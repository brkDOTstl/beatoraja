package bms.player.beatoraja.play;

import static bms.player.beatoraja.skin.SkinProperty.*;

import java.util.List;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Level;
import java.util.logging.Logger;

import bms.model.BMSModel;
import bms.model.TimeLine;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.JudgeEventQueue;
import bms.player.beatoraja.input.KeyInputLog;
import bms.player.beatoraja.skin.SkinPropertyMapper;

/**
 * キー入力処理用スレッド
 *
 * @author exch
 */
class KeyInputProccessor {

	private final BMSPlayer player;

	private JudgeThread judge;
	private SecondaryJudgingGroup secondaryJudging;

	private long prevtime = -1;
	private int[] scratch;
	private int[] scratchKey;

	private final LaneProperty laneProperty;

	//キービーム判定同期用
	private boolean isJudgeStarted = false;

	//キービーム停止用
	private boolean keyBeamStop = false;

	public KeyInputProccessor(BMSPlayer player, LaneProperty laneProperty) {
		this.player = player;
		this.laneProperty = laneProperty;
		this.scratch = new int[laneProperty.getScratchKeyAssign().length];
		this.scratchKey = new int[laneProperty.getScratchKeyAssign().length];
	}

	public void startJudge(BMSModel model, KeyInputLog[] keylog, long milliMarginTime) {
		startJudge(model, keylog, milliMarginTime, null);
	}

	void setSecondaryJudging(SecondaryJudgingGroup secondaryJudging) {
		this.secondaryJudging = secondaryJudging;
	}

	public void startJudge(BMSModel model, KeyInputLog[] keylog, long milliMarginTime, int[] keyboardKeys) {
        startJudge(model, keylog, milliMarginTime, keyboardKeys, null);
    }

    public void startJudge(BMSModel model, KeyInputLog[] keylog, long milliMarginTime,
            int[] keyboardKeys, int[] controllerKeys) {
        startJudge(model, keylog, milliMarginTime, keyboardKeys, controllerKeys, null);
    }

    public void startJudge(BMSModel model, KeyInputLog[] keylog, long milliMarginTime,
            int[] keyboardKeys, int[] controllerKeys, int[] mouseScratchKeys) {
		player.main.getInputProcessor().beginInputJudge(keyboardKeys, controllerKeys, mouseScratchKeys, keylog != null);
		judge = new JudgeThread(model.getAllTimeLines(), keylog, milliMarginTime);
		judge.start();
		isJudgeStarted = true;
	}

	public void input() {
		final MainController main = player.main;
		final long now = player.timer.getNowTime();
		final BMSPlayerInputProcessor input = main.getInputProcessor();
		final long[] auto_presstime = player.getJudgeManager().getAutoPresstime();
		// オートプレイでは入力を無効にしているので、自動で押したキーだけを見る
		final boolean autoplay = player.resource.getPlayMode().mode == BMSPlayerMode.Mode.AUTOPLAY;

		final int[] laneoffset = laneProperty.getLaneSkinOffset();
		for (int lane = 0; lane < laneoffset.length; lane++) {
			// キービームフラグON/OFF
			final int offset = laneoffset[lane];
			boolean pressed = false;
			boolean scratch = false;
			if(!keyBeamStop) {
				for (int key : laneProperty.getLaneKeyAssign()[lane]) {
					if ((!autoplay && input.getKeyState(key)) || auto_presstime[key] != Long.MIN_VALUE) {
						pressed = true;
						if(laneProperty.getLaneScratchAssign()[lane] != -1
								&& scratchKey[laneProperty.getLaneScratchAssign()[lane]] != key) {
							scratch = true;
							scratchKey[laneProperty.getLaneScratchAssign()[lane]] = key;
						}
					}
				}
			}
			final int timerOn = SkinPropertyMapper.keyOnTimerId(laneProperty.getLanePlayer()[lane], offset);
			final int timerOff = SkinPropertyMapper.keyOffTimerId(laneProperty.getLanePlayer()[lane], offset);
			if (pressed) {
				if(!isJudgeStarted || player.resource.getPlayMode().mode == BMSPlayerMode.Mode.AUTOPLAY) {
					if (!player.timer.isTimerOn(timerOn) || scratch) {
						player.timer.setTimerOn(timerOn);
						player.timer.setTimerOff(timerOff);
					}
				}
			} else {
				if (player.timer.isTimerOn(timerOn)) {
					player.timer.setTimerOn(timerOff);
					player.timer.setTimerOff(timerOn);
				}
			}
		}

		if(prevtime >= 0) {
			final long deltatime = now - prevtime;
			for (int s = 0; s < scratch.length; s++) {
				scratch[s] += s % 2 == 0 ? 2160 - deltatime : deltatime;
				final int key0 = laneProperty.getScratchKeyAssign()[s][1];
				final int key1 = laneProperty.getScratchKeyAssign()[s][0];
				if ((!autoplay && input.getKeyState(key0)) || auto_presstime[key0] != Long.MIN_VALUE) {
					scratch[s] += deltatime * 2;
				} else if ((!autoplay && input.getKeyState(key1)) || auto_presstime[key1] != Long.MIN_VALUE) {
					scratch[s] += 2160 - deltatime * 2;
				}
				scratch[s] %= 2160;
				
				player.getOffsetValue(OFFSET_SCRATCHANGLE_1P + s).r = scratch[s] / 6;
			}
		}
		prevtime = now;
	}

