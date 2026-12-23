package bms.player.beatoraja.play;

import static bms.player.beatoraja.skin.SkinProperty.TIMER_PLAY;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;
import java.util.stream.Stream;

import bms.model.BMSModel;
import bms.model.Note;
import bms.model.TimeLine;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.audio.AudioBus;
import bms.player.beatoraja.audio.AudioDriver;
import bms.player.beatoraja.input.HighResPacer;

/**
 * キー音処理用クラス
 * 
 * @author exch
 */
public class KeySoundProcessor {

	public static final String REALTIME_BGM_CLOCK_PROPERTY = "beatoraja.realtimeBgmClock";
	private static final String AUDIO_DIAGNOSTICS_PROPERTY = "beatoraja.audioDiagnostics";

	private static final long HIGH_RES_HANDOFF_NANOS = 22_000_000L;
	private static final long HIGH_RES_GUARD_NANOS = 20_000_000L;
	private static final long MAX_COARSE_PARK_NANOS = 250_000_000L;
	private static final long PAUSED_PARK_NANOS = 20_000_000L;
	/** 次の音までの待ちの上限(μs)。再生速度の変更や停止にこの間隔で追従する / Longest single wait; speed changes and stops are noticed this often */
	static final long MAX_WAIT_MICROS = 10_000;
	private static final long LEGACY_MAX_PARK_NANOS = MAX_WAIT_MICROS * 1000L;
	private static final long MAX_QUOTIENT_FOR_NANOS = Long.MAX_VALUE / 100_000L;

	private static final VarHandle CLOCK_CHANGE_SEQ;
	static {
		try {
			CLOCK_CHANGE_SEQ = MethodHandles.lookup().findVarHandle(
					KeySoundProcessor.class, "clockChangeSeq", long.class);
		} catch (ReflectiveOperationException e) {
			throw new ExceptionInInitializerError(e);
		}
	}

	private final AudioDriver audio;
	private final Supplier<TimerManager.PlayClockSnapshot> playClockSupplier;
	private final DoubleSupplier bgVolumeSupplier;
	private final ReentrantLock playGate;
	private final Supplier<HighResPacer> pacerFactory;
	private volatile long clockChangeSeq;
	/**
	 * BGレーン再生用スレッド
	 */
	private volatile AutoplayThread autoThread;
	private volatile AutoplayThread lastStartedThread;
	private volatile BgmDispatchSummary lastDispatchSummary;

	public static boolean isRealtimeBgmClockEnabled() {
		return !"false".equalsIgnoreCase(System.getProperty(REALTIME_BGM_CLOCK_PROPERTY));
	}

	private static boolean isAudioDiagnosticsEnabled() {
		return Boolean.getBoolean(AUDIO_DIAGNOSTICS_PROPERTY);
	}

	public KeySoundProcessor(BMSPlayer player) {
		this(player.main.getAudioProcessor(),
				player.timer,
				player::getPlaySpeed,
				() -> player.resource.getConfig().getAudioConfig().getBgvolume(),
				player.main.getBgmPlayGate(),
				HighResPacer::openForCurrentThread);
	}

	KeySoundProcessor(AudioDriver audio, LongSupplier playMicroTimeSupplier, DoubleSupplier bgVolumeSupplier) {
		this(audio, playMicroTimeSupplier, bgVolumeSupplier, new ReentrantLock());
	}

	KeySoundProcessor(AudioDriver audio, LongSupplier playMicroTimeSupplier, DoubleSupplier bgVolumeSupplier,
			ReentrantLock playGate) {
		this(audio,
				() -> new TimerManager.PlayClockSnapshot(
						playMicroTimeSupplier.getAsLong(), 100, 0L, System.nanoTime(), false),
				bgVolumeSupplier,
				playGate,
				null,
				false);
	}

	KeySoundProcessor(AudioDriver audio,
			Supplier<TimerManager.PlayClockSnapshot> playClockSupplier,
			DoubleSupplier bgVolumeSupplier,
			ReentrantLock playGate,
			Supplier<HighResPacer> pacerFactory) {
		this(audio, playClockSupplier, bgVolumeSupplier, playGate, pacerFactory, true);
	}

