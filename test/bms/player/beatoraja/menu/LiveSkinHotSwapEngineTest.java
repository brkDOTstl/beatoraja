package bms.player.beatoraja.menu;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;
import static bms.player.beatoraja.skin.SkinProperty.OFFSET_ALL;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.InputAdapter;
import com.badlogic.gdx.utils.Array;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.model.TimeLine;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.MainState.PendingSkinStageCommit;
import bms.player.beatoraja.PlayModeConfig;
import bms.player.beatoraja.PlaySide;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.SkinConfig;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.decide.MusicDecide;
import bms.player.beatoraja.decide.MusicDecideSkin;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.JudgeEventQueue;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.input.PollingLwjgl3Input;
import bms.player.beatoraja.input.keyboard.RawKeyboardQueue;
import bms.player.beatoraja.menu.InGameMenuController.RootActionId;
import bms.player.beatoraja.menu.InGameMenuController.View;
import bms.player.beatoraja.menu.InGameMenuOverlay.PersistentSkinDrawerInputFilter;
import bms.player.beatoraja.mod.ModPlayIsolationPolicy;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.PlaySkin;
import bms.player.beatoraja.result.CourseResult;
import bms.player.beatoraja.result.CourseResultSkin;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.result.MusicResultSkin;
import bms.player.beatoraja.select.MusicSelectSkin;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.skin.Skin;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinObject.SkinOffset;
import bms.player.beatoraja.skin.SkinType;

/**
 * Phase 8A Engine regression suite covering:
 * <ol>
 *   <li>All 5 stages ({@code MUSICSELECT / DECIDE / PLAY / RESULT / COURSERESULT}) active SkinType &amp;
 *       {@link MusicDecide} / {@link MusicResult} live preview + {@code localRankingLoadGate}.</li>
 *   <li>{@link MainState#previewInGameMenuSkinChange} 3 modes ({@code (null, draft)}, {@code (target, null)},
 *       {@code (target, draft)} across unsaved switches &amp; Reset) with zero {@link PlayerConfig} mutation and zero disk writes.</li>
 *   <li>{@link MainState#commitInGameMenuSkinPreview} single-stage, multi-stage ({@code otherStageCommits}),
 *       and {@code (null, null, others)} without touching the active stage, with zero redundant skin reload.</li>
 *   <li>Atomic {@link PlayerConfig} + {@code skinHistory} rollback on real &amp; simulated disk-write failure,
 *       keeping the live preview skin rendered on screen for retry.</li>
 *   <li>{@link BMSPlayer} {@code STATE_PLAY} live preview, zero {@code saveConfig(0)} during preview,
 *       atomic failure rollback, retry commit, and {@link ModPlayIsolationPolicy} writeback isolation.</li>
 *   <li>{@link PersistentSkinDrawerInputFilter} collapsed/expanded hit-testing, pointer capture,
 *       numeric-edit outside-click cancellation, dropdown ESC peel, and {@code STATE_PLAY} 0 LN drop.</li>
 *   <li>{@link MainController} persistent skin drawer lifecycle across all 5 stages, suspension behind ESC/non-switchable states,
 *       {@link InGameMenuController} draft preservation, real host entry routing, and 0 {@code SkinPropertyMapper} refs.</li>
 * </ol>
 */
public final class LiveSkinHotSwapEngineTest {

	private static int passedSections;

	public static void main(String[] args) throws Exception {
		runAll();
	}

	public static void runAll() throws Exception {
		passedSections = 0;
		testSection1AllFiveStagesAndDecideResultPreview();
		testSection2PreviewThreeModesZeroConfigMutationAndFailureRollback();
		testSection3CommitSingleMultiStageAndOthersOnly();
		testSection4CommitDiskFailureAtomicRollbackAndRetry();
		testSection5BmsPlayerLivePreviewRollbackAndIsolation();
		testSection6PersistentDrawerInputFilterAndZeroLnDrop();
		testSection7PersistentDrawerLifecycleStageSuspensionAndEntryRouting();
		System.out.println("LiveSkinHotSwapEngineTest PASSED (" + passedSections
				+ "/7 sections: 5-stage Decide/Result preview & gate, 3-mode zero-disk preview & rollback, "
				+ "single/multi/others-only atomic commit, write-failure full rollback & retry, "
				+ "BMSPlayer live preview/rollback/isolation, non-blocking filter 0-LN-drop, "
				+ "persistent drawer lifecycle & host entry routing)");
	}

	// ---- Section 1 -----------------------------------------------------------------------------

	private static void testSection1AllFiveStagesAndDecideResultPreview() throws Exception {
		Path tempDir = Files.createTempDirectory("live-skin-sec1-");
		try {
			Env env = createEnv(tempDir, "p1");
			Path decideA = tempDir.resolve("decideA.json");
			Path decideB = tempDir.resolve("decideB.json");
			SkinHeader hDecideA = makeHeader(decideA, SkinType.DECIDE, "DecideA");
			SkinHeader hDecideB = makeHeader(decideB, SkinType.DECIDE, "DecideB");

			SkinConfig savedDecide = new SkinConfig(decideA.toString());
			savedDecide.setProperties(makeProps("Fade", 1, "Bg", "a.png", 10));
			env.player.setSkinConfig(SkinType.DECIDE, PlaySide.P1, savedDecide);

			ProbeDecide decide = new ProbeDecide(env.main, new TimerManager(), env.resource);
			ProbeDecideSkin skinA = new ProbeDecideSkin(hDecideA);
			skinA.putOffset(OFFSET_ALL, 12, -4);
			decide.setSkin(skinA);

			checkEq(SkinType.DECIDE, decide.getActiveSkinType(), "MusicDecide activeSkinType == DECIDE");
			check(decide.canSwitchSkinFromMenu(), "MusicDecide supports menu skin switch");
			checkEq(decideA.toString(), decide.getCurrentDisplayedMenuSkinPath(), "displayed path == decideA");

			// Reject wrong skin type (MusicSelectSkin on MusicDecide)
			ProbeSelectSkin wrongSkin = new ProbeSelectSkin(makeHeader(tempDir.resolve("sel.json"), SkinType.MUSIC_SELECT, "Wrong"));
			check(!decide.previewWith(hDecideB, null, (t, c) -> wrongSkin), "MusicDecide rejects MusicSelectSkin");
			check(decide.getSkin() == skinA && wrongSkin.disposals == 1 && skinA.disposals == 0,
					"wrong skin disposed, skinA preserved");

			// Failure inside prepare() restores old skin and offsets
			ProbeDecideSkin failingPrepare = new ProbeDecideSkin(hDecideB);
			failingPrepare.putOffset(OFFSET_ALL, 99, 88);
			failingPrepare.failPrepare = true;
			env.main.getOffset(OFFSET_ALL).x = 12f;
			env.main.getOffset(OFFSET_ALL).y = -4f;
			check(!decide.previewWith(hDecideB, null, (t, c) -> failingPrepare), "prepare() failure returns false");
			check(decide.getSkin() == skinA && failingPrepare.disposals == 1, "prepare failure disposes candidate");
			checkFloat(12f, env.main.getOffset(OFFSET_ALL).x, "OFFSET_ALL.x restored after prepare failure");
			checkFloat(-4f, env.main.getOffset(OFFSET_ALL).y, "OFFSET_ALL.y restored after prepare failure");

			// Valid Decide preview succeeds in memory without mutating PlayerConfig or writing disk
			ProbeDecideSkin skinB = new ProbeDecideSkin(hDecideB);
			skinB.putOffset(OFFSET_ALL, 25, 5);
			check(decide.previewWith(hDecideB, null, (t, c) -> skinB), "MusicDecide live preview succeeds");
			check(decide.getSkin() == skinB && skinA.disposals == 1, "skinB active and skinA disposed");
			checkEq(decideB.toString(), decide.getCurrentDisplayedMenuSkinPath(), "displayed path updated to decideB");
			checkEq(decideA.toString(), env.player.getSkinConfig(SkinType.DECIDE, PlaySide.P1).getPath(),
					"PlayerConfig NOT mutated by preview");
			check(!Files.exists(env.playerJsonPath), "config_player.json NOT written by preview");

			// MusicResult preview sets localRankingLoadGate == true while loader runs
			Path resA = tempDir.resolve("resA.json");
			SkinHeader hResA = makeHeader(resA, SkinType.RESULT, "ResA");
			ProbeResult result = new ProbeResult(env.main, new TimerManager(), env.resource);
			result.localRankingEnabled = true;
			ProbeResultSkin resSkinA = new ProbeResultSkin(hResA);
			result.setSkin(resSkinA);
			checkEq(SkinType.RESULT, result.getActiveSkinType(), "MusicResult activeSkinType == RESULT");

			AtomicBoolean gateObserved = new AtomicBoolean(false);
			ProbeResultSkin resSkinA2 = new ProbeResultSkin(hResA);
			check(result.previewWith(null, makeProps("Graph", 2, "Bg", "r2.png", 0), (t, c) -> {
				gateObserved.set(result.isLocalRankingLoadGateActive());
				return resSkinA2;
			}), "MusicResult same-skin preview succeeds");
			check(gateObserved.get(), "MusicResult localRankingLoadGate was active during preview loader");
			check(!result.isLocalRankingLoadGateActive(), "MusicResult localRankingLoadGate cleared after loader");

			// Verify CourseResult & MusicSelector active types too
			MusicSelector selector = allocate(MusicSelector.class);
			CourseResult course = allocate(CourseResult.class);
			checkEq(SkinType.MUSIC_SELECT, selector.getActiveSkinType(), "MusicSelector == MUSIC_SELECT");
			checkEq(SkinType.COURSE_RESULT, course.getActiveSkinType(), "CourseResult == COURSE_RESULT");
		} finally {
			deleteTree(tempDir);
		}
		passedSections++;
	}