	// キービームフラグON 判定同期用
	public void inputKeyOn(int lane) {
		final int offset = laneProperty.getLaneSkinOffset()[lane];
		if(!keyBeamStop) {
			final int timerOn = SkinPropertyMapper.keyOnTimerId(laneProperty.getLanePlayer()[lane], offset);
			final int timerOff = SkinPropertyMapper.keyOffTimerId(laneProperty.getLanePlayer()[lane], offset);
			if (!player.timer.isTimerOn(timerOn) || laneProperty.getLaneScratchAssign()[lane] != -1) {
				player.timer.setTimerOn(timerOn);
				player.timer.setTimerOff(timerOff);
			}
		}
	}

	public List<SecondaryJudgingGroup.Result> stopJudge(boolean primaryFinished) {
		if (judge != null) {
			keyBeamStop = true;
			isJudgeStarted = false;
			judge.stop = true;
			LockSupport.unpark(judge);
			judge.interrupt();
			if (!joinJudge(judge, STOP_TIMEOUT_MS)) {
				// 音声デバイスの停止などで戻らなくても、ゲームは落とさずスコアの保存へ進む。 / Keep the game and the score even if the thread is stuck.
				Logger.getGlobal().severe("判定スレッドが停止しませんでした");
			}
			player.main.getInputProcessor().endInputJudge();
			judge = null;
			var secondary = secondaryJudging;
			secondaryJudging = null;
			return secondary != null ? secondary.finish(primaryFinished) : List.of();
		}
		secondaryJudging = null;
		return List.of();
	}

	private static final long STOP_TIMEOUT_MS = 5000;

	/** 割り込まれても時間いっぱいまで待つ / Waits out the timeout even when this thread is interrupted */
	static boolean joinJudge(Thread thread, long timeoutMs) {
		final long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
		boolean interrupted = false;
		for (long rest = timeoutMs; rest > 0 && thread.isAlive(); rest = (deadline - System.nanoTime()) / 1_000_000L) {
			try {
				thread.join(rest);
			} catch (InterruptedException e) {
				interrupted = true;
			}
		}
		if (interrupted) Thread.currentThread().interrupt();
		return !thread.isAlive();
	}

	public void setKeyBeamStop(boolean inputStop) {
		this.keyBeamStop = inputStop;
	}

	/**
	 * プレイログからのキー自動入力、判定処理用スレッド
	 */
	class JudgeThread extends Thread {

		// TODO 判定処理スレッドはJudgeManagerに渡した方がいいかも

		private final TimeLine[] timelines;
		private volatile boolean stop = false;
		/**
		 * 自動入力するキー入力ログ
		 */
		private final KeyInputLog[] keylog;
		private final long microMarginTime;

		public JudgeThread(TimeLine[] timelines, KeyInputLog[] keylog, long milliMarginTime) {
			this.timelines = timelines;
			this.keylog = keylog;
			this.microMarginTime = milliMarginTime * 1000;
		}