	KeySoundProcessor(AudioDriver audio,
			TimerManager timer,
			IntSupplier playSpeedSupplier,
			DoubleSupplier bgVolumeSupplier,
			ReentrantLock playGate,
			Supplier<HighResPacer> pacerFactory) {
		this(audio,
				productionPlayClockSupplier(timer, playSpeedSupplier),
				bgVolumeSupplier,
				playGate,
				pacerFactory,
				true);
	}

	private KeySoundProcessor(AudioDriver audio,
			Supplier<TimerManager.PlayClockSnapshot> playClockSupplier,
			DoubleSupplier bgVolumeSupplier,
			ReentrantLock playGate,
			Supplier<HighResPacer> pacerFactory,
			boolean defaultPacerIfNull) {
		this.audio = audio;
		this.playClockSupplier = playClockSupplier;
		this.bgVolumeSupplier = bgVolumeSupplier;
		this.playGate = playGate != null ? playGate : new ReentrantLock();
		this.pacerFactory = pacerFactory != null
				? pacerFactory
				: (defaultPacerIfNull ? HighResPacer::openForCurrentThread : null);
	}

	private static Supplier<TimerManager.PlayClockSnapshot> productionPlayClockSupplier(
			TimerManager timer, IntSupplier playSpeedSupplier) {
		return () -> {
			if (isRealtimeBgmClockEnabled() && timer.hasRealtimePlayClock()) {
				TimerManager.PlayClockSnapshot snapshot = timer.getPlayClockSnapshot();
				if (snapshot.realtime()) {
					return snapshot;
				}
			}
			int speed = playSpeedSupplier != null ? playSpeedSupplier.getAsInt() : 100;
			return new TimerManager.PlayClockSnapshot(
					timer.getNowMicroTime(TIMER_PLAY),
					speed,
					0L,
					System.nanoTime(),
					false);
		};
	}

	public synchronized void startBGPlay(BMSModel model, long starttime) {
		stopBGPlay();
		lastDispatchSummary = null;
		AutoplayThread next = new AutoplayThread(model, starttime);
		autoThread = next;
		lastStartedThread = next;
		next.start();
	}

	public synchronized void stopBGPlay() {
		AutoplayThread current = autoThread;
		if (current != null) {
			current.requestStop();
			autoThread = null;
		}
	}

	/**
	 * いまの譜面上の時刻(μs)。プレイタイマーは描画のたびにしか進まないので、前の描画からの経過を時計で足す。
	 * 再生速度が 100% でないときは、前の描画からの経過にだけ速度を掛ける(それまでの分はプレイタイマーに反映済み)。
	 * The chart time now: the play timer only moves once per frame, so the time since that frame is added from the clock,
	 * scaled by the play speed (earlier frames already carry the speed in the play timer).
	 *
	 * @param clockMicro 時計から読んだ今の時刻 / now, read from the clock
	 * @param frameMicro 前の描画の時刻 / time of the last frame
	 * @param playStartMicro プレイタイマーの開始時刻 / start of the play timer
	 * @param speed 再生速度(%) / play speed in percent
	 */
	static long chartTime(long clockMicro, long frameMicro, long playStartMicro, int speed) {
		return (clockMicro - playStartMicro) + (clockMicro - frameMicro) * (speed - 100) / 100;
	}

	/** 譜面上の時間を、再生速度での実時間(μs)に直す / Converts a chart-time span to real time at the play speed */
	static long realMicros(long chartMicros, int speed) {
		return chartMicros * 100 / Math.max(1, speed);
	}

	void notifyPlayClockChanged() {
		CLOCK_CHANGE_SEQ.getAndAdd(this, 1L);
		AutoplayThread active = autoThread;
		if (active != null) {
			LockSupport.unpark(active);
		}
	}

	synchronized AutoplayThread currentThreadForTest() {
		return autoThread;
	}

	BgmDispatchSummary lastDispatchSummaryForTest() {
		return lastDispatchSummary;
	}

	static long computeWallRemainingNanos(long chartRemainingMicro, int playSpeedPercent) {
		if (chartRemainingMicro <= 0L || playSpeedPercent <= 0) {
			return 0L;
		}
		if (playSpeedPercent == 100) {
			return chartRemainingMicro > Long.MAX_VALUE / 1000L
					? Long.MAX_VALUE
					: chartRemainingMicro * 1000L;
		}
		long speed = playSpeedPercent;
		long q = chartRemainingMicro / speed;
		if (q > MAX_QUOTIENT_FOR_NANOS) {
			return Long.MAX_VALUE;
		}
		long r = chartRemainingMicro % speed;
		long qNanos = q * 100_000L;
		long rNanos = (r * 100_000L + speed - 1L) / speed;
		return qNanos > Long.MAX_VALUE - rNanos ? Long.MAX_VALUE : qNanos + rNanos;
	}