	// ---- Section 2 -----------------------------------------------------------------------------

	private static void testSection2PreviewThreeModesZeroConfigMutationAndFailureRollback() throws Exception {
		Path tempDir = Files.createTempDirectory("live-skin-sec2-");
		try {
			Env env = createEnv(tempDir, "p2");
			Path selA = tempDir.resolve("selA.json");
			Path selB = tempDir.resolve("selB.json");
			SkinHeader hA = makeHeader(selA, SkinType.MUSIC_SELECT, "SelectA");
			SkinHeader hB = makeHeader(selB, SkinType.MUSIC_SELECT, "SelectB");

			SkinConfig.Property savedPropsA = makeProps("OptA", 1, "Note", "note_a.png", 10);
			SkinConfig savedCfg = new SkinConfig(selA.toString());
			savedCfg.setProperties(savedPropsA);
			env.player.setSkinConfig(SkinType.MUSIC_SELECT, PlaySide.P1, savedCfg);
			SkinConfig histB = new SkinConfig(selB.toString());
			histB.setProperties(makeProps("OptB", 42, "Note", "note_b_hist.png", -5));
			env.player.setSkinHistory(PlaySide.P1, new SkinConfig[] { histB });

			check(PlayerConfig.writeWithResult(env.config.getPlayerpath(), env.player), "seed config_player.json");
			byte[] diskBefore = Files.readAllBytes(env.playerJsonPath);

			ProbeSelector select = new ProbeSelector(env.main, new TimerManager(), env.resource);
			ProbeSelectSkin skinA0 = new ProbeSelectSkin(hA);
			select.setSkin(skinA0);

			// Mode 1: (null, draft) reloads currently displayed Skin A with draft
			AtomicReference<SkinConfig> loadedCfg = new AtomicReference<>();
			ProbeSelectSkin skinA1 = new ProbeSelectSkin(hA);
			SkinConfig.Property draftA = makeProps("OptA", 2, "Note", "note_a_live.png", 20);
			check(select.previewWith(null, draftA, (t, c) -> {
				loadedCfg.set(c);
				return skinA1;
			}), "Mode 1 (null, draft) succeeds");
			checkEq(selA.toString(), loadedCfg.get().getPath(), "Mode 1 loads selA");
			checkEq(2, loadedCfg.get().getProperties().getOption()[0].value, "Mode 1 passes draft option=2");
			checkEq("note_a_live.png", loadedCfg.get().getProperties().getFile()[0].path, "Mode 1 passes draft file");

			// Mode 2: (target, null) switches preview to Skin B using Skin B's saved history
			ProbeSelectSkin skinB1 = new ProbeSelectSkin(hB);
			check(select.previewWith(hB, null, (t, c) -> {
				loadedCfg.set(c);
				return skinB1;
			}), "Mode 2 (target, null) switches to selB");
			checkEq(selB.toString(), loadedCfg.get().getPath(), "Mode 2 loads selB");
			checkEq(42, loadedCfg.get().getProperties().getOption()[0].value, "Mode 2 reads selB history opt=42");
			checkEq(selB.toString(), select.getCurrentDisplayedMenuSkinPath(), "displayed path now selB");

			// Mode 1 AFTER unsaved switch: (null, draftB2) MUST reload currently displayed Skin B, NOT saved Skin A!
			ProbeSelectSkin skinB2 = new ProbeSelectSkin(hB);
			SkinConfig.Property draftB2 = makeProps("OptB", 99, "Note", "note_b_live2.png", 7);
			check(select.previewWith(null, draftB2, (t, c) -> {
				loadedCfg.set(c);
				return skinB2;
			}), "Mode 1 after unsaved switch succeeds");
			checkEq(selB.toString(), loadedCfg.get().getPath(), "Mode 1 after unsaved switch targets displayed selB");
			checkEq(99, loadedCfg.get().getProperties().getOption()[0].value, "Mode 1 passes draftB2 opt=99");

			// Loader exception preserves skinB2 cleanly
			check(!select.previewWith(null, draftA, (t, c) -> {
				throw new IllegalStateException("boom");
			}), "loader exception returns false");
			check(select.getSkin() == skinB2 && skinB2.disposals == 0, "skinB2 preserved on loader exception");

			// Mode 3: (target, explicitDraft) atomic cross-skin Reset back to Skin A with original saved props!
			ProbeSelectSkin skinAReset = new ProbeSelectSkin(hA);
			check(select.previewWith(hA, savedPropsA, (t, c) -> {
				loadedCfg.set(c);
				return skinAReset;
			}), "Mode 3 (target, draft) cross-skin Reset succeeds");
			checkEq(selA.toString(), loadedCfg.get().getPath(), "Mode 3 loads selA");
			checkEq(1, loadedCfg.get().getProperties().getOption()[0].value, "Mode 3 passes explicit saved opt=1");
			checkEq("note_a.png", loadedCfg.get().getProperties().getFile()[0].path, "Mode 3 passes explicit saved file");

			// Assert ZERO PlayerConfig mutation and ZERO disk write across all preview operations!
			check(env.player.getSkinConfig(SkinType.MUSIC_SELECT, PlaySide.P1) == savedCfg, "saved SkinConfig identity unchanged");
			checkEq(selA.toString(), savedCfg.getPath(), "saved SkinConfig path unchanged");
			checkEq(1, savedCfg.getProperties().getOption()[0].value, "saved option value unchanged");
			checkEq(1, env.player.getSkinHistory(PlaySide.P1).length, "skinHistory unchanged");
			check(Arrays.equals(diskBefore, Files.readAllBytes(env.playerJsonPath)), "config_player.json byte-identical after previews");
		} finally {
			deleteTree(tempDir);
		}
		passedSections++;
	}

