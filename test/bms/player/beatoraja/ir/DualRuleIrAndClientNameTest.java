package bms.player.beatoraja.ir;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.LongArray;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.ClearType;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.IRConfig;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainController.IRStatus;
import bms.player.beatoraja.MainLoader;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.PlayerResource.AlternateResultScore;
import bms.player.beatoraja.PlayerResource.GaugeHistory;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.TestFiles;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.mod.ModLifecycleListener;
import bms.player.beatoraja.mod.ModPlayIsolationPolicy;
import bms.player.beatoraja.mod.ModRuntime;
import bms.player.beatoraja.mod.ModSingleSongIrGate;
import bms.player.beatoraja.pattern.KeyModeConvert;
import bms.player.beatoraja.play.AbstractGrooveGauge;
import bms.player.beatoraja.play.BMSPlayerRule;
import bms.player.beatoraja.play.GaugeProperty;
import bms.player.beatoraja.play.GrooveGauge;
import bms.player.beatoraja.play.PlayProvenance;
import bms.player.beatoraja.play.PrimaryScoringSelection;
import bms.player.beatoraja.play.ScoringEligibility;
import bms.player.beatoraja.play.SecondaryScoringRule;
import bms.player.beatoraja.result.AbstractResult;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.song.SongData;
import sun.misc.Unsafe;

/**
 * Offline verification suite for T1111:
 * 1) Full 24-case multi-rule IR opt-in matrix in {@link MusicResult#prepare()} (legacy vs opt-in vs throwing,
 *    per-rule eligibility/PB/completion, wrong-chart/duplicate/mislabeled alternates, LR2-only, per-rule retry
 *    isolation, and Arena-style isolated mod dual-rule upload via {@link ModSingleSongIrGate});
 * 2) Real child-process {@code IRWorkerMain --metadata} discovery + {@link IsolatedIRConnection} worker
 *    round-trip using plugins compiled against an older {@link IRConnection} ABI without
 *    {@code supportsMultiRulePlayData()};
 * 3) {@code MainController.getClientName()} == {@code "beatoraja-e"}, window title separation, and preserved
 *    {@code MainController.getVersion()} compatibility.
 */
public final class DualRuleIrAndClientNameTest {

	private static final String CHART_SHA = "1".repeat(64);
	private static final String OTHER_SHA = "2".repeat(64);
	private static final Unsafe UNSAFE = loadUnsafe();

	private DualRuleIrAndClientNameTest() {
	}

	public static void main(String[] args) throws Exception {
		testClientNameAndVersionSeparation();
		testOfflineMultiRuleMatrix();
		testPerRuleRetryAndUnknownOutcomeIsolation();
		testIsolatedModDualRuleUpload();
		testRealIsolatedWorkerOldAbiDiscoveryAndRoundTrip();
		System.out.println("DualRuleIrAndClientNameTest passed (24-case matrix, retry/mod isolation, old-ABI isolated workers, beatoraja-e naming)");
	}

	// =========================================================================
	// Part 1: Client name ("beatoraja-e") vs version ("beatoraja 0.9.0")
	// =========================================================================