	private static long safeSubtractPositive(long targetMicro, long currentMicro) {
		if (targetMicro <= currentMicro) {
			return 0L;
		}
		if (currentMicro < 0L && targetMicro > Long.MAX_VALUE + currentMicro) {
			return Long.MAX_VALUE;
		}
		return targetMicro - currentMicro;
	}

	record BgmDispatchSummary(
			long timelines,
			long notes,
			long count,
			double meanUs,
			long maxUs,
			long p95UpperUs,
			long over1ms,
			long over5ms,
			long earlyCount) {
	}

	private static final class BgmDispatchStats {
		private final long[] buckets = new long[32];
		private long timelines;
		private long notes;
		private long count;
		private long totalUs;
		private long maxUs;
		private long over1ms;
		private long over5ms;
		private long earlyCount;

		void recordTimeline(long targetNoteMicro, long actualPlayMicro, boolean realtime) {
			timelines++;
			if (!realtime) {
				return;
			}
			long latenessUs = actualPlayMicro - targetNoteMicro;
			count++;
			totalUs += latenessUs;
			if (latenessUs < 0L) {
				earlyCount++;
			} else {
				if (latenessUs > maxUs) {
					maxUs = latenessUs;
				}
				if (latenessUs > 1_000L) {
					over1ms++;
				}
				if (latenessUs > 5_000L) {
					over5ms++;
				}
			}
			long bucketUs = Math.max(0L, latenessUs);
			int bucket = bucketUs <= 1L ? 0 : Math.min(31, 64 - Long.numberOfLeadingZeros(bucketUs - 1L));
			buckets[bucket]++;
		}

		void recordNote() {
			notes++;
		}

		BgmDispatchSummary finishAndLog() {
			long p95UpperUs = 0L;
			if (count > 0L) {
				long rank = (long) Math.ceil(count * 0.95);
				long seen = 0L;
				for (int i = 0; i < buckets.length; i++) {
					seen += buckets[i];
					if (seen >= rank) {
						p95UpperUs = i == 31 ? Long.MAX_VALUE : (1L << i);
						break;
					}
				}
			}
			double meanUs = count > 0L ? totalUs / (double) count : 0.0;
			BgmDispatchSummary summary = new BgmDispatchSummary(
					timelines, notes, count, meanUs, maxUs, p95UpperUs, over1ms, over5ms, earlyCount);
			Logger.getGlobal().info(String.format(Locale.ROOT,
					"BGM dispatch diagnostics [softwareDispatchOnly=true, hardwareLatencyMeasured=false, latenessUnit=chartMicros] "
							+ "timelines=%d, notes=%d, count=%d, meanUs=%.1f, maxUs=%d, p95UpperUs=%d, "
							+ "over1ms=%d, over5ms=%d, earlyCount=%d",
					summary.timelines(), summary.notes(), summary.count(), summary.meanUs(),
					summary.maxUs(), summary.p95UpperUs(), summary.over1ms(), summary.over5ms(),
					summary.earlyCount()));
			return summary;
		}
	}

	private record PreStartCandidate(Note note, long triggerMicro) {
	}

	private record ResumedDispatch(Note note, long sourceElapsedUs) {
	}

	private float safeGlobalPitch() {
		try {
			return audio.getGlobalPitch();
		} catch (NullPointerException e) {
			return 1.0f;
		}
	}

	private long safeNoteDurationMicros(Note note) {
		try {
			return audio.getNoteDurationMicros(note);
		} catch (NullPointerException e) {
			return 0L;
		}
	}

	private static Map<Integer, PreStartCandidate> recordPreStartTrigger(
			Map<Integer, PreStartCandidate> map, Note note, long triggerMicro) {
		final int wav = note.getWav();
		if (wav < 0) {
			return map;
		}
		if (map == null) {
			map = new LinkedHashMap<>();
		}
		map.put(wav, new PreStartCandidate(note, triggerMicro));
		return map;
	}

	/**
	 * BGレーン再生用スレッド
	 *
	 * @author exch
	 */
	class AutoplayThread extends Thread {

		private volatile boolean stop = false;
		private volatile BgmDispatchSummary dispatchSummary;