		private static final long IDLE_SWEEP_US = 1000L;

		// A legacy replay slot keeps only the last edge in a render step.
		// Splitting that step can turn a missed short tap into a hit. Mixed
		// replays share one timeline, so one legacy key pins the whole replay.
		private boolean canUseRealtimeClock(JudgeEventQueue queue) {
			if (keylog == null) return true;
			if (queue == null) return false;
			for (KeyInputLog event : keylog) {
				if (!queue.isQueued(event.getKeycode())) return false;
			}
			return true;
		}

		@Override
		public void run() {
			int index = 0;

			long maxJudgeStepUs = 0;
			final BMSPlayerInputProcessor input = player.main.getInputProcessor();
			final JudgeEventQueue queue = input != null ? input.getJudgeEventQueue() : null;
			final AbstractJudgeManager judge = player.getJudgeManager();
			final long lasttime = timelines[timelines.length - 1].getMicroTime() + BMSPlayer.TIME_MARGIN * 1000;

			final Thread self = Thread.currentThread();
			final boolean allowRealtime = canUseRealtimeClock(queue);
			final boolean wakeEnabled = keylog == null && bms.player.beatoraja.TimerManager.isRealtimeJudgeClockEnabled();
			if (queue != null && wakeEnabled) {
				queue.setWakeListener(() -> LockSupport.unpark(self));
			}

			long prevtime = -1;
			boolean judgeFailed = false;
			try {
				while (!stop) {
					final boolean realtime = allowRealtime && player.timer.hasRealtimePlayClock();
					long mtime = realtime
							? player.timer.getRealtimePlayMicroTime()
							: player.timer.getNowMicroTime(TIMER_PLAY);
					if (realtime && prevtime != -1 && mtime < prevtime) {
						mtime = prevtime;
					}

					final boolean hasInput = queue != null && queue.available() > 0;
					final boolean replayDue = keylog != null && index < keylog.length
							&& keylog[index].getTime() + microMarginTime <= mtime;
					final boolean shouldUpdate = realtime
							? (prevtime == -1 || hasInput || replayDue || (mtime - prevtime) >= IDLE_SWEEP_US || mtime >= lasttime)
							: (mtime != prevtime);

					if (shouldUpdate) {
						// リプレイデータ再生
						if (keylog != null) {
							while (index < keylog.length && keylog[index].getTime() + microMarginTime <= mtime) {
								final KeyInputLog key = keylog[index];
								input.setKeyState(key.getKeycode(), key.isPressed(), key.getTime() + microMarginTime);
								index++;
							}
						}

						try {
							judge.update(mtime, secondaryJudging);
						} catch (RuntimeException e) {
							// ここで抜けると、曲の残りが判定されないまま続く。 / Leaving here would let the song run on with nothing judged.
							if (!judgeFailed) {
								judgeFailed = true;
								Logger.getGlobal().log(Level.SEVERE, "判定処理中の例外", e);
								player.judgingFailed();
							}
						}

						if (prevtime != -1) {
							maxJudgeStepUs = Math.max(maxJudgeStepUs, mtime - prevtime);
						}

						prevtime = mtime;
					} else if (realtime) {
						long waitUs = IDLE_SWEEP_US - Math.max(0L, mtime - prevtime);
						if (keylog != null && index < keylog.length) {
							long untilReplay = (keylog[index].getTime() + microMarginTime) - mtime;
							if (untilReplay > 0L && untilReplay < waitUs) {
								waitUs = untilReplay;
							}
						}
						LockSupport.parkNanos(Math.max(50_000L, waitUs * 1000L));
					} else {
						try {
							sleep(0, 500000);
						} catch (InterruptedException e) {
						}
					}

					if (mtime >= lasttime) {
						break;
					}
				}
			} finally {
				if (queue != null && wakeEnabled) {
					queue.setWakeListener(null);
				}
			}

			if (keylog != null) {
				input.resetAllKeyState();
			}

			Logger.getGlobal().info("入力パフォーマンス(max ms) : " + maxJudgeStepUs / 1000.0);
		}
	}
}