	private static void testClientNameAndVersionSeparation() throws Exception {
		checkEq("beatoraja-e", MainController.getClientName(), "MainController.getClientName()");
		checkEq("beatoraja-e 0.9.0", MainController.getDisplayVersion(), "MainController.getDisplayVersion()");
		checkEq("beatoraja 0.9.0", MainController.getVersion(), "MainController.getVersion() preserved");

		// Reflective lookup path used by Rice IR plugin (b8e3b808).
		Method getClientName = MainController.class.getMethod("getClientName");
		checkEq("beatoraja-e", getClientName.invoke(null), "Reflective MainController.getClientName()");

		// SongDownloadService version extraction compatibility.
		checkEq("0.9.0", MainController.getVersion().replaceFirst("^beatoraja ", ""),
				"SongDownloadService version extraction stays 0.9.0");

		// MainLoader / GameLauncher LWJGL3 window title uses display version ("beatoraja-e 0.9.0").
		Config config = new Config();
		config.validate();
		Method createCfg = MainLoader.class.getDeclaredMethod("createApplicationConfiguration", Config.class);
		createCfg.setAccessible(true);
		Lwjgl3ApplicationConfiguration appCfg = (Lwjgl3ApplicationConfiguration) createCfg.invoke(null, config);
		String title = (String) readField(appCfg, appCfg.getClass().getSuperclass(), "title");
		checkEq("beatoraja-e 0.9.0", title, "LWJGL3 window title must be beatoraja-e 0.9.0");

		// Verify MainLoader source keeps getVersion() for version checks while using getDisplayVersion() for title.
		Path mainLoaderSrc = Path.of("src/bms/player/beatoraja/MainLoader.java");
		if (Files.isRegularFile(mainLoaderSrc)) {
			String text = Files.readString(mainLoaderSrc, StandardCharsets.UTF_8);
			check(text.contains("primaryStage.setTitle(MainController.getDisplayVersion() + \" configuration\")"),
					"MainLoader JavaFX stage title must use MainController.getDisplayVersion()");
			check(text.contains("ir.getVersionInfo(MainController.getVersion())"),
					"MainLoader IR version check must keep MainController.getVersion()");
			check(text.contains("MainController.getVersion().contains(name)"),
					"MainLoader GitHub version check must keep MainController.getVersion()");
		}

		// Build-time display-version manifest resolution: valid formal release suffixes resolve cleanly,
		// while missing/blank/invalid/non-beatoraja-e values always fall back to default "beatoraja-e 0.9.0".
		Method resolveDisplay = MainController.class.getDeclaredMethod("resolveDisplayVersion", String.class);
		resolveDisplay.setAccessible(true);
		checkEq("beatoraja-e 0.9.0", resolveDisplay.invoke(null, new Object[] { null }), "null manifest value");
		checkEq("beatoraja-e 0.9.0", resolveDisplay.invoke(null, ""), "empty manifest value");
		checkEq("beatoraja-e 0.9.0", resolveDisplay.invoke(null, "   "), "blank manifest value");
		checkEq("beatoraja-e 0.9.0", resolveDisplay.invoke(null, "beatoraja 0.9.0_e1"), "wrong client prefix rejected");
		checkEq("beatoraja-e 0.9.0", resolveDisplay.invoke(null, "beatoraja-e 0.9.1_e1"), "mismatched base version rejected");
		checkEq("beatoraja-e 0.9.0", resolveDisplay.invoke(null, "beatoraja-e 0.9.0_e"), "empty _e digits rejected");
		checkEq("beatoraja-e 0.9.0", resolveDisplay.invoke(null, "beatoraja-e 0.9.0_e1\nEvil"), "multiline rejected");
		checkEq("beatoraja-e 0.9.0", resolveDisplay.invoke(null, "beatoraja-e 0.9.0 bad"), "space in suffix rejected");
		checkEq("beatoraja-e 0.9.0_e1", resolveDisplay.invoke(null, "beatoraja-e 0.9.0_e1"), "_e1 suffix accepted");
		checkEq("beatoraja-e 0.9.0_e01", resolveDisplay.invoke(null, "  beatoraja-e 0.9.0_e01  "), "_e01 trimmed & accepted");

		// Real JAR manifest read path (both absent header -> default and formal release header -> injected).
		Method readManifest = MainController.class.getDeclaredMethod("readManifestDisplayVersion", Path.class);
		readManifest.setAccessible(true);
		Path tempDir = Files.createTempDirectory("beatoraja-display-ver-test-");
		try {
			checkEq("beatoraja-e 0.9.0", readManifest.invoke(null, tempDir), "directory falls back to default");
			Path defaultJar = tempDir.resolve("dev-default.jar");
			java.util.jar.Manifest defaultMf = new java.util.jar.Manifest();
			defaultMf.getMainAttributes().put(java.util.jar.Attributes.Name.MANIFEST_VERSION, "1.0");
			try (java.util.jar.JarOutputStream jos = new java.util.jar.JarOutputStream(
					Files.newOutputStream(defaultJar), defaultMf)) {
				// manifest-only JAR
			}
			checkEq("beatoraja-e 0.9.0", readManifest.invoke(null, defaultJar), "JAR without header stays default");

			Path releaseJar = tempDir.resolve("release-e1.jar");
			java.util.jar.Manifest releaseMf = new java.util.jar.Manifest();
			releaseMf.getMainAttributes().put(java.util.jar.Attributes.Name.MANIFEST_VERSION, "1.0");
			releaseMf.getMainAttributes().putValue("Beatoraja-Enhanced-Display-Version", "beatoraja-e 0.9.0_e1");
			try (java.util.jar.JarOutputStream jos = new java.util.jar.JarOutputStream(
					Files.newOutputStream(releaseJar), releaseMf)) {
				// manifest-only JAR
			}
			checkEq("beatoraja-e 0.9.0_e1", readManifest.invoke(null, releaseJar), "JAR with header resolves _e1");
		} finally {
			try (var walk = Files.walk(tempDir)) {
				walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
					try {
						Files.deleteIfExists(p);
					} catch (Exception ignored) {
					}
				});
			}
		}
	}

	// =========================================================================
	// Part 2: 22-case offline MusicResult.prepare() matrix
	// =========================================================================

	private static void testOfflineMultiRuleMatrix() throws Exception {
		// 1. standard (R only, sync off)
		runMatrixCase("standard", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 50, 5, ClearType.Easy.id, 2),
				true, List.of(),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				List.of(BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.Beatoraja_7));

		// 2. R+L (R main + L alt with gauge=-1 preserved)
		ScoreData lr2MinusOne = makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 96, 3, ClearType.Normal.id, -1);
		RecordingIR optInRL = runMatrixCase("r_plus_l", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 50, 5, ClearType.Easy.id, 2),
				true, List.of(makeAlternate(SecondaryScoringRule.LR2, lr2MinusOne,
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 40, 6, ClearType.Easy.id, 2), true)),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				List.of(BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.Beatoraja_7, BMSPlayerRule.LunaticRave2),
				List.of(BMSPlayerRule.Beatoraja_7));
		checkEq(-1, optInRL.sent.get(1).gauge, "R+L opt-in preserves secondary LR2 gauge=-1");

		// 3. L+R (L main + R alt with gauge=-1 preserved)
		ScoreData rMinusOne = makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 94, 4, ClearType.Normal.id, -1);
		RecordingIR optInLR = runMatrixCase("l_plus_r", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.LR2,
				makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 98, 2, ClearType.Hard.id, 3),
				makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 60, 5, ClearType.Normal.id, 2),
				true, List.of(makeAlternate(SecondaryScoringRule.BEATORAJA, rMinusOne,
						makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 50, 6, ClearType.Easy.id, 2), true)),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				List.of(BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.LunaticRave2, BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.Beatoraja_7));
		checkEq(-1, optInLR.sent.get(1).gauge, "L+R opt-in preserves secondary Beatoraja gauge=-1");

		// 4. lrOnly (L primary, syncScoring=false, NO BEATORAJA score!)
		runMatrixCase("lr_only", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.LR2,
				makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 98, 2, ClearType.Hard.id, 3),
				makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 60, 5, ClearType.Normal.id, 2),
				true, List.of(),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				List.of(),
				List.of(BMSPlayerRule.LunaticRave2),
				List.of());

		// 5. replay
		runMatrixCase("replay", new MatrixCase(
				BMSPlayerMode.REPLAY_1, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				new ScoreData(), true,
				List.of(makeAlternate(SecondaryScoringRule.LR2,
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 96, 3, ClearType.Normal.id, 2),
						new ScoreData(), true)),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				List.of(), List.of(), List.of());

		// 6. autoplay
		runMatrixCase("autoplay", new MatrixCase(
				BMSPlayerMode.AUTOPLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 0, ClearType.Max.id, 2),
				new ScoreData(), true,
				List.of(makeAlternate(SecondaryScoringRule.LR2,
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 100, 0, ClearType.Max.id, 2),
						new ScoreData(), true)),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				List.of(), List.of(), List.of());

		// 7. battle result
		runMatrixCase("battle", new MatrixCase(
				BMSPlayerMode.PLAY, true, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				new ScoreData(), true,
				List.of(makeAlternate(SecondaryScoringRule.LR2,
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 96, 3, ClearType.Normal.id, 2),
						new ScoreData(), true)),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				List.of(), List.of(), List.of());

		// 8. ineligible provenance (training)
		PlayProvenance ineligible = PlayProvenance.courseConstraintViolation(null);
		check(!ineligible.irUploadEligible(), "fixture provenance must disallow IR");
		runMatrixCase("ineligible_provenance", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				new ScoreData(), true,
				List.of(makeAlternate(SecondaryScoringRule.LR2,
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 96, 3, ClearType.Normal.id, 2),
						new ScoreData(), true)),
				true, true, ineligible, false, true, IRConfig.IR_SEND_ALWAYS),
				List.of(), List.of(), List.of());

		// 9. course IR restricted
		runMatrixCase("course_restricted", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				new ScoreData(), true,
				List.of(makeAlternate(SecondaryScoringRule.LR2,
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 96, 3, ClearType.Normal.id, 2),
						new ScoreData(), true)),
				true, true, PlayProvenance.standard(), true, false, IRConfig.IR_SEND_ALWAYS),
				List.of(), List.of(), List.of());

		// 10. missing alt L
		runMatrixCase("missing_alt", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				new ScoreData(), true, List.of(),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				List.of(BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.Beatoraja_7));

		// 11. stale alt L (wrong chart sha256)
		runMatrixCase("stale_alt_l", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				new ScoreData(), true,
				List.of(makeAlternate(SecondaryScoringRule.LR2,
						makeScore(OTHER_SHA, BMSPlayerRule.LunaticRave2, 96, 3, ClearType.Normal.id, 2),
						new ScoreData(), true)),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				List.of(BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.Beatoraja_7));

		// 12. stale alt R (L main + wrong chart sha256 on R alt)
		runMatrixCase("stale_alt_r", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.LR2,
				makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 98, 2, ClearType.Normal.id, 2),
				new ScoreData(), true,
				List.of(makeAlternate(SecondaryScoringRule.BEATORAJA,
						makeScore(OTHER_SHA, BMSPlayerRule.Beatoraja_7, 94, 3, ClearType.Normal.id, 2),
						new ScoreData(), true)),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				List.of(),
				List.of(BMSPlayerRule.LunaticRave2),
				List.of());

		// 13. stale primary (wrong sha256 on primary R, valid L alt)
		runMatrixCase("stale_primary", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(OTHER_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				new ScoreData(), true,
				List.of(makeAlternate(SecondaryScoringRule.LR2,
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 96, 3, ClearType.Normal.id, 2),
						new ScoreData(), true)),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				List.of(BMSPlayerRule.Beatoraja_7), // legacy selectIRScore() preserved intact
				List.of(BMSPlayerRule.LunaticRave2), // opt-in strictly validates primary chart sha
				List.of(BMSPlayerRule.Beatoraja_7));

		// 14. duplicate L alternates -> only first valid L sent
		RecordingIR optInDupL = runMatrixCase("dup_alt_l", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				new ScoreData(), true,
				List.of(
						makeAlternate(SecondaryScoringRule.LR2,
								makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 96, 3, ClearType.Normal.id, 2),
								new ScoreData(), true),
						makeAlternate(SecondaryScoringRule.LR2,
								makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 50, 9, ClearType.Easy.id, 2),
								new ScoreData(), true)),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				List.of(BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.Beatoraja_7, BMSPlayerRule.LunaticRave2),
				List.of(BMSPlayerRule.Beatoraja_7));
		checkEq(96, optInDupL.sent.get(1).getExscore(), "Duplicate L alternates must keep first valid L");

		// 15. duplicate primary rule in alternates + valid L -> primary R kept, duplicate R ignored
		RecordingIR optInDupR = runMatrixCase("dup_alt_r_and_primary", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				new ScoreData(), true,
				List.of(
						makeAlternate(SecondaryScoringRule.BEATORAJA,
								makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 20, 10, ClearType.Easy.id, 2),
								new ScoreData(), true),
						makeAlternate(SecondaryScoringRule.LR2,
								makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 96, 3, ClearType.Normal.id, 2),
								new ScoreData(), true)),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				List.of(BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.Beatoraja_7, BMSPlayerRule.LunaticRave2),
				List.of(BMSPlayerRule.Beatoraja_7));
		checkEq(100, optInDupR.sent.get(0).getExscore(), "Duplicate R alternate must not overwrite primary R");

		// 16. mislabeled alternate (ruleId="lr2" carrying Beatoraja_7 score) -> rejected
		runMatrixCase("mislabeled_alt_rule", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				new ScoreData(), true,
				List.of(makeAlternate(SecondaryScoringRule.LR2,
						makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 88, 3, ClearType.Normal.id, 2),
						new ScoreData(), true)),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				List.of(BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.Beatoraja_7));

		// 17. blockL (R eligible, L ineligible)
		runMatrixCase("block_l", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				new ScoreData(), true,
				List.of(makeAlternate(SecondaryScoringRule.LR2,
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 96, 3, ClearType.Normal.id, 2),
						new ScoreData(), true)),
				true, false, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				List.of(BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.Beatoraja_7));

		// 18. blockR (R ineligible, L eligible)
		runMatrixCase("block_r", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				new ScoreData(), true,
				List.of(makeAlternate(SecondaryScoringRule.LR2,
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 96, 3, ClearType.Normal.id, 2),
						new ScoreData(), true)),
				false, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				List.of(),
				List.of(BMSPlayerRule.LunaticRave2),
				List.of());

		// 19. complete-only: R completed, L failed
		runMatrixCase("complete_only_l_fail", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				new ScoreData(), true,
				List.of(makeAlternate(SecondaryScoringRule.LR2,
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 96, 3, ClearType.Failed.id, 2),
						new ScoreData(), false)),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_COMPLETE_SONG),
				List.of(BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.Beatoraja_7));

		// 20. complete-only: R failed, L completed
		runMatrixCase("complete_only_r_fail", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Failed.id, 2),
				new ScoreData(), false,
				List.of(makeAlternate(SecondaryScoringRule.LR2,
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 96, 3, ClearType.Normal.id, 2),
						new ScoreData(), true)),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_COMPLETE_SONG),
				List.of(),
				List.of(BMSPlayerRule.LunaticRave2),
				List.of());

		// 21. update-score: R PB, L non-PB
		runMatrixCase("update_score_l_nopb", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 90, 2, ClearType.Normal.id, 2),
				true,
				List.of(makeAlternate(SecondaryScoringRule.LR2,
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 80, 5, ClearType.Normal.id, 2),
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 90, 2, ClearType.Hard.id, 3), true)),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_UPDATE_SCORE),
				List.of(BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.Beatoraja_7),
				List.of(BMSPlayerRule.Beatoraja_7));

		// 22. update-score: R non-PB, L PB
		runMatrixCase("update_score_r_nopb", new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 80, 5, ClearType.Normal.id, 2),
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 90, 2, ClearType.Hard.id, 3),
				true,
				List.of(makeAlternate(SecondaryScoringRule.LR2,
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 96, 1, ClearType.Hard.id, 3),
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 80, 5, ClearType.Normal.id, 2), true)),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_UPDATE_SCORE),
				List.of(),
				List.of(BMSPlayerRule.LunaticRave2),
				List.of());
	}

	// =========================================================================
	// Part 3: Independent per-rule retry & OUTCOME_UNKNOWN isolation
	// =========================================================================

	private static void testPerRuleRetryAndUnknownOutcomeIsolation() throws Exception {
		AtomicInteger rAttempts = new AtomicInteger();
		AtomicInteger lAttempts = new AtomicInteger();
		List<BMSPlayerRule> succeeded = new CopyOnWriteArrayList<>();

		IRConnection flakyOptIn = new TestIRConnectionBase() {
			@Override
			public boolean supportsMultiRulePlayData() {
				return true;
			}

			@Override
			public IRResponse<Object> sendPlayData(IRChartData chart, IRScoreData score) {
				if (score.rule == BMSPlayerRule.LunaticRave2) {
					lAttempts.incrementAndGet();
					succeeded.add(score.rule);
					return new SimpleIRResponse<>(true, "ok-lr2", null);
				}
				int n = rAttempts.incrementAndGet();
				if (n == 1) {
					return new SimpleIRResponse<>(false, "transient-beatoraja", null);
				}
				succeeded.add(score.rule);
				return new SimpleIRResponse<>(true, "ok-beatoraja-retry", null);
			}

			@Override
			public IRResponse<IRScoreData[]> getPlayData(IRPlayerData player, IRChartData chart) {
				return new SimpleIRResponse<>(false, "skip", null);
			}
		};

		IRConfig cfg = new IRConfig();
		cfg.setIrname("FlakyOptIn");
		cfg.setIrsend(IRConfig.IR_SEND_ALWAYS);

		Fixture f = buildFixture(new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				new ScoreData(), true,
				List.of(makeAlternate(SecondaryScoringRule.LR2,
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 96, 3, ClearType.Normal.id, 2),
						new ScoreData(), true)),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				new IRStatus[]{new IRStatus(cfg, flakyOptIn, new IRPlayerData("p1", "tester", ""))});

		f.result.prepare();
		waitForIrFinished(f.result);
		checkEq(1, rAttempts.get(), "R attempted once on first prepare");
		checkEq(1, lAttempts.get(), "L attempted once and succeeded on first prepare");
		checkEq(List.of(BMSPlayerRule.LunaticRave2), new ArrayList<>(succeeded), "Only L succeeded initially");

		// Switch to REPLAY so no new scores enqueue, then run prepare() to drain retry queue.
		f.resource.setPlayMode(BMSPlayerMode.REPLAY_1);
		f.result.prepare();
		waitForIrFinished(f.result);
		checkEq(2, rAttempts.get(), "R retried once on subsequent prepare");
		checkEq(1, lAttempts.get(), "L was NOT re-sent during R retry");
		checkEq(List.of(BMSPlayerRule.LunaticRave2, BMSPlayerRule.Beatoraja_7), new ArrayList<>(succeeded),
				"Both rules eventually succeeded independently");

		// Verify OUTCOME_UNKNOWN on L does NOT auto-retry L while R still succeeds.
		AtomicInteger unknownLAttempts = new AtomicInteger();
		AtomicInteger okRAttempts = new AtomicInteger();
		IRConnection unknownLr2OptIn = new TestIRConnectionBase() {
			@Override
			public boolean supportsMultiRulePlayData() {
				return true;
			}

			@Override
			public IRResponse<Object> sendPlayData(IRChartData chart, IRScoreData score) {
				if (score.rule == BMSPlayerRule.LunaticRave2) {
					unknownLAttempts.incrementAndGet();
					return IRSubmissionResponse.unknown("timeout");
				}
				okRAttempts.incrementAndGet();
				return new SimpleIRResponse<>(true, "ok", null);
			}

			@Override
			public IRResponse<IRScoreData[]> getPlayData(IRPlayerData player, IRChartData chart) {
				return new SimpleIRResponse<>(false, "skip", null);
			}
		};

		Fixture f2 = buildFixture(new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				new ScoreData(), true,
				List.of(makeAlternate(SecondaryScoringRule.LR2,
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 96, 3, ClearType.Normal.id, 2),
						new ScoreData(), true)),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				new IRStatus[]{new IRStatus(cfg, unknownLr2OptIn, new IRPlayerData("p1", "tester", ""))});

		f2.result.prepare();
		waitForIrFinished(f2.result);
		f2.resource.setPlayMode(BMSPlayerMode.REPLAY_1);
		f2.result.prepare();
		waitForIrFinished(f2.result);
		checkEq(1, okRAttempts.get(), "R sent once");
		checkEq(1, unknownLAttempts.get(), "OUTCOME_UNKNOWN L must never blindly auto-retry");
	}

	// =========================================================================
	// Part 4: Isolated mod play (Arena) dual-rule upload via ModSingleSongIrGate
	// =========================================================================

	private static void testIsolatedModDualRuleUpload() throws Exception {
		RecordingIR legacy = new RecordingIR(false, false);
		RecordingIR optIn = new RecordingIR(true, false);

		IRConfig legacyCfg = new IRConfig();
		legacyCfg.setIrname("LegacyModIR");
		legacyCfg.setIrsend(IRConfig.IR_SEND_ALWAYS);
		IRConfig optInCfg = new IRConfig();
		optInCfg.setIrname("OptInModIR");
		optInCfg.setIrsend(IRConfig.IR_SEND_ALWAYS);

		Fixture f = buildFixture(new MatrixCase(
				BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
				makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
				new ScoreData(), true,
				List.of(makeAlternate(SecondaryScoringRule.LR2,
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 96, 3, ClearType.Normal.id, -1),
						new ScoreData(), true)),
				true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS),
				new IRStatus[]{
						new IRStatus(legacyCfg, legacy, new IRPlayerData("p1", "tester", "")),
						new IRStatus(optInCfg, optIn, new IRPlayerData("p1", "tester", ""))
				});

		ModRuntime runtime = new ModRuntime();
		runtime.registerMod(new bms.player.beatoraja.mod.BeatorajaMod() {
			@Override public String id() { return "arena-test"; }
			@Override public String name() { return "Arena Test"; }
			@Override public String version() { return "1.0.0"; }
			@Override public void onEnable(bms.player.beatoraja.mod.ModHostContext host) {}
			@Override public void onDisable() {}
		}, null);
		runtime.enableMod("arena-test");

		ModPlayIsolationPolicy policy = ModPlayIsolationPolicy.isolated(
				"arena-test", "attempt-dual-1", "sha256:" + CHART_SHA, true, true, false);
		setField(f.main, MainController.class, "modRuntime", runtime);
		setField(f.main, MainController.class, "lastPlayIsolationPolicy", policy);
		setField(f.main, MainController.class, "lastPlayOutcomeSummary",
				new MainController.ModPlayOutcomeSummary("attempt-dual-1", ModLifecycleListener.PlayOutcome.FINISHED, true, true));
		setField(f.result, MusicResult.class, "resultIsolationPolicy", policy);

		f.result.prepare();
		waitForIrFinished(f.result);

		checkEq(List.of(BMSPlayerRule.Beatoraja_7), legacy.rules(),
				"Isolated mod play: legacy IR receives only BEATORAJA");
		checkEq(List.of(BMSPlayerRule.Beatoraja_7, BMSPlayerRule.LunaticRave2), optIn.rules(),
				"Isolated mod play: opt-in IR receives both BEATORAJA and LR2");
		checkEq(-1, optIn.sent.get(1).gauge, "Isolated mod play preserves LR2 gauge=-1");

		ModSingleSongIrGate gate = runtime.getSingleSongIrGate();
		check(gate.isAcknowledged("arena-test", "attempt-dual-1", CHART_SHA, "beatoraja", "LegacyModIR"),
				"Gate acknowledged legacy beatoraja");
		check(gate.isAcknowledged("arena-test", "attempt-dual-1", CHART_SHA, "beatoraja", "OptInModIR"),
				"Gate acknowledged opt-in beatoraja");
		check(gate.isAcknowledged("arena-test", "attempt-dual-1", CHART_SHA, "lr2", "OptInModIR"),
				"Gate acknowledged opt-in lr2 independently");

		// Repeat prepare() on same attempt must deduplicate ALL destinations & rules to 0 extra sends.
		f.result.prepare();
		waitForIrFinished(f.result);
		checkEq(1, legacy.sent.size(), "Repeat isolated prepare deduplicates legacy");
		checkEq(2, optIn.sent.size(), "Repeat isolated prepare deduplicates both opt-in rules");
	}

	// =========================================================================
	// Part 5: Real child-process --metadata discovery & worker round-trip
	//         using 3 plugins compiled against an OLD IRConnection ABI
	// =========================================================================

	private static void testRealIsolatedWorkerOldAbiDiscoveryAndRoundTrip() throws Exception {
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		check(compiler != null, "JDK JavaCompiler must be available");

		Path root = Files.createTempDirectory("dual-rule-old-abi-ir-");
		String prevCp = System.getProperty(IRProcessSupport.PLUGIN_CLASSPATH);
		String prevExplicit = System.getProperty(IRProcessSupport.PLUGIN_CLASSPATH_EXPLICIT);
		String prevLogProp = System.getProperty("beatoraja.test.dualrule.logdir");
		try {
			Path stubSrc = Files.createDirectories(root.resolve("stub-src"));
			Path stubOut = Files.createDirectories(root.resolve("stub-out"));
			Path pluginSrc = Files.createDirectories(root.resolve("plugin-src"));
			Path pluginOut = Files.createDirectories(root.resolve("plugin-out"));
			Path logDir = Files.createDirectories(root.resolve("logs"));
			Path pluginJar = root.resolve("old-abi-plugins.jar");

			// Minimal OLD-ABI IRConnection stub WITHOUT supportsMultiRulePlayData()!
			Path oldAbiIrConn = stubSrc.resolve("bms/player/beatoraja/ir/IRConnection.java");
			Files.createDirectories(oldAbiIrConn.getParent());
			Files.writeString(oldAbiIrConn, """
					package bms.player.beatoraja.ir;
					public interface IRConnection {
						IRResponse<IRPlayerData> register(IRAccount account);
						IRResponse<IRPlayerData> login(IRAccount account);
						IRResponse<IRPlayerData[]> getRivals();
						IRResponse<IRTableData[]> getTableDatas();
						IRResponse<IRScoreData[]> getPlayData(IRPlayerData player, IRChartData chart);
						IRResponse<IRScoreData[]> getCoursePlayData(IRPlayerData player, IRCourseData course);
						IRResponse<Object> sendPlayData(IRChartData model, IRScoreData score);
						IRResponse<Object> sendCoursePlayData(IRCourseData course, IRScoreData score);
						String getSongURL(IRChartData chart);
						String getCourseURL(IRCourseData course);
						String getPlayerURL(IRPlayerData player);
					}
					""", StandardCharsets.UTF_8);

			compile(compiler, List.of("-cp", System.getProperty("java.class.path"), "-d", stubOut.toString(),
					oldAbiIrConn.toString()));

			String escapedLogDir = logDir.toAbsolutePath().toString().replace("\\", "\\\\");

			// Compile 3 plugins strictly against stubOut (OLD IRConnection ABI!) before runtime classpath.
			Path baseSrc = pluginSrc.resolve("bms/player/beatoraja/ir/OldAbiBase.java");
			Files.createDirectories(baseSrc.getParent());
			Files.writeString(baseSrc, """
					package bms.player.beatoraja.ir;
					import java.nio.charset.StandardCharsets;
					import java.nio.file.Files;
					import java.nio.file.Path;
					import java.nio.file.StandardOpenOption;
					import bms.player.beatoraja.MainController;
					public abstract class OldAbiBase implements IRConnection {
						protected static final Path LOG_DIR = Path.of("%s");
						protected final String pluginId;
						protected OldAbiBase(String pluginId) { this.pluginId = pluginId; }
						protected static void append(String file, String line) {
							try {
								Files.writeString(LOG_DIR.resolve(file), line + "\\n", StandardCharsets.UTF_8,
										StandardOpenOption.CREATE, StandardOpenOption.APPEND);
							} catch (Exception e) { throw new RuntimeException(e); }
						}
						protected static String readClientName() {
							try {
								Object v = MainController.class.getMethod("getClientName").invoke(null);
								return v != null ? v.toString() : "null";
							} catch (Throwable t) {
								return "fallback";
							}
						}
						public IRResponse<IRPlayerData> register(IRAccount a) { return new SimpleIRResponse<>(true, "ok", new IRPlayerData("p1", "u", "")); }
						public IRResponse<IRPlayerData> login(IRAccount a) { return new SimpleIRResponse<>(true, "ok", new IRPlayerData("p1", "u", "")); }
						public IRResponse<IRPlayerData[]> getRivals() { return new SimpleIRResponse<>(true, "ok", new IRPlayerData[0]); }
						public IRResponse<IRTableData[]> getTableDatas() { return new SimpleIRResponse<>(true, "ok", new IRTableData[0]); }
						public IRResponse<IRScoreData[]> getPlayData(IRPlayerData p, IRChartData c) { return new SimpleIRResponse<>(false, "skip", null); }
						public IRResponse<IRScoreData[]> getCoursePlayData(IRPlayerData p, IRCourseData c) { return new SimpleIRResponse<>(true, "ok", new IRScoreData[0]); }
						public IRResponse<Object> sendPlayData(IRChartData m, IRScoreData s) {
							append(pluginId + ".send.log",
									(m != null ? m.sha256 : "null") + "|" + (s != null ? s.rule : "null")
											+ "|" + (s != null ? s.gauge : "null")
											+ "|" + (s != null ? s.getExscore() : "null")
											+ "|" + readClientName());
							return new SimpleIRResponse<>(true, "ok", null);
						}
						public IRResponse<Object> sendCoursePlayData(IRCourseData c, IRScoreData s) { return new SimpleIRResponse<>(true, "ok", null); }
						public String getSongURL(IRChartData c) { return null; }
						public String getCourseURL(IRCourseData c) { return null; }
						public String getPlayerURL(IRPlayerData p) { return null; }
					}
					""".formatted(escapedLogDir), StandardCharsets.UTF_8);

			Path legacySrc = pluginSrc.resolve("bms/player/beatoraja/ir/OldAbiLegacyIR.java");
			Files.writeString(legacySrc, """
					package bms.player.beatoraja.ir;
					public class OldAbiLegacyIR extends OldAbiBase {
						public static final String NAME = "OldAbiLegacyIR";
						public static final String HOME = "https://legacy.example/";
						public OldAbiLegacyIR() {
							super("legacy");
							append("legacy.ctor.log", "constructed");
						}
					}
					""", StandardCharsets.UTF_8);

			Path optInSrc = pluginSrc.resolve("bms/player/beatoraja/ir/OldAbiOptInIR.java");
			Files.writeString(optInSrc, """
					package bms.player.beatoraja.ir;
					public class OldAbiOptInIR extends OldAbiBase implements AutoCloseable {
						public static final String NAME = "OldAbiOptInIR";
						public static final String HOME = "https://optin.example/";
						public OldAbiOptInIR() {
							super("optin");
						}
						public boolean supportsMultiRulePlayData() {
							System.out.println("noisy stdout from opt-in capability probe");
							return true;
						}
						@Override
						public void close() {
							append("optin.close.log", "closed");
						}
					}
					""", StandardCharsets.UTF_8);

			Path throwingSrc = pluginSrc.resolve("bms/player/beatoraja/ir/OldAbiThrowingIR.java");
			Files.writeString(throwingSrc, """
					package bms.player.beatoraja.ir;
					public class OldAbiThrowingIR extends OldAbiBase {
						public static final String NAME = "OldAbiThrowingIR";
						public static final String HOME = "https://throwing.example/";
						public OldAbiThrowingIR() {
							super("throwing");
						}
						public boolean supportsMultiRulePlayData() {
							throw new RuntimeException("simulated capability error");
						}
					}
					""", StandardCharsets.UTF_8);

			String oldAbiCp = stubOut.toAbsolutePath() + java.io.File.pathSeparator + System.getProperty("java.class.path");
			compile(compiler, List.of("-cp", oldAbiCp, "-d", pluginOut.toString(),
					baseSrc.toString(), legacySrc.toString(), optInSrc.toString(), throwingSrc.toString()));

			try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(pluginJar))) {
				try (var stream = Files.walk(pluginOut)) {
					for (Path file : stream.filter(Files::isRegularFile).toList()) {
						String entryName = pluginOut.relativize(file).toString().replace('\\', '/');
						jar.putNextEntry(new JarEntry(entryName));
						jar.write(Files.readAllBytes(file));
						jar.closeEntry();
					}
				}
			}

			System.setProperty(IRProcessSupport.PLUGIN_CLASSPATH, pluginJar.toAbsolutePath().toString());
			System.setProperty(IRProcessSupport.PLUGIN_CLASSPATH_EXPLICIT, "true");
			IRConnectionManager.clearMetadataCacheForTest();

			Set<String> discovered = Set.of(IRConnectionManager.getAllAvailableIRConnectionName());
			checkEq(Set.of("OldAbiLegacyIR", "OldAbiOptInIR", "OldAbiThrowingIR"), discovered,
					"Real --metadata worker must discover all 3 old-ABI plugins cleanly");
			checkEq("https://optin.example/", IRConnectionManager.getHomeURL("OldAbiOptInIR"),
					"Metadata HOME preserved alongside supportsMultiRulePlayData");

			check(!IRConnectionManager.supportsMultiRulePlayData("OldAbiLegacyIR"),
					"Old-ABI legacy plugin reports supportsMultiRulePlayData=false");
			check(IRConnectionManager.supportsMultiRulePlayData("OldAbiOptInIR"),
					"Old-ABI opt-in plugin reports supportsMultiRulePlayData=true");
			check(!IRConnectionManager.supportsMultiRulePlayData("OldAbiThrowingIR"),
					"Old-ABI throwing plugin safely falls back to supportsMultiRulePlayData=false");
			check(!Files.exists(logDir.resolve("legacy.ctor.log")),
					"Legacy plugin MUST NOT be instantiated during --metadata discovery");
			check(Files.exists(logDir.resolve("optin.close.log")),
					"AutoCloseable opt-in plugin closed cleanly after --metadata capability probe");

			IRConnection legacyConn = IRConnectionManager.getIRConnection("OldAbiLegacyIR");
			IRConnection optInConn = IRConnectionManager.getIRConnection("OldAbiOptInIR");
			IRConnection throwingConn = IRConnectionManager.getIRConnection("OldAbiThrowingIR");
			try {
				check(legacyConn instanceof IsolatedIRConnection && !legacyConn.supportsMultiRulePlayData(),
						"IsolatedIRConnection caches false for legacy");
				check(optInConn instanceof IsolatedIRConnection && optInConn.supportsMultiRulePlayData(),
						"IsolatedIRConnection caches true for opt-in");
				check(throwingConn instanceof IsolatedIRConnection && !throwingConn.supportsMultiRulePlayData(),
						"IsolatedIRConnection caches false for throwing");

				// Direct public IsolatedIRConnection(String) constructor must also resolve cached capability.
				try (IsolatedIRConnection directOptIn = new IsolatedIRConnection("OldAbiOptInIR")) {
					check(directOptIn.supportsMultiRulePlayData(),
							"Public IsolatedIRConnection(name) inherits cached multi-rule capability");
				}

				// Run real MusicResult.prepare() with all 3 isolated workers for R+L (with LR2 gauge=-1)!
				IRStatus[] statuses = {
						status("OldAbiLegacyIR", legacyConn, IRConfig.IR_SEND_ALWAYS),
						status("OldAbiOptInIR", optInConn, IRConfig.IR_SEND_ALWAYS),
						status("OldAbiThrowingIR", throwingConn, IRConfig.IR_SEND_ALWAYS)
				};
				Fixture rl = buildFixture(new MatrixCase(
						BMSPlayerMode.PLAY, false, SecondaryScoringRule.BEATORAJA,
						makeScore(CHART_SHA, BMSPlayerRule.Beatoraja_7, 100, 2, ClearType.Normal.id, 2),
						new ScoreData(), true,
						List.of(makeAlternate(SecondaryScoringRule.LR2,
								makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 96, 3, ClearType.Normal.id, -1),
								new ScoreData(), true)),
						true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS), statuses);
				rl.result.prepare();
				waitForIrFinished(rl.result);

				// Run real MusicResult.prepare() for lrOnly (L primary, sync off)!
				Fixture lrOnly = buildFixture(new MatrixCase(
						BMSPlayerMode.PLAY, false, SecondaryScoringRule.LR2,
						makeScore(CHART_SHA, BMSPlayerRule.LunaticRave2, 88, 4, ClearType.Hard.id, 3),
						new ScoreData(), true, List.of(),
						true, true, PlayProvenance.standard(), false, true, IRConfig.IR_SEND_ALWAYS), statuses);
				lrOnly.result.prepare();
				waitForIrFinished(lrOnly.result);

				List<String> legacyLogs = readLines(logDir.resolve("legacy.send.log"));
				List<String> optInLogs = readLines(logDir.resolve("optin.send.log"));
				List<String> throwingLogs = readLines(logDir.resolve("throwing.send.log"));

				checkEq(List.of(CHART_SHA + "|Beatoraja_7|2|100|beatoraja-e"), legacyLogs,
						"Isolated legacy worker receives ONLY standard R on R+L and 0 on lrOnly");
				checkEq(List.of(
						CHART_SHA + "|Beatoraja_7|2|100|beatoraja-e",
						CHART_SHA + "|LunaticRave2|-1|96|beatoraja-e",
						CHART_SHA + "|LunaticRave2|3|88|beatoraja-e"), optInLogs,
						"Isolated opt-in worker receives R+L (with gauge=-1) and lrOnly, all reporting beatoraja-e");
				checkEq(List.of(CHART_SHA + "|Beatoraja_7|2|100|beatoraja-e"), throwingLogs,
						"Isolated throwing worker falls back to legacy single-rule behavior");
			} finally {
				IRConnectionManager.close(legacyConn);
				IRConnectionManager.close(optInConn);
				IRConnectionManager.close(throwingConn);
			}
		} finally {
			IRConnectionManager.clearMetadataCacheForTest();
			restoreProperty(IRProcessSupport.PLUGIN_CLASSPATH, prevCp);
			restoreProperty(IRProcessSupport.PLUGIN_CLASSPATH_EXPLICIT, prevExplicit);
			restoreProperty("beatoraja.test.dualrule.logdir", prevLogProp);
			TestFiles.deleteTree(root);
		}
	}

	// =========================================================================
	// Helpers
	// =========================================================================

	private record MatrixCase(
			BMSPlayerMode playMode,
			boolean battle,
			SecondaryScoringRule primaryRule,
			ScoreData primaryScore,
			ScoreData primaryPreviousBest,
			boolean primaryCompleted,
			List<AlternateResultScore> alternates,
			boolean beatorajaEligible,
			boolean lr2Eligible,
			PlayProvenance provenance,
			boolean inCourse,
			boolean courseIrEligible,
			int irSendPolicy) {
	}

	private record Fixture(MainController main, PlayerResource resource, MusicResult result) {
	}

	private static RecordingIR runMatrixCase(
			String name,
			MatrixCase tc,
			List<BMSPlayerRule> expectedLegacy,
			List<BMSPlayerRule> expectedOptIn,
			List<BMSPlayerRule> expectedThrowing) throws Exception {
		RecordingIR legacy = new RecordingIR(false, false);
		RecordingIR optIn = new RecordingIR(true, false);
		RecordingIR throwing = new RecordingIR(false, true);

		IRStatus[] statuses = {
				status("LegacyIR", legacy, tc.irSendPolicy()),
				status("OptInIR", optIn, tc.irSendPolicy()),
				status("ThrowingIR", throwing, tc.irSendPolicy())
		};
		Fixture f = buildFixture(tc, statuses);
		f.result.prepare();
		waitForIrFinished(f.result);

		checkEq(expectedLegacy, legacy.rules(), name + " legacy rules");
		checkEq(expectedOptIn, optIn.rules(), name + " opt-in rules");
		checkEq(expectedThrowing, throwing.rules(), name + " throwing rules");
		return optIn;
	}

	private static Fixture buildFixture(MatrixCase tc, IRStatus[] statuses) throws Exception {
		BMSModel model = new BMSModel();
		model.setMode(Mode.BEAT_7K);
		model.setSHA256(CHART_SHA);
		model.setMD5("3".repeat(32));
		model.setTitle("DualRuleTestChart");

		SongData song = new SongData(model, false);
		song.setSha256(CHART_SHA);
		song.setMd5("3".repeat(32));
		song.setTitle("DualRuleTestChart");

		Config config = new Config();
		config.validate();
		config.setIrSendCount(2);
		PlayerConfig playerConfig = new PlayerConfig();
		playerConfig.setLr2Mode(tc.primaryRule() == SecondaryScoringRule.LR2);
		playerConfig.setSyncScoring(!tc.alternates().isEmpty());

		PlayerResource resource = allocate(PlayerResource.class);
		setField(resource, PlayerResource.class, "config", config);
		setField(resource, PlayerResource.class, "pconfig", playerConfig);
		setField(resource, PlayerResource.class, "model", model);
		setField(resource, PlayerResource.class, "songdata", song);
		setField(resource, PlayerResource.class, "orgmode", Mode.BEAT_7K);
		setField(resource, PlayerResource.class, "mode", tc.playMode());
		setField(resource, PlayerResource.class, "score", tc.primaryScore());
		setField(resource, PlayerResource.class, "alternateResultScores", List.copyOf(tc.alternates()));
		setField(resource, PlayerResource.class, "primaryScoringSelection",
				new PrimaryScoringSelection(tc.primaryRule(), tc.primaryRule(), ""));
		resource.setScoringEligibility(SecondaryScoringRule.BEATORAJA, new ScoringEligibility(tc.beatorajaEligible(), 0));
		resource.setScoringEligibility(SecondaryScoringRule.LR2, new ScoringEligibility(tc.lr2Eligible(), 0));
		setField(resource, PlayerResource.class, "playProvenance", tc.provenance());
		setField(resource, PlayerResource.class, "course", tc.inCourse() ? new BMSModel[]{model} : null);
		setField(resource, PlayerResource.class, "courseIrUploadEligible", tc.courseIrEligible());

		ReplayData replay = new ReplayData();
		if (tc.battle()) {
			replay.keyModeConvert = KeyModeConvert.BATTLE.id();
		}
		setField(resource, PlayerResource.class, "replay", replay);

		GrooveGauge primaryGauge = new GrooveGauge(model, AbstractGrooveGauge.NORMAL, GaugeProperty.SEVENKEYS);
		setField(resource, PlayerResource.class, "grooveGauge", primaryGauge);
		setField(resource, PlayerResource.class, "gauge", makeGaugeSamples(tc.primaryCompleted() ? 80f : 0f));

		MainController main = allocate(MainController.class);
		setField(main, MainController.class, "config", config);
		setField(main, MainController.class, "player", playerConfig);
		setField(main, MainController.class, "resource", resource);
		setField(main, MainController.class, "timer", new TimerManager());
		setField(main, MainController.class, "ir", statuses);
		setField(main, MainController.class, "rivals", new bms.player.beatoraja.RivalDataAccessor());
		setField(main, MainController.class, "sound", new bms.player.beatoraja.SystemSoundManager(main));

		MusicResult result = allocate(MusicResult.class);
		setField(result, MainState.class, "main", main);
		setField(result, MainState.class, "resource", resource);
		setField(result, MainState.class, "timer", new TimerManager());
		setField(result, AbstractResult.class, "oldscore", tc.primaryPreviousBest());
		setField(result, MusicResult.class, "irSendStatus", new CopyOnWriteArrayList<>());
		setField(result, MusicResult.class, "resultChart", new IRChartData(song, 0));
		setField(result, MusicResult.class, "resultIsolationPolicy", ModPlayIsolationPolicy.NONE);
		return new Fixture(main, resource, result);
	}

	private static AlternateResultScore makeAlternate(
			SecondaryScoringRule rule, ScoreData score, ScoreData prev, boolean completed) {
		BMSModel m = new BMSModel();
		m.setMode(Mode.BEAT_7K);
		GrooveGauge g = new GrooveGauge(m, AbstractGrooveGauge.NORMAL, GaugeProperty.SEVENKEYS);
		GaugeHistory history = new GaugeHistory(g, makeGaugeSamples(completed ? 80f : 0f), LongArray.with(0L, 1_000_000L), 1_000_000L);
		return new AlternateResultScore(rule.id(), rule.displayName(), score, prev, history, completed);
	}

	private static FloatArray[] makeGaugeSamples(float endValue) {
		FloatArray[] samples = new FloatArray[9];
		for (int i = 0; i < samples.length; i++) {
			samples[i] = FloatArray.with(20f, endValue);
		}
		return samples;
	}

	private static ScoreData makeScore(String sha, BMSPlayerRule rule, int exscore, int minbp, int clear, int gauge) {
		ScoreData s = new ScoreData(Mode.BEAT_7K);
		s.setSha256(sha);
		s.setRule(rule);
		s.setEpg(exscore / 2);
		s.setEgr(exscore % 2);
		s.setCombo(Math.max(1, exscore / 2));
		s.setNotes(100);
		s.setPassnotes(100);
		s.setMinbp(minbp);
		s.setClear(clear);
		s.setGauge(gauge);
		return s;
	}

	private static IRStatus status(String name, IRConnection conn, int sendPolicy) {
		IRConfig cfg = new IRConfig();
		cfg.setIrname(name);
		cfg.setIrsend(sendPolicy);
		return new IRStatus(cfg, conn, new IRPlayerData("p1", "tester", ""));
	}

	private static final class RecordingIR extends TestIRConnectionBase {
		private final boolean multiRule;
		private final boolean throwOnCapability;
		final List<IRScoreData> sent = new CopyOnWriteArrayList<>();

		RecordingIR(boolean multiRule, boolean throwOnCapability) {
			this.multiRule = multiRule;
			this.throwOnCapability = throwOnCapability;
		}

		@Override
		public boolean supportsMultiRulePlayData() {
			if (throwOnCapability) {
				throw new RuntimeException("capability threw");
			}
			return multiRule;
		}

		@Override
		public IRResponse<Object> sendPlayData(IRChartData chart, IRScoreData score) {
			sent.add(score);
			return new SimpleIRResponse<>(true, "ok", null);
		}

		@Override
		public IRResponse<IRScoreData[]> getPlayData(IRPlayerData player, IRChartData chart) {
			return new SimpleIRResponse<>(true, "ok", new IRScoreData[0]);
		}

		List<BMSPlayerRule> rules() {
			return sent.stream().map(s -> s.rule).collect(Collectors.toList());
		}
	}

	private static void waitForIrFinished(MusicResult result) throws Exception {
		long deadline = System.nanoTime() + 15_000_000_000L;
		while (result.getState() == AbstractResult.STATE_IR_PROCESSING && System.nanoTime() < deadline) {
			Thread.sleep(10);
		}
		check(result.getState() != AbstractResult.STATE_IR_PROCESSING,
				"MusicResult IR thread did not finish within timeout");
	}

	private static void compile(JavaCompiler compiler, List<String> options) {
		var err = new java.io.ByteArrayOutputStream();
		int rc = compiler.run(null, null, err, options.toArray(String[]::new));
		check(rc == 0, "javac failed (rc=" + rc + "): " + err.toString(StandardCharsets.UTF_8));
	}

	private static List<String> readLines(Path file) throws IOException {
		return Files.exists(file) ? Files.readAllLines(file, StandardCharsets.UTF_8) : List.of();
	}

	private static void restoreProperty(String key, String value) {
		if (value == null) System.clearProperty(key); else System.setProperty(key, value);
	}

	private static Unsafe loadUnsafe() {
		try {
			Field f = Unsafe.class.getDeclaredField("theUnsafe");
			f.setAccessible(true);
			return (Unsafe) f.get(null);
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	@SuppressWarnings("unchecked")
	private static <T> T allocate(Class<T> type) throws Exception {
		return (T) UNSAFE.allocateInstance(type);
	}

	private static void setField(Object target, Class<?> owner, String name, Object value) throws Exception {
		Field f = owner.getDeclaredField(name);
		f.setAccessible(true);
		f.set(target, value);
	}

	private static Object readField(Object target, Class<?> owner, String name) throws Exception {
		Field f = owner.getDeclaredField(name);
		f.setAccessible(true);
		return f.get(target);
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	private static void checkEq(Object expected, Object actual, String message) {
		if (!Objects.equals(expected, actual)) {
			throw new AssertionError(message + " — expected: " + expected + ", actual: " + actual);
		}
	}
}