		private final long starttime;
		final TimeLine[] timelines;
		private long seenClockChangeSeq;
		private final BooleanSupplier waitAbortCheck = () -> stop || clockChangeSeq != seenClockChangeSeq;

		public AutoplayThread(BMSModel model, long starttime) {
			super("beatoraja-bgm-autoplay");
			setDaemon(true);
			this.starttime = starttime;
			timelines = Stream.of(model.getAllTimeLines())
					.filter(tl -> tl.getBackGroundNotes().length > 0)
					.toArray(TimeLine[]::new);
		}

		void requestStop() {
			stop = true;
			LockSupport.unpark(this);
			interrupt();
		}

		BgmDispatchSummary dispatchSummaryForTest() {
			return dispatchSummary;
		}

		private void finishStats(BgmDispatchStats stats) {
			if (stats != null) {
				BgmDispatchSummary summary = stats.finishAndLog();
				this.dispatchSummary = summary;
				if (lastStartedThread == this) {
					lastDispatchSummary = summary;
				}
			}
		}

		private List<ResumedDispatch> collectPreStartDispatches(int preStartEndIndex) {
			if (starttime <= 0L || preStartEndIndex <= 0 || stop) {
				return List.of();
			}
			Map<Integer, PreStartCandidate> lastTriggers = null;
			for (int i = 0; i < preStartEndIndex; i++) {
				final long tlMicro = timelines[i].getMicroTime();
				for (Note bg : timelines[i].getBackGroundNotes()) {
					if (bg == null) {
						continue;
					}
					lastTriggers = recordPreStartTrigger(lastTriggers, bg, tlMicro);
					for (Note layer : bg.getLayeredNotes()) {
						if (layer != null) {
							lastTriggers = recordPreStartTrigger(lastTriggers, layer, tlMicro);
						}
					}
				}
			}
			if (lastTriggers == null || lastTriggers.isEmpty()) {
				return List.of();
			}
			final float gp = safeGlobalPitch();
			final double pitchScale = (Float.isFinite(gp) && gp > 0f) ? gp : 1.0;
			List<ResumedDispatch> result = null;
			for (PreStartCandidate cand : lastTriggers.values()) {
				if (stop) {
					return List.of();
				}
				final long elapsedChartUs = starttime - cand.triggerMicro();
				if (elapsedChartUs <= 0L) {
					continue;
				}
				final long assetDurationUs = safeNoteDurationMicros(cand.note());
				if (assetDurationUs <= 0L) {
					continue;
				}
				final long sourceElapsedUs = Math.round(elapsedChartUs * pitchScale);
				if (sourceElapsedUs <= 0L || sourceElapsedUs >= assetDurationUs) {
					continue;
				}
				if (result == null) {
					result = new ArrayList<>();
				}
				result.add(new ResumedDispatch(cand.note(), sourceElapsedUs));
			}
			return result != null ? result : List.of();
		}