	// ---- Section 3 -----------------------------------------------------------------------------

	private static void testSection3CommitSingleMultiStageAndOthersOnly() throws Exception {
		Path tempDir = Files.createTempDirectory("live-skin-sec3-");
		try {
			Env env = createEnv(tempDir, "p3");
			env.player.setIndependentPlaySides(true);
			Path selA = tempDir.resolve("selA.json");
			Path selB = tempDir.resolve("selB.json");
			Path decB = tempDir.resolve("decB.json");
			Path play2P = tempDir.resolve("play7_2p.json");
			Path resB = tempDir.resolve("resB.json");
			SkinHeader hSelA = makeHeader(selA, SkinType.MUSIC_SELECT, "SelA");
			SkinHeader hSelB = makeHeader(selB, SkinType.MUSIC_SELECT, "SelB");

			SkinConfig initSel = new SkinConfig(selA.toString());
			initSel.setProperties(makeProps("OptSel", 1, "Bg", "sel_a.png", 3));
			env.player.setSkinConfig(SkinType.MUSIC_SELECT, PlaySide.P1, initSel);

			ProbeSelector select = new ProbeSelector(env.main, new TimerManager(), env.resource);
			ProbeSelectSkin skinA = new ProbeSelectSkin(hSelA);
			select.setSkin(skinA);

			// Preview switch to selB first
			ProbeSelectSkin skinB = new ProbeSelectSkin(hSelB);
			check(select.previewWith(hSelB, makeProps("OptSel", 7, "Bg", "sel_b.png", 15), (t, c) -> skinB),
					"preview selB");

			// Case A + B: Multi-stage atomic commit (active MUSIC_SELECT + DECIDE P1 + PLAY_7KEYS P2 + RESULT P1)
			List<PendingSkinStageCommit> others = List.of(
					new PendingSkinStageCommit(SkinType.DECIDE, PlaySide.P1, decB.toString(),
							makeProps("OptDec", 11, "Bg", "dec_b.png", 4)),
					new PendingSkinStageCommit(SkinType.PLAY_7KEYS, PlaySide.P2, play2P.toString(),
							makeProps("OptP2", 22, "Note", "p2_note.png", -8)),
					new PendingSkinStageCommit(SkinType.RESULT, PlaySide.P1, resB.toString(),
							makeProps("OptRes", 33, "Bg", "res_b.png", 9)));

			select.persistCalls.set(0);
			check(select.commitInGameMenuSkinPreview(hSelB, makeProps("OptSel", 7, "Bg", "sel_b.png", 15), others),
					"multi-stage commit succeeds");
			checkEq(1, select.persistCalls.get(), "strictly 1 atomic disk write for all 4 stages");
			check(!select.wasLastMenuSkinPersistFailed(), "persist failed flag == false");
			check(select.getSkin() == skinB && skinB.disposals == 0, "ZERO redundant skin reload on commit");

			// Reload from disk and verify ALL 4 stages persisted cleanly!
			PlayerConfig reloaded = PlayerConfig.readPlayerConfig(env.config.getPlayerpath(), env.player.getId());
			check(reloaded != null, "reloaded PlayerConfig from disk");
			checkEq(selB.toString(), reloaded.getSkinConfig(SkinType.MUSIC_SELECT, PlaySide.P1).getPath(), "disk MUSIC_SELECT path");
			checkEq(7, reloaded.getSkinConfig(SkinType.MUSIC_SELECT, PlaySide.P1).getProperties().getOption()[0].value, "disk MUSIC_SELECT opt");
			checkEq(decB.toString(), reloaded.getSkinConfig(SkinType.DECIDE, PlaySide.P1).getPath(), "disk DECIDE path");
			checkEq(11, reloaded.getSkinConfig(SkinType.DECIDE, PlaySide.P1).getProperties().getOption()[0].value, "disk DECIDE opt");
			checkEq(play2P.toString(), reloaded.getSkinConfig(SkinType.PLAY_7KEYS, PlaySide.P2).getPath(), "disk PLAY_7KEYS P2 path");
			checkEq(22, reloaded.getSkinConfig(SkinType.PLAY_7KEYS, PlaySide.P2).getProperties().getOption()[0].value, "disk PLAY_7KEYS P2 opt");
			checkEq(resB.toString(), reloaded.getSkinConfig(SkinType.RESULT, PlaySide.P1).getPath(), "disk RESULT path");
			checkEq(33, reloaded.getSkinConfig(SkinType.RESULT, PlaySide.P1).getProperties().getOption()[0].value, "disk RESULT opt");

			// Case C (Astra #1964): commitInGameMenuSkinPreview(null, null, othersOnly) MUST NOT touch active stage!
			SkinConfig activeCfgBefore = env.player.getSkinConfig(SkinType.MUSIC_SELECT, PlaySide.P1);
			SkinConfig.Property activePropsBefore = activeCfgBefore.getProperties();
			Path decC = tempDir.resolve("decC.json");
			select.persistCalls.set(0);
			check(select.commitInGameMenuSkinPreview(null, null, List.of(
					new PendingSkinStageCommit(SkinType.DECIDE, PlaySide.P1, decC.toString(),
							makeProps("OptDec", 88, "Bg", "dec_c.png", 1)))),
					"commit(null, null, othersOnly) succeeds");
			checkEq(1, select.persistCalls.get(), "1 disk write for othersOnly");
			check(env.player.getSkinConfig(SkinType.MUSIC_SELECT, PlaySide.P1) == activeCfgBefore
					&& activeCfgBefore.getProperties() == activePropsBefore
					&& activePropsBefore.getOption()[0].value == 7,
					"active MUSIC_SELECT untouched by (null, null, others)");
			checkEq(decC.toString(), env.player.getSkinConfig(SkinType.DECIDE, PlaySide.P1).getPath(), "DECIDE updated to decC");
			checkEq(88, env.player.getSkinConfig(SkinType.DECIDE, PlaySide.P1).getProperties().getOption()[0].value, "DECIDE opt=88");

			// Empty commit(null, null, empty) returns false with 0 disk writes
			select.persistCalls.set(0);
			check(!select.commitInGameMenuSkinPreview(null, null, List.of()), "empty commit returns false");
			checkEq(0, select.persistCalls.get(), "0 disk writes on empty commit");
		} finally {
			deleteTree(tempDir);
		}
		passedSections++;
	}

	// ---- Section 4 -----------------------------------------------------------------------------

