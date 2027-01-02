package bms.player.beatoraja.menu;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.InputAdapter;
import com.badlogic.gdx.utils.Array;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayConfig;
import bms.player.beatoraja.PlayModeConfig;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.JudgeEventQueue;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.input.PollingLwjgl3Input;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor.ControlKeys;
import bms.player.beatoraja.input.keyboard.RawKeyboardQueue;
import bms.player.beatoraja.play.AbstractJudgeManager;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.ControlInputProcessor;
import bms.player.beatoraja.play.JudgeManager;
import bms.player.beatoraja.play.LaneRenderer;
import bms.player.beatoraja.result.CourseResult;
import bms.player.beatoraja.result.CourseResultSkin;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.result.MusicResultSkin;
import bms.player.beatoraja.result.ResultKeyProperty;
import bms.player.beatoraja.select.BarManager;
import bms.player.beatoraja.select.MusicSelectInputProcessor;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.skin.Skin;
import bms.player.beatoraja.skin.SkinProperty;
import bms.player.beatoraja.song.SongData;

/**
 * Headless Wave 1 (W1-A) regression suite covering:
 * <ol>
 *   <li>{@link EscHoldTracker} state machine (short-release, long-abort, non-play press edge, suppression, focus loss, reset, clamping).</li>
 *   <li>{@link InGameMenuState} strict 1-layer ESC priority ({@code resolveEscPress}) and state transitions.</li>
 *   <li>Pre-play controller navigation ({@code pollPrePlayNavigation}, analog &amp; digital scratch repeat, white/black confirm/back, held-key suppression).</li>
 *   <li>HARD LN-HOLD INVARIANT ({@code LIVE_PLAY_MENU} never disrupts held lane keys, {@code JudgeEventQueue}, or {@code inputBoundaryGeneration},
 *       plus {@link InGameMenuState.LivePlayMenuInputFilter} routing &amp; {@code setOverlayInput(true)} regression contrast).</li>
 *   <li>{@link ControlInputProcessor}, {@link MusicSelectInputProcessor}, {@link MusicResult}, and {@link CourseResult} ESC integration.</li>
 * </ol>
 */
public final class InGameMenuInputAndEscTest {

	private static final long MS_TO_NS = 1_000_000L;
	private static int passedSections = 0;

	public static void main(String[] args) throws Exception {
		testEscHoldTracker();
		testStrictSingleLayerEscPriority();
		testPrePlayControllerNavigationAndSuppression();
		testLivePlayLnHoldInvariantAndFilter();
		testControlInputProcessorEscAndLiveMenuIntegration();
		testSelectAndResultEscIntegration();
		testConsumeMenuEscapeUltraShortTapAndSingleConsumerGuard();
		System.out.println("InGameMenuInputAndEscTest PASSED (" + passedSections
				+ " sections: EscHoldTracker, strict 1-layer ESC stack, pre-play controller nav & suppression, "
				+ "HARD LN-hold invariant + LivePlayMenuInputFilter + setOverlayInput contrast, "
				+ "ControlInputProcessor/Select/Result ESC wiring, consumeMenuEscape ultra-short tap & single-consumer guard)");
	}

	private static void testEscHoldTracker() {
		// 1. normalizeAbortDurationMs clamping
		checkEq(1000L, EscHoldTracker.normalizeAbortDurationMs(0L), "0 -> default 1000ms");
		checkEq(1000L, EscHoldTracker.normalizeAbortDurationMs(-1L), "-1 -> default 1000ms");
		checkEq(1000L, EscHoldTracker.normalizeAbortDurationMs(-5000L), "negative -> default 1000ms");
		checkEq(200L, EscHoldTracker.normalizeAbortDurationMs(1L), "1 -> min 200ms");
		checkEq(200L, EscHoldTracker.normalizeAbortDurationMs(199L), "199 -> min 200ms");
		checkEq(200L, EscHoldTracker.normalizeAbortDurationMs(200L), "200 preserved");
		checkEq(800L, EscHoldTracker.normalizeAbortDurationMs(800L), "800 preserved");
		checkEq(1000L, EscHoldTracker.normalizeAbortDurationMs(1000L), "1000 preserved");
		checkEq(1500L, EscHoldTracker.normalizeAbortDurationMs(1500L), "1500 preserved");
		checkEq(10_000L, EscHoldTracker.normalizeAbortDurationMs(10_000L), "10000 preserved");
		checkEq(10_000L, EscHoldTracker.normalizeAbortDurationMs(10_001L), "10001 -> max 10000ms");
		checkEq(10_000L, EscHoldTracker.normalizeAbortDurationMs(99_999L), "99999 -> max 10000ms");

		var taps = new EscHoldTracker();
		checkEq(EscHoldTracker.Action.SHORT_RELEASE, taps.completedTap(11, 0, 200), "completed tap acts now");
		check(!taps.isHoldingForAbort(), "completed tap does not arm a long abort");
		checkEq(EscHoldTracker.Action.NONE, taps.completedTap(11, 900 * MS_TO_NS, 200), "same frame cannot retrigger");
		checkEq(EscHoldTracker.Action.NONE, taps.update(false, 1800 * MS_TO_NS, 200), "stall after tap never aborts");
		taps.onFocusLost();
		checkEq(EscHoldTracker.Action.NONE, taps.completedTap(12, 2000 * MS_TO_NS, 200), "focus suppression still applies");
		taps.suppressCurrentHold();
		checkEq(EscHoldTracker.Action.NONE, taps.completedTap(13, 2100 * MS_TO_NS, 200), "consumed ESC stays consumed");
		checkEq(EscHoldTracker.Action.SHORT_RELEASE, taps.completedTap(14, 2150 * MS_TO_NS, 200), "next distinct tap");

		// 1b. SHORT_PRESS_MAX_MS constant & boundary checks (<=100ms SHORT_RELEASE, (100ms, threshold) NONE)
		checkEq(100L, EscHoldTracker.SHORT_PRESS_MAX_MS, "SHORT_PRESS_MAX_MS == 100ms");

		// 2. Short press (<= 100ms) vs cancelled hold ((100ms, threshold)) under default (1000ms) and custom thresholds (800ms, 2500ms)
		for (long threshold : new long[] { 1000L, 800L, 2500L }) {
			EscHoldTracker tracker = new EscHoldTracker();
			long t0 = 10_000L * MS_TO_NS;
			checkEq(EscHoldTracker.Action.NONE, tracker.update(false, t0, threshold), "idle before press");
			check(!tracker.isHoldingForAbort(), "not holding before press");
			check(!tracker.isAbortRingVisible(t0), "ring hidden before press");

			// 2a. Short press released at exact 100ms boundary -> SHORT_RELEASE, ring stays hidden <= 100ms
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0, threshold), "press edge returns NONE");
			check(tracker.isHoldingForAbort(), "holding after press");
			check(!tracker.isAbortRingVisible(t0), "ring hidden at 0ms");
			check(!tracker.isAbortFired(), "abort not fired at t0");
			checkEq(0L, tracker.getHeldDurationMs(t0), "held duration 0 at press");