		@Override
		public void run() {
			int p = 0;
			while (p < timelines.length && timelines[p].getMicroTime() < starttime) {
				p++;
			}
			final List<ResumedDispatch> preStartDispatches = collectPreStartDispatches(p);
			int preStartIndex = 0;
			final int preStartCount = preStartDispatches.size();
			int noteIndex = 0;
			boolean timelineRecorded = false;
			final BgmDispatchStats stats = isAudioDiagnosticsEnabled() ? new BgmDispatchStats() : null;
			if (stop || (preStartIndex >= preStartCount && p >= timelines.length)) {
				finishStats(stats);
				return;
			}

			try (HighResPacer pacer = pacerFactory != null ? pacerFactory.get() : null) {
				while (!stop && (preStartIndex < preStartCount || p < timelines.length)) {
					seenClockChangeSeq = clockChangeSeq;
					final TimerManager.PlayClockSnapshot snapshot = playClockSupplier.get();
					long time = snapshot.playMicro();

					// BGレーン再生 (never dispatch any BG note early, even after playGate contention/rewind)
					boolean dispatchedAny = false;
					boolean rewound = false;
					if (!stop && preStartIndex < preStartCount && starttime <= time) {
						final float bgVolume = (float) bgVolumeSupplier.getAsDouble();
						while (preStartIndex < preStartCount) {
							if (stop) {
								return;
							}
							while (true) {
								try {
									playGate.lockInterruptibly();
									break;
								} catch (InterruptedException e) {
									if (stop) {
										return;
									}
								}
							}
							try {
								if (stop) {
									return;
								}
								final TimerManager.PlayClockSnapshot latest = playClockSupplier.get();
								if (stop) {
									return;
								}
								final long latestTime = latest.playMicro();
								time = latestTime;
								if (latestTime < starttime) {
									rewound = true;
									break;
								}
								final ResumedDispatch dispatch = preStartDispatches.get(preStartIndex);
								if (audio.playResumed(dispatch.note(), bgVolume, 0, AudioBus.BG, dispatch.sourceElapsedUs())
										&& stats != null) {
									stats.recordNote();
								}
								preStartIndex++;
								dispatchedAny = true;
							} finally {
								playGate.unlock();
							}
						}
					}
					while (!stop && !rewound && preStartIndex >= preStartCount
							&& p < timelines.length && timelines[p].getMicroTime() <= time) {
						final long targetMicro = timelines[p].getMicroTime();
						final Note[] bgNotes = timelines[p].getBackGroundNotes();
						final float bgVolume = (float) bgVolumeSupplier.getAsDouble();
						while (noteIndex < bgNotes.length) {
							if (stop) {
								return;
							}
							while (true) {
								try {
									playGate.lockInterruptibly();
									break;
								} catch (InterruptedException e) {
									if (stop) {
										return;
									}
								}
							}
							try {
								if (stop) {
									return;
								}
								final TimerManager.PlayClockSnapshot latest = playClockSupplier.get();
								if (stop) {
									return;
								}
								final long latestTime = latest.playMicro();
								time = latestTime;
								if (latestTime < targetMicro) {
									rewound = true;
									break;
								}
								if (stats != null && !timelineRecorded) {
									stats.recordTimeline(targetMicro, latestTime, latest.realtime());
									timelineRecorded = true;
								}
								audio.play(bgNotes[noteIndex], bgVolume, 0, AudioBus.BG);
								if (stats != null) {
									stats.recordNote();
								}
								noteIndex++;
							} finally {
								playGate.unlock();
							}
						}
						if (rewound) {
							break;
						}
						dispatchedAny = true;
						p++;
						noteIndex = 0;
						timelineRecorded = false;
					}
					if (stop || (preStartIndex >= preStartCount && p >= timelines.length)) {
						break;
					}
					// Re-read current clock after dispatching a batch or rewinding before waiting.
					if (dispatchedAny || rewound) {
						continue;
					}
					if (stop) {
						break;
					}
					if (clockChangeSeq != seenClockChangeSeq) {
						continue;
					}

					final int speed = snapshot.playSpeedPercent();
					if (speed <= 0) {
						LockSupport.parkNanos(PAUSED_PARK_NANOS);
						if (Thread.interrupted() && stop) {
							break;
						}
						continue;
					}

					final long nextTargetMicro = preStartIndex < preStartCount
							? starttime
							: timelines[p].getMicroTime();
					final long chartRemainingMicro = safeSubtractPositive(nextTargetMicro, time);
					final long wallRemainingNanos = computeWallRemainingNanos(chartRemainingMicro, speed);

					if (snapshot.realtime()) {
						if (wallRemainingNanos > HIGH_RES_HANDOFF_NANOS) {
							long coarseParkNanos = Math.min(
									wallRemainingNanos - HIGH_RES_GUARD_NANOS,
									MAX_COARSE_PARK_NANOS);
							LockSupport.parkNanos(coarseParkNanos);
							if (Thread.interrupted() && stop) {
								break;
							}
						} else if (pacer != null) {
							pacer.waitUntil(snapshot.wallNanos() + wallRemainingNanos, waitAbortCheck);
							if (Thread.interrupted() && stop) {
								break;
							}
							if (wallRemainingNanos <= HighResPacer.EARLY_TOLERANCE_NANOS && !stop) {
								Thread.onSpinWait();
							}
						} else {
							LockSupport.parkNanos(Math.min(wallRemainingNanos, LEGACY_MAX_PARK_NANOS));
							if (Thread.interrupted() && stop) {
								break;
							}
						}
					} else {
						LockSupport.parkNanos(Math.min(wallRemainingNanos, LEGACY_MAX_PARK_NANOS));
						if (Thread.interrupted() && stop) {
							break;
						}
					}
				}
			} finally {
				finishStats(stats);
			}
		}
	}
}