	private static void testSection4CommitDiskFailureAtomicRollbackAndRetry() throws Exception {
		Path tempDir = Files.createTempDirectory("live-skin-sec4-");
		try {
			Env env = createEnv(tempDir, "p4");
			Path selA = tempDir.resolve("selA.json");
			Path selB = tempDir.resolve("selB.json");
			Path decA = tempDir.resolve("decA.json");
			Path decB = tempDir.resolve("decB.json");
			Path resA = tempDir.resolve("resA.json");
			Path hist0Path = tempDir.resolve("hist0.json");
			SkinHeader hSelA = makeHeader(selA, SkinType.MUSIC_SELECT, "SelA");
			SkinHeader hSelB = makeHeader(selB, SkinType.MUSIC_SELECT, "SelB");

			SkinConfig cfgSelA = new SkinConfig(selA.toString());
			SkinConfig.Property propsSelA = makeProps("OptSel", 10, "Bg", "sel_a.png", 3);
			cfgSelA.setProperties(propsSelA);
			SkinConfig cfgDecA = new SkinConfig(decA.toString());
			SkinConfig.Property propsDecA = makeProps("OptDec", 1, "Bg", "dec_a.png", 2);
			cfgDecA.setProperties(propsDecA);
			SkinConfig cfgResA = new SkinConfig(resA.toString());
			SkinConfig.Property propsResA = makeProps("OptRes", 7, "Bg", "res_a.png", 4);
			cfgResA.setProperties(propsResA);
			SkinConfig hist0 = new SkinConfig(hist0Path.toString());
			hist0.setProperties(makeProps("Hist", 5, "Bg", "h0.png", 0));

			env.player.setSkinConfig(SkinType.MUSIC_SELECT, PlaySide.P1, cfgSelA);
			env.player.setSkinConfig(SkinType.DECIDE, PlaySide.P1, cfgDecA);
			env.player.setSkinConfig(SkinType.RESULT, PlaySide.P1, cfgResA);
			env.player.setSkinHistory(PlaySide.P1, new SkinConfig[] { hist0 });

			ProbeSelector select = new ProbeSelector(env.main, new TimerManager(), env.resource);
			ProbeSelectSkin skinA = new ProbeSelectSkin(hSelA);
			select.setSkin(skinA);

			// Live preview switch to selB (rendered on screen)
			ProbeSelectSkin skinB = new ProbeSelectSkin(hSelB);
			check(select.previewWith(hSelB, makeProps("OptSel", 99, "Bg", "sel_b.png", 44), (t, c) -> skinB),
					"preview selB active on screen");

			// 1) Test REAL disk-write failure by pointing playerpath to a regular file
			Path blockingFile = Files.createFile(tempDir.resolve("cannot-mkdir-here"));
			String validPlayerPath = env.config.getPlayerpath();
			env.config.setPlayerpath(blockingFile.toString());

			List<PendingSkinStageCommit> others = List.of(
					new PendingSkinStageCommit(SkinType.DECIDE, PlaySide.P1, decB.toString(),
							makeProps("OptDec", 55, "Bg", "dec_b.png", 9)),
					// Same-path in-place property update on RESULT to verify in-place rollback preserves identity + original values!
					new PendingSkinStageCommit(SkinType.RESULT, PlaySide.P1, resA.toString(),
							makeProps("OptRes", 77, "Bg", "res_a_mod.png", 18)));

			check(!select.commitInGameMenuSkinPreview(hSelB, makeProps("OptSel", 99, "Bg", "sel_b.png", 44), others),
					"real disk write failure returns false");
			check(select.wasLastMenuSkinPersistFailed(), "wasLastMenuSkinPersistFailed == true");

			// Verify FULL atomic rollback of ALL stages & skinHistory in PlayerConfig!
			check(env.player.getSkinConfig(SkinType.MUSIC_SELECT, PlaySide.P1) == cfgSelA, "MUSIC_SELECT SkinConfig restored");
			checkEq(selA.toString(), cfgSelA.getPath(), "MUSIC_SELECT path rolled back to selA");
			check(cfgSelA.getProperties() == propsSelA && propsSelA.getOption()[0].value == 10 && propsSelA.getOffset()[0].x == 3,
					"MUSIC_SELECT properties identity & values rolled back");
			check(env.player.getSkinConfig(SkinType.DECIDE, PlaySide.P1) == cfgDecA
					&& cfgDecA.getProperties().getOption()[0].value == 1,
					"DECIDE rolled back to decA opt=1");
			check(env.player.getSkinConfig(SkinType.RESULT, PlaySide.P1) == cfgResA
					&& cfgResA.getProperties() == propsResA
					&& propsResA.getOption()[0].value == 7
					&& "res_a.png".equals(propsResA.getFile()[0].path)
					&& propsResA.getOffset()[0].x == 4,
					"RESULT in-place properties identity & values rolled back completely");
			checkEq(1, env.player.getSkinHistory(PlaySide.P1).length, "skinHistory length rolled back to 1");
			checkEq(hist0Path.toString(), env.player.getSkinHistory(PlaySide.P1)[0].getPath(), "skinHistory[0] rolled back to hist0");

			// Verify live rendered preview skin STAYED ALIVE on screen for retry!
			check(select.getSkin() == skinB && skinB.disposals == 0, "live preview skinB kept alive after write failure");

			// 2) Restore writable playerpath and RETRY commit -> succeeds atomically!
			env.config.setPlayerpath(validPlayerPath);
			check(select.commitInGameMenuSkinPreview(hSelB, makeProps("OptSel", 99, "Bg", "sel_b.png", 44), others),
					"retry commit succeeds after fixing playerpath");
			check(!select.wasLastMenuSkinPersistFailed(), "persist failed cleared on retry success");
			checkEq(selB.toString(), env.player.getSkinConfig(SkinType.MUSIC_SELECT, PlaySide.P1).getPath(), "retry saved selB");
			checkEq(decB.toString(), env.player.getSkinConfig(SkinType.DECIDE, PlaySide.P1).getPath(), "retry saved decB");
			checkEq(77, env.player.getSkinConfig(SkinType.RESULT, PlaySide.P1).getProperties().getOption()[0].value, "retry saved resA opt=77");
		} finally {
			deleteTree(tempDir);
		}
		passedSections++;
	}

	// ---- Section 5 -----------------------------------------------------------------------------