			long at100 = t0 + EscHoldTracker.SHORT_PRESS_MAX_MS * MS_TO_NS;
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, at100, threshold), "100ms held returns NONE");
			check(!tracker.isAbortRingVisible(at100), "ring still hidden at exact 100ms");
			float p100 = tracker.getHoldProgress(at100, threshold);
			float expectedP100 = 100.0f / threshold;
			check(Math.abs(p100 - expectedP100) < 0.01f,
					"full-hold linear progress at 100ms near " + expectedP100 + ", got " + p100);

			EscHoldTracker.Action shortRel = tracker.update(false, at100, threshold);
			checkEq(EscHoldTracker.Action.SHORT_RELEASE, shortRel,
					"release at exact 100ms fires SHORT_RELEASE (threshold=" + threshold + ")");
			check(shortRel.isToggleAction(), "SHORT_RELEASE is toggle action");
			check(!tracker.isHoldingForAbort(), "not holding after short release");
			check(!tracker.isAbortRingVisible(at100), "ring hidden after short release");

			// 2b. Cancelled hold released in (100ms, threshold) -> ring visible > 100ms, release emits NONE (does NOT open menu!)
			long tCancel = t0 + 1000L * MS_TO_NS;
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, tCancel, threshold), "cancel hold press");
			long at101 = tCancel + 101L * MS_TO_NS;
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, at101, threshold), "101ms held returns NONE");
			check(tracker.isAbortRingVisible(at101), "ring becomes visible at 101ms (> 100ms)");

			long mid = tCancel + (threshold / 2) * MS_TO_NS;
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, mid, threshold), "mid-hold returns NONE");
			checkEq(threshold / 2, tracker.getHeldDurationMs(mid), "mid held duration");
			check(tracker.isAbortRingVisible(mid), "ring visible at mid-hold");
			float progress = tracker.getHoldProgress(mid, threshold);
			check(progress > 0.45f && progress < 0.55f, "mid full-hold linear progress near 0.5, got " + progress);

			long justBefore = tCancel + (threshold - 1) * MS_TO_NS;
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, justBefore, threshold), "just before threshold returns NONE");

			EscHoldTracker.Action cancelRel = tracker.update(false, justBefore + 500_000L, threshold);
			checkEq(EscHoldTracker.Action.NONE, cancelRel,
					"release in (100ms, threshold) emits NONE and does NOT open menu (threshold=" + threshold + ")");
			check(!tracker.isHoldingForAbort(), "not holding after cancelled release");
			check(!tracker.isAbortRingVisible(justBefore + MS_TO_NS), "ring hidden after cancelled release");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(false, justBefore + 2 * MS_TO_NS, threshold), "idle after cancelled release");
		}

		// 3. Long press >= threshold: LONG_ABORT strictly ONCE, NONE on continued hold, NONE on release (never opens menu!)
		for (long threshold : new long[] { 1000L, 800L, 2500L }) {
			EscHoldTracker tracker = new EscHoldTracker();
			long t0 = 50_000L * MS_TO_NS;
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0, threshold), "long press start");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0 + (threshold - 1) * MS_TO_NS, threshold), "1ms before abort");
			EscHoldTracker.Action abort = tracker.update(true, t0 + threshold * MS_TO_NS, threshold);
			checkEq(EscHoldTracker.Action.LONG_ABORT, abort, "exact threshold fires LONG_ABORT");
			check(!abort.isToggleAction(), "LONG_ABORT is NOT toggle action");
			check(tracker.isAbortFired(), "abortFired true after abort");
			check(!tracker.isHoldingForAbort(), "holdingForAbort false after abort fired");

			// Continued hold must NEVER re-fire abort
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0 + (threshold + 500) * MS_TO_NS, threshold), "continued hold emits NONE");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0 + (threshold + 2000) * MS_TO_NS, threshold), "longer hold emits NONE");
			// Release after abort must NEVER fire SHORT_RELEASE
			checkEq(EscHoldTracker.Action.NONE, tracker.update(false, t0 + (threshold + 2100) * MS_TO_NS, threshold), "release after abort emits NONE");
			check(!tracker.isAbortFired(), "abortFired cleared on release");

			// Subsequent fresh short press works normally
			long tNext = t0 + (threshold + 3000) * MS_TO_NS;
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, tNext, threshold), "next press down");
			checkEq(EscHoldTracker.Action.SHORT_RELEASE, tracker.update(false, tNext + 100 * MS_TO_NS, threshold), "next short press works");
		}

		// 3b. Cross-sample threshold release (D2 finding #3): 0ms down, 1495ms held, 1505ms first observed release -> LONG_ABORT once, NEVER SHORT_RELEASE
		{
			EscHoldTracker tracker = new EscHoldTracker();
			long t0 = 75_000L * MS_TO_NS;
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0, 1500L), "cross-sample down at 0ms");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0 + 1495L * MS_TO_NS, 1500L), "cross-sample still held at 1495ms");
			checkEq(EscHoldTracker.Action.LONG_ABORT, tracker.update(false, t0 + 1505L * MS_TO_NS, 1500L),
					"cross-sample release at 1505ms emits LONG_ABORT, NOT SHORT_RELEASE");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(false, t0 + 1520L * MS_TO_NS, 1500L), "no duplicate abort after release");
			check(!tracker.isHoldingForAbort() && !tracker.isAbortFired(), "tracker clean after cross-sample abort");

			// Exact threshold release at 1500ms also emits LONG_ABORT once
			long t1 = t0 + 5000L * MS_TO_NS;
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t1, 1500L), "exact boundary down");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t1 + 1499L * MS_TO_NS, 1500L), "1499ms held");
			checkEq(EscHoldTracker.Action.LONG_ABORT, tracker.update(false, t1 + 1500L * MS_TO_NS, 1500L), "1500ms release emits LONG_ABORT");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(false, t1 + 1510L * MS_TO_NS, 1500L), "idle after exact boundary abort");

			// Focus-loss suppression STILL wins across the 1495ms -> 1505ms boundary
			long t2 = t1 + 5000L * MS_TO_NS;
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t2, 1500L), "focus-loss boundary down");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t2 + 1495L * MS_TO_NS, 1500L), "focus-loss 1495ms held");
			tracker.onFocusLost();
			checkEq(EscHoldTracker.Action.NONE, tracker.update(false, t2 + 1505L * MS_TO_NS, 1500L),
					"focus loss suppresses cross-sample abort/menu on 1505ms release");
		}

		// 4. Non-play mode (allowLongAbort = false): SHORT_PRESS once on press edge, NONE on hold/release
		{
			EscHoldTracker tracker = new EscHoldTracker();
			long t0 = 100_000L * MS_TO_NS;
			EscHoldTracker.Action press = tracker.update(true, t0, false, 1500L);
			checkEq(EscHoldTracker.Action.SHORT_PRESS, press, "non-play press edge emits SHORT_PRESS");
			check(press.isToggleAction(), "SHORT_PRESS is toggle action");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0 + 100 * MS_TO_NS, false, 1500L), "non-play hold emits NONE");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0 + 3000 * MS_TO_NS, false, 1500L), "non-play long hold never aborts");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(false, t0 + 3100 * MS_TO_NS, false, 1500L), "non-play release emits NONE");
			checkEq(EscHoldTracker.Action.SHORT_PRESS, tracker.update(true, t0 + 3200 * MS_TO_NS, false, 1500L), "non-play second press emits SHORT_PRESS");
		}

		// 5. suppressCurrentHold()
		{
			EscHoldTracker tracker = new EscHoldTracker();
			long t0 = 200_000L * MS_TO_NS;
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0, 1500L), "press before suppress");
			tracker.suppressCurrentHold();
			check(!tracker.isHoldingForAbort(), "holding cleared by suppressCurrentHold");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0 + 2000 * MS_TO_NS, 1500L), "suppressed hold past threshold emits NONE");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(false, t0 + 2100 * MS_TO_NS, 1500L), "release of suppressed hold emits NONE");
			// Next fresh press works
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0 + 2200 * MS_TO_NS, 1500L), "fresh press after suppress");
			checkEq(EscHoldTracker.Action.SHORT_RELEASE, tracker.update(false, t0 + 2300 * MS_TO_NS, 1500L), "fresh release works after suppress");
		}

		// 6. onFocusLost() - Case A: released while unfocused
		{
			EscHoldTracker tracker = new EscHoldTracker();
			long t0 = 300_000L * MS_TO_NS;
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0, 1500L), "press before focus loss");
			tracker.onFocusLost();
			checkEq(EscHoldTracker.Action.NONE, tracker.update(false, t0 + 500 * MS_TO_NS, 1500L), "refocus with ESC released emits NONE");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0 + 600 * MS_TO_NS, 1500L), "fresh press after refocus");
			checkEq(EscHoldTracker.Action.SHORT_RELEASE, tracker.update(false, t0 + 700 * MS_TO_NS, 1500L), "fresh short release works");
		}

		// 7. onFocusLost() - Case B: still held on refocus
		{
			EscHoldTracker tracker = new EscHoldTracker();
			long t0 = 400_000L * MS_TO_NS;
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0, 1500L), "press before focus loss");
			tracker.onFocusLost();
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0 + 500 * MS_TO_NS, 1500L), "refocus while still held stays suppressed");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0 + 2500 * MS_TO_NS, 1500L), "continued hold after refocus never aborts");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(false, t0 + 2600 * MS_TO_NS, 1500L), "release after refocus emits NONE");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0 + 2700 * MS_TO_NS, 1500L), "fresh press after release");
			checkEq(EscHoldTracker.Action.LONG_ABORT, tracker.update(true, t0 + 4200 * MS_TO_NS, 1500L), "fresh long abort works");
		}

		// 8. reset(true) suppresses currently-held ESC until release
		{
			EscHoldTracker tracker = new EscHoldTracker();
			long t0 = 500_000L * MS_TO_NS;
			tracker.reset(true);
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0, 1500L), "reset(true) suppresses held tick 1");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0 + 3000 * MS_TO_NS, 1500L), "reset(true) suppresses held past threshold");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(false, t0 + 3100 * MS_TO_NS, 1500L), "reset(true) suppresses release");
			checkEq(EscHoldTracker.Action.NONE, tracker.update(true, t0 + 3200 * MS_TO_NS, 1500L), "press after reset(true) release");
			checkEq(EscHoldTracker.Action.SHORT_RELEASE, tracker.update(false, t0 + 3300 * MS_TO_NS, 1500L), "release works cleanly");

			tracker.reset(false);
			checkEq(EscHoldTracker.Action.NONE, tracker.update(false, t0 + 3400 * MS_TO_NS, 1500L), "reset(false) idle");
		}

		passedSections++;
	}

	private static void testStrictSingleLayerEscPriority() {
		InGameMenuState menu = new InGameMenuState();
		List<MenuInputMode> modeEvents = new ArrayList<>();
		menu.setModeChangeListener(modeEvents::add);

		AtomicBoolean favorite = new AtomicBoolean(true);
		AtomicBoolean skinAdj = new AtomicBoolean(true);
		AtomicBoolean clickPanel = new AtomicBoolean(true);
		AtomicInteger openCount = new AtomicInteger();

		// Open modal menu with 2 nested sub-layers
		menu.openModal(false);
		menu.pushSubLayer("confirm-reset");
		menu.pushSubLayer("confirm-final");
		checkEq(MenuInputMode.MODAL, menu.getInputMode(), "menu is MODAL");
		checkEq(3, menu.getLayerDepth(), "root + 2 sub-layers = depth 3");
		checkEq("confirm-final", menu.getTopSubLayer(), "top sub-layer");

		Runnable closeFav = () -> favorite.set(false);
		Runnable closeSkin = () -> skinAdj.set(false);
		Runnable closeClick = () -> clickPanel.set(false);
		Runnable openMenu = () -> {
			openCount.incrementAndGet();
			menu.openModal(false);
		};

		// 1. IME/text input active -> IGNORED_TEXT_INPUT, closes ZERO layers
		InGameMenuState.EscLayerResult r0 = menu.resolveEscPress(
				true, favorite.get(), skinAdj.get(), clickPanel.get(),
				closeFav, closeSkin, closeClick, openMenu);
		checkEq(InGameMenuState.EscLayerResult.IGNORED_TEXT_INPUT, r0, "text input swallows ESC");
		check(favorite.get() && skinAdj.get() && clickPanel.get(), "all overlays remain open during text input");
		check(menu.isOpen() && menu.getLayerDepth() == 3, "menu & sub-layers untouched during text input");

		// Also verify internal menu textInputActive flag alone blocks ESC
		menu.setTextInputActive(true);
		InGameMenuState.EscLayerResult r0b = menu.resolveEscPress(
				false, favorite.get(), skinAdj.get(), clickPanel.get(),
				closeFav, closeSkin, closeClick, openMenu);
		checkEq(InGameMenuState.EscLayerResult.IGNORED_TEXT_INPUT, r0b, "internal textInputActive swallows ESC");
		menu.setTextInputActive(false);

		// 2. Peel strictly 1 layer per ESC press in exact priority order
		checkEq(InGameMenuState.EscLayerResult.CLOSED_FAVORITE_OVERLAY,
				menu.resolveEscPress(false, favorite.get(), skinAdj.get(), clickPanel.get(),
						closeFav, closeSkin, closeClick, openMenu),
				"press 1 closes favorite overlay only");
		check(!favorite.get() && skinAdj.get() && clickPanel.get() && menu.getLayerDepth() == 3,
				"only favorite closed");

		checkEq(InGameMenuState.EscLayerResult.CLOSED_SKIN_ADJUSTMENT,
				menu.resolveEscPress(false, favorite.get(), skinAdj.get(), clickPanel.get(),
						closeFav, closeSkin, closeClick, openMenu),
				"press 2 closes skin adjustment only");
		check(!skinAdj.get() && clickPanel.get() && menu.getLayerDepth() == 3,
				"only skin adjustment closed");

		checkEq(InGameMenuState.EscLayerResult.CLOSED_SELECT_CLICK_PANEL,
				menu.resolveEscPress(false, favorite.get(), skinAdj.get(), clickPanel.get(),
						closeFav, closeSkin, closeClick, openMenu),
				"press 3 closes select click panel only");
		check(!clickPanel.get() && menu.isOpen() && menu.getLayerDepth() == 3,
				"only click panel closed");

		checkEq(InGameMenuState.EscLayerResult.POPPED_MENU_SUBLAYER,
				menu.resolveEscPress(false, favorite.get(), skinAdj.get(), clickPanel.get(),
						closeFav, closeSkin, closeClick, openMenu),
				"press 4 pops top sub-layer");
		checkEq(2, menu.getLayerDepth(), "layer depth 2 (root + 1 sub-layer)");
		checkEq("confirm-reset", menu.getTopSubLayer(), "remaining sub-layer");

		checkEq(InGameMenuState.EscLayerResult.POPPED_MENU_SUBLAYER,
				menu.resolveEscPress(false, favorite.get(), skinAdj.get(), clickPanel.get(),
						closeFav, closeSkin, closeClick, openMenu),
				"press 5 pops second sub-layer");
		checkEq(1, menu.getLayerDepth(), "layer depth 1 (root only)");
		check(menu.isOpen(), "menu still open after popping last sub-layer");

		checkEq(InGameMenuState.EscLayerResult.CLOSED_MENU,
				menu.resolveEscPress(false, favorite.get(), skinAdj.get(), clickPanel.get(),
						closeFav, closeSkin, closeClick, openMenu),
				"press 6 closes menu");
		check(!menu.isOpen() && menu.getInputMode() == MenuInputMode.CLOSED, "menu now CLOSED");

		checkEq(InGameMenuState.EscLayerResult.OPENED_MENU,
				menu.resolveEscPress(false, favorite.get(), skinAdj.get(), clickPanel.get(),
						closeFav, closeSkin, closeClick, openMenu),
				"press 7 opens menu");
		checkEq(1, openCount.get(), "openAction invoked once");
		check(menu.isOpen(), "menu reopened");

		// 3. onStateChanged resets menu, sublayers, prePlayHold, textInputActive
		menu.openModal(true);
		menu.pushSubLayer("nested");
		menu.setTextInputActive(true);
		check(menu.isPrePlayHoldActive(), "prePlayHold active before state change");
		menu.onStateChanged();
		check(!menu.isOpen() && !menu.isPrePlayHoldActive() && !menu.isTextInputActive() && menu.getLayerDepth() == 0,
				"onStateChanged cleanly resets all menu state");
		check(modeEvents.get(modeEvents.size() - 1) == MenuInputMode.CLOSED, "modeChangeListener notified CLOSED");

		passedSections++;
	}

	private static void testPrePlayControllerNavigationAndSuppression() throws Exception {
		PlayerConfig player = new PlayerConfig();
		BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(player.getMode7().getKeyboardConfig());
		KeyboardQueueTestSupport.set(input, BMSPlayerInputProcessor.class, "analogScroll", true);
		KeyboardQueueTestSupport.set(input, BMSPlayerInputProcessor.class, "lastAnalogValue", new float[256]);
		KeyboardQueueTestSupport.set(input, BMSPlayerInputProcessor.class, "analogLastResetTime", new long[256]);

		InGameMenuState menu = new InGameMenuState();
		menu.configureNavigation(300, 100, 1);

		// 1. Capture held key 0 (white) & key 1 (black) before opening pre-play modal
		input.setKeyState(0, true, 1000L);
		input.setKeyState(1, true, 1000L);
		menu.captureHeldKeysAsSuppressed(input, Mode.BEAT_7K);
		menu.openModal(true);
		check(menu.isPrePlayHoldActive(), "pre-play modal hold active");
		check(menu.isKeySuppressedAfterPrePlayClose(input, 0), "held key 0 is suppressed");
		check(menu.isKeySuppressedAfterPrePlayClose(input, 1), "held key 1 is suppressed");

		// While still held, pollPrePlayNavigation must NOT trigger CONFIRM or BACK
		checkEq(InGameMenuState.PrePlayNavAction.NONE,
				menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 1000L),
				"held white/black keys suppressed on open");
		// Release key 0 -> clears suppression for key 0, key 1 stays suppressed
		input.setKeyState(0, false, 2000L);
		checkEq(InGameMenuState.PrePlayNavAction.NONE,
				menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 1050L),
				"releasing suppressed key 0 emits NONE");
		check(!menu.isKeySuppressedAfterPrePlayClose(input, 0), "key 0 suppression cleared after release");
		check(menu.isKeySuppressedAfterPrePlayClose(input, 1), "key 1 still suppressed while held");

		// Fresh press on key 0 -> CONFIRM once (edge-only, no repeat while held)
		input.setKeyState(0, true, 3000L);
		checkEq(InGameMenuState.PrePlayNavAction.CONFIRM,
				menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 1100L),
				"white key rising edge -> CONFIRM");
		checkEq(InGameMenuState.PrePlayNavAction.NONE,
				menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 1200L),
				"white key held -> NONE (no repeat)");
		input.setKeyState(0, false, 4000L);
		menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 1250L);

		// Release then fresh press on key 1 -> BACK once
		input.setKeyState(1, false, 4500L);
		menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 1300L);
		input.setKeyState(1, true, 5000L);
		checkEq(InGameMenuState.PrePlayNavAction.BACK,
				menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 1350L),
				"black key rising edge -> BACK");
		checkEq(InGameMenuState.PrePlayNavAction.NONE,
				menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 1400L),
				"black key held -> NONE");
		input.setKeyState(1, false, 5500L);
		menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 1450L);

		// 2. Digital scratch navigation + repeat cadence (BEAT_7K: key 7 role=+2 -> UP/LEFT, key 8 role=-2 -> DOWN/RIGHT)
		input.setKeyState(7, true, 6000L);
		checkEq(InGameMenuState.PrePlayNavAction.UP,
				menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 2000L),
				"digital scratch up initial edge -> UP");
		checkEq(InGameMenuState.PrePlayNavAction.NONE,
				menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 2299L),
				"before repeatInitialMs (300ms) -> NONE");
		checkEq(InGameMenuState.PrePlayNavAction.UP,
				menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 2300L),
				"at repeatInitialMs -> UP repeat");
		checkEq(InGameMenuState.PrePlayNavAction.NONE,
				menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 2399L),
				"before repeatIntervalMs (100ms) -> NONE");
		checkEq(InGameMenuState.PrePlayNavAction.LEFT,
				menu.pollPrePlayNavigation(input, Mode.BEAT_7K, true, 2400L),
				"at repeatIntervalMs in adjustMode -> LEFT");
		input.setKeyState(7, false, 6500L);
		menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 2450L);

		// Digital scratch down -> DOWN (nav) and RIGHT (adjust)
		input.setKeyState(8, true, 7000L);
		checkEq(InGameMenuState.PrePlayNavAction.DOWN,
				menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 3000L),
				"digital scratch down -> DOWN");
		checkEq(InGameMenuState.PrePlayNavAction.RIGHT,
				menu.pollPrePlayNavigation(input, Mode.BEAT_7K, true, 3300L),
				"digital scratch down repeat in adjustMode -> RIGHT");
		input.setKeyState(8, false, 7500L);
		menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 3350L);

		// 3. Analog scratch navigation (BEAT_7K: key 7 sign=+1 -> DOWN/RIGHT, key 8 sign=-1 -> UP/LEFT)
		input.setAnalogState(7, true, 0f);
		input.resetAnalogInput(7);
		input.setAnalogState(7, true, 0.01f); // >= 1 analog tick
		checkEq(InGameMenuState.PrePlayNavAction.DOWN,
				menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 4000L),
				"analog scratch key 7 positive tick in nav mode -> DOWN");

		input.setAnalogState(7, true, 0f);
		input.resetAnalogInput(7);
		input.setAnalogState(7, true, 0.01f);
		checkEq(InGameMenuState.PrePlayNavAction.RIGHT,
				menu.pollPrePlayNavigation(input, Mode.BEAT_7K, true, 4050L),
				"analog scratch key 7 positive tick in adjustMode -> RIGHT");

		input.setAnalogState(8, true, 0f);
		input.resetAnalogInput(8);
		input.setAnalogState(8, true, 0.01f);
		checkEq(InGameMenuState.PrePlayNavAction.UP,
				menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 4100L),
				"analog scratch key 8 positive tick in nav mode -> UP");

		input.setAnalogState(8, true, 0f);
		input.resetAnalogInput(8);
		input.setAnalogState(8, true, 0.01f);
		checkEq(InGameMenuState.PrePlayNavAction.LEFT,
				menu.pollPrePlayNavigation(input, Mode.BEAT_7K, true, 4150L),
				"analog scratch key 8 positive tick in adjustMode -> LEFT");

		// 4. Held keys captured on close stay suppressed until physical release
		input.setKeyState(2, true, 8000L);
		menu.close();
		menu.captureHeldKeysAsSuppressed(input, Mode.BEAT_7K);
		check(menu.isKeySuppressedAfterPrePlayClose(input, 2), "key 2 suppressed immediately after close while held");
		check(menu.isKeySuppressedAfterPrePlayClose(input, 2), "key 2 remains suppressed while still held");
		input.setKeyState(2, false, 9000L);
		check(!menu.isKeySuppressedAfterPrePlayClose(input, 2), "key 2 clears suppression upon release");
		input.setKeyState(2, true, 10000L);
		check(!menu.isKeySuppressedAfterPrePlayClose(input, 2), "fresh key 2 press after release is NOT suppressed");

		// 5. LIVE_PLAY_MENU must NEVER poll pre-play controller nav
		menu.openLivePlayMenu(false);
		input.setKeyState(0, true, 11000L);
		checkEq(InGameMenuState.PrePlayNavAction.NONE,
				menu.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 5000L),
				"LIVE_PLAY_MENU ignores pollPrePlayNavigation");

		passedSections++;
	}

	private static void testLivePlayLnHoldInvariantAndFilter() throws Exception {
		Input previousGdxInput = Gdx.input;
		BMSPlayerInputProcessor input = null;
		try {
			// Real BMSPlayerInputProcessor backed by headless PollingLwjgl3Input stub (zero GLFW/MIDI/audio)
			RawKeyboardQueue rawQueue = new RawKeyboardQueue();
			PollingLwjgl3Input polling = KeyboardQueueTestSupport.headlessRawPollingInput(rawQueue);
			KeyboardQueueTestSupport.set(polling, PollingLwjgl3Input.class, "suppressedKeys", new boolean[256]);
			KeyboardQueueTestSupport.set(polling, com.badlogic.gdx.AbstractInput.class, "pressedKeys",
					new boolean[Input.Keys.MAX_KEYCODE + 1]);
			Gdx.input = polling;

			Config config = new Config();
			PlayerConfig player = new PlayerConfig();
			PlayModeConfig.KeyboardConfig kb = player.getMode7().getKeyboardConfig();
			kb.setKeyAssign(new int[] {
					Keys.Z, Keys.S, Keys.X, Keys.D, Keys.C, Keys.F, Keys.V, Keys.SHIFT_LEFT, Keys.CONTROL_LEFT
			});
			kb.setStart(Keys.Q);
			kb.setSelect(Keys.W);

			input = KeyboardQueueTestSupport.input(config, player, new Array<>());
			input.setKeyboardConfig(kb);
			input.resetAllKeyState();
			input.beginInputJudge(null, null, null, false);

			JudgeEventQueue queue = input.getJudgeEventQueue();
			check(queue.isQueued(0), "lane 0 is active in JudgeEventQueue");

			InGameMenuState menu = new InGameMenuState();
			final BMSPlayerInputProcessor inputRef = input;
			menu.setModeChangeListener(next -> inputRef.setLiveMenuInput(next == MenuInputMode.LIVE_PLAY_MENU));
			EscHoldTracker esc = new EscHoldTracker();

			// Step 1: Hold gameplay lane 0 (LN press down)
			input.keyboardKeyChanged(10_000L, 0, true);
			check(input.getKeyState(0), "LN lane 0 keystate is true");
			checkEq(1, queue.available(), "exactly 1 press event queued for LN down");

			long boundaryBefore = getInputBoundaryGeneration(input);

			// Step 2: Open LIVE_PLAY_MENU via EscHoldTracker short-press (<= 100ms) + release
			long t0 = 1_000_000_000L;
			checkEq(EscHoldTracker.Action.NONE, esc.update(true, t0, 1500L), "ESC down");
			checkEq(EscHoldTracker.Action.SHORT_RELEASE, esc.update(false, t0 + 80 * MS_TO_NS, 1500L), "ESC short release (<=100ms) opens live menu");
			menu.openLivePlayMenu(false);

			check(!input.isOverlayInput(), "LIVE_PLAY_MENU must NEVER set overlayInput=true");
			check(input.isLiveMenuInput(), "LIVE_PLAY_MENU sets liveMenuInput=true");
			check(polling.isLiveMenuActive(), "PollingLwjgl3Input liveMenuActive=true");
			checkEq(boundaryBefore, getInputBoundaryGeneration(input), "inputBoundaryGeneration UNCHANGED on LIVE_PLAY_MENU open");
			check(input.getKeyState(0), "LN lane 0 STILL held after opening LIVE_PLAY_MENU");
			checkEq(1, queue.available(), "ZERO synthetic key-ups emitted on LIVE_PLAY_MENU open");

			// Step 3: Route mouse & keyboard events through LivePlayMenuInputFilter while LN is held
			RecordingDelegate delegate = new RecordingDelegate();
			AtomicBoolean replayOrAutoplay = new AtomicBoolean(true);
			InGameMenuState.LivePlayMenuInputFilter filter = new InGameMenuState.LivePlayMenuInputFilter(
					delegate, input, menu::isLivePlayMenu, replayOrAutoplay::get);

			// Mouse events route cleanly to menu delegate, scrolled is always consumed
			check(filter.touchDown(100, 200, 0, Input.Buttons.LEFT), "touchDown reaches delegate");
			check(filter.touchDragged(120, 220, 0), "touchDragged reaches delegate");
			check(filter.touchUp(120, 220, 0, Input.Buttons.LEFT), "touchUp reaches delegate");
			check(filter.mouseMoved(130, 230), "mouseMoved reaches delegate");
			delegate.scrollReturn = false;
			check(filter.scrolled(0f, -1f), "scrolled ALWAYS returns true (consumed) in LIVE_PLAY_MENU");
			checkEq(1, delegate.touchDownCount, "delegate saw touchDown");
			checkEq(1, delegate.touchDraggedCount, "delegate saw touchDragged");
			checkEq(1, delegate.touchUpCount, "delegate saw touchUp");
			checkEq(1, delegate.mouseMovedCount, "delegate saw mouseMoved");
			checkEq(1, delegate.scrolledCount, "delegate saw scrolled");
			check(input.getKeyState(0) && queue.available() == 1, "LN untouched after mouse interaction");

			// Active play lane keys, START, SELECT, ESC, and NUM_1..NUM_4 (in replay/autoplay) MUST return false
			int[] blockedKeys = {
					Keys.Z, Keys.S, Keys.X, Keys.D, Keys.C, Keys.F, Keys.V, Keys.SHIFT_LEFT, Keys.CONTROL_LEFT,
					Keys.Q, Keys.W, Keys.ESCAPE, Keys.NUM_1, Keys.NUM_2, Keys.NUM_3, Keys.NUM_4
			};
			for (int blocked : blockedKeys) {
				check(!filter.keyDown(blocked), "LivePlayMenuInputFilter must block keyDown(" + blocked + ")");
				check(!filter.keyTyped('a'), "LivePlayMenuInputFilter must suppress keyTyped immediately after blocked keyDown(" + blocked + ")");
				check(!filter.keyUp(blocked), "LivePlayMenuInputFilter must block keyUp(" + blocked + ")");
			}
			checkEq(0, delegate.keyDowns.size(), "delegate received ZERO blocked keyDowns");
			checkEq(0, delegate.keyUps.size(), "delegate received ZERO blocked keyUps");
			checkEq(0, delegate.keyTypedChars.size(), "delegate received ZERO blocked keyTyped chars");

			// Non-conflicting key reaches delegate
			check(filter.keyDown(Keys.TAB), "non-conflicting TAB reaches delegate");
			check(filter.keyTyped('\t'), "keyTyped for TAB reaches delegate");
			check(filter.keyUp(Keys.TAB), "TAB keyUp reaches delegate");
			checkEq(1, delegate.keyDowns.size(), "delegate saw TAB keyDown");
			checkEq(Keys.TAB, delegate.keyDowns.get(0), "delegate keyDown == TAB");

			// When replayOrAutoplay == false, unbound NUM_1..NUM_4 are NOT blocked by replay guard
			replayOrAutoplay.set(false);
			for (int numKey : new int[] { Keys.NUM_1, Keys.NUM_2, Keys.NUM_3, Keys.NUM_4 }) {
				check(filter.keyDown(numKey), "unbound NUM key " + numKey + " passes when replayOrAutoplay=false");
				check(filter.keyUp(numKey), "unbound NUM keyUp " + numKey + " passes when replayOrAutoplay=false");
			}
			// Lane keys still blocked when replayOrAutoplay == false
			check(!filter.keyDown(Keys.Z), "lane key Z still blocked when replayOrAutoplay=false");

			// Step 4: Close LIVE_PLAY_MENU via ESC short-press + release
			long tClose = t0 + 500 * MS_TO_NS;
			checkEq(EscHoldTracker.Action.NONE, esc.update(true, tClose, 1500L), "ESC close down");
			checkEq(EscHoldTracker.Action.SHORT_RELEASE, esc.update(false, tClose + 100 * MS_TO_NS, 1500L), "ESC short release closes live menu");
			menu.close();

			check(!input.isLiveMenuInput(), "liveMenuInput=false after close");
			check(!polling.isLiveMenuActive(), "PollingLwjgl3Input liveMenuActive=false after close");
			checkEq(boundaryBefore, getInputBoundaryGeneration(input), "inputBoundaryGeneration STILL UNCHANGED after close");
			check(input.getKeyState(0), "LN lane 0 STILL held after closing LIVE_PLAY_MENU");
			checkEq(1, queue.available(), "STILL zero synthetic key-ups after close");

			// Step 5: Genuine final LN release
			input.keyboardKeyChanged(50_000L, 0, false);
			check(!input.getKeyState(0), "LN lane 0 now released");

			JudgeEventQueue.Batch batch = new JudgeEventQueue.Batch();
			queue.drain(batch);
			checkEq(2, batch.size, "JudgeEventQueue has EXACTLY 2 events (original press + final release)");
			checkEq(0, batch.keys[0], "event 0 key == 0");
			check(batch.pressed[0], "event 0 pressed == true");
			checkEq(10_000L, batch.times[0], "event 0 time == 10_000us");
			checkEq(0, batch.keys[1], "event 1 key == 0");
			check(!batch.pressed[1], "event 1 pressed == false");
			checkEq(50_000L, batch.times[1], "event 1 time == 50_000us");

			// Step 6: CONTRAST CHECK - prove setOverlayInput(true) WOULD break LN hold (detects regressions!)
			input.keyboardKeyChanged(60_000L, 0, true);
			check(input.getKeyState(0), "contrast LN lane 0 held");
			long genBeforeOverlay = getInputBoundaryGeneration(input);
			input.setOverlayInput(true);
			check(getInputBoundaryGeneration(input) > genBeforeOverlay,
					"contrast: setOverlayInput(true) increments inputBoundaryGeneration");
			check(!input.getKeyState(0), "contrast: setOverlayInput(true) forcibly releases held LN key");
			JudgeEventQueue.Batch contrastBatch = new JudgeEventQueue.Batch();
			queue.drain(contrastBatch);
			checkEq(2, contrastBatch.size, "contrast: JudgeEventQueue contains press + synthetic release");
			check(contrastBatch.pressed[0] && !contrastBatch.pressed[1], "contrast: second event is synthetic key-up");
			input.setOverlayInput(false);
		} finally {
			if (input != null) {
				input.dispose();
			}
			Gdx.input = previousGdxInput;
		}
		passedSections++;
	}

	private static void testControlInputProcessorEscAndLiveMenuIntegration() throws Exception {
		// Build headless ControlInputProcessor fixture wired to real MainController.inGameMenuState + BMSPlayer
		PlayerConfig playerConfig = new PlayerConfig();
		playerConfig.setEscAbortPressDuration(800);
		PlayConfig saved = playerConfig.getMode7().getPlayconfig();
		saved.setLanecover(0.25f);
		saved.setEnablelanecover(true);

		BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(playerConfig.getMode7().getKeyboardConfig());
		MainController main = KeyboardQueueTestSupport.allocate(MainController.class);
		InGameMenuState menuState = new InGameMenuState();
		menuState.setModeChangeListener(mode -> input.setLiveMenuInput(mode == MenuInputMode.LIVE_PLAY_MENU));
		KeyboardQueueTestSupport.set(main, MainController.class, "inGameMenuState", menuState);
		KeyboardQueueTestSupport.set(main, MainController.class, "input", input);
		KeyboardQueueTestSupport.set(main, MainController.class, "player", playerConfig);

		PlayerResource resource = KeyboardQueueTestSupport.allocate(PlayerResource.class);
		KeyboardQueueTestSupport.set(resource, PlayerResource.class, "pconfig", playerConfig);
		SongData song = new SongData();
		song.setNotes(10);
		KeyboardQueueTestSupport.set(resource, PlayerResource.class, "songdata", song);

		BMSModel model = new BMSModel();
		model.setMode(Mode.BEAT_7K);

		LaneRenderer renderer = KeyboardQueueTestSupport.allocate(LaneRenderer.class);
		PlayConfig runtime = saved.clone();
		KeyboardQueueTestSupport.set(renderer, LaneRenderer.class, "playconfig", runtime);
		KeyboardQueueTestSupport.set(renderer, LaneRenderer.class, "basebpm", 120d);
		KeyboardQueueTestSupport.set(renderer, LaneRenderer.class, "nowbpm", 120d);
		KeyboardQueueTestSupport.set(renderer, LaneRenderer.class, "basehispeed", 2f);
		KeyboardQueueTestSupport.set(renderer, LaneRenderer.class, "hispeedmargin", 0.25f);

		AtomicInteger stopPlayCalls = new AtomicInteger();
		StopTrackingBMSPlayer player = KeyboardQueueTestSupport.allocate(StopTrackingBMSPlayer.class);
		player.stopCalls = stopPlayCalls;
		KeyboardQueueTestSupport.set(player, MainState.class, "main", main);
		KeyboardQueueTestSupport.set(player, MainState.class, "resource", resource);
		KeyboardQueueTestSupport.set(player, MainState.class, "timer", new TimerManager());
		KeyboardQueueTestSupport.set(player, BMSPlayer.class, "model", model);
		KeyboardQueueTestSupport.set(player, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);

		ScoreData score = new ScoreData();
		score.setNotes(10);
		JudgeManager judge = KeyboardQueueTestSupport.allocate(JudgeManager.class);
		KeyboardQueueTestSupport.set(judge, AbstractJudgeManager.class, "score", score);
		KeyboardQueueTestSupport.set(player, BMSPlayer.class, "players", new BMSPlayer.PlayerProperty[] {
				new BMSPlayer.PlayerProperty(renderer, judge, null, null)
		});
		KeyboardQueueTestSupport.set(main, MainController.class, "current", player);

		ControlInputProcessor control = new ControlInputProcessor(player, BMSPlayerMode.PLAY);
		KeyboardQueueTestSupport.set(player, BMSPlayer.class, "control", control);

		AtomicLong fakeNowNanos = new AtomicLong(1_000_000_000L);
		Method setClock = ControlInputProcessor.class.getDeclaredMethod("setNanoClockForTest", LongSupplier.class);
		setClock.setAccessible(true);
		setClock.invoke(control, (LongSupplier) fakeNowNanos::get);

		// 1a. Mid-hold cancel (700ms in (100ms, 800ms)) -> shows ring > 100ms, release cancels cleanly (neither abort nor menu!)
		setControlKey(input, ControlKeys.ESCAPE, true, 1000L);
		control.input();
		check(!player.isEscAbortRingVisible(), "ring hidden at 0ms");
		fakeNowNanos.addAndGet(100L * MS_TO_NS);
		control.input();
		check(!player.isEscAbortRingVisible(), "ring still hidden at 100ms");
		fakeNowNanos.addAndGet(600L * MS_TO_NS);
		control.input();
		check(player.isEscAbortRingVisible(), "ring visible at 700ms (> 100ms)");
		checkEq(0, stopPlayCalls.get(), "no abort at 700ms < 800ms");
		check(!menuState.isOpen(), "menu does not open before release in play");

		setControlKey(input, ControlKeys.ESCAPE, false, Long.MIN_VALUE);
		fakeNowNanos.addAndGet(10L * MS_TO_NS);
		control.input();
		checkEq(0, stopPlayCalls.get(), "no abort on cancelled 710ms release");
		check(!menuState.isOpen(), "cancelled release (>100ms, <abortMs) must NOT open menu");
		check(!player.consumeEscAbortTriggered(), "cancelled release must NOT latch escAbortTriggered");
		checkEq(0L, player.getEscAbortTriggeredNanos(), "cancelled release leaves escAbortTriggeredNanos == 0");

		// 1b. Short ESC press (<= 100ms) -> toggles LIVE_PLAY_MENU, does NOT call stopPlay or show ring
		fakeNowNanos.addAndGet(50L * MS_TO_NS);
		setControlKey(input, ControlKeys.ESCAPE, true, 1500L);
		control.input();
		fakeNowNanos.addAndGet(80L * MS_TO_NS);
		check(!player.isEscAbortRingVisible(), "ring stays hidden during <= 100ms press");
		setControlKey(input, ControlKeys.ESCAPE, false, Long.MIN_VALUE);
		control.input();
		checkEq(0, stopPlayCalls.get(), "still no abort on <=100ms short release");
		checkEq(MenuInputMode.LIVE_PLAY_MENU, menuState.getInputMode(), "short ESC release (<=100ms) opens LIVE_PLAY_MENU in STATE_PLAY");
		check(input.isLiveMenuInput(), "input.isLiveMenuInput() == true");

		// 2. While live menu is open, cursor UP/DOWN and mouse scroll MUST NOT move lane cover
		float coverBefore = runtime.getLanecover();
		setControlKey(input, ControlKeys.UP, true, 2000L);
		input.addScroll(0f, -4f);
		control.input();
		setControlKey(input, ControlKeys.UP, false, Long.MIN_VALUE);
		check(Math.abs(runtime.getLanecover() - coverBefore) < 1e-6f,
				"UP key and scroll wheel ignored for lanecover while LIVE_PLAY_MENU is open");
		input.resetScroll();

		// 3. Long ESC hold (>= 800ms) -> calls stopPlay() ONCE, and releasing NEVER re-toggles menu!
		menuState.close();
		check(!menuState.isOpen(), "menu closed before abort test");
		fakeNowNanos.addAndGet(100L * MS_TO_NS);
		setControlKey(input, ControlKeys.ESCAPE, true, 3000L);
		control.input();
		fakeNowNanos.addAndGet(799L * MS_TO_NS);
		control.input();
		checkEq(0, stopPlayCalls.get(), "no abort at 799ms");
		fakeNowNanos.addAndGet(1L * MS_TO_NS);
		final long expectedAbortNanos = fakeNowNanos.get();
		control.input();
		checkEq(1, stopPlayCalls.get(), "LONG_ABORT calls stopPlay() at 800ms");
		checkEq(expectedAbortNanos, player.getEscAbortTriggeredNanos(), "LONG_ABORT records abortTriggeredNanos");
		check(player.consumeEscAbortTriggered(), "consumeEscAbortTriggered() returns true once after LONG_ABORT");
		check(!player.consumeEscAbortTriggered(), "consumeEscAbortTriggered() is one-shot (2nd call false)");
		checkEq(expectedAbortNanos, player.getEscAbortTriggeredNanos(), "abortTriggeredNanos retained after edge consumed");
		// Continued hold does not call stopPlay again
		fakeNowNanos.addAndGet(500L * MS_TO_NS);
		control.input();
		checkEq(1, stopPlayCalls.get(), "continued hold does not double-abort");
		check(!player.consumeEscAbortTriggered(), "continued hold does not re-latch abort trigger");
		// Release after abort does not open menu
		setControlKey(input, ControlKeys.ESCAPE, false, Long.MIN_VALUE);
		fakeNowNanos.addAndGet(50L * MS_TO_NS);
		control.input();
		check(!menuState.isOpen(), "release after LONG_ABORT must NOT open menu");

		// 4. Pre-play STATE_READY short ESC opens MODAL with prePlayHold=true
		KeyboardQueueTestSupport.set(player, BMSPlayer.class, "state", BMSPlayer.STATE_READY);
		fakeNowNanos.addAndGet(100L * MS_TO_NS);
		setControlKey(input, ControlKeys.ESCAPE, true, 4000L);
		control.input();
		setControlKey(input, ControlKeys.ESCAPE, false, Long.MIN_VALUE);
		fakeNowNanos.addAndGet(100L * MS_TO_NS);
		control.input();
		checkEq(MenuInputMode.MODAL, menuState.getInputMode(), "STATE_READY opens MODAL menu");
		check(menuState.isPrePlayHoldActive(), "STATE_READY activates prePlayHold");
		check(!input.isLiveMenuInput(), "MODAL does not set liveMenuInput");

		passedSections++;
	}

	private static void testSelectAndResultEscIntegration() throws Exception {
		// A. MusicResult ESC opens MODAL menu (not exit/fadeout) and respects skin.isTextInputActive()
		{
			PlayerConfig pcfg = new PlayerConfig();
			BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(pcfg.getMode7().getKeyboardConfig());
			MainController main = KeyboardQueueTestSupport.allocate(MainController.class);
			InGameMenuState menuState = new InGameMenuState();
			KeyboardQueueTestSupport.set(main, MainController.class, "inGameMenuState", menuState);
			KeyboardQueueTestSupport.set(main, MainController.class, "input", input);
			KeyboardQueueTestSupport.set(main, MainController.class, "player", pcfg);

			MusicResult result = KeyboardQueueTestSupport.allocate(MusicResult.class);
			TimerManager timer = new TimerManager();
			timer.setTimerOff(SkinProperty.TIMER_FADEOUT);
			timer.setTimerOn(SkinProperty.TIMER_STARTINPUT);
			MusicResultSkin skin = KeyboardQueueTestSupport.allocate(MusicResultSkin.class);
			KeyboardQueueTestSupport.set(skin, Skin.class, "input", -1);
			PlayerResource res = KeyboardQueueTestSupport.allocate(PlayerResource.class);
			KeyboardQueueTestSupport.set(res, PlayerResource.class, "score", new ScoreData());
			KeyboardQueueTestSupport.set(result, MainState.class, "main", main);
			KeyboardQueueTestSupport.set(result, MainState.class, "resource", res);
			KeyboardQueueTestSupport.set(result, MainState.class, "timer", timer);
			KeyboardQueueTestSupport.set(result, MainState.class, "skin", skin);
			KeyboardQueueTestSupport.set(result, MusicResult.class, "property", ResultKeyProperty.get(Mode.BEAT_7K));
			KeyboardQueueTestSupport.set(result, MusicResult.class, "alternateScores", new ArrayList<>());
			KeyboardQueueTestSupport.set(main, MainController.class, "current", result);

			// Press ESC on MusicResult -> opens unified MODAL menu, does NOT start fadeout
			setControlKey(input, ControlKeys.ESCAPE, true, 1000L);
			result.input();
			checkEq(MenuInputMode.MODAL, menuState.getInputMode(), "MusicResult ESC opens MODAL menu");
			check(!timer.isTimerOn(SkinProperty.TIMER_FADEOUT), "MusicResult ESC does NOT trigger TIMER_FADEOUT");
		}

		// B. CourseResult ESC opens MODAL menu (not exit/fadeout)
		{
			PlayerConfig pcfg = new PlayerConfig();
			BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(pcfg.getMode7().getKeyboardConfig());
			MainController main = KeyboardQueueTestSupport.allocate(MainController.class);
			InGameMenuState menuState = new InGameMenuState();
			KeyboardQueueTestSupport.set(main, MainController.class, "inGameMenuState", menuState);
			KeyboardQueueTestSupport.set(main, MainController.class, "input", input);
			KeyboardQueueTestSupport.set(main, MainController.class, "player", pcfg);

			CourseResult course = KeyboardQueueTestSupport.allocate(CourseResult.class);
			TimerManager timer = new TimerManager();
			timer.setTimerOff(SkinProperty.TIMER_FADEOUT);
			timer.setTimerOn(SkinProperty.TIMER_STARTINPUT);
			CourseResultSkin skin = KeyboardQueueTestSupport.allocate(CourseResultSkin.class);
			PlayerResource res = KeyboardQueueTestSupport.allocate(PlayerResource.class);
			KeyboardQueueTestSupport.set(res, PlayerResource.class, "score", new ScoreData());
			KeyboardQueueTestSupport.set(course, MainState.class, "main", main);
			KeyboardQueueTestSupport.set(course, MainState.class, "resource", res);
			KeyboardQueueTestSupport.set(course, MainState.class, "timer", timer);
			KeyboardQueueTestSupport.set(course, MainState.class, "skin", skin);
			KeyboardQueueTestSupport.set(course, CourseResult.class, "property", ResultKeyProperty.get(Mode.BEAT_7K));
			KeyboardQueueTestSupport.set(main, MainController.class, "current", course);

			setControlKey(input, ControlKeys.ESCAPE, true, 1000L);
			course.input();
			checkEq(MenuInputMode.MODAL, menuState.getInputMode(), "CourseResult ESC opens MODAL menu");
			check(!timer.isTimerOn(SkinProperty.TIMER_FADEOUT), "CourseResult ESC does NOT trigger TIMER_FADEOUT");
		}

		// C. MusicSelectInputProcessor: ESC closes clickPanel first (1 layer), then next ESC opens MODAL menu (not exit)
		{
			PlayerConfig pcfg = new PlayerConfig();
			BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(pcfg.getMode7().getKeyboardConfig());
			MainController main = KeyboardQueueTestSupport.allocate(MainController.class);
			InGameMenuState menuState = new InGameMenuState();
			KeyboardQueueTestSupport.set(main, MainController.class, "inGameMenuState", menuState);
			KeyboardQueueTestSupport.set(main, MainController.class, "input", input);
			KeyboardQueueTestSupport.set(main, MainController.class, "player", pcfg);
			KeyboardQueueTestSupport.set(main, MainController.class, "config", new Config());

			MusicSelector select = KeyboardQueueTestSupport.allocate(MusicSelector.class);
			BarManager manager = KeyboardQueueTestSupport.allocate(BarManager.class);
			KeyboardQueueTestSupport.set(manager, BarManager.class, "currentsongs", new bms.player.beatoraja.select.bar.Bar[0]);
			bms.player.beatoraja.select.BarRenderer bar = KeyboardQueueTestSupport.allocate(bms.player.beatoraja.select.BarRenderer.class);
			KeyboardQueueTestSupport.set(bar, bms.player.beatoraja.select.BarRenderer.class, "select", select);
			KeyboardQueueTestSupport.set(bar, bms.player.beatoraja.select.BarRenderer.class, "manager", manager);
			KeyboardQueueTestSupport.set(bar, bms.player.beatoraja.select.BarRenderer.class, "analogTicksPerScroll", 1);
			TimerManager timer = new TimerManager();
			PlayerResource res = KeyboardQueueTestSupport.allocate(PlayerResource.class);
			KeyboardQueueTestSupport.set(res, PlayerResource.class, "pconfig", pcfg);
			bms.player.beatoraja.SystemSoundManager ssm = KeyboardQueueTestSupport.allocate(bms.player.beatoraja.SystemSoundManager.class);
			KeyboardQueueTestSupport.set(ssm, bms.player.beatoraja.SystemSoundManager.class, "soundmap", new com.badlogic.gdx.utils.ObjectMap<>());
			KeyboardQueueTestSupport.set(main, MainController.class, "sound", ssm);
			KeyboardQueueTestSupport.set(main, MainController.class, "resource", res);
			KeyboardQueueTestSupport.set(select, MainState.class, "main", main);
			KeyboardQueueTestSupport.set(select, MainState.class, "resource", res);
			KeyboardQueueTestSupport.set(select, MainState.class, "timer", timer);
			KeyboardQueueTestSupport.set(select, MusicSelector.class, "manager", manager);
			KeyboardQueueTestSupport.set(select, MusicSelector.class, "bar", bar);
			KeyboardQueueTestSupport.set(select, MusicSelector.class, "config", pcfg);
			KeyboardQueueTestSupport.set(select, MusicSelector.class, "clickPanel", 1);
			KeyboardQueueTestSupport.set(main, MainController.class, "current", select);

			MusicSelectInputProcessor selectInput = new MusicSelectInputProcessor(select);

			// Press 1 with clickPanel == 1: closes clickPanel ONLY, does NOT open in-game menu
			input.beginSkinInputFrame();
			setControlKey(input, ControlKeys.ESCAPE, true, 1000L);
			selectInput.input();
			checkEq(0, select.getClickPanel(), "Select ESC press 1 closes clickPanel");
			check(!menuState.isOpen(), "Select ESC press 1 does NOT simultaneously open in-game menu");

			// Press 2 with clickPanel == 0: opens MODAL in-game menu (does NOT exit)
			input.beginSkinInputFrame();
			setControlKey(input, ControlKeys.ESCAPE, true, 2000L);
			selectInput.input();
			checkEq(MenuInputMode.MODAL, menuState.getInputMode(), "Select ESC press 2 opens MODAL in-game menu");

			// Press 3 via MainController.toggleInGameMenu: closes MODAL menu cleanly
			main.toggleInGameMenu();
			checkEq(MenuInputMode.CLOSED, menuState.getInputMode(), "Select ESC press 3 closes MODAL menu");
		}

		passedSections++;
	}

	private static void testConsumeMenuEscapeUltraShortTapAndSingleConsumerGuard() throws Exception {
		Input previousGdxInput = Gdx.input;
		BMSPlayerInputProcessor input = null;
		try {
			AtomicBoolean gdxEscJustPressed = new AtomicBoolean(false);
			AtomicBoolean gdxEscPressed = new AtomicBoolean(false);
			Input stubInput = (Input) Proxy.newProxyInstance(
					Input.class.getClassLoader(),
					new Class<?>[] { Input.class },
					(proxy, method, args) -> {
						String name = method.getName();
						if ("isKeyJustPressed".equals(name) && args != null && args.length == 1
								&& ((Integer) args[0]) == Keys.ESCAPE) {
							return gdxEscJustPressed.get();
						}
						if ("isKeyPressed".equals(name) && args != null && args.length == 1
								&& ((Integer) args[0]) == Keys.ESCAPE) {
							return gdxEscPressed.get();
						}
						Class<?> rt = method.getReturnType();
						if (rt == boolean.class) return false;
						if (rt == int.class) return 0;
						if (rt == long.class) return 0L;
						if (rt == float.class) return 0f;
						if (rt == double.class) return 0d;
						return null;
					});
			Gdx.input = stubInput;

			Config config = new Config();
			PlayerConfig player = new PlayerConfig();
			input = KeyboardQueueTestSupport.input(config, player, new Array<>());
			input.resetAllKeyState();
			KeyBoardInputProcesseor kb = input.getKeyBoardInputProcesseor();

			// 1. Ultra-short inter-poll ESC tap (justPressed=true, pressed=false) fires ONCE per frame
			gdxEscJustPressed.set(true);
			gdxEscPressed.set(false);
			input.beginSkinInputFrame();
			check(input.consumeMenuEscape(), "ultra-short inter-poll ESC tap returns true on 1st call");
			check(!input.consumeMenuEscape(), "2nd consumeMenuEscape in same frame returns false (1-consumer guard)");

			// 2. beginSkinInputFrame() resets for the next render frame
			input.beginSkinInputFrame();
			check(input.consumeMenuEscape(), "beginSkinInputFrame resets and catches next frame ultra-short tap");
			check(!input.consumeMenuEscape(), "2nd call on next frame still blocked");

			// 3. Blocked while textmode == true, AND blocked on the SAME frame right after setTextInputMode(false)
			input.beginSkinInputFrame();
			kb.setTextInputMode(true);
			check(!input.consumeMenuEscape(), "ultra-short ESC blocked while textmode == true");
			kb.setTextInputMode(false);
			check(!input.consumeMenuEscape(), "ultra-short ESC blocked on same frame immediately after setTextInputMode(false)");
			input.beginSkinInputFrame();
			check(input.consumeMenuEscape(), "ultra-short ESC works again on frame after exiting textmode");

			// 4. Blocked after explicit consumeEscapeTapThisFrame()
			input.beginSkinInputFrame();
			input.consumeEscapeTapThisFrame();
			check(!input.consumeMenuEscape(), "ultra-short ESC blocked after consumeEscapeTapThisFrame()");
			input.beginSkinInputFrame();
			check(input.consumeMenuEscape(), "ultra-short ESC unblocked after next beginSkinInputFrame()");

			// 5. Blocked when polling already fired ESC in the same frame (0 double-fire)
			input.beginSkinInputFrame();
			setControlKey(input, ControlKeys.ESCAPE, true, 12_345L);
			check(input.consumeMenuEscape(), "polled ESC press fires on 1st consumeMenuEscape()");
			check(!input.consumeMenuEscape(), "fallback justPressed does NOT double-fire after polled ESC in same frame");
			setControlKey(input, ControlKeys.ESCAPE, false, Long.MIN_VALUE);

			// 6. Still physically held (isKeyPressed=true) without polled edge does not synthesize tap
			input.beginSkinInputFrame();
			gdxEscJustPressed.set(true);
			gdxEscPressed.set(true);
			check(!input.consumeMenuEscape(), "physically held ESC (pressed=true) does not trigger inter-poll tap path");

			// 7. Same-frame race: consumer 1 eats justPressed, then poll publishes ESC edge -> consumer 2 must return false AND drain polled edge
			gdxEscJustPressed.set(true);
			gdxEscPressed.set(false);
			input.beginSkinInputFrame();
			check(input.consumeMenuEscape(), "consumer 1 eats ultra-short justPressed ESC tap");
			setControlKey(input, ControlKeys.ESCAPE, true, 22_222L);
			check(!input.consumeMenuEscape(), "consumer 2 blocked even if poll publishes ESC later in same frame");
			gdxEscJustPressed.set(false);
			input.beginSkinInputFrame();
			check(!input.consumeMenuEscape(), "drained same-frame polled ESC edge does NOT leak into next frame");
			setControlKey(input, ControlKeys.ESCAPE, false, Long.MIN_VALUE);

			// 8. Same-frame race after consumeEscapeTapThisFrame(): polled ESC published in same frame is blocked & drained
			gdxEscJustPressed.set(false);
			gdxEscPressed.set(false);
			input.beginSkinInputFrame();
			input.consumeEscapeTapThisFrame();
			setControlKey(input, ControlKeys.ESCAPE, true, 33_333L);
			check(!input.consumeMenuEscape(), "polled ESC edge blocked on same frame after consumeEscapeTapThisFrame()");
			input.beginSkinInputFrame();
			check(!input.consumeMenuEscape(), "polled ESC edge drained after consumeEscapeTapThisFrame() does not leak to next frame");
			setControlKey(input, ControlKeys.ESCAPE, false, Long.MIN_VALUE);

			passedSections++;
		} finally {
			if (input != null) {
				input.dispose();
			}
			Gdx.input = previousGdxInput;
		}
	}

	private static long getInputBoundaryGeneration(BMSPlayerInputProcessor input) throws Exception {
		Method m = BMSPlayerInputProcessor.class.getDeclaredMethod("getInputBoundaryGenerationForTest");
		m.setAccessible(true);
		return (Long) m.invoke(input);
	}

	private static void setControlKey(BMSPlayerInputProcessor input, ControlKeys key, boolean pressed, long keyTime)
			throws Exception {
		KeyBoardInputProcesseor kb = input.getKeyBoardInputProcesseor();
		Field stateField = KeyBoardInputProcesseor.class.getDeclaredField("keystate");
		stateField.setAccessible(true);
		boolean[] states = (boolean[]) stateField.get(kb);
		states[key.keycode] = pressed;

		Field timeField = KeyBoardInputProcesseor.class.getDeclaredField("keytime");
		timeField.setAccessible(true);
		long[] times = (long[]) timeField.get(kb);
		times[key.keycode] = keyTime;
	}

	private static final class StopTrackingBMSPlayer extends BMSPlayer {
		AtomicInteger stopCalls;

		StopTrackingBMSPlayer() {
			super(null, null);
		}

		@Override
		public void stopPlay() {
			stopCalls.incrementAndGet();
		}
	}

	private static final class RecordingDelegate extends InputAdapter {
		int touchDownCount;
		int touchDraggedCount;
		int touchUpCount;
		int mouseMovedCount;
		int scrolledCount;
		boolean scrollReturn = true;
		final List<Integer> keyDowns = new ArrayList<>();
		final List<Integer> keyUps = new ArrayList<>();
		final List<Character> keyTypedChars = new ArrayList<>();

		@Override
		public boolean keyDown(int keycode) {
			keyDowns.add(keycode);
			return true;
		}

		@Override
		public boolean keyUp(int keycode) {
			keyUps.add(keycode);
			return true;
		}

		@Override
		public boolean keyTyped(char character) {
			keyTypedChars.add(character);
			return true;
		}

		@Override
		public boolean touchDown(int screenX, int screenY, int pointer, int button) {
			touchDownCount++;
			return true;
		}

		@Override
		public boolean touchDragged(int screenX, int screenY, int pointer) {
			touchDraggedCount++;
			return true;
		}

		@Override
		public boolean touchUp(int screenX, int screenY, int pointer, int button) {
			touchUpCount++;
			return true;
		}

		@Override
		public boolean mouseMoved(int screenX, int screenY) {
			mouseMovedCount++;
			return true;
		}

		@Override
		public boolean scrolled(float amountX, float amountY) {
			scrolledCount++;
			return scrollReturn;
		}
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	private static void checkEq(Object expected, Object actual, String message) {
		if (expected == null ? actual != null : !expected.equals(actual)) {
			throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
		}
	}
}
