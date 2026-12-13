package bms.player.beatoraja;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import java.util.function.LongSupplier;

import bms.player.beatoraja.skin.SkinProperty;

/**
 * タイマー管理用クラス
 * 
 * @author exch
 */
public class TimerManager {

	public static final String REALTIME_JUDGE_CLOCK_PROPERTY = "beatoraja.realtimeJudgeClock";

	private static final VarHandle TIMER_ARRAY = MethodHandles.arrayElementVarHandle(long[].class);

	/**
	 * Immutable monotonic play-clock anchor published by the render thread so JudgeThread can
	 * read sub-millisecond gameplay time independently of render frame cadence or VSync.
	 */
	private record PlayClockAnchor(long anchorClockNanos, long basePlayMicro, int playSpeedPercent, long epoch) {
		long playMicroAt(long nowNanos) {
			long deltaMicro = (nowNanos - anchorClockNanos) / 1000L;
			if (deltaMicro <= 0L) {
				return basePlayMicro;
			}
			if (playSpeedPercent == 100) {
				return basePlayMicro + deltaMicro;
			}
			return basePlayMicro + (deltaMicro * playSpeedPercent) / 100L;
		}
	}

	/**
	 * 状態の開始時間
	 */
	private volatile long starttime;
	private volatile long nowmicrotime;

	public static final int timerCount = SkinProperty.TIMER_MAX + 1;
	private final long[] timer = new long[timerCount];

	private MainState current;

	/** ナノ秒の時計。通常は System.nanoTime、スキンプレビューでは専用の時計を使う */
	private final LongSupplier clock;

	private volatile PlayClockAnchor playClockAnchor;
	private long playClockEpoch;

	public TimerManager() {
		this(System::nanoTime);
	}

	public TimerManager(LongSupplier clock) {
		this.clock = clock;
	}

	public static boolean isRealtimeJudgeClockEnabled() {
		return !"false".equalsIgnoreCase(System.getProperty(REALTIME_JUDGE_CLOCK_PROPERTY));
	}

	public long getStartTime() {
		return starttime / 1000000;
	}

	public long getStartMicroTime() {
		return starttime / 1000;
	}

	public long getNowTime() {
		return nowmicrotime / 1000;
	}

	public long getNowTime(int id) {
		if(isTimerOn(id)) {
			return (nowmicrotime - getMicroTimer(id)) / 1000;
		}
		return 0;
	}

	public long getNowMicroTime() {
		return nowmicrotime;
	}

	public long getNowMicroTime(int id) {
		if(isTimerOn(id)) {
			return nowmicrotime - getMicroTimer(id);
		}
		return 0;
	}

	/**
	 * Publishes an atomic realtime play-clock anchor anchored at {@code anchorMicroSinceStart}
	 * (the same frame timestamp written to {@code TIMER_PLAY}) with initial play time {@code basePlayMicro}.
	 */
	public void startPlayClock(long anchorMicroSinceStart, long basePlayMicro, int playSpeedPercent) {
		long anchorNanos = starttime + anchorMicroSinceStart * 1000L;
		playClockAnchor = new PlayClockAnchor(anchorNanos, basePlayMicro, Math.max(0, playSpeedPercent), ++playClockEpoch);
	}

	/**
	 * Atomically re-anchors the realtime play clock when play speed changes (Practice / Fast-forward),
	 * preserving monotonic continuity from the current play time.
	 */
	public void updatePlayClockRate(int playSpeedPercent) {
		PlayClockAnchor prev = playClockAnchor;
		if (prev == null) {
			return;
		}
		int clamped = Math.max(0, playSpeedPercent);
		if (prev.playSpeedPercent() == clamped) {
			return;
		}
		long nowNanos = clock.getAsLong();
		long currentPlayMicro = prev.playMicroAt(nowNanos);
		playClockAnchor = new PlayClockAnchor(nowNanos, currentPlayMicro, clamped, ++playClockEpoch);
	}

	public void clearPlayClock() {
		playClockAnchor = null;
	}

	public boolean hasRealtimePlayClock() {
		return isRealtimeJudgeClockEnabled() && playClockAnchor != null;
	}

	/**
	 * Returns real-time monotonic play time in microseconds for JudgeThread, independent of render
	 * frame snapshots. Falls back cleanly to {@link #getNowMicroTime(int)} with {@code TIMER_PLAY}
	 * when disabled via opt-out flag or when no realtime play anchor has been published (e.g. replay tests).
	 */
	public long getRealtimePlayMicroTime() {
		if (!isRealtimeJudgeClockEnabled()) {
			return getNowMicroTime(SkinProperty.TIMER_PLAY);
		}
		PlayClockAnchor anchor = playClockAnchor;
		if (anchor == null) {
			return getNowMicroTime(SkinProperty.TIMER_PLAY);
		}
		return anchor.playMicroAt(clock.getAsLong());
	}

	public long getTimer(int id) {
		return getMicroTimer(id) / 1000;
	}

	public long getMicroTimer(int id) {
		if (id >= 0 && id < timerCount) {
			return (long) TIMER_ARRAY.getVolatile(timer, id);
		} else {
			var skin = current != null ? current.getSkin() : null;
			return skin != null ? skin.getMicroCustomTimer(id) : Long.MIN_VALUE;
		}
	}

	public boolean isTimerOn(int id) {
		return getMicroTimer(id) != Long.MIN_VALUE;
	}

	public void setTimerOn(int id) {
		setMicroTimer(id, nowmicrotime);
	}

	public void setTimerOff(int id) {
		setMicroTimer(id, Long.MIN_VALUE);
	}

	public void setMicroTimer(int id, long microtime) {
		if (id >= 0 && id < timerCount) {
			TIMER_ARRAY.setVolatile(timer, id, microtime);
			if (id == SkinProperty.TIMER_PLAY && microtime == Long.MIN_VALUE) {
				playClockAnchor = null;
			}
		} else {
			current.getSkin().setMicroCustomTimer(id, microtime);
		}
	}

	public void switchTimer(int id, boolean on) {
		if(on) {
			if(getMicroTimer(id) == Long.MIN_VALUE) {
				setMicroTimer(id, nowmicrotime);
			}
		} else {
			setMicroTimer(id, Long.MIN_VALUE);
		}
	}

	public MainState getMainState() {
		return current;
	}
	
	public void setMainState(MainState current) {
		this.current = current;
		playClockAnchor = null;
		
		Arrays.fill(timer, Long.MIN_VALUE);
		starttime = clock.getAsLong();
		nowmicrotime = ((clock.getAsLong() - starttime) / 1000);
	}
	
	public void update() {
		nowmicrotime = ((clock.getAsLong() - starttime) / 1000);
	}
}