	private static void testSection5BmsPlayerLivePreviewRollbackAndIsolation() throws Exception {
		Path tempDir = Files.createTempDirectory("live-skin-sec5-");
		try {
			Env env = createEnv(tempDir, "p5");
			Path playA = tempDir.resolve("playA.json");
			Path playB = tempDir.resolve("playB.json");
			Path selB = tempDir.resolve("selB.json");
			SkinHeader hPlayA = makeHeader(playA, SkinType.PLAY_7KEYS, "PlayA");
			SkinHeader hPlayB = makeHeader(playB, SkinType.PLAY_7KEYS, "PlayB");

			SkinConfig cfgPlayA = new SkinConfig(playA.toString());
			cfgPlayA.setProperties(makeProps("Bomb", 1, "Note", "note_a.png", 0));
			env.player.setSkinConfig(SkinType.PLAY_7KEYS, PlaySide.P1, cfgPlayA);

			BMSModel model = new BMSModel();
			model.setMode(Mode.BEAT_7K);
			model.setAllTimeLine(new TimeLine[0]);
			set(env.resource, PlayerResource.class, "model", model);
			set(env.resource, PlayerResource.class, "mode", BMSPlayerMode.PLAY);

			BMSPlayer bmsPlayer = allocate(BMSPlayer.class);
			set(bmsPlayer, MainState.class, "main", env.main);
			set(bmsPlayer, MainState.class, "resource", env.resource);
			set(bmsPlayer, MainState.class, "timer", new TimerManager());
			set(bmsPlayer, BMSPlayer.class, "model", model);
			set(bmsPlayer, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);
			set(bmsPlayer, BMSPlayer.class, "activeSkinKey", SettingsResolver.skinPathFor(env.player, SkinType.PLAY_7KEYS, PlaySide.P1));
			set(bmsPlayer, BMSPlayer.class, "playIsolationPolicy", ModPlayIsolationPolicy.NONE);

			ProbePlaySkin pSkinA = new ProbePlaySkin(hPlayA);
			bmsPlayer.setSkin(pSkinA);

			// 1) Live preview switch in STATE_PLAY: zero PlayerConfig mutation, zero activeSkinKey change, zero disk write
			String initialActiveSkinKey = (String) getField(bmsPlayer, BMSPlayer.class, "activeSkinKey");
			ProbePlaySkin pSkinB = new ProbePlaySkin(hPlayB);
			SkinConfig.Property draftPlayB = makeProps("Bomb", 4, "Note", "note_b.png", 6);
			check(invokePreviewPlaySkin(bmsPlayer, hPlayB, draftPlayB, (t, c) -> pSkinB),
					"BMSPlayer STATE_PLAY live preview succeeds");
			check(bmsPlayer.getSkin() == pSkinB && pSkinA.disposals == 1, "pSkinB live on BMSPlayer");
			checkEq(playA.toString(), env.player.getSkinConfig(SkinType.PLAY_7KEYS, PlaySide.P1).getPath(),
					"BMSPlayer preview did NOT mutate PlayerConfig");
			checkEq(initialActiveSkinKey, getField(bmsPlayer, BMSPlayer.class, "activeSkinKey"),
					"BMSPlayer preview did NOT mutate activeSkinKey");
			check(!Files.exists(env.playerJsonPath), "BMSPlayer preview wrote 0 bytes to disk");
			check(pSkinB.getEditableNoteProperties() != null
					&& pSkinB.getEditableNoteProperties().getOption()[0].value == 4,
					"preview PlaySkin holds detached editableNoteProperties copy");

			// 2) Simulated real disk failure on commit: rolls back PlayerConfig (PLAY + SELECT + null DECIDE) & preserves activeSkinKey & live pSkinB!
			SkinConfig origSelectCfg = env.player.getSkinConfig(SkinType.MUSIC_SELECT, PlaySide.P1);
			String origSelectPath = origSelectCfg != null ? origSelectCfg.getPath() : null;
			env.player.setSkinConfig(SkinType.DECIDE, PlaySide.P1, null);
			Path decB = tempDir.resolve("decB.json");
			Path blockingFile = Files.createFile(tempDir.resolve("play-write-blocked"));
			String validPlayerPath = env.config.getPlayerpath();
			env.config.setPlayerpath(blockingFile.toString());
			List<PendingSkinStageCommit> selectCommit = List.of(
					new PendingSkinStageCommit(SkinType.MUSIC_SELECT, PlaySide.P1, selB.toString(),
							makeProps("SelOpt", 3, "Bg", "sel_b.png", 0)),
					new PendingSkinStageCommit(SkinType.DECIDE, PlaySide.P1, decB.toString(),
							makeProps("DecOpt", 2, "Bg", "dec_b.png", 0)));
			check(!bmsPlayer.commitInGameMenuSkinPreview(hPlayB, draftPlayB, selectCommit),
					"BMSPlayer commit fails cleanly on unwritable path");
			check(bmsPlayer.wasLastMenuSkinPersistFailed(), "BMSPlayer persist failed flag == true");
			checkEq(playA.toString(), env.player.getSkinConfig(SkinType.PLAY_7KEYS, PlaySide.P1).getPath(),
					"BMSPlayer PLAY_7KEYS rolled back to playA");
			check(env.player.getSkinConfig(SkinType.MUSIC_SELECT, PlaySide.P1) == origSelectCfg
					&& java.util.Objects.equals(origSelectPath,
							env.player.getSkinConfig(SkinType.MUSIC_SELECT, PlaySide.P1) != null
									? env.player.getSkinConfig(SkinType.MUSIC_SELECT, PlaySide.P1).getPath() : null),
					"BMSPlayer otherStage MUSIC_SELECT rolled back to original SkinConfig");
			check(env.player.getSkinConfig(SkinType.DECIDE, PlaySide.P1) == null,
					"BMSPlayer otherStage DECIDE rolled back to null");
			checkEq(initialActiveSkinKey, getField(bmsPlayer, BMSPlayer.class, "activeSkinKey"),
					"BMSPlayer activeSkinKey NOT mutated on failed commit");
			check(bmsPlayer.getSkin() == pSkinB && pSkinB.disposals == 0,
					"BMSPlayer keeps live preview pSkinB on screen for retry");

			// 3) Retry with valid path succeeds & updates activeSkinKey + stored editableNoteProperties!
			env.config.setPlayerpath(validPlayerPath);
			check(bmsPlayer.commitInGameMenuSkinPreview(hPlayB, draftPlayB, selectCommit),
					"BMSPlayer retry commit succeeds");
			check(!bmsPlayer.wasLastMenuSkinPersistFailed(), "BMSPlayer persist failed cleared");
			checkEq(playB.toString(), env.player.getSkinConfig(SkinType.PLAY_7KEYS, PlaySide.P1).getPath(),
					"BMSPlayer saved playB");
			checkEq(selB.toString(), env.player.getSkinConfig(SkinType.MUSIC_SELECT, PlaySide.P1).getPath(),
					"BMSPlayer saved selB");
			checkEq(SettingsResolver.skinPathFor(env.player, SkinType.PLAY_7KEYS, PlaySide.P1),
					getField(bmsPlayer, BMSPlayer.class, "activeSkinKey"),
					"BMSPlayer activeSkinKey updated after successful commit");
			check(pSkinB.getEditableNoteProperties() == env.player.getSkinConfig(SkinType.PLAY_7KEYS, PlaySide.P1).getProperties(),
					"PlaySkin editableNoteProperties bound to stored PlayerConfig Property");
			check(Files.exists(env.playerJsonPath), "config_player.json written on retry");

			// 4) ModPlayIsolationPolicy skips disk write cleanly
			Path isoDir = Files.createTempDirectory("live-skin-sec5-iso-");
			try {
				Files.createDirectories(isoDir.resolve(env.player.getId()));
				env.config.setPlayerpath(isoDir.toString());
				set(bmsPlayer, BMSPlayer.class, "playIsolationPolicy",
						ModPlayIsolationPolicy.isolated("mod-test", "attempt-1", "chart-1", false, false));
				check(bmsPlayer.commitInGameMenuSkinPreview(hPlayB, makeProps("Bomb", 8, "Note", "iso.png", 1)),
						"isolated BMSPlayer commit returns true without disk write");
				check(!Files.exists(isoDir.resolve(env.player.getId()).resolve("config_player.json")),
						"isolated BMSPlayer wrote ZERO config_player.json");
			} finally {
				deleteTree(isoDir);
			}
		} finally {
			deleteTree(tempDir);
		}
		passedSections++;
	}

	// ---- Section 6 -----------------------------------------------------------------------------

