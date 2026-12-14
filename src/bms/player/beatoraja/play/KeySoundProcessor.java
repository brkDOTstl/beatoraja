package bms.player.beatoraja.play;

import static bms.player.beatoraja.skin.SkinProperty.TIMER_PLAY;

import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;
import java.util.stream.Stream;

import bms.model.BMSModel;
import bms.model.Note;
import bms.model.TimeLine;
import bms.player.beatoraja.audio.AudioBus;
import bms.player.beatoraja.audio.AudioDriver;

/**
 * キー音処理用クラス
 * 
 * @author exch
 */
public class KeySoundProcessor {

	private final AudioDriver audio;
	private final LongSupplier playMicroTimeSupplier;
	private final DoubleSupplier bgVolumeSupplier;
	private final ReentrantLock playGate;
	/**
	 * BGレーン再生用スレッド
	 */
	private AutoplayThread autoThread;

	public KeySoundProcessor(BMSPlayer player) {
		this(player.main.getAudioProcessor(),
				() -> player.timer.getNowMicroTime(TIMER_PLAY),
				() -> player.resource.getConfig().getAudioConfig().getBgvolume(),
				player.main.getBgmPlayGate());
	}

	KeySoundProcessor(AudioDriver audio, LongSupplier playMicroTimeSupplier, DoubleSupplier bgVolumeSupplier) {
		this(audio, playMicroTimeSupplier, bgVolumeSupplier, new ReentrantLock());
	}

	KeySoundProcessor(AudioDriver audio, LongSupplier playMicroTimeSupplier, DoubleSupplier bgVolumeSupplier,
			ReentrantLock playGate) {
		this.audio = audio;
		this.playMicroTimeSupplier = playMicroTimeSupplier;
		this.bgVolumeSupplier = bgVolumeSupplier;
		this.playGate = playGate != null ? playGate : new ReentrantLock();
	}

	public synchronized void startBGPlay(BMSModel model, long starttime) {
		stopBGPlay();
		AutoplayThread next = new AutoplayThread(model, starttime);
		autoThread = next;
		next.start();
	}

	public synchronized void stopBGPlay() {
		if (autoThread != null) {
			autoThread.requestStop();
			autoThread = null;
		}
	}

	synchronized AutoplayThread currentThreadForTest() {
		return autoThread;
	}

	/**
	 * BGレーン再生用スレッド
	 *
	 * @author exch
	 */
	class AutoplayThread extends Thread {

		private volatile boolean stop = false;

		private final long starttime;
		final TimeLine[] timelines;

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
			interrupt();
		}

		@Override
		public void run() {
			int p = 0;
			while (p < timelines.length && timelines[p].getMicroTime() < starttime) {
				p++;
			}

			while (!stop && p < timelines.length) {
				final long time = playMicroTimeSupplier.getAsLong();
				// BGレーン再生
				while (!stop && p < timelines.length && timelines[p].getMicroTime() <= time) {
					final float bgVolume = (float) bgVolumeSupplier.getAsDouble();
					for (Note n : timelines[p].getBackGroundNotes()) {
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
							audio.play(n, bgVolume, 0, AudioBus.BG);
						} finally {
							playGate.unlock();
						}
					}
					p++;
				}
				if (stop || p >= timelines.length) {
					break;
				}
				final long sleepMicros = timelines[p].getMicroTime() - time;
				if (sleepMicros >= 1000) {
					try {
						sleep(sleepMicros / 1000);
					} catch (InterruptedException e) {
						if (stop) {
							return;
						}
					}
				} else if (sleepMicros > 0) {
					LockSupport.parkNanos(sleepMicros * 1000L);
				}
			}
		}
	}
}