	private static void testSection6PersistentDrawerInputFilterAndZeroLnDrop() throws Exception {
		Input previousGdxInput = Gdx.input;
		BMSPlayerInputProcessor realInput = null;
		try {
			RawKeyboardQueue rawQueue = new RawKeyboardQueue();
			PollingLwjgl3Input polling = KeyboardQueueTestSupport.headlessRawPollingInput(rawQueue);
			set(polling, PollingLwjgl3Input.class, "suppressedKeys", new boolean[256]);
			set(polling, com.badlogic.gdx.AbstractInput.class, "pressedKeys", new boolean[Input.Keys.MAX_KEYCODE + 1]);
			Gdx.input = polling;

			Config config = new Config();
			PlayerConfig pcfg = new PlayerConfig();
			PlayModeConfig.KeyboardConfig kb = pcfg.getMode7().getKeyboardConfig();
			kb.setKeyAssign(new int[] {
					Keys.Z, Keys.S, Keys.X, Keys.D, Keys.C, Keys.F, Keys.V, Keys.SHIFT_LEFT, Keys.CONTROL_LEFT
			});
			kb.setStart(Keys.Q);
			kb.setSelect(Keys.W);

			realInput = KeyboardQueueTestSupport.input(config, pcfg, new Array<>());
			realInput.setKeyboardConfig(kb);
			realInput.resetAllKeyState();
			realInput.beginInputJudge(null, null, null, false);

			// Hold LN lane 0 (Keys.Z)
			JudgeEventQueue queue = realInput.getJudgeEventQueue();
			realInput.keyboardKeyChanged(10_000L, 0, true);
			long genBefore = getInputBoundaryGeneration(realInput);
			check(realInput.getKeyState(0) && queue.available() == 1, "LN lane 0 held before filter test");

			AtomicBoolean visible = new AtomicBoolean(true);
			AtomicBoolean expanded = new AtomicBoolean(false);
			AtomicBoolean dropdownOpen = new AtomicBoolean(false);
			AtomicBoolean numericEditing = new AtomicBoolean(false);
			AtomicBoolean livePlay = new AtomicBoolean(true);
			AtomicInteger outsideCancels = new AtomicInteger();
			AtomicInteger escConsumedCallbacks = new AtomicInteger();
			List<String> delegateEvents = new ArrayList<>();

			PersistentSkinDrawerInputFilter filter = new PersistentSkinDrawerInputFilter(
					new InputAdapter() {
						@Override public boolean mouseMoved(int x, int y) { delegateEvents.add("move:" + x + "," + y); return true; }
						@Override public boolean touchDown(int x, int y, int p, int b) { delegateEvents.add("down:" + x + "," + y); return true; }
						@Override public boolean touchDragged(int x, int y, int p) { delegateEvents.add("drag:" + x + "," + y); return true; }
						@Override public boolean touchUp(int x, int y, int p, int b) { delegateEvents.add("up:" + x + "," + y); return true; }
						@Override public boolean scrolled(float ax, float ay) { delegateEvents.add("scroll:" + ay); return true; }
						@Override public boolean keyDown(int keycode) { delegateEvents.add("kd:" + keycode); return true; }
						@Override public boolean keyUp(int keycode) { delegateEvents.add("ku:" + keycode); return true; }
						@Override public boolean keyTyped(char c) { delegateEvents.add("kt:" + c); return true; }
					},
					realInput,
					visible::get,
					(x, y) -> expanded.get() ? x >= 900 : (x >= 1250 && y >= 296 && y <= 424),
					dropdownOpen::get,
					numericEditing::get,
					() -> {
						outsideCancels.incrementAndGet();
						numericEditing.set(false);
					},
					escConsumedCallbacks::incrementAndGet,
					livePlay::get,
					() -> false);

			// A. Collapsed drawer: hover forwards without consuming; clicks/scroll/keys outside handle 100% passthrough!
			check(!filter.mouseMoved(500, 360), "mouseMoved never blocks game");
			check(delegateEvents.contains("move:500,360"), "mouseMoved forwarded to drawer stage for hover timers");
			check(!filter.touchDown(500, 360, 0, Input.Buttons.LEFT), "collapsed click outside handle passes through");
			check(!filter.touchDragged(510, 360, 0), "uncaptured drag passes through");
			check(!filter.touchUp(510, 360, 0, Input.Buttons.LEFT), "uncaptured touchUp passes through");
			check(!filter.scrolled(0f, -1f), "collapsed scroll outside handle passes through");
			check(!filter.keyDown(Keys.Z) && !filter.keyDown(Keys.UP) && !filter.keyDown(Keys.ESCAPE),
					"collapsed keyboard 100% passthrough");
			// Click on right-edge handle IS consumed!
			check(filter.touchDown(1265, 360, 0, Input.Buttons.LEFT), "handle click consumed");
			check(filter.touchUp(1265, 360, 0, Input.Buttons.LEFT), "captured handle touchUp consumed");

			// B. Expanded drawer: inside consumed (incl. drag outside once captured), outside passthrough
			expanded.set(true);
			check(filter.touchDown(1000, 200, 1, Input.Buttons.LEFT), "expanded inside click consumed");
			check(filter.touchDragged(700, 200, 1), "captured slider drag continues even outside drawer bounds");
			check(filter.touchUp(700, 200, 1, Input.Buttons.LEFT), "captured slider touchUp consumed");
			check(!filter.touchDown(400, 200, 2, Input.Buttons.LEFT), "expanded outside click passes through to game");
			filter.mouseMoved(1000, 300);
			check(filter.scrolled(0f, 1f), "expanded scroll inside drawer consumed");
			filter.mouseMoved(400, 300);
			check(!filter.scrolled(0f, 1f), "expanded scroll outside drawer passes through to game");

			// C. Keyboard while NOT numeric editing: 100% passthrough
			check(!filter.keyDown(Keys.Z) && !filter.keyDown(Keys.ENTER) && !filter.keyTyped('a'),
					"expanded keyboard passthrough when not numeric-editing");

			// D. Keyboard while numeric editing in STATE_PLAY: digits go to drawer, active play lane key Z STILL blocked from drawer!
			numericEditing.set(true);
			check(filter.keyDown(Keys.NUM_5) && filter.keyTyped('5') && filter.keyUp(Keys.NUM_5),
					"numeric digit routed to drawer");
			check(!filter.keyDown(Keys.Z), "active play lane key Z STILL yields to gameplay in STATE_PLAY");
			check(!filter.keyTyped('z'), "suppressed keyTyped for active play lane key");
			// Clicking outside cancels numeric edit and passes click through!
			check(!filter.touchDown(300, 300, 3, Input.Buttons.LEFT), "outside click while numeric-editing passes through");
			checkEq(1, outsideCancels.get(), "outside click cancelled active numeric edit");
			check(!numericEditing.get(), "numeric editing cleared after outside click");

			// E. Dropdown ESC peel + same-frame ESC suppression (never double-opens ESC main menu!)
			dropdownOpen.set(true);
			check(filter.keyDown(Keys.ESCAPE), "dropdown ESC consumed by drawer");
			checkEq(1, escConsumedCallbacks.get(), "dropdown ESC fired onEscapeConsumed to suppress same-frame menu toggle");
			dropdownOpen.set(false);
			check(!filter.keyDown(Keys.ESCAPE), "ESC passes through once dropdown closed");
			checkEq(1, escConsumedCallbacks.get(), "passthrough ESC does not fire onEscapeConsumed");

			// Verify ZERO LN disruption & liveMenuInput stays false (outside-drawer lanecover/scroll/MouseScratch unblocked!)
			check(!realInput.isOverlayInput(), "isOverlayInput() stayed false throughout");
			check(!realInput.isLiveMenuInput(), "isLiveMenuInput() stayed false so outside-drawer lanecover/wheel/MouseScratch never blocked or jumped");
			checkEq(0, realInput.getScroll(), "inside-drawer scroll never accumulated in BMSPlayerInputProcessor");
			checkEq(genBefore, getInputBoundaryGeneration(realInput), "0 inputBoundaryGeneration increments");
			check(realInput.getKeyState(0) && queue.available() == 1, "LN lane 0 held without a single synthetic key-up");

			// Genuine LN release
			realInput.keyboardKeyChanged(80_000L, 0, false);
			JudgeEventQueue.Batch batch = new JudgeEventQueue.Batch();
			queue.drain(batch);
			checkEq(2, batch.size, "JudgeEventQueue has ONLY genuine press + release");
		} finally {
			Gdx.input = previousGdxInput;
			if (realInput != null) {
				realInput.resetAllKeyState();
			}
		}
		passedSections++;
	}

	// ---- Section 7 -----------------------------------------------------------------------------

	private static void testSection7PersistentDrawerLifecycleStageSuspensionAndEntryRouting() throws Exception {
		Path tempDir = Files.createTempDirectory("live-skin-sec7-");
		try {
			Env env = createEnv(tempDir, "p7");
			Path selA = tempDir.resolve("selA.json");
			Path decA = tempDir.resolve("decA.json");
			SkinHeader hSelA = makeHeader(selA, SkinType.MUSIC_SELECT, "SelA");
			hSelA.setCustomOffsets(new SkinHeader.CustomOffset[] {
					new SkinHeader.CustomOffset("All", OFFSET_ALL, true, true, false, false, false, false)
			});
			SkinHeader hDecA = makeHeader(decA, SkinType.DECIDE, "DecA");

			ProbeSelector select = new ProbeSelector(env.main, new TimerManager(), env.resource);
			select.setSkin(new ProbeSelectSkin(hSelA));
			ProbeDecide decide = new ProbeDecide(env.main, new TimerManager(), env.resource);
			decide.setSkin(new ProbeDecideSkin(hDecA));
			MainState nonSwitchable = new MainState(env.main, MainState.MainStateType.CONFIG, new TimerManager(), env.resource) {
				@Override public void create() {}
				@Override public void render() {}
			};

			set(env.main, MainController.class, "current", select);
			InGameMenuState menuState = env.main.getInGameMenuState();
			SkinSettingsController skinCtrl = new SkinSettingsController(
					env.main, () -> List.of(hSelA, hDecA), env.main::getOffset);
			InGameMenuController menuCtrl = new InGameMenuController(env.main, skinCtrl);
			set(env.main, MainController.class, "inGameMenuController", menuCtrl);
			menuState.setModeChangeListener(menuCtrl::onMenuModeChanged);

			// 1) Without overlay host attached: legacy executeRootAction(SKIN_SETTINGS) opens View.SKIN_SETTINGS
			check(!env.main.hasPersistentSkinDrawerHost(), "no overlay host attached initially");
			menuState.openModal(false);
			check(menuCtrl.executeRootAction(RootActionId.SKIN_SETTINGS), "legacy SKIN_SETTINGS action succeeds");
			checkEq(View.SKIN_SETTINGS, menuCtrl.getCurrentView(), "legacy mode opens View.SKIN_SETTINGS");
			check(menuState.isDraggablePanelActive(), "legacy mode sets draggablePanelActive");
			check(!env.main.isPersistentSkinDrawerActive(), "legacy mode keeps persistentSkinDrawerActive false");

			// 2) With overlay host attached: real executeRootAction(SKIN_SETTINGS) activates persistent cross-stage drawer!
			InGameMenuOverlay stubOverlayHost = allocate(InGameMenuOverlay.class);
			set(stubOverlayHost, InGameMenuOverlay.class, "disposed", true); // safe headless stub for lifecycle hooks
			env.main.attachInGameMenuOverlay(stubOverlayHost);
			check(env.main.hasPersistentSkinDrawerHost(), "overlay host attached");

			// Edit live offset while in ESC menu -> activating persistent mode closes ESC WITHOUT cancelling unsaved offset!
			menuCtrl.openView(View.ROOT);
			skinCtrl.refresh();
			skinCtrl.stepOffset(0, SkinSettingsController.AXIS_X, 15);
			check(skinCtrl.hasUnsavedOffsetEdits(), "unsaved offset edit present before persistent activation");
			checkFloat(15f, env.main.getOffset(OFFSET_ALL).x, "live OFFSET_ALL.x == 15");

			check(menuCtrl.executeRootAction(RootActionId.SKIN_SETTINGS), "persistent SKIN_SETTINGS entry succeeds");
			check(env.main.isPersistentSkinDrawerActive(), "persistentSkinDrawerActive == true");
			check(!menuState.isOpen(), "ESC modal menu automatically closed so game stays interactive");
			check(env.main.isPersistentSkinDrawerVisibleOnCurrentState(), "persistent drawer visible on MusicSelector");
			check(skinCtrl.hasUnsavedOffsetEdits(), "unsaved offset edit preserved (NOT cancelled when ESC closed)");
			checkFloat(15f, env.main.getOffset(OFFSET_ALL).x, "live OFFSET_ALL.x still 15 after entering persistent mode");

			// 3) Cross-stage visibility & suspension: Decide visible, CONFIG suspended (not cleared!), ESC open suspended (not cleared!)
			set(env.main, MainController.class, "current", decide);
			check(env.main.isPersistentSkinDrawerActive() && env.main.isPersistentSkinDrawerVisibleOnCurrentState(),
					"persistent drawer survives & stays visible on MusicDecide");

			set(env.main, MainController.class, "current", nonSwitchable);
			check(env.main.isPersistentSkinDrawerActive(), "persistent mode NOT cleared on CONFIG");
			check(!env.main.isPersistentSkinDrawerVisibleOnCurrentState(), "persistent drawer suspended on CONFIG");

			set(env.main, MainController.class, "current", select);
			check(env.main.isPersistentSkinDrawerVisibleOnCurrentState(), "persistent drawer visible again back on Select");

			// Opening and closing ESC main menu suspends visibility temporarily without clearing persistent mode or drafts
			menuState.openModal(false);
			check(!env.main.isPersistentSkinDrawerVisibleOnCurrentState(), "suspended while ESC main menu is open");
			menuCtrl.closeMenu();
			check(env.main.isPersistentSkinDrawerActive() && env.main.isPersistentSkinDrawerVisibleOnCurrentState(),
					"restored when ESC main menu closes");
			check(skinCtrl.hasUnsavedOffsetEdits(), "unsaved edits still intact after ESC open/close");

			// Exiting persistent mode cleanly clears state
			env.main.setPersistentSkinDrawerActive(false);
			check(!env.main.isPersistentSkinDrawerActive() && !env.main.isPersistentSkinDrawerVisibleOnCurrentState(),
					"persistent mode cleanly exited");

			// 3b) BMSPlayer.acceptsPlayHotkeys() stays true in persistent drawer mode when NOT numeric-editing
			BMSModel m7 = new BMSModel();
			m7.setMode(Mode.BEAT_7K);
			m7.setAllTimeLine(new TimeLine[0]);
			BMSPlayer playState = allocate(BMSPlayer.class);
			set(playState, MainState.class, "main", env.main);
			set(playState, MainState.class, "resource", env.resource);
			set(playState, MainState.class, "timer", new TimerManager());
			set(playState, BMSPlayer.class, "model", m7);
			set(playState, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);
			playState.setSkin(new ProbePlaySkin(makeHeader(tempDir.resolve("p7.json"), SkinType.PLAY_7KEYS, "P7")));
			set(env.main, MainController.class, "current", playState);
			env.main.setPersistentSkinDrawerActive(true);
			check(env.main.isPersistentSkinDrawerVisibleOnCurrentState(), "persistent drawer visible on BMSPlayer");
			check(!env.main.isPersistentSkinDrawerNumericEditingActive(), "not numeric-editing initially");
			check(playState.acceptsPlayHotkeys(), "acceptsPlayHotkeys() true while persistent drawer is not numeric-editing");
			env.main.setPersistentSkinDrawerActive(false);

			// 4) Hard guard: ZERO SkinPropertyMapper references in SkinSettingsController & SkinSettingsPanel
			String ctrlSrc = Files.readString(Path.of("src/bms/player/beatoraja/menu/SkinSettingsController.java"), StandardCharsets.UTF_8);
			String panelSrc = Files.readString(Path.of("src/bms/player/beatoraja/menu/SkinSettingsPanel.java"), StandardCharsets.UTF_8);
			check(!ctrlSrc.contains("SkinPropertyMapper"), "SkinSettingsController has 0 SkinPropertyMapper refs");
			check(!panelSrc.contains("SkinPropertyMapper"), "SkinSettingsPanel has 0 SkinPropertyMapper refs");
		} finally {
			deleteTree(tempDir);
		}
		passedSections++;
	}

	// ---- Fixtures & Helpers --------------------------------------------------------------------

	private static final class Env {
		final Config config;
		final PlayerConfig player;
		final PlayerResource resource;
		final MainController main;
		final Path playerJsonPath;

		Env(Config config, PlayerConfig player, PlayerResource resource, MainController main, Path playerJsonPath) {
			this.config = config;
			this.player = player;
			this.resource = resource;
			this.main = main;
			this.playerJsonPath = playerJsonPath;
		}
	}

	private static Env createEnv(Path tempDir, String playerId) throws Exception {
		Config config = new Config();
		Path playersRoot = Files.createDirectories(tempDir.resolve("players"));
		Files.createDirectories(playersRoot.resolve(playerId));
		config.setPlayerpath(playersRoot.toString());
		PlayerConfig player = new PlayerConfig();
		player.setId(playerId);
		player.setName(playerId);

		MainController main = allocate(MainController.class);
		SkinOffset[] offsets = new SkinOffset[MainController.offsetCount];
		Arrays.setAll(offsets, i -> new SkinOffset());
		set(main, MainController.class, "offset", offsets);
		set(main, MainController.class, "config", config);
		set(main, MainController.class, "player", player);

		PlayerResource resource = allocate(PlayerResource.class);
		set(resource, PlayerResource.class, "config", config);
		set(resource, PlayerResource.class, "pconfig", player);
		set(main, MainController.class, "resource", resource);

		Path jsonPath = playersRoot.resolve(playerId).resolve("config_player.json");
		return new Env(config, player, resource, main, jsonPath);
	}

	private static SkinHeader makeHeader(Path path, SkinType type, String name) {
		SkinHeader h = new SkinHeader();
		h.setPath(path);
		h.setSkinType(type);
		h.setName(name);
		h.setSourceResolution(Resolution.HD);
		h.setDestinationResolution(Resolution.HD);
		return h;
	}

	private static SkinConfig.Property makeProps(String optName, int optVal, String fileName, String filePath, int offsetX) {
		SkinConfig.Property p = new SkinConfig.Property();
		SkinConfig.Option o = new SkinConfig.Option();
		o.name = optName;
		o.value = optVal;
		p.setOption(new SkinConfig.Option[] { o });
		SkinConfig.FilePath f = new SkinConfig.FilePath();
		f.name = fileName;
		f.path = filePath;
		p.setFile(new SkinConfig.FilePath[] { f });
		SkinConfig.Offset off = new SkinConfig.Offset();
		off.name = "All";
		off.x = offsetX;
		p.setOffset(new SkinConfig.Offset[] { off });
		return p;
	}

	private static boolean invokePreviewPlaySkin(
			BMSPlayer player,
			SkinHeader target,
			SkinConfig.Property draft,
			BiFunction<SkinType, SkinConfig, Skin> loader) throws Exception {
		Method m = BMSPlayer.class.getDeclaredMethod(
				"previewInGameMenuSkinChange", SkinHeader.class, SkinConfig.Property.class, BiFunction.class);
		m.setAccessible(true);
		return (Boolean) m.invoke(player, target, draft, loader);
	}

	private static final class ProbeDecide extends MusicDecide {
		ProbeDecide(MainController main, TimerManager timer, PlayerResource resource) {
			super(main, timer, resource);
		}

		boolean previewWith(SkinHeader target, SkinConfig.Property draft, BiFunction<SkinType, SkinConfig, Skin> loader) {
			return previewInGameMenuSkinChange(target, draft, loader);
		}
	}

	private static final class ProbeResult extends MusicResult {
		boolean localRankingEnabled;

		ProbeResult(MainController main, TimerManager timer, PlayerResource resource) {
			super(main, timer, resource);
		}

		@Override
		public boolean hasLocalOfflineRanking() {
			return localRankingEnabled;
		}

		boolean previewWith(SkinHeader target, SkinConfig.Property draft, BiFunction<SkinType, SkinConfig, Skin> loader) {
			return previewInGameMenuSkinChange(target, draft, loader);
		}
	}

	private static final class ProbeSelector extends MusicSelector {
		final AtomicInteger persistCalls = new AtomicInteger();

		ProbeSelector(MainController main, TimerManager timer, PlayerResource resource) {
			super(main, timer, resource);
		}

		boolean previewWith(SkinHeader target, SkinConfig.Property draft, BiFunction<SkinType, SkinConfig, Skin> loader) {
			return previewInGameMenuSkinChange(target, draft, loader);
		}

		@Override
		protected boolean persistMenuSkinProfile(PlayerConfig profile) {
			persistCalls.incrementAndGet();
			return super.persistMenuSkinProfile(profile);
		}
	}

	private static final class ProbeDecideSkin extends MusicDecideSkin {
		int disposals;
		boolean failPrepare;

		ProbeDecideSkin(SkinHeader header) {
			super(header);
		}

		void putOffset(int id, int x, int y) {
			SkinConfig.Offset off = new SkinConfig.Offset();
			off.name = "All";
			off.x = x;
			off.y = y;
			getOffset().put(id, off);
		}

		@Override
		public void prepare(MainState state) {
			if (failPrepare) {
				throw new RuntimeException("simulated prepare failure");
			}
		}

		@Override
		public void dispose() {
			disposals++;
		}
	}

	private static final class ProbeSelectSkin extends MusicSelectSkin {
		int disposals;

		ProbeSelectSkin(SkinHeader header) {
			super(header);
		}

		@Override
		public void prepare(MainState state) {
		}

		@Override
		public void dispose() {
			disposals++;
		}
	}

	private static final class ProbeResultSkin extends MusicResultSkin {
		int disposals;

		ProbeResultSkin(SkinHeader header) {
			super(header);
		}

		@Override
		public void prepare(MainState state) {
		}

		@Override
		public void dispose() {
			disposals++;
		}
	}

	private static final class ProbePlaySkin extends PlaySkin {
		int disposals;

		ProbePlaySkin(SkinHeader header) {
			super(header);
		}

		@Override
		public void prepare(MainState state) {
		}

		@Override
		public void dispose() {
			disposals++;
		}
	}

	private static long getInputBoundaryGeneration(BMSPlayerInputProcessor input) throws Exception {
		Method m = BMSPlayerInputProcessor.class.getDeclaredMethod("getInputBoundaryGenerationForTest");
		m.setAccessible(true);
		return (Long) m.invoke(input);
	}

	private static Object getField(Object target, Class<?> owner, String name) throws Exception {
		Field f = owner.getDeclaredField(name);
		f.setAccessible(true);
		return f.get(target);
	}

	private static void deleteTree(Path root) throws IOException {
		if (root == null || !Files.exists(root)) return;
		Files.walkFileTree(root, new SimpleFileVisitor<>() {
			@Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
				Files.deleteIfExists(file);
				return FileVisitResult.CONTINUE;
			}
			@Override public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
				Files.deleteIfExists(dir);
				return FileVisitResult.CONTINUE;
			}
		});
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}

	private static void checkEq(Object expected, Object actual, String message) {
		if (expected == null ? actual != null : !expected.equals(actual)) {
			throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
		}
	}

	private static void checkFloat(float expected, float actual, String message) {
		if (Float.floatToIntBits(expected) != Float.floatToIntBits(actual) && Math.abs(expected - actual) > 1e-5f) {
			throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
		}
	}
}
