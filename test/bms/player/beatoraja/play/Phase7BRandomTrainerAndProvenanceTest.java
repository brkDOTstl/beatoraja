package bms.player.beatoraja.play;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.Json;

import bms.model.BMSDecoder;
import bms.model.BMSModel;
import bms.model.BMSModelUtils;
import bms.model.LongNote;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.Note;
import bms.model.TimeLine;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.CourseData;
import bms.player.beatoraja.IRConfig;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainController.IRStatus;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerData;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.ScoreProvenanceStore;
import bms.player.beatoraja.ScoreProvenanceStore.AttemptProvenance;
import bms.player.beatoraja.ScoreProvenanceStore.BestMetricSources;
import bms.player.beatoraja.ScoreTrophies;
import bms.player.beatoraja.TestFiles;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.ir.IRChartData;
import bms.player.beatoraja.ir.IRConnection;
import bms.player.beatoraja.ir.IRCourseData;
import bms.player.beatoraja.ir.IRPlayerData;
import bms.player.beatoraja.ir.IRResponse;
import bms.player.beatoraja.ir.IRScoreData;
import bms.player.beatoraja.pattern.FixedLaneShuffleModifier;
import bms.player.beatoraja.pattern.LaneShuffleModifier;
import bms.player.beatoraja.pattern.PatternModifier;
import bms.player.beatoraja.pattern.PatternModifier.AssistLevel;
import bms.player.beatoraja.pattern.Random;
import bms.player.beatoraja.pattern.RandomTrainerConfig;
import bms.player.beatoraja.pattern.RandomTrainerConfig.ArrangementMode;
import bms.player.beatoraja.pattern.RandomTrainerConfig.ExtractedPermutation;
import bms.player.beatoraja.pattern.RandomTrainerConfig.ManualIrPolicy;
import bms.player.beatoraja.play.PlayProvenance.Source;
import bms.player.beatoraja.result.CourseResult;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.song.SongData;

/**
 * Headless regression coverage for Phase 7B-1 (Random Trainer, Lane Arrangement, Training Mode,
 * PlayProvenance, and Sidecar Score Provenance):
 * <ul>
 *   <li>Section 1: {@link FixedLaneShuffleModifier} &amp; {@link RandomTrainerConfig} presets/constraints/JSON</li>
 *   <li>Section 2: {@link PlayProvenance}, mixed DP, course 3-way accumulation, &amp; ordinary S-RAN parity</li>
 *   <li>Section 3: Sidecar DB provenance, per-metric splits, delete sync, rollback triggers, &amp; read-only guard</li>
 *   <li>Section 4: {@link ReplayData}, training speed/judge isolation, {@code #RANDOM}/retry parity, &amp; IR gates</li>
 *   <li>Section 5: Dan/Course constraint integrity ({@code CLASS}/{@code MIRROR} rules, slot isolation, &amp; config preservation)</li>
 *   <li>Section 6: Toolbox {@code 鎖}/{@code 組} {@link BMSPlayer} lifecycle ({@code #774}/{@code #776}), {@code manualOnceVersion},
 *       {@code generateGroupPermutation}, {@code mirrorLocks}, {@code moveLaneSkipLocked}, &amp; all 8 keymodes</li>
 * </ul>
 */
public final class Phase7BRandomTrainerAndProvenanceTest {

	private static int passedSections = 0;

	public static void main(String[] args) throws Exception {
		testSection1FixedLaneModifierAndRandomTrainerConfig();
		testSection2PlayProvenanceMixedDpCourseAndSRanParity();
		testSection3SidecarDbProvenanceAndTransactionAtomicity();
		testSection4ReplayDataTrainingSpeedJudgeAndIrGates();
		testSection5DanCourseConstraintIntegrity();
		testSection6ToolboxLifecycleGroupMirrorMoveAndAllKeymodes();
		System.out.println("Phase7BRandomTrainerAndProvenanceTest PASSED (" + passedSections
				+ "/6 sections: FixedLaneShuffleModifier & RandomTrainerConfig presets/constraints, "
				+ "PlayProvenance/mixed-DP/course/S-RAN parity, sidecar DB provenance & atomic rollback, "
				+ "ReplayData/training-speed-judge/IR gate & retry isolation, "
				+ "Dan/Course CLASS/MIRROR constraint integrity & option-slot isolation, "
				+ "Toolbox #774/#776 lifecycle, group/mirror/skip-locked & all 8 keymodes)");
	}

	// ============================================================================================
	// Section 1: FixedLaneShuffleModifier & RandomTrainerConfig presets/constraints
	// ============================================================================================

	private static void testSection1FixedLaneModifierAndRandomTrainerConfig() {
		// 1A. Strict bijection across BEAT_5K, BEAT_7K, POPN_9K, BEAT_10K, BEAT_14K
		verifyModePermutation(Mode.BEAT_5K, 0, false, new int[] { 4, 2, 0, 3, 1 });
		verifyModePermutation(Mode.BEAT_5K, 0, true, new int[] { 5, 3, 1, 4, 2, 0 });
		verifyModePermutation(Mode.BEAT_7K, 0, false, new int[] { 6, 4, 2, 0, 5, 3, 1 });
		verifyModePermutation(Mode.BEAT_7K, 0, true, new int[] { 7, 5, 3, 1, 6, 4, 2, 0 });
		verifyModePermutation(Mode.POPN_9K, 0, false, new int[] { 8, 6, 4, 2, 0, 7, 5, 3, 1 });
		verifyModePermutation(Mode.BEAT_10K, 0, false, new int[] { 3, 1, 4, 0, 2 });
		verifyModePermutation(Mode.BEAT_10K, 1, false, new int[] { 2, 4, 0, 3, 1 });
		verifyModePermutation(Mode.BEAT_14K, 0, false, new int[] { 6, 5, 4, 3, 2, 1, 0 });
		verifyModePermutation(Mode.BEAT_14K, 1, false, new int[] { 1, 2, 3, 4, 5, 6, 0 });
		verifyModePermutation(Mode.BEAT_14K, 1, true, new int[] { 7, 6, 5, 4, 3, 2, 1, 0 });

		// 1B. Invalid permutations rejected without mutating chart
		for (int[] badPerm : new int[][] {
				null,
				new int[0],
				new int[] { 0, 1, 2, 3, 4, 5 }, // wrong length for 7K
				new int[] { 0, 1, 2, 3, 4, 5, 5 }, // duplicate
				new int[] { -1, 1, 2, 3, 4, 5, 6 }, // negative
				new int[] { 0, 1, 2, 3, 4, 5, 7 } // out of range
		}) {
			BMSModel m = buildSyntheticModel(Mode.BEAT_7K);
			String before = snapshotModel(m);
			FixedLaneShuffleModifier mod = new FixedLaneShuffleModifier(0, false, badPerm);
			mod.modify(m);
			check(!mod.wasApplied(), "invalid perm rejected: " + Arrays.toString(badPerm));
			checkEq(before, snapshotModel(m), "invalid perm leaves chart unchanged: " + Arrays.toString(badPerm));
		}

		// 1C. RandomTrainerConfig LibGDX Json roundtrip + legacy PlayerConfig compatibility
		RandomTrainerConfig rtc = new RandomTrainerConfig();
		rtc.setArrangementMode(ArrangementMode.CONSTRAINED_RANDOM);
		rtc.setArrangementMode1P(ArrangementMode.MANUAL_FIXED);
		rtc.setArrangementMode2P(ArrangementMode.CONSTRAINED_RANDOM);
		rtc.setFixedLanes1P(new int[] { 6, 5, 4, 3, 2, 1, 0 });
		rtc.setFixedLanes2P(new int[] { 1, 0, 3, 2, 5, 4, 6 });
		rtc.setIncludeScratch(true);
		rtc.setSameColor1P(true);
		rtc.setSameColor2P(false);
		rtc.setLockedPositions1P(new int[] { 0, -1, -1, 3, -1, -1, -1 });
		rtc.setLockedPositions2P(new int[] { -1, 1, -1, -1, -1, -1, 6 });
		rtc.setMaxOriginalPositions(2);
		rtc.setTrainingSpeedPercent(75);
		rtc.setTrainingJudgeRank(1);
		rtc.setManualIrPolicy(ManualIrPolicy.BLOCK_IR);
		rtc.setConstrainedIrPolicy(ManualIrPolicy.ALLOW_IR);
		rtc.setConstrainedAsTraining(Boolean.TRUE);
		rtc.recordRecentPattern(0, new int[] { 0, 1, 2, 3, 4, 5, 6 });
		rtc.recordRecentPattern(0, new int[] { 6, 5, 4, 3, 2, 1, 0 });
		rtc.recordRecentPattern(1, new int[] { 1, 2, 3, 4, 5, 6, 0 });

		Json json = new Json();
		RandomTrainerConfig rtRound = json.fromJson(RandomTrainerConfig.class, json.toJson(rtc));
		check(rtRound.validate(), "RandomTrainerConfig validates after roundtrip");
		checkEq(ArrangementMode.CONSTRAINED_RANDOM, rtRound.getArrangementMode(), "arrangementMode roundtrip");
		checkEq(ArrangementMode.MANUAL_FIXED, rtRound.getArrangementMode1P(), "arrangementMode1P roundtrip");
		checkEq(ArrangementMode.CONSTRAINED_RANDOM, rtRound.getArrangementMode2P(), "arrangementMode2P roundtrip");
		checkEq(ArrangementMode.MANUAL_FIXED, rtRound.getArrangementMode(0), "getArrangementMode(0)");
		checkEq(ArrangementMode.CONSTRAINED_RANDOM, rtRound.getArrangementMode(1), "getArrangementMode(1)");
		checkArrayEq(new int[] { 6, 5, 4, 3, 2, 1, 0 }, rtRound.getFixedLanes1P(), "fixedLanes1P roundtrip");
		checkArrayEq(new int[] { 1, 0, 3, 2, 5, 4, 6 }, rtRound.getFixedLanes2P(), "fixedLanes2P roundtrip");
		check(rtRound.isIncludeScratch(), "includeScratch roundtrip");
		check(rtRound.isSameColor1P() && !rtRound.isSameColor2P(), "sameColor1P/2P roundtrip");
		checkArrayEq(new int[] { 0, -1, -1, 3, -1, -1, -1 }, rtRound.getLockedPositions1P(), "lockedPositions1P");
		checkArrayEq(new int[] { -1, 1, -1, -1, -1, -1, 6 }, rtRound.getLockedPositions2P(), "lockedPositions2P");
		checkEq(2, rtRound.getMaxOriginalPositions(), "maxOriginalPositions roundtrip");
		checkEq(75, rtRound.getTrainingSpeedPercent(), "trainingSpeedPercent roundtrip");
		checkEq(1, rtRound.getTrainingJudgeRank(), "trainingJudgeRank roundtrip");
		checkEq(ManualIrPolicy.BLOCK_IR, rtRound.getEffectiveManualIrPolicy(), "manualIrPolicy roundtrip");
		checkEq(ManualIrPolicy.ALLOW_IR, rtRound.getEffectiveConstrainedIrPolicy(), "constrainedIrPolicy roundtrip");
		check(rtRound.isConstrainedTreatedAsTraining(), "constrainedAsTraining roundtrip");
		checkEq(2, rtRound.getRecentPatterns(0).size(), "recentPatterns1P count");
		checkArrayEq(new int[] { 6, 5, 4, 3, 2, 1, 0 }, rtRound.getRecentPatterns(0).get(0), "recentPatterns1P newest first");
		checkEq(1, rtRound.getRecentPatterns(1).size(), "recentPatterns2P count");

		// PlayerConfig embedding + legacy JSON compatibility
		PlayerConfig pc = new PlayerConfig();
		pc.setRandomTrainer(rtc);
		PlayerConfig pcRound = json.fromJson(PlayerConfig.class, json.toJson(pc));
		pcRound.validate();
		checkEq(75, pcRound.getRandomTrainer().getTrainingSpeedPercent(), "PlayerConfig embeds RandomTrainerConfig");
		checkEq(ManualIrPolicy.BLOCK_IR, pcRound.getRandomTrainer().getEffectiveManualIrPolicy(), "PlayerConfig manualIrPolicy");

		PlayerConfig legacyPc = json.fromJson(PlayerConfig.class, "{}");
		legacyPc.validate();
		RandomTrainerConfig legacyRtc = legacyPc.getRandomTrainer();
		check(legacyRtc != null, "legacy PlayerConfig creates non-null default RandomTrainerConfig");
		checkEq(ArrangementMode.OFF, legacyRtc.getArrangementMode(), "legacy default OFF");
		checkEq(ManualIrPolicy.ALLOW_IR, legacyRtc.getEffectiveManualIrPolicy(), "legacy default manualIrPolicy=ALLOW_IR");
		checkEq(ManualIrPolicy.ALLOW_IR, legacyRtc.getEffectiveConstrainedIrPolicy(), "legacy default constrainedIrPolicy=ALLOW_IR");
		check(!legacyRtc.isConstrainedTreatedAsTraining(), "legacy default constrainedAsTraining=false");
		checkEq(100, legacyRtc.getTrainingSpeedPercent(), "legacy default speed=100");
		checkEq(-1, legacyRtc.getTrainingJudgeRank(), "legacy default judgeRank=-1");
		check(legacyRtc.isDefaultInactive(), "legacy default isDefaultInactive");

		// Clamping & defensive copy
		RandomTrainerConfig clamp = new RandomTrainerConfig();
		clamp.setTrainingSpeedPercent(10);
		checkEq(RandomTrainerConfig.SPEED_MIN, clamp.getTrainingSpeedPercent(), "speed clamped to min 50");
		clamp.setTrainingSpeedPercent(500);
		checkEq(RandomTrainerConfig.SPEED_MAX, clamp.getTrainingSpeedPercent(), "speed clamped to max 200");
		clamp.setTrainingJudgeRank(-99);
		checkEq(-1, clamp.getTrainingJudgeRank(), "negative judge rank normalized to -1");
		clamp.setTrainingJudgeRank(9999);
		checkEq(1000, clamp.getTrainingJudgeRank(), "high judge rank clamped to 1000");

		RandomTrainerConfig copy = rtc.copy();
		int[] mutFixed = copy.getFixedLanes1P();
		mutFixed[0] = 99;
		checkEq(6, copy.getFixedLanes1P()[0], "getFixedLanes1P returns defensive clone");
		checkEq(6, rtc.getFixedLanes1P()[0], "copy does not alias source");

		// 1D. Constrained permutation solver: deterministic seed, locks, maxOriginalPositions, colorGroups
		int[] locks7 = new int[] { 2, -1, -1, 3, -1, -1, -1 };
		int[] pSeedA = RandomTrainerConfig.generateConstrainedPermutation(7, locks7, 1, 12345L);
		int[] pSeedB = RandomTrainerConfig.generateConstrainedPermutation(7, locks7, 1, 12345L);
		check(pSeedA != null, "constrained perm solvable");
		checkArrayEq(pSeedA, pSeedB, "same seed produces deterministic identical permutation");
		check(FixedLaneShuffleModifier.isValidPermutation(pSeedA, 7), "constrained perm is valid bijection");
		checkEq(2, pSeedA[0], "lock[0]=2 honored");
		checkEq(3, pSeedA[3], "lock[3]=3 honored");
		check(countFixedPoints(pSeedA) <= 1, "maxOriginalPositions=1 honored");

		// Derangement (maxOriginalPositions=0) across multiple seeds
		for (long seed = 1; seed <= 25; seed++) {
			int[] derange = RandomTrainerConfig.generateConstrainedPermutation(7, null, 0, seed * 31L);
			check(derange != null && FixedLaneShuffleModifier.isValidPermutation(derange, 7), "derangement valid");
			checkEq(0, countFixedPoints(derange), "derangement has 0 fixed points");
		}

		// Color groups for 5K/7K/9K/10K/14K/24K (with & without scratch)
		checkArrayEq(new int[] { 0, 1, 0, 1, 0 }, RandomTrainerConfig.keyColorGroups(Mode.BEAT_5K, 0, false), "5K colors");
		checkArrayEq(new int[] { 0, 1, 0, 1, 0, 2 }, RandomTrainerConfig.keyColorGroups(Mode.BEAT_5K, 0, true), "5K+S colors");
		checkArrayEq(new int[] { 0, 1, 0, 1, 0, 1, 0 }, RandomTrainerConfig.keyColorGroups(Mode.BEAT_7K, 0, false), "7K colors");
		checkArrayEq(new int[] { 0, 1, 0, 1, 0, 1, 0, 2 }, RandomTrainerConfig.keyColorGroups(Mode.BEAT_7K, 0, true), "7K+S colors");
		checkArrayEq(new int[] { 0, 1, 2, 3, 4, 3, 2, 1, 0 }, RandomTrainerConfig.keyColorGroups(Mode.POPN_9K, 0, false), "9K colors");
		checkArrayEq(new int[] { 0, 1, 0, 1, 0 }, RandomTrainerConfig.keyColorGroups(Mode.BEAT_10K, 1, false), "10K 2P colors");
		checkArrayEq(new int[] { 0, 1, 0, 1, 0, 1, 0 }, RandomTrainerConfig.keyColorGroups(Mode.BEAT_14K, 1, false), "14K 2P colors");
		int[] cg24 = RandomTrainerConfig.keyColorGroups(Mode.KEYBOARD_24K, 0, false);
		checkEq(24, cg24.length, "24K playable key color count");
		checkArrayEq(new int[] { 0, 1, 0, 1, 0, 0, 1, 0, 1, 0, 1, 0 }, Arrays.copyOf(cg24, 12), "24K octave white/black colors");
		int[] cg24s = RandomTrainerConfig.keyColorGroups(Mode.KEYBOARD_24K, 0, true);
		checkEq(26, cg24s.length, "24K+wheel key color count");
		checkEq(2, cg24s[24], "24K wheel up group 2");
		checkEq(2, cg24s[25], "24K wheel down group 2");

		// Color-group constrained permutation preserves every key's color group across modes
		for (Mode m : new Mode[] { Mode.BEAT_5K, Mode.BEAT_7K, Mode.POPN_9K, Mode.BEAT_14K, Mode.KEYBOARD_24K }) {
			int[] groups = RandomTrainerConfig.keyColorGroups(m, 0, false);
			int maxOrig = m == Mode.POPN_9K ? 1 : 0; // POPN_9K center red key (index 4) is singleton group 4 -> must stay fixed!
			int[] perm = RandomTrainerConfig.generateConstrainedPermutation(groups.length, null, maxOrig, groups, 98765L);
			check(perm != null && FixedLaneShuffleModifier.isValidPermutation(perm, groups.length),
					"same-color perm solvable for " + m);
			for (int i = 0; i < groups.length; i++) {
				checkEq(groups[i], groups[perm[i]], "same-color preserved at slot " + i + " for " + m);
			}
			check(countFixedPoints(perm) <= maxOrig, "same-color maxOriginalPositions honored for " + m);
		}

		// Cross-color, duplicate, out-of-range, wrong-length, unsatisfiable -> null cleanly
		int[] cg7 = RandomTrainerConfig.keyColorGroups(Mode.BEAT_7K, 0, false);
		check(RandomTrainerConfig.generateConstrainedPermutation(7, new int[] { 1, -1, -1, -1, -1, -1, -1 }, -1, cg7, 1L) == null,
				"cross-color lock (white slot locked to blue key) returns null");
		check(RandomTrainerConfig.generateConstrainedPermutation(7, new int[] { 0, 0, -1, -1, -1, -1, -1 }, -1, null, 1L) == null,
				"duplicate lock returns null");
		check(RandomTrainerConfig.generateConstrainedPermutation(7, new int[] { 7, -1, -1, -1, -1, -1, -1 }, -1, null, 1L) == null,
				"out-of-range lock returns null");
		check(RandomTrainerConfig.generateConstrainedPermutation(7, null, -1, new int[] { 0, 1 }, 1L) == null,
				"wrong-length colorGroups returns null");
		check(RandomTrainerConfig.generateConstrainedPermutation(7, new int[] { 0, 1, -1, -1, -1, -1, -1 }, 1, null, 1L) == null,
				"unsatisfiable maxOriginalPositions (2 locked fixed points > 1) returns null");
		// POPN_9K singleton center red (group 4) with maxOriginalPositions=0 is unsatisfiable!
		int[] cgPopn9 = RandomTrainerConfig.keyColorGroups(Mode.POPN_9K, 0, false);
		check(RandomTrainerConfig.generateConstrainedPermutation(9, null, 0, cgPopn9, 1L) == null,
				"POPN_9K same-color with maxOriginalPositions=0 unsatisfiable -> null");

		// recentPatterns dedup & cap at MAX_RECENT_PATTERNS = 10
		RandomTrainerConfig hist = new RandomTrainerConfig();
		for (int s = 0; s < 12; s++) {
			hist.recordRecentPattern(0, RandomTrainerConfig.shiftPermutation(7, s % 7));
		}
		// 7 distinct shifts were added; let's add 12 strictly distinct permutations!
		RandomTrainerConfig hist12 = new RandomTrainerConfig();
		int[][] distinct12 = new int[12][];
		for (int i = 0; i < 12; i++) {
			int[] p = RandomTrainerConfig.generateConstrainedPermutation(7, null, -1, 1000L + i * 97L);
			// Ensure unique
			while (containsPattern(distinct12, i, p)) {
				p = RandomTrainerConfig.generateConstrainedPermutation(7, null, -1, 50000L + i * 131L + Arrays.hashCode(p));
			}
			distinct12[i] = p;
			hist12.recordRecentPattern(0, p);
		}
		List<int[]> rec = hist12.getRecentPatterns(0);
		checkEq(RandomTrainerConfig.MAX_RECENT_PATTERNS, rec.size(), "recentPatterns capped at MAX_RECENT_PATTERNS=10");
		checkArrayEq(distinct12[11], rec.get(0), "most recently recorded pattern is at index 0");
		checkArrayEq(distinct12[2], rec.get(9), "oldest retained pattern is index 2 (0 and 1 evicted)");
		// Dedup moves existing entry to front without growing size
		hist12.recordRecentPattern(0, distinct12[5]);
		List<int[]> recDedup = hist12.getRecentPatterns(0);
		checkEq(RandomTrainerConfig.MAX_RECENT_PATTERNS, recDedup.size(), "dedup keeps size at 10");
		checkArrayEq(distinct12[5], recDedup.get(0), "dedup promotes existing pattern to index 0");

		// parseLaneDigits / formatLaneDigits
		checkArrayEq(new int[] { 6, 5, 4, 3, 2, 1, 0 }, RandomTrainerConfig.parseLaneDigits("7654321", 7), "parseLaneDigits 7K");
		checkEq("7654321", RandomTrainerConfig.formatLaneDigits(new int[] { 6, 5, 4, 3, 2, 1, 0 }), "formatLaneDigits 7K");
		check(RandomTrainerConfig.parseLaneDigits("1123456", 7) == null, "parseLaneDigits rejects duplicate");
		check(RandomTrainerConfig.parseLaneDigits("123456", 7) == null, "parseLaneDigits rejects wrong length");

		// 1E. Preset helpers: mirror, shift, extractStandardRandomPermutation, extractReplayPermutation
		checkArrayEq(new int[] { 6, 5, 4, 3, 2, 1, 0 }, RandomTrainerConfig.mirrorPermutation(7), "mirrorPermutation(7)");
		checkArrayEq(new int[] { 2, 3, 4, 5, 6, 0, 1 }, RandomTrainerConfig.shiftPermutation(7, 2), "shiftPermutation(7, +2)");
		checkArrayEq(new int[] { 6, 0, 1, 2, 3, 4, 5 }, RandomTrainerConfig.shiftPermutation(7, -1), "shiftPermutation(7, -1)");
		check(RandomTrainerConfig.mirrorPermutation(0) == null, "mirrorPermutation(0) -> null");

		// Verify extractStandardRandomPermutation matches actual PatternModifier.create outputs!
		PlayerConfig dummyPc = new PlayerConfig();
		long testSeed = 424242L;
		for (int optId : new int[] { 0, 1, 2, 3, 8 }) { // IDENTITY, MIRROR, RANDOM, ROTATE, RANDOM_EX
			ExtractedPermutation ext = RandomTrainerConfig.extractStandardRandomPermutation(Mode.BEAT_7K, 0, optId, testSeed);
			check(ext != null, "extractStandardRandomPermutation non-null for opt " + optId);
			BMSModel mActual = buildSyntheticModel(Mode.BEAT_7K);
			BMSModel mFixed = buildSyntheticModel(Mode.BEAT_7K);
			PatternModifier pm = PatternModifier.create(optId, 0, Mode.BEAT_7K, dummyPc);
			pm.setSeed(testSeed);
			pm.modify(mActual);
			FixedLaneShuffleModifier fixed = new FixedLaneShuffleModifier(0, ext.includeScratch(), ext.permutation());
			fixed.modify(mFixed);
			checkEq(snapshotModel(mActual), snapshotModel(mFixed),
					"extractStandardRandomPermutation matches PatternModifier.create for option " + optId);
		}
		// Also verify CROSS directly via LaneCrossShuffleModifier parity if invoked via extract? Wait: CROSS isn't in OPTION_GENERAL,
		// verify per-note options & out-of-range IDs are rejected cleanly:
		for (int badOpt : new int[] { 4, 5, 6, 7, 9, -1, 10, 999 }) { // S_RANDOM, SPIRAL, H_RANDOM, ALL_SCR, S_RANDOM_EX, out-of-range
			check(RandomTrainerConfig.extractStandardRandomPermutation(Mode.BEAT_7K, 0, badOpt, testSeed) == null,
					"extractStandardRandomPermutation returns null for per-note/out-of-range option " + badOpt);
		}
		check(RandomTrainerConfig.extractStandardRandomPermutation(Mode.POPN_9K, 0, -1, testSeed) == null,
				"PMS out-of-range -1 returns null");
		check(RandomTrainerConfig.extractStandardRandomPermutation(Mode.POPN_9K, 0, 999, testSeed) == null,
				"PMS out-of-range 999 returns null");

		// extractReplayPermutation prefers valid fixedLanePattern, falls back to randomoption/seed for 1P & 2P
		ReplayData rdFixed = new ReplayData();
		rdFixed.fixedLanePattern = new int[][] { { 6, 5, 4, 3, 2, 1, 0 }, { 1, 0, 3, 2, 5, 4, 6 } };
		rdFixed.fixedLaneIncludeScratch = false;
		rdFixed.randomoption = 2;
		rdFixed.randomoptionseed = 999L;
		ExtractedPermutation fromFixed0 = RandomTrainerConfig.extractReplayPermutation(rdFixed, Mode.BEAT_14K, 0);
		ExtractedPermutation fromFixed1 = RandomTrainerConfig.extractReplayPermutation(rdFixed, Mode.BEAT_14K, 1);
		check(fromFixed0 != null && !fromFixed0.includeScratch(), "extractReplayPermutation 1P uses fixedLanePattern");
		checkArrayEq(new int[] { 6, 5, 4, 3, 2, 1, 0 }, fromFixed0.permutation(), "extractReplayPermutation 1P exact");
		check(fromFixed1 != null && !fromFixed1.includeScratch(), "extractReplayPermutation 2P uses fixedLanePattern");
		checkArrayEq(new int[] { 1, 0, 3, 2, 5, 4, 6 }, fromFixed1.permutation(), "extractReplayPermutation 2P exact");

		ReplayData rdStd = new ReplayData();
		rdStd.randomoption = 2; // RANDOM
		rdStd.randomoptionseed = testSeed;
		rdStd.randomoption2 = 1; // MIRROR
		rdStd.randomoption2seed = testSeed;
		ExtractedPermutation fromStd0 = RandomTrainerConfig.extractReplayPermutation(rdStd, Mode.BEAT_14K, 0);
		ExtractedPermutation fromStd1 = RandomTrainerConfig.extractReplayPermutation(rdStd, Mode.BEAT_14K, 1);
		ExtractedPermutation expStd0 = RandomTrainerConfig.extractStandardRandomPermutation(Mode.BEAT_14K, 0, 2, testSeed);
		check(fromStd0 != null && Arrays.equals(expStd0.permutation(), fromStd0.permutation()),
				"extractReplayPermutation 1P fallback to standard RANDOM");
		check(fromStd1 != null && Arrays.equals(RandomTrainerConfig.mirrorPermutation(7), fromStd1.permutation()),
				"extractReplayPermutation 2P fallback to standard MIRROR");

		passedSections++;
	}

	// ============================================================================================
	// Section 2: PlayProvenance, Mixed DP, Course 3-Way Accumulation, & Ordinary S-RAN Parity
	// ============================================================================================

	private static void testSection2PlayProvenanceMixedDpCourseAndSRanParity() throws Exception {
		int[][] samplePat = new int[][] { { 6, 5, 4, 3, 2, 1, 0 } };
		int[][] sampleDpPat = new int[][] { { 6, 5, 4, 3, 2, 1, 0 }, { 1, 2, 3, 4, 5, 6, 0 } };

		// 2A. Default ALLOW_IR for non-scratch MANUAL_FIXED and CONSTRAINED_RANDOM
		RandomTrainerConfig defaultRtc = new RandomTrainerConfig();
		PlayProvenance pManDefault = PlayProvenance.resolve(defaultRtc, true, false, false, 0, false, false, samplePat);
		checkEq(Source.MANUAL_FIXED, pManDefault.source(), "default MANUAL_FIXED source");
		check(pManDefault.localScoreEligible() && pManDefault.autoReplayEligible() && pManDefault.irUploadEligible(),
				"default MANUAL_FIXED allows local, autoReplay, and IR");
		checkEq("MANUAL", pManDefault.dbTag(), "MANUAL dbTag");

		PlayProvenance pConDefault = PlayProvenance.resolve(defaultRtc, false, true, false, 0, false, false, samplePat);
		checkEq(Source.CONSTRAINED_RANDOM, pConDefault.source(), "default CONSTRAINED_RANDOM source");
		check(pConDefault.localScoreEligible() && pConDefault.autoReplayEligible() && pConDefault.irUploadEligible(),
				"default CONSTRAINED_RANDOM allows local, autoReplay, and IR");
		checkEq("CONSTRAINED", pConDefault.dbTag(), "CONSTRAINED dbTag");

		// 2B. Independent toggling of manualIrPolicy vs constrainedIrPolicy
		RandomTrainerConfig manBlockConAllow = new RandomTrainerConfig();
		manBlockConAllow.setManualIrPolicy(ManualIrPolicy.BLOCK_IR);
		manBlockConAllow.setConstrainedIrPolicy(ManualIrPolicy.ALLOW_IR);
		check(!PlayProvenance.resolve(manBlockConAllow, true, false, false, 0, false, false, samplePat).irUploadEligible(),
				"manual=BLOCK_IR blocks manual IR");
		check(PlayProvenance.resolve(manBlockConAllow, false, true, false, 0, false, false, samplePat).irUploadEligible(),
				"constrained=ALLOW_IR remains allowed when manual=BLOCK_IR");

		RandomTrainerConfig manAllowConBlock = new RandomTrainerConfig();
		manAllowConBlock.setManualIrPolicy(ManualIrPolicy.ALLOW_IR);
		manAllowConBlock.setConstrainedIrPolicy(ManualIrPolicy.BLOCK_IR);
		check(PlayProvenance.resolve(manAllowConBlock, true, false, false, 0, false, false, samplePat).irUploadEligible(),
				"manual=ALLOW_IR remains allowed when constrained=BLOCK_IR");
		check(!PlayProvenance.resolve(manAllowConBlock, false, true, false, 0, false, false, samplePat).irUploadEligible(),
				"constrained=BLOCK_IR blocks constrained IR");

		// 2C. Mixed DP (1P=MANUAL + 2P=CONSTRAINED AND 1P=CONSTRAINED + 2P=MANUAL)
		// Direct PlayProvenance.resolve policy matrix:
		PlayProvenance mixAllowAllow = PlayProvenance.resolve(defaultRtc, true, true, false, 0, false, false, sampleDpPat);
		checkEq(Source.CONSTRAINED_RANDOM, mixAllowAllow.source(), "mixed DP source is CONSTRAINED_RANDOM");
		check(mixAllowAllow.localScoreEligible() && mixAllowAllow.autoReplayEligible() && mixAllowAllow.irUploadEligible(),
				"mixed DP ALLOW+ALLOW -> IR allowed");

		PlayProvenance mixBlockAllow = PlayProvenance.resolve(manBlockConAllow, true, true, false, 0, false, false, sampleDpPat);
		check(mixBlockAllow.localScoreEligible() && mixBlockAllow.autoReplayEligible() && !mixBlockAllow.irUploadEligible(),
				"mixed DP manual=BLOCK + constrained=ALLOW -> IR blocked by intersection");

		PlayProvenance mixAllowBlock = PlayProvenance.resolve(manAllowConBlock, true, true, false, 0, false, false, sampleDpPat);
		check(mixAllowBlock.localScoreEligible() && mixAllowBlock.autoReplayEligible() && !mixAllowBlock.irUploadEligible(),
				"mixed DP manual=ALLOW + constrained=BLOCK -> IR blocked by intersection");

		RandomTrainerConfig conAsTrain = new RandomTrainerConfig();
		conAsTrain.setConstrainedAsTraining(Boolean.TRUE);
		PlayProvenance mixTrain = PlayProvenance.resolve(conAsTrain, true, true, false, 0, false, false, sampleDpPat);
		checkEq(Source.TRAINING, mixTrain.source(), "mixed DP with constrainedAsTraining=true escalates to TRAINING");
		check(!mixTrain.localScoreEligible() && !mixTrain.autoReplayEligible() && !mixTrain.irUploadEligible(),
				"mixed DP TRAINING sets local=false, autoReplay=false, ir=false");

		// End-to-end mixed DP side-order check via ReplayData.arrangementModes in BOTH orders:
		// Order A: 1P=MANUAL_FIXED + 2P=CONSTRAINED_RANDOM
		// Order B: 1P=CONSTRAINED_RANDOM + 2P=MANUAL_FIXED
		for (String[] sideModes : new String[][] {
				{ "MANUAL_FIXED", "CONSTRAINED_RANDOM" },
				{ "CONSTRAINED_RANDOM", "MANUAL_FIXED" }
		}) {
			boolean[] flags = accumulateDpSideModes(sideModes);
			check(flags[0] && flags[1], "both manualFixedApplied and constrainedApplied set for " + Arrays.toString(sideModes));
			PlayProvenance pInter = PlayProvenance.resolve(manBlockConAllow, flags[0], flags[1], false, 0, false, false, sampleDpPat);
			check(!pInter.irUploadEligible() && pInter.localScoreEligible(),
					"mixed DP side order " + Arrays.toString(sideModes) + " intersects IR policy");
			PlayProvenance pEsc = PlayProvenance.resolve(conAsTrain, flags[0], flags[1], false, 0, false, false, sampleDpPat);
			checkEq(Source.TRAINING, pEsc.source(),
					"mixed DP side order " + Arrays.toString(sideModes) + " escalates to TRAINING");
			check(!pEsc.localScoreEligible() && !pEsc.autoReplayEligible() && !pEsc.irUploadEligible(),
					"mixed DP side order " + Arrays.toString(sideModes) + " disables all 3 gates");
		}

		// 2D. scratchModified / assist>0 -> ASSIST_MODIFIER; trainingSpeed / trainingJudge -> TRAINING
		PlayProvenance pScratch = PlayProvenance.resolve(defaultRtc, true, false, true, 1, false, false, samplePat);
		checkEq(Source.ASSIST_MODIFIER, pScratch.source(), "scratchModified -> ASSIST_MODIFIER");
		check(pScratch.localScoreEligible() && pScratch.autoReplayEligible() && !pScratch.irUploadEligible(),
				"ASSIST_MODIFIER blocks IR while keeping local/autoReplay");
		checkEq("ASSIST", pScratch.dbTag(), "ASSIST dbTag");

		PlayProvenance pAssistOnly = PlayProvenance.resolve(defaultRtc, false, false, false, 1, false, false, null);
		checkEq(Source.ASSIST_MODIFIER, pAssistOnly.source(), "assist>0 -> ASSIST_MODIFIER");
		check(!pAssistOnly.irUploadEligible(), "assist>0 blocks IR");

		PlayProvenance pSpeed = PlayProvenance.resolve(defaultRtc, false, false, false, 0, true, false, null);
		checkEq(Source.TRAINING, pSpeed.source(), "trainingSpeed -> TRAINING");
		check(!pSpeed.localScoreEligible() && !pSpeed.autoReplayEligible() && !pSpeed.irUploadEligible(),
				"trainingSpeed disables local, autoReplay, IR");
		checkEq("TRAINING", pSpeed.dbTag(), "TRAINING dbTag");

		PlayProvenance pJudge = PlayProvenance.resolve(defaultRtc, true, false, false, 0, false, true, samplePat);
		checkEq(Source.TRAINING, pJudge.source(), "trainingJudge -> TRAINING (overrides MANUAL_FIXED)");
		check(!pJudge.localScoreEligible() && !pJudge.autoReplayEligible() && !pJudge.irUploadEligible(),
				"trainingJudge disables local, autoReplay, IR");

		// 2E. Ordinary S-RAN parity: AssistLevel.NONE (assist=0), PlayProvenance.STANDARD (local/autoReplay/IR = true)
		PlayerConfig sranPc = new PlayerConfig();
		PatternModifier sranMod = PatternModifier.create(4, 0, Mode.BEAT_7K, sranPc); // Random.OPTION_GENERAL[4] == S_RANDOM
		checkEq(Random.S_RANDOM, Random.getRandom(4, Mode.BEAT_7K), "option 4 is S_RANDOM");
		checkEq(AssistLevel.NONE, sranMod.getAssistLevel(), "ordinary S-RAN has AssistLevel.NONE");
		checkEq(0, sranMod.getAssistLevel().ordinal(), "ordinary S-RAN assist level ordinal == 0");
		PlayProvenance pSran = PlayProvenance.resolve(sranPc.getRandomTrainer(), false, false, false,
				sranMod.getAssistLevel().ordinal(), false, false, null);
		checkEq(Source.STANDARD, pSran.source(), "ordinary S-RAN resolves to PlayProvenance.STANDARD");
		check(pSran.localScoreEligible() && pSran.autoReplayEligible() && pSran.irUploadEligible(),
				"ordinary S-RAN preserves full local/autoReplay/IR eligibility");

		// 2F. PlayerResource course 3-way accumulation
		PlayerResource res = allocate(PlayerResource.class);
		set(res, PlayerResource.class, "courseReplay", new com.badlogic.gdx.utils.Array<ReplayData>());
		set(res, PlayerResource.class, "coursegauge", new com.badlogic.gdx.utils.Array<FloatArray[]>());
		BMSModel[] twoStages = new BMSModel[] { buildSyntheticModel(Mode.BEAT_7K), buildSyntheticModel(Mode.BEAT_7K) };

		// Case 1: stage 1 STANDARD + stage 2 TRAINING -> course all false
		res.setCourseBMSModels(twoStages);
		res.recordStageProvenance(PlayProvenance.standard());
		check(res.isCourseLocalScoreEligible() && res.isCourseAutoReplayEligible() && res.isCourseIrUploadEligible(),
				"after stage 1 STANDARD, all 3 course flags true");
		res.recordStageProvenance(pSpeed);
		check(!res.isCourseLocalScoreEligible() && !res.isCourseAutoReplayEligible() && !res.isCourseIrUploadEligible(),
				"after stage 2 TRAINING, all 3 course flags false");
		// Recording a subsequent STANDARD stage does NOT restore course flags mid-course!
		res.recordStageProvenance(PlayProvenance.standard());
		check(!res.isCourseLocalScoreEligible() && !res.isCourseAutoReplayEligible() && !res.isCourseIrUploadEligible(),
				"subsequent STANDARD stage cannot clear accumulated course TRAINING taint");

		// Case 2: reset on new setCourseBMSModels(), then stage 1 STANDARD + stage 2 MANUAL(BLOCK_IR)
		res.setCourseBMSModels(twoStages);
		check(res.isCourseLocalScoreEligible() && res.isCourseAutoReplayEligible() && res.isCourseIrUploadEligible(),
				"setCourseBMSModels resets all 3 course flags to true");
		res.recordStageProvenance(PlayProvenance.standard());
		PlayProvenance pManBlock = PlayProvenance.resolve(manBlockConAllow, true, false, false, 0, false, false, samplePat);
		res.recordStageProvenance(pManBlock);
		check(res.isCourseLocalScoreEligible(), "stage 2 MANUAL(BLOCK_IR) keeps course localScoreEligible=true");
		check(res.isCourseAutoReplayEligible(), "stage 2 MANUAL(BLOCK_IR) keeps course autoReplayEligible=true");
		check(!res.isCourseIrUploadEligible(), "stage 2 MANUAL(BLOCK_IR) sets courseIrUploadEligible=false");

		// Case 3: clear() resets all 3 flags + playProvenance back to standard
		res.clear();
		check(res.isCourseLocalScoreEligible() && res.isCourseAutoReplayEligible() && res.isCourseIrUploadEligible(),
				"clear() resets all 3 course flags to true");
		checkEq(Source.STANDARD, res.getPlayProvenance().source(), "clear() resets playProvenance to STANDARD");

		passedSections++;
	}

	// ============================================================================================
	// Section 3: Sidecar DB Provenance & Transaction Atomicity
	// ============================================================================================

	private static void testSection3SidecarDbProvenanceAndTransactionAtomicity() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7b1-sec3-");
		try {
			// 3A. ScoreData.copy() deep-copies arrangementSource & arrangementPattern without array aliasing
			ScoreData orig = makeScore("a".repeat(64), 0, 5, 400, 100, 10, 50, 100);
			orig.setArrangementSource("MANUAL");
			int[][] pat = new int[][] { { 6, 5, 4, 3, 2, 1, 0 } };
			orig.setArrangementPattern(pat);
			String trophyBefore = orig.getTrophy();
			ScoreData copied = orig.copy();
			checkEq("MANUAL", copied.getArrangementSource(), "ScoreData.copy copies arrangementSource");
			check(copied.getArrangementPattern() != null && copied.getArrangementPattern() != orig.getArrangementPattern(),
					"ScoreData.copy deep-copies outer pattern array");
			checkArrayEq(new int[] { 6, 5, 4, 3, 2, 1, 0 }, copied.getArrangementPattern()[0],
					"ScoreData.copy preserves pattern values");
			orig.getArrangementPattern()[0][0] = 0;
			checkEq(6, copied.getArrangementPattern()[0][0], "ScoreData.copy does not alias inner pattern row");
			checkEq(trophyBefore, copied.getTrophy(), "ScoreTrophies untouched by arrangement provenance");

			// 3B. Strict read-only guard on fresh profile lacking sidecar tables
			Path roProfile = tempDir.resolve("ro-player");
			Config roCfg = makeProfileConfig(roProfile);
			String shaRo = "1".repeat(64);
			BMSModel roModel = makeHashModel(shaRo);
			try (PlayDataAccessor pda = new PlayDataAccessor(roCfg)) {
				ScoreData unmarked = makeScore(shaRo, 0, 5, 200, 50, 5, 40, 100);
				unmarked.setArrangementSource(null);
				check(pda.tryWriteScoreData(unmarked, roModel, 0, true), "unmarked write succeeds");
				// Read provenance strictly read-only -> must return null and NEVER create sidecar tables!
				check(pda.readBestProvenance(roModel, 0) == null, "readBestProvenance returns null when sidecar absent");
				check(pda.readRuleBestProvenance(SecondaryScoringRule.LR2, shaRo, 0) == null,
						"readRuleBestProvenance(LR2) returns null when score_lr2.db absent");
				check(pda.readLatestAttemptProvenance(shaRo, 0) == null,
						"readLatestAttemptProvenance returns null when sidecar absent");
			}
			Path roScoreDb = roProfile.resolve("player1").resolve("score.db");
			Path roLogDb = roProfile.resolve("player1").resolve("scoredatalog.db");
			Path roLr2Db = roProfile.resolve("player1").resolve("score_lr2.db");
			check(!Files.exists(roLr2Db), "readRuleBestProvenance(LR2) never creates score_lr2.db");
			check(!sqliteTableExists(roScoreDb, "score_provenance"),
					"readBestProvenance never creates score_provenance table");
			check(!sqliteTableExists(roLogDb, "scoredatalog_provenance"),
					"readLatestAttemptProvenance never creates scoredatalog_provenance table");

			// Verify PRAGMA table_info(score) has ZERO new provenance columns
			Set<String> scoreCols = sqliteTableColumns(roScoreDb, "score");
			check(!scoreCols.contains("arrangement_source") && !scoreCols.contains("arrangement_pattern")
					&& !scoreCols.contains("clear_source") && !scoreCols.contains("exscore_source"),
					"PRAGMA table_info(score) has zero new provenance columns");

			// 3C. Split per-metric BEST provenance, unmarked latest attempt, unmarked partial clear, & deleteScoreData
			Path mainProfile = tempDir.resolve("main-player");
			Config mainCfg = makeProfileConfig(mainProfile);
			String sha = "2".repeat(64);
			BMSModel model = makeHashModel(sha);

			try (PlayDataAccessor pda = new PlayDataAccessor(mainCfg)) {
				// Play 1: MANUAL sets initial best for clear(5), EX(1000=500*2), minbp(20), combo(50)
				ScoreData p1 = makeScore(sha, 0, 5, 500, 0, 20, 50, 100);
				p1.setArrangementSource("MANUAL");
				p1.setArrangementPattern(new int[][] { { 6, 5, 4, 3, 2, 1, 0 } });
				check(pda.tryWriteScoreData(p1, model, 0, true), "Play 1 MANUAL write succeeds");

				BestMetricSources b1 = pda.readBestProvenance(model, 0);
				check(b1 != null, "Play 1 best provenance recorded");
				checkEq("MANUAL", b1.clearSource(), "Play 1 clearSource=MANUAL");
				checkEq("MANUAL", b1.exscoreSource(), "Play 1 exscoreSource=MANUAL");
				checkEq("MANUAL", b1.minbpSource(), "Play 1 minbpSource=MANUAL");
				checkEq("MANUAL", b1.maxcomboSource(), "Play 1 maxcomboSource=MANUAL");

				AttemptProvenance a1 = pda.readLatestAttemptProvenance(sha, 0);
				check(a1 != null && a1.logRowId() > 0, "Play 1 attempt provenance rowid recorded");
				checkEq("MANUAL", a1.source(), "Play 1 attempt source=MANUAL");
				checkEq("7654321", a1.pattern(), "Play 1 attempt pattern=7654321");

				// Play 2: STANDARD improves clear(6), minbp(10), combo(80) — does NOT beat EX(900 < 1000)!
				ScoreData p2 = makeScore(sha, 0, 6, 450, 0, 10, 80, 100);
				p2.setArrangementSource("STANDARD");
				p2.setArrangementPattern(null);
				check(pda.tryWriteScoreData(p2, model, 0, true), "Play 2 STANDARD write succeeds");

				BestMetricSources b2 = pda.readBestProvenance(model, 0);
				check(b2 != null, "Play 2 best provenance present");
				checkEq("STANDARD", b2.clearSource(), "Play 2 clearSource updated to STANDARD");
				checkEq("MANUAL", b2.exscoreSource(), "Play 2 exscoreSource stays MANUAL (not improved!)");
				checkEq("STANDARD", b2.minbpSource(), "Play 2 minbpSource updated to STANDARD");
				checkEq("STANDARD", b2.maxcomboSource(), "Play 2 maxcomboSource updated to STANDARD");

				AttemptProvenance a2 = pda.readLatestAttemptProvenance(sha, 0);
				check(a2 != null && a2.logRowId() > a1.logRowId(), "Play 2 attempt has newer rowid");
				checkEq("STANDARD", a2.source(), "Play 2 attempt source=STANDARD");

				// Play 3: Unmarked (source=null) worse attempt -> readLatestAttemptProvenance MUST return null (no fallback!)
				ScoreData p3 = makeScore(sha, 0, 1, 100, 0, 50, 10, 100);
				p3.setArrangementSource(null);
				check(pda.tryWriteScoreData(p3, model, 0, true), "Play 3 unmarked write succeeds");
				check(pda.readLatestAttemptProvenance(sha, 0) == null,
						"unmarked latest attempt returns null (does NOT fall back to previous STANDARD row!)");
				// Best provenance must remain untouched since nothing improved
				BestMetricSources b3 = pda.readBestProvenance(model, 0);
				checkEq(b2, b3, "unmarked non-improving attempt leaves best provenance untouched");

				// Play 4: Unmarked new EX best (1200 > 1000) clears ONLY exscoreSource, keeping clear/minbp/combo!
				ScoreData p4 = makeScore(sha, 0, 1, 600, 0, 50, 10, 100);
				p4.setArrangementSource(null);
				check(pda.tryWriteScoreData(p4, model, 0, true), "Play 4 unmarked EX best succeeds");
				BestMetricSources b4 = pda.readBestProvenance(model, 0);
				check(b4 != null, "Play 4 best provenance row still exists for remaining 3 metrics");
				check(b4.exscoreSource() == null, "Play 4 unmarked EX best clears exscoreSource to null");
				checkEq("STANDARD", b4.clearSource(), "Play 4 clearSource preserved");
				checkEq("STANDARD", b4.minbpSource(), "Play 4 minbpSource preserved");
				checkEq("STANDARD", b4.maxcomboSource(), "Play 4 maxcomboSource preserved");

				// Play 5: deleteScoreData synchronously removes score_provenance row
				pda.deleteScoreData(model, 0);
				check(pda.readScoreData(model, 0) == null, "deleteScoreData removes score row");
				check(pda.readBestProvenance(model, 0) == null, "deleteScoreData synchronously deletes score_provenance row");
			}
			Path mainScoreDb = mainProfile.resolve("player1").resolve("score.db");
			checkEq(0L, sqliteQueryLong(mainScoreDb, "SELECT COUNT(*) FROM score_provenance WHERE sha256 = ?", sha),
					"score_provenance row physically deleted after deleteScoreData");

			// 3D. Forced SQLite BEFORE INSERT / BEFORE UPDATE abort trigger rollback — BEATORAJA score.db!
			Path trigProfile = tempDir.resolve("trig-player");
			Config trigCfg = makeProfileConfig(trigProfile);
			String shaTrig = "3".repeat(64);
			BMSModel trigModel = makeHashModel(shaTrig);
			Path trigPlayerDir = trigProfile.resolve("player1");
			Path trigScoreDb = trigPlayerDir.resolve("score.db");
			Path trigScoreLogDb = trigPlayerDir.resolve("scorelog.db");
			Path trigScoreDataLogDb = trigPlayerDir.resolve("scoredatalog.db");

			// Seed initial score + score_provenance row
			int playcountBefore;
			long scoreLogRowsBefore;
			long dataLogRowsBefore;
			try (PlayDataAccessor pda = new PlayDataAccessor(trigCfg)) {
				ScoreData seed = makeScore(shaTrig, 0, 5, 300, 0, 15, 40, 100);
				seed.setArrangementSource("STANDARD");
				check(pda.tryWriteScoreData(seed, trigModel, 0, true), "seed write before trigger succeeds");
				PlayerData pd = pda.readPlayerData();
				playcountBefore = pd != null ? (int) pd.getPlaycount() : 0;
			}
			scoreLogRowsBefore = sqliteQueryLong(trigScoreLogDb, "SELECT COUNT(*) FROM scorelog", null);
			dataLogRowsBefore = sqliteQueryLong(trigScoreDataLogDb, "SELECT COUNT(*) FROM scoredatalog", null);

			// Install BEFORE INSERT and BEFORE UPDATE abort triggers on score_provenance!
			installAbortTriggers(trigScoreDb, "score_provenance");

			try (PlayDataAccessor pda = new PlayDataAccessor(trigCfg)) {
				ScoreData improved = makeScore(shaTrig, 0, 6, 450, 0, 5, 90, 100);
				improved.setArrangementSource("MANUAL");
				improved.setArrangementPattern(new int[][] { { 6, 5, 4, 3, 2, 1, 0 } });
				check(!pda.tryWriteScoreData(improved, trigModel, 0, true),
						"BEATORAJA tryWriteScoreData returns false when score_provenance trigger aborts");

				ScoreData after = pda.readScoreData(trigModel, 0);
				check(after != null, "previous score row still present after rollback");
				checkEq(600, after.getExscore(), "score.db EX rolled back to pre-failure 600");
				checkEq(5, after.getClear(), "score.db clear rolled back to pre-failure 5");
				checkEq(1, after.getPlaycount(), "score.db playcount rolled back to 1");
				PlayerData pdAfter = pda.readPlayerData();
				checkEq(playcountBefore, (int) pdAfter.getPlaycount(), "player table playcount unchanged on rollback");
			}
			checkEq(scoreLogRowsBefore, sqliteQueryLong(trigScoreLogDb, "SELECT COUNT(*) FROM scorelog", null),
					"scorelog.db unchanged on provenance abort rollback");
			checkEq(dataLogRowsBefore, sqliteQueryLong(trigScoreDataLogDb, "SELECT COUNT(*) FROM scoredatalog", null),
					"scoredatalog.db unchanged on provenance abort rollback");

			// 3E. Forced SQLite BEFORE INSERT / BEFORE UPDATE abort trigger rollback — LR2 RuleScoreStore (score_lr2.db)!
			Path lr2Profile = tempDir.resolve("lr2-player");
			Config lr2Cfg = makeProfileConfig(lr2Profile);
			String shaLr2 = "4".repeat(64);
			Path lr2Dir = lr2Profile.resolve("player1");
			Path lr2ScoreDb = lr2Dir.resolve("score_lr2.db");
			Path lr2ScoreLogDb = lr2Dir.resolve("scorelog_lr2.db");
			Path lr2ScoreDataLogDb = lr2Dir.resolve("scoredatalog_lr2.db");

			try (PlayDataAccessor pda = new PlayDataAccessor(lr2Cfg)) {
				ScoreData lr2SeedMeta = makeScore(shaLr2, 0, 5, 250, 0, 10, 50, 100);
				lr2SeedMeta.setArrangementSource("MANUAL");
				lr2SeedMeta.setArrangementPattern(new int[][] { { 1, 0, 2, 3, 4, 5, 6 } });
				PlayDataAccessor.ScoreAttempt seedAttempt = makeLr2Attempt(shaLr2, 0, 5, 250, 10, 50, 100, lr2SeedMeta);
				check(pda.tryWriteRuleAttempt(SecondaryScoringRule.LR2, seedAttempt, true),
						"LR2 seed attempt succeeds");
				BestMetricSources lr2Prov = pda.readRuleBestProvenance(SecondaryScoringRule.LR2, shaLr2, 0);
				check(lr2Prov != null && "MANUAL".equals(lr2Prov.exscoreSource()),
						"LR2 score_provenance populated on initial write");
			}
			long lr2LogBefore = sqliteQueryLong(lr2ScoreLogDb, "SELECT COUNT(*) FROM scorelog", null);
			long lr2DataLogBefore = sqliteQueryLong(lr2ScoreDataLogDb, "SELECT COUNT(*) FROM scoredatalog", null);

			installAbortTriggers(lr2ScoreDb, "score_provenance");

			try (PlayDataAccessor pda = new PlayDataAccessor(lr2Cfg)) {
				ScoreData lr2ImpMeta = makeScore(shaLr2, 0, 6, 480, 0, 2, 95, 100);
				lr2ImpMeta.setArrangementSource("STANDARD");
				PlayDataAccessor.ScoreAttempt impAttempt = makeLr2Attempt(shaLr2, 0, 6, 480, 2, 95, 100, lr2ImpMeta);
				check(!pda.tryWriteRuleAttempt(SecondaryScoringRule.LR2, impAttempt, true),
						"LR2 tryWriteRuleAttempt returns false when score_provenance trigger aborts");
				ScoreData lr2BestAfter = pda.readLunaticRave2Best(shaLr2, 0);
				check(lr2BestAfter != null, "LR2 previous best intact after rollback");
				checkEq(500, lr2BestAfter.getExscore(), "LR2 score_lr2.db EX rolled back to pre-failure 500");
				checkEq(5, lr2BestAfter.getClear(), "LR2 score_lr2.db clear rolled back to pre-failure 5");
			}
			checkEq(lr2LogBefore, sqliteQueryLong(lr2ScoreLogDb, "SELECT COUNT(*) FROM scorelog", null),
					"scorelog_lr2.db unchanged on LR2 provenance abort rollback");
			checkEq(lr2DataLogBefore, sqliteQueryLong(lr2ScoreDataLogDb, "SELECT COUNT(*) FROM scoredatalog", null),
					"scoredatalog_lr2.db unchanged on LR2 provenance abort rollback");

			passedSections++;
		} finally {
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 4: ReplayData, Training Speed/Judge, #RANDOM/Retry, & IR Gate / Retry Retention
	// ============================================================================================

	private static void testSection4ReplayDataTrainingSpeedJudgeAndIrGates() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7b1-sec4-");
		try {
			// 4A. ReplayData deep-copy, JSON roundtrip, and validate() sanitization
			int[][] dpPat = new int[][] { { 6, 5, 4, 3, 2, 1, 0 }, { 1, 2, 3, 4, 5, 6, 0 } };
			String[] dpModes = new String[] { "MANUAL_FIXED", "CONSTRAINED_RANDOM" };
			int[][] patClone = ReplayData.copyLanePattern(dpPat);
			String[] modesClone = ReplayData.copyArrangementModes(dpModes);
			dpPat[0][0] = 0;
			dpModes[0] = "MUTATED";
			checkEq(6, patClone[0][0], "ReplayData.copyLanePattern deep-clones inner arrays");
			checkEq("MANUAL_FIXED", modesClone[0], "ReplayData.copyArrangementModes clones array");

			bms.player.beatoraja.input.KeyInputLog[] sampleKeylog = new bms.player.beatoraja.input.KeyInputLog[] {
					new bms.player.beatoraja.input.KeyInputLog(1000L, 0, true) };
			ReplayData rdValid = new ReplayData();
			rdValid.keylog = sampleKeylog;
			rdValid.arrangementMode = "CONSTRAINED_RANDOM";
			rdValid.arrangementModes = new String[] { "MANUAL_FIXED", "CONSTRAINED_RANDOM" };
			rdValid.fixedLanePattern = new int[][] { { 6, 5, 4, 3, 2, 1, 0 }, { 1, 2, 3, 4, 5, 6, 0 } };
			rdValid.fixedLaneIncludeScratch = true;
			Json json = new Json();
			ReplayData rdRound = json.fromJson(ReplayData.class, json.toJson(rdValid));
			check(rdRound.validate(), "valid ReplayData validates cleanly");
			checkEq("CONSTRAINED_RANDOM", rdRound.arrangementMode, "ReplayData.arrangementMode roundtrip");
			check(rdRound.arrangementModes != null && rdRound.arrangementModes.length == 2
					&& "MANUAL_FIXED".equals(rdRound.arrangementModes[0])
					&& "CONSTRAINED_RANDOM".equals(rdRound.arrangementModes[1]),
					"ReplayData.arrangementModes roundtrip");
			checkArrayEq(new int[] { 6, 5, 4, 3, 2, 1, 0 }, rdRound.fixedLanePattern[0], "ReplayData.fixedLanePattern[0]");
			check(rdRound.fixedLaneIncludeScratch, "ReplayData.fixedLaneIncludeScratch roundtrip");

			// Malformed fixedLanePattern -> sanitized to null (and arrangementModes also cleared)
			ReplayData rdMalformed = new ReplayData();
			rdMalformed.keylog = sampleKeylog;
			rdMalformed.arrangementMode = "MANUAL_FIXED";
			rdMalformed.arrangementModes = new String[] { "MANUAL_FIXED" };
			rdMalformed.fixedLanePattern = new int[][] { { 0, 0, 2, 3, 4, 5, 6 } }; // duplicate 0
			check(rdMalformed.validate(), "malformed fixedLanePattern sanitized without failing validate()");
			check(rdMalformed.fixedLanePattern == null, "malformed fixedLanePattern nulled out");
			check(rdMalformed.arrangementModes == null, "arrangementModes cleared when fixedLanePattern invalid");

			// Unknown arrangementModes entries normalized to null
			ReplayData rdUnknownMode = new ReplayData();
			rdUnknownMode.keylog = sampleKeylog;
			rdUnknownMode.fixedLanePattern = new int[][] { { 0, 1, 2, 3, 4, 5, 6 } };
			rdUnknownMode.arrangementModes = new String[] { "BOGUS_MODE" };
			check(rdUnknownMode.validate(), "unknown arrangementModes sanitized");
			check(rdUnknownMode.arrangementModes == null, "all-unknown arrangementModes array nulled out");

			// Legacy ReplayData missing all new fields untouched
			ReplayData rdLegacy = json.fromJson(ReplayData.class, "{keylog:[{time:1000,keycode:0,pressed:true}]}");
			check(rdLegacy.validate(), "legacy ReplayData validates");
			check(rdLegacy.arrangementMode == null && rdLegacy.arrangementModes == null
					&& rdLegacy.fixedLanePattern == null && !rdLegacy.fixedLaneIncludeScratch,
					"legacy ReplayData stays null/false");

			// 4B. Training speed non-compounding (75% -> reload -> 100%: 6000 -> 8000 -> 6000ms) & training judge isolation
			Path bmeFile = tempDir.resolve("training_speed.bme");
			Files.writeString(bmeFile,
					"#PLAYER 1\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 a.wav\n"
							+ "#00311:01\n"); // measure 3 at 120 BPM (2000ms/measure) = 6000ms!
			PlayerConfig trainPc = new PlayerConfig();
			trainPc.setCustomJudge(false);
			trainPc.setKeyJudgeWindowRatePerfectGreat(100);
			Config appCfg = makeProfileConfig(tempDir.resolve("speed-profile"));
			PlayerResource speedRes = allocate(PlayerResource.class);
			set(speedRes, PlayerResource.class, "config", appCfg);
			set(speedRes, PlayerResource.class, "pconfig", trainPc);
			set(speedRes, PlayerResource.class, "courseReplay", new com.badlogic.gdx.utils.Array<ReplayData>());
			set(speedRes, PlayerResource.class, "coursegauge", new com.badlogic.gdx.utils.Array<FloatArray[]>());
			BMSModel loadedModel = speedRes.loadBMSModel(bmeFile, 0);
			check(loadedModel != null, "load temp .bme via PlayerResource.loadBMSModel");
			set(speedRes, PlayerResource.class, "model", loadedModel);
			int origJudgeRank = speedRes.getBMSModel().getJudgerank();
			checkEq(6000L, firstNoteMillis(speedRes.getBMSModel()), "initial note timestamp is 6000ms");
			checkEq(75, origJudgeRank, "initial validated chart judgerank for #RANK 2 is 75");

			// Apply 75% training speed & training judge rank 25 (matching BMSPlayer PLAY branch)
			BMSModelUtils.changeFrequency(speedRes.getBMSModel(), 0.75f);
			speedRes.getBMSModel().setJudgerank(25);
			checkEq(8000L, firstNoteMillis(speedRes.getBMSModel()), "75% training speed scales 6000ms -> 8000ms");
			checkEq(25, speedRes.getBMSModel().getJudgerank(), "training judge overrides model judgerank to 25");
			check(!trainPc.isCustomJudge() && trainPc.getKeyJudgeWindowRatePerfectGreat() == 100,
					"training judge leaves PlayerConfig judge settings untouched");

			// Reload fresh (QuickRetry back to 100%) -> exact 6000ms, never compounded!
			speedRes.reloadBMSFile();
			checkEq(6000L, firstNoteMillis(speedRes.getBMSModel()),
					"reloadBMSFile restores exact 6000ms (zero 75%->100% speed compounding!)");
			checkEq(origJudgeRank, speedRes.getBMSModel().getJudgerank(),
					"reloadBMSFile restores chart judgerank " + origJudgeRank);

			// 4C. MusicResult.shouldSendIRScore, updateScoreDatabase training gate, & IRSendStatus snapshot retention
			Path irProfile = tempDir.resolve("ir-profile");
			Config irCfg = makeProfileConfig(irProfile);
			PlayerConfig irPc = new PlayerConfig();
			String shaIr = "5".repeat(64);
			BMSModel irModel = makeHashModel(shaIr);

			try (PlayDataAccessor pda = new PlayDataAccessor(irCfg)) {
				MainController main = allocate(MainController.class);
				set(main, MainController.class, "config", irCfg);
				set(main, MainController.class, "playdata", pda);
				bms.player.beatoraja.SystemSoundManager noopSound = allocate(bms.player.beatoraja.SystemSoundManager.class);
				set(noopSound, bms.player.beatoraja.SystemSoundManager.class, "soundmap", new com.badlogic.gdx.utils.ObjectMap<>());
				set(main, MainController.class, "sound", noopSound);
				set(main, MainController.class, "ircache", new bms.player.beatoraja.ir.RankingDataCache());

				PlayerResource mrRes = allocate(PlayerResource.class);
				set(mrRes, PlayerResource.class, "config", irCfg);
				set(mrRes, PlayerResource.class, "pconfig", irPc);
				set(mrRes, PlayerResource.class, "model", irModel);
				set(mrRes, PlayerResource.class, "mode", BMSPlayerMode.PLAY);
				set(mrRes, PlayerResource.class, "updateScore", true);
				set(mrRes, PlayerResource.class, "updateCourseScore", true);
				set(mrRes, PlayerResource.class, "courseReplay", new com.badlogic.gdx.utils.Array<ReplayData>());
				set(mrRes, PlayerResource.class, "coursegauge", new com.badlogic.gdx.utils.Array<FloatArray[]>());
				set(mrRes, PlayerResource.class, "courseLocalScoreEligible", true);
				set(mrRes, PlayerResource.class, "courseAutoReplayEligible", true);
				set(mrRes, PlayerResource.class, "courseIrUploadEligible", true);
				set(mrRes, PlayerResource.class, "playProvenance", PlayProvenance.standard());
				set(main, MainController.class, "resource", mrRes);

				MusicResult mr = allocate(MusicResult.class);
				set(mr, MainState.class, "main", main);
				set(mr, MainState.class, "resource", mrRes);
				set(mr, MainState.class, "timer", new TimerManager());
				set(mr, MainState.class, "score", new bms.player.beatoraja.ScoreDataProperty());
				set(mr, bms.player.beatoraja.result.AbstractResult.class, "timingDistribution",
						new bms.player.beatoraja.result.AbstractResult.TimingDistribution(150));

				ScoreData newScore = makeScore(shaIr, 0, 5, 400, 0, 5, 80, 100);
				ScoreData oldScore = makeScore(shaIr, 0, 1, 100, 0, 20, 20, 100);
				Object irSelection = newIrScoreSelection(newScore, oldScore, true);

				// STANDARD -> true
				mrRes.recordStageProvenance(PlayProvenance.standard());
				check(invokeShouldSendIRScore(mr, irSelection, IRConfig.IR_SEND_ALWAYS),
						"MusicResult.shouldSendIRScore: STANDARD -> true");

				// MANUAL_FIXED ALLOW_IR -> true
				RandomTrainerConfig allowCfg = new RandomTrainerConfig();
				allowCfg.setManualIrPolicy(ManualIrPolicy.ALLOW_IR);
				mrRes.recordStageProvenance(PlayProvenance.resolve(allowCfg, true, false, false, 0, false, false,
						new int[][] { { 6, 5, 4, 3, 2, 1, 0 } }));
				check(invokeShouldSendIRScore(mr, irSelection, IRConfig.IR_SEND_ALWAYS),
						"MusicResult.shouldSendIRScore: MANUAL(ALLOW_IR) -> true");

				// MANUAL_FIXED BLOCK_IR -> false
				RandomTrainerConfig blockCfg = new RandomTrainerConfig();
				blockCfg.setManualIrPolicy(ManualIrPolicy.BLOCK_IR);
				mrRes.recordStageProvenance(PlayProvenance.resolve(blockCfg, true, false, false, 0, false, false,
						new int[][] { { 6, 5, 4, 3, 2, 1, 0 } }));
				check(!invokeShouldSendIRScore(mr, irSelection, IRConfig.IR_SEND_ALWAYS),
						"MusicResult.shouldSendIRScore: MANUAL(BLOCK_IR) -> false");

				// TRAINING -> false
				PlayProvenance trainingProv = PlayProvenance.resolve(allowCfg, false, false, false, 0, true, false, null);
				mrRes.recordStageProvenance(trainingProv);
				check(!invokeShouldSendIRScore(mr, irSelection, IRConfig.IR_SEND_ALWAYS),
						"MusicResult.shouldSendIRScore: TRAINING -> false");

				// Course intersection: stage 1 MANUAL(BLOCK_IR) taints courseIrUploadEligible=false;
				// stage 2 STANDARD (irUploadEligible=true) MUST STILL return false!
				mrRes.setCourseBMSModels(new BMSModel[] { irModel, irModel });
				mrRes.recordStageProvenance(PlayProvenance.resolve(blockCfg, true, false, false, 0, false, false,
						new int[][] { { 6, 5, 4, 3, 2, 1, 0 } }));
				mrRes.recordStageProvenance(PlayProvenance.standard());
				check(mrRes.getPlayProvenance().irUploadEligible() && !mrRes.isCourseIrUploadEligible(),
						"stage 2 STANDARD has stage IR=true but course IR=false");
				check(!invokeShouldSendIRScore(mr, irSelection, IRConfig.IR_SEND_ALWAYS),
						"MusicResult.shouldSendIRScore intersects courseIrUploadEligible -> false");
				set(mrRes, PlayerResource.class, "course", null);

				// updateScore=false blocks IR even on STANDARD
				mrRes.setUpdateScore(false);
				mrRes.recordStageProvenance(PlayProvenance.standard());
				check(!invokeShouldSendIRScore(mr, irSelection, IRConfig.IR_SEND_ALWAYS),
						"MusicResult.shouldSendIRScore: updateScore=false -> false");
				mrRes.setUpdateScore(true);

				// MusicResult.updateScoreDatabase() skips ALL formal writes when localScoreEligible == false (TRAINING)
				mrRes.setScoreData(newScore);
				mrRes.recordStageProvenance(trainingProv);
				Method updateScoreDb = MusicResult.class.getDeclaredMethod("updateScoreDatabase");
				updateScoreDb.setAccessible(true);
				updateScoreDb.invoke(mr);
				check(pda.readScoreData(irModel, 0) == null,
						"MusicResult.updateScoreDatabase skips formal score.db write in TRAINING mode");
				checkEq(0L, pda.readPlayerData().getPlaycount(),
						"MusicResult.updateScoreDatabase leaves player playcount at 0 in TRAINING mode");

				// Queued IRSendStatus snapshot retention & retry across a subsequent TRAINING play!
				List<IRScoreData> sentScores = Collections.synchronizedList(new ArrayList<>());
				AtomicInteger sendAttempts = new AtomicInteger(0);
				IRConnection stubIr = (IRConnection) Proxy.newProxyInstance(
						IRConnection.class.getClassLoader(),
						new Class<?>[] { IRConnection.class },
						(proxy, method, args) -> {
							if ("sendPlayData".equals(method.getName())) {
								int attempt = sendAttempts.incrementAndGet();
								IRScoreData payload = (IRScoreData) args[1];
								sentScores.add(payload);
								boolean ok = attempt >= 2; // fail attempt 1, succeed attempt 2!
								return new IRResponse<Object>() {
									@Override public boolean isSucceeded() { return ok; }
									@Override public String getMessage() { return ok ? "ok" : "transient failure"; }
									@Override public Object getData() { return null; }
								};
							}
							if ("getPlayData".equals(method.getName())) {
								return new IRResponse<IRScoreData[]>() {
									@Override public boolean isSucceeded() { return false; }
									@Override public String getMessage() { return "skip"; }
									@Override public IRScoreData[] getData() { return new IRScoreData[0]; }
								};
							}
							return null;
						});
				IRConfig ircfg = new IRConfig();
				ircfg.setIrsend(IRConfig.IR_SEND_ALWAYS);
				IRStatus irStatus = new IRStatus(ircfg, stubIr, new IRPlayerData("p1", "Tester", ""));
				set(main, MainController.class, "ir", new IRStatus[] { irStatus });
				irCfg.setIrSendCount(3);

				// First, enqueue an IRSendStatus with a defensive copy (matching MusicResult.prepare line 401)
				ScoreData queuedSource = makeScore(shaIr, 0, 6, 450, 0, 2, 99, 100);
				ScoreData snapshotCopy = queuedSource.copy();
				// Mutate original AFTER snapshot — queued IRSendStatus must send original 900 EX, NOT mutated 0!
				queuedSource.setEpg(0);
				Class<?> irSendCls = Class.forName("bms.player.beatoraja.result.MusicResult$IRSendStatus");
				var irSendCtor = irSendCls.getDeclaredConstructor(IRConnection.class, IRChartData.class, ScoreData.class);
				irSendCtor.setAccessible(true);
				SongData chartSong = new SongData(irModel, false);
				IRChartData irChart = new IRChartData(chartSong, 0);
				Object queuedEntry = irSendCtor.newInstance(stubIr, irChart, snapshotCopy);
				Method sendMethod = irSendCls.getDeclaredMethod("send");
				sendMethod.setAccessible(true);
				check(!(Boolean) sendMethod.invoke(queuedEntry), "first IR send fails transiently (retained for retry)");
				checkEq(1, sendAttempts.get(), "attempt 1 executed");

				// Place retained entry into MusicResult.irSendStatus, then run MusicResult.prepare() for a TRAINING play!
				List<Object> queueList = new java.util.concurrent.CopyOnWriteArrayList<>();
				set(mr, MusicResult.class, "irSendStatus", queueList);
				queueList.add(queuedEntry);
				set(mr, MusicResult.class, "resultChart", irChart);
				set(mr, bms.player.beatoraja.result.AbstractResult.class, "oldscore", oldScore);

				// Current play is TRAINING with a totally different EX score (200) -> must NOT be enqueued!
				ScoreData trainScore = makeScore(shaIr, 0, 5, 100, 0, 0, 50, 100);
				mrRes.setScoreData(trainScore);
				mrRes.recordStageProvenance(trainingProv);
				GrooveGauge dummyGauge = GrooveGauge.create(irModel, GrooveGauge.NORMAL, mrRes);
				FloatArray histArr = new FloatArray();
				histArr.add(80f);
				FloatArray[] gauges = new FloatArray[9];
				Arrays.fill(gauges, histArr);
				mrRes.setGrooveGauge(dummyGauge);
				mrRes.setGauge(gauges);

				mr.prepare();
				waitForIrFinished(mr, MusicResult.class);
				checkEq(2, sendAttempts.get(),
						"queued IRSendStatus retried during subsequent TRAINING play (and training score NOT enqueued!)");
				checkEq(900, sentScores.get(1).getExscore(),
						"retried IRSendStatus sent immutable snapshot EX=900 (unaffected by source mutation or training score)");
				check(queueList.isEmpty(), "succeeded IRSendStatus removed from queue");

				// 4D. CourseResult 3-way gate: courseLocalScoreEligible=false skips DB write; courseIrUploadEligible=false skips IR
				CourseResult cr = allocate(CourseResult.class);
				set(cr, MainState.class, "main", main);
				set(cr, MainState.class, "resource", mrRes);
				set(cr, MainState.class, "timer", new TimerManager());
				set(cr, MainState.class, "score", new bms.player.beatoraja.ScoreDataProperty());
				set(cr, bms.player.beatoraja.result.AbstractResult.class, "timingDistribution",
						new bms.player.beatoraja.result.AbstractResult.TimingDistribution(150));
				set(cr, bms.player.beatoraja.result.AbstractResult.class, "oldscore", oldScore);
				set(cr, CourseResult.class, "irSendStatus", new java.util.concurrent.CopyOnWriteArrayList<>());

				CourseData courseData = new CourseData();
				courseData.setName("TestDan");
				courseData.setRelease(true);
				courseData.setConstraint(new CourseData.CourseDataConstraint[0]);
				mrRes.setCourseData(courseData);
				mrRes.setCourseBMSModels(new BMSModel[] { irModel, irModel });
				ScoreData courseScore = makeScore(shaIr + shaIr, 0, 5, 700, 0, 3, 150, 200);
				mrRes.setCourseScoreData(courseScore);
				// Taint course with TRAINING (local=false, autoReplay=false, ir=false)
				mrRes.recordStageProvenance(trainingProv);
				check(!mrRes.isCourseLocalScoreEligible() && !mrRes.isCourseIrUploadEligible(),
						"course tainted by TRAINING");

				Method crUpdateDb = CourseResult.class.getDeclaredMethod("updateScoreDatabase");
				crUpdateDb.setAccessible(true);
				crUpdateDb.invoke(cr);
				check(pda.readScoreData(new BMSModel[] { irModel, irModel }, 0, 0, new CourseData.CourseDataConstraint[0]) == null,
						"CourseResult.updateScoreDatabase skips DB write when courseLocalScoreEligible=false");

				// Taint course with MANUAL(BLOCK_IR) -> courseIrUploadEligible=false -> CourseResult.prepare enqueues 0 IR sends
				mrRes.setCourseBMSModels(new BMSModel[] { irModel, irModel });
				mrRes.recordStageProvenance(PlayProvenance.resolve(blockCfg, true, false, false, 0, false, false,
						new int[][] { { 6, 5, 4, 3, 2, 1, 0 } }));
				int attemptsBeforeCourse = sendAttempts.get();
				cr.prepare();
				waitForIrFinished(cr, CourseResult.class);
				checkEq(attemptsBeforeCourse, sendAttempts.get(),
						"CourseResult.prepare sends 0 IR requests when courseIrUploadEligible=false");
			}

			passedSections++;
		} finally {
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 5: Dan/Course Constraint Integrity (CLASS / MIRROR, option-slot isolation, config safety)
	// ============================================================================================

	private static void testSection5DanCourseConstraintIntegrity() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7b1-sec5-");
		try {
			int[] id7 = new int[] { 0, 1, 2, 3, 4, 5, 6 };
			int[] mir7 = new int[] { 6, 5, 4, 3, 2, 1, 0 };
			int[] custom7 = new int[] { 1, 0, 2, 3, 4, 5, 6 };
			int[] id7Scr = new int[] { 0, 1, 2, 3, 4, 5, 6, 7 };
			int[] mir7Scr = new int[] { 7, 6, 5, 4, 3, 2, 1, 0 };

			FixedLaneShuffleModifier fId1P = new FixedLaneShuffleModifier(0, false, id7);
			FixedLaneShuffleModifier fMir1P = new FixedLaneShuffleModifier(0, false, mir7);
			FixedLaneShuffleModifier fCustom1P = new FixedLaneShuffleModifier(0, false, custom7);
			FixedLaneShuffleModifier fIdScr1P = new FixedLaneShuffleModifier(0, true, id7Scr);
			FixedLaneShuffleModifier fMirScr1P = new FixedLaneShuffleModifier(0, true, mir7Scr);

			FixedLaneShuffleModifier fId2P = new FixedLaneShuffleModifier(1, false, id7);
			FixedLaneShuffleModifier fMir2P = new FixedLaneShuffleModifier(1, false, mir7);
			FixedLaneShuffleModifier fCustom2P = new FixedLaneShuffleModifier(1, false, custom7);
			FixedLaneShuffleModifier fIdScr2P = new FixedLaneShuffleModifier(1, true, id7Scr);

			// 5A. BMSPlayer.isCourseArrangementPermissible across SP (BEAT_7K) and DP (BEAT_14K)
			// CLASS — SP: allows ONLY non-scratch identity/NORMAL
			check(BMSPlayer.isCourseArrangementPermissible(true, false, Mode.BEAT_7K, null, 0, null, 0, 0),
					"CLASS SP: native NORMAL allowed");
			check(BMSPlayer.isCourseArrangementPermissible(true, false, Mode.BEAT_7K, fId1P, 0, null, 0, 0),
					"CLASS SP: non-scratch fixed identity allowed");
			check(!BMSPlayer.isCourseArrangementPermissible(true, false, Mode.BEAT_7K, null, 1, null, 0, 0),
					"CLASS SP: native MIRROR rejected");
			check(!BMSPlayer.isCourseArrangementPermissible(true, false, Mode.BEAT_7K, null, 2, null, 0, 0),
					"CLASS SP: native RANDOM rejected");
			check(!BMSPlayer.isCourseArrangementPermissible(true, false, Mode.BEAT_7K, fMir1P, 0, null, 0, 0),
					"CLASS SP: fixed MIRROR rejected");
			check(!BMSPlayer.isCourseArrangementPermissible(true, false, Mode.BEAT_7K, fCustom1P, 0, null, 0, 0),
					"CLASS SP: fixed custom perm rejected");
			check(!BMSPlayer.isCourseArrangementPermissible(true, false, Mode.BEAT_7K, fIdScr1P, 0, null, 0, 0),
					"CLASS SP: scratch-modified identity rejected");

			// CLASS — DP: allows ONLY (NORMAL, NORMAL, doubleOption==0); rejects flip/mirror/custom/scratch/asymmetric
			check(BMSPlayer.isCourseArrangementPermissible(true, false, Mode.BEAT_14K, null, 0, null, 0, 0),
					"CLASS DP: native (NORMAL, NORMAL, 0) allowed");
			check(BMSPlayer.isCourseArrangementPermissible(true, false, Mode.BEAT_14K, fId1P, 0, fId2P, 0, 0),
					"CLASS DP: fixed non-scratch (ID, ID, 0) allowed");
			check(!BMSPlayer.isCourseArrangementPermissible(true, false, Mode.BEAT_14K, null, 0, null, 0, 1),
					"CLASS DP: FLIP (doubleOption=1) rejected");
			check(!BMSPlayer.isCourseArrangementPermissible(true, false, Mode.BEAT_14K, fCustom1P, 0, null, 0, 0),
					"CLASS DP: asymmetric 1P=custom + 2P=native NORMAL rejected");
			check(!BMSPlayer.isCourseArrangementPermissible(true, false, Mode.BEAT_14K, null, 0, fCustom2P, 0, 0),
					"CLASS DP: asymmetric 1P=native NORMAL + 2P=custom rejected");
			check(!BMSPlayer.isCourseArrangementPermissible(true, false, Mode.BEAT_14K, fId1P, 0, fIdScr2P, 0, 0),
					"CLASS DP: scratch-modified 2P identity rejected");
			check(!BMSPlayer.isCourseArrangementPermissible(true, false, Mode.BEAT_14K, fMir1P, 0, fMir2P, 0, 1),
					"CLASS DP: MIRROR+FLIP rejected under CLASS");

			// MIRROR — SP: allows NORMAL or non-scratch MIRROR; rejects custom & scratch-modified
			check(BMSPlayer.isCourseArrangementPermissible(false, true, Mode.BEAT_7K, null, 0, null, 0, 0),
					"MIRROR SP: native NORMAL allowed");
			check(BMSPlayer.isCourseArrangementPermissible(false, true, Mode.BEAT_7K, null, 1, null, 0, 0),
					"MIRROR SP: native MIRROR allowed");
			check(BMSPlayer.isCourseArrangementPermissible(false, true, Mode.BEAT_7K, fId1P, 0, null, 0, 0),
					"MIRROR SP: fixed non-scratch identity allowed");
			check(BMSPlayer.isCourseArrangementPermissible(false, true, Mode.BEAT_7K, fMir1P, 0, null, 0, 0),
					"MIRROR SP: fixed non-scratch mirror allowed");
			check(!BMSPlayer.isCourseArrangementPermissible(false, true, Mode.BEAT_7K, fCustom1P, 0, null, 0, 0),
					"MIRROR SP: fixed custom perm rejected");
			check(!BMSPlayer.isCourseArrangementPermissible(false, true, Mode.BEAT_7K, fMirScr1P, 0, null, 0, 0),
					"MIRROR SP: scratch-modified mirror rejected");
			check(!BMSPlayer.isCourseArrangementPermissible(false, true, Mode.BEAT_7K, null, 2, null, 0, 0),
					"MIRROR SP: native RANDOM rejected");

			// MIRROR — DP: allows ONLY (NORMAL, NORMAL, 0) OR (MIRROR, MIRROR, 1)
			check(BMSPlayer.isCourseArrangementPermissible(false, true, Mode.BEAT_14K, null, 0, null, 0, 0),
					"MIRROR DP: (NORMAL, NORMAL, 0) allowed");
			check(BMSPlayer.isCourseArrangementPermissible(false, true, Mode.BEAT_14K, null, 1, null, 1, 1),
					"MIRROR DP: native (MIRROR, MIRROR, 1) allowed");
			check(BMSPlayer.isCourseArrangementPermissible(false, true, Mode.BEAT_14K, fMir1P, 0, fMir2P, 0, 1),
					"MIRROR DP: fixed non-scratch (MIRROR, MIRROR, 1) allowed");
			check(!BMSPlayer.isCourseArrangementPermissible(false, true, Mode.BEAT_14K, fMir1P, 0, null, 0, 0),
					"MIRROR DP: asymmetric 1P=fixed MIRROR + 2P=native NORMAL rejected");
			check(!BMSPlayer.isCourseArrangementPermissible(false, true, Mode.BEAT_14K, fMir1P, 0, fMir2P, 0, 0),
					"MIRROR DP: (MIRROR, MIRROR, doubleOption=0 without FLIP) rejected");
			check(!BMSPlayer.isCourseArrangementPermissible(false, true, Mode.BEAT_14K, null, 0, null, 0, 1),
					"MIRROR DP: (NORMAL, NORMAL, FLIP=1) rejected");
			check(!BMSPlayer.isCourseArrangementPermissible(false, true, Mode.BEAT_14K, fCustom1P, 0, fMir2P, 0, 1),
					"MIRROR DP: custom 1P + mirror 2P rejected");
			check(!BMSPlayer.isCourseArrangementPermissible(false, true, Mode.BEAT_14K, fMirScr1P, 0, fMir2P, 0, 1),
					"MIRROR DP: scratch-modified mirror 1P rejected");

			// 5B. PlayProvenance.courseConstraintViolation revokes all 3 course flags & MusicResult.mergeCourseArrangementSource
			PlayerResource violRes = allocate(PlayerResource.class);
			set(violRes, PlayerResource.class, "courseReplay", new com.badlogic.gdx.utils.Array<ReplayData>());
			set(violRes, PlayerResource.class, "coursegauge", new com.badlogic.gdx.utils.Array<FloatArray[]>());
			BMSModel s1Model = makeHashModel("a1".repeat(32));
			BMSModel s2Model = makeHashModel("b2".repeat(32));
			violRes.setCourseBMSModels(new BMSModel[] { s1Model, s2Model });
			violRes.recordStageProvenance(PlayProvenance.standard());
			check(violRes.isCourseLocalScoreEligible() && violRes.isCourseAutoReplayEligible()
					&& violRes.isCourseIrUploadEligible() && !violRes.hasCourseCustomArrangement(),
					"standard stage 1 leaves all course flags eligible & customArrangement=false");

			PlayProvenance violation = PlayProvenance.courseConstraintViolation(new int[][] { custom7 });
			checkEq(Source.TRAINING, violation.source(), "courseConstraintViolation source is TRAINING");
			checkEq("courseConstraintViolated", violation.reason(), "courseConstraintViolation reason");
			check(!violation.localScoreEligible() && !violation.autoReplayEligible() && !violation.irUploadEligible(),
					"courseConstraintViolation revokes local, autoReplay, and IR");
			violRes.recordStageProvenance(violation);
			check(!violRes.isCourseLocalScoreEligible() && !violRes.isCourseAutoReplayEligible()
					&& !violRes.isCourseIrUploadEligible(),
					"recording courseConstraintViolation revokes all 3 course flags");

			// mergeCourseArrangementSource priority: CONSTRAINED > MANUAL > ASSIST > STANDARD
			checkEq("MANUAL", MusicResult.mergeCourseArrangementSource(null, "MANUAL"), "merge null + MANUAL -> MANUAL");
			checkEq("MANUAL", MusicResult.mergeCourseArrangementSource("MANUAL", "STANDARD"), "merge MANUAL + STANDARD -> MANUAL");
			checkEq("MANUAL", MusicResult.mergeCourseArrangementSource("STANDARD", "MANUAL"), "merge STANDARD + MANUAL -> MANUAL");
			checkEq("CONSTRAINED", MusicResult.mergeCourseArrangementSource("MANUAL", "CONSTRAINED"),
					"merge MANUAL + CONSTRAINED -> CONSTRAINED");
			checkEq("CONSTRAINED", MusicResult.mergeCourseArrangementSource("CONSTRAINED", "STANDARD"),
					"merge CONSTRAINED + STANDARD -> CONSTRAINED");

			// 5C. Real CourseResult.updateScoreDatabase() slot isolation (option=2 for custom vs option=0/1 for standard/mirror)
			Path courseProfile = tempDir.resolve("course-slots");
			Config courseCfg = makeProfileConfig(courseProfile);
			PlayerConfig coursePc = new PlayerConfig();
			BMSModel[] courseModels = new BMSModel[] { s1Model, s2Model };
			CourseData.CourseDataConstraint[] noConstraints = new CourseData.CourseDataConstraint[0];
			String courseHash = s1Model.getSHA256() + s2Model.getSHA256();

			try (PlayDataAccessor pda = new PlayDataAccessor(courseCfg)) {
				MainController main = allocate(MainController.class);
				set(main, MainController.class, "config", courseCfg);
				set(main, MainController.class, "playdata", pda);
				set(main, MainController.class, "ircache", new bms.player.beatoraja.ir.RankingDataCache());

				PlayerResource crRes = allocate(PlayerResource.class);
				set(crRes, PlayerResource.class, "config", courseCfg);
				set(crRes, PlayerResource.class, "pconfig", coursePc);
				set(crRes, PlayerResource.class, "mode", BMSPlayerMode.PLAY);
				set(crRes, PlayerResource.class, "updateScore", true);
				set(crRes, PlayerResource.class, "updateCourseScore", true);
				set(crRes, PlayerResource.class, "courseReplay", new com.badlogic.gdx.utils.Array<ReplayData>());
				set(crRes, PlayerResource.class, "coursegauge", new com.badlogic.gdx.utils.Array<FloatArray[]>());
				CourseData cd = new CourseData();
				cd.setName("SlotIsolationCourse");
				cd.setRelease(true);
				cd.setConstraint(noConstraints);
				crRes.setCourseData(cd);
				set(main, MainController.class, "resource", crRes);

				CourseResult cr = allocate(CourseResult.class);
				set(cr, MainState.class, "main", main);
				set(cr, MainState.class, "resource", crRes);
				set(cr, MainState.class, "timer", new TimerManager());
				set(cr, MainState.class, "score", new bms.player.beatoraja.ScoreDataProperty());
				set(cr, bms.player.beatoraja.result.AbstractResult.class, "timingDistribution",
						new bms.player.beatoraja.result.AbstractResult.TimingDistribution(150));
				set(cr, CourseResult.class, "irSendStatus", new java.util.concurrent.CopyOnWriteArrayList<>());

				// Case 1: Stage 1 MANUAL_FIXED + Stage 2 STANDARD with config.random==0 -> MUST write option=2 (NEVER slot 0!)
				coursePc.setRandom(0);
				crRes.setCourseBMSModels(courseModels);
				RandomTrainerConfig defaultRtc = new RandomTrainerConfig();
				crRes.recordStageProvenance(PlayProvenance.resolve(defaultRtc, true, false, false, 0, false, false,
						new int[][] { custom7 }));
				crRes.recordStageProvenance(PlayProvenance.standard());
				check(crRes.hasCourseCustomArrangement(),
						"hasCourseCustomArrangement stays true after Stage 1 MANUAL + Stage 2 STANDARD");

				ScoreData customCourseScore = makeScore(courseHash, 0, 5, 400, 0, 5, 100, 200);
				customCourseScore.setArrangementSource(
						MusicResult.mergeCourseArrangementSource("MANUAL", "STANDARD"));
				crRes.setCourseScoreData(customCourseScore);
				cr.updateScoreDatabase();

				check(pda.readScoreData(courseModels, 0, 0, noConstraints) == null,
						"custom-arrangement course NEVER pollutes slot 0 (Regular Dan)");
				check(pda.readScoreData(courseModels, 0, 1, noConstraints) == null,
						"custom-arrangement course NEVER pollutes slot 1 (Mirror Dan)");
				ScoreData slot2 = pda.readScoreData(courseModels, 0, 2, noConstraints);
				check(slot2 != null && slot2.getExscore() == 800,
						"custom-arrangement course writes cleanly to slot 2 (Random Dan)");

				// Case 2: Stage 1 CONSTRAINED_RANDOM + Stage 2 STANDARD with config.random==1 (MIRROR) -> MUST write option=2 (NEVER slot 1!)
				coursePc.setRandom(1);
				crRes.setCourseBMSModels(courseModels);
				crRes.recordStageProvenance(PlayProvenance.resolve(defaultRtc, false, true, false, 0, false, false,
						new int[][] { custom7 }));
				crRes.recordStageProvenance(PlayProvenance.standard());
				check(crRes.hasCourseCustomArrangement(),
						"hasCourseCustomArrangement stays true for Stage 1 CONSTRAINED + Stage 2 STANDARD");

				ScoreData constrainedCourseScore = makeScore(courseHash, 0, 6, 450, 0, 2, 120, 200);
				constrainedCourseScore.setArrangementSource(
						MusicResult.mergeCourseArrangementSource("CONSTRAINED", "STANDARD"));
				crRes.setCourseScoreData(constrainedCourseScore);
				cr.updateScoreDatabase();

				check(pda.readScoreData(courseModels, 0, 1, noConstraints) == null,
						"constrained-arrangement course with random==1 NEVER pollutes slot 1 (Mirror Dan)");
				ScoreData slot2Updated = pda.readScoreData(courseModels, 0, 2, noConstraints);
				check(slot2Updated != null && slot2Updated.getExscore() == 900,
						"constrained-arrangement course updates slot 2 (Random Dan) to EX=900");

				// Case 3: Ordinary STANDARD (random==0) writes slot 0, ordinary MIRROR (random==1) writes slot 1!
				coursePc.setRandom(0);
				crRes.setCourseBMSModels(courseModels);
				crRes.recordStageProvenance(PlayProvenance.standard());
				crRes.recordStageProvenance(PlayProvenance.standard());
				check(!crRes.hasCourseCustomArrangement(), "ordinary STANDARD course has customArrangement=false");
				crRes.setCourseScoreData(makeScore(courseHash, 0, 5, 300, 0, 10, 90, 200));
				cr.updateScoreDatabase();
				ScoreData slot0 = pda.readScoreData(courseModels, 0, 0, noConstraints);
				check(slot0 != null && slot0.getExscore() == 600, "ordinary STANDARD course writes slot 0");

				coursePc.setRandom(1);
				crRes.setCourseBMSModels(courseModels);
				crRes.recordStageProvenance(PlayProvenance.standard());
				crRes.recordStageProvenance(PlayProvenance.standard());
				crRes.setCourseScoreData(makeScore(courseHash, 0, 5, 350, 0, 8, 95, 200));
				cr.updateScoreDatabase();
				ScoreData slot1 = pda.readScoreData(courseModels, 0, 1, noConstraints);
				check(slot1 != null && slot1.getExscore() == 700, "ordinary MIRROR course writes slot 1");

				// 5D. Real headless BMSPlayer entering restricted CLASS / MIRROR course:
				//     (i) suppresses live trainer without mutating PlayerConfig.getRandomTrainer()
				//     (ii) rejects a violating chartOption by revoking all 3 course eligibility flags!
				PlayerConfig danPc = new PlayerConfig();
				danPc.setRandom(0);
				danPc.getRandomTrainer().setArrangementMode(ArrangementMode.MANUAL_FIXED);
				danPc.getRandomTrainer().setFixedLanes1P(custom7);
				danPc.getRandomTrainer().setIncludeScratch(false);

				BMSModel classStage = makeHashModel("c3".repeat(32));
				String beforeNotes = snapshotModel(classStage);
				PlayerResource danRes = allocate(PlayerResource.class);
				set(danRes, PlayerResource.class, "config", courseCfg);
				set(danRes, PlayerResource.class, "pconfig", danPc);
				set(danRes, PlayerResource.class, "model", classStage);
				set(danRes, PlayerResource.class, "orgmode", Mode.BEAT_7K);
				set(danRes, PlayerResource.class, "songdata", new SongData(classStage, false));
				set(danRes, PlayerResource.class, "mode", BMSPlayerMode.PLAY);
				set(danRes, PlayerResource.class, "replay", new ReplayData());
				set(danRes, PlayerResource.class, "updateScore", true);
				set(danRes, PlayerResource.class, "updateCourseScore", true);
				set(danRes, PlayerResource.class, "courseReplay", new com.badlogic.gdx.utils.Array<ReplayData>());
				set(danRes, PlayerResource.class, "coursegauge", new com.badlogic.gdx.utils.Array<FloatArray[]>());
				CourseData classCourse = new CourseData();
				classCourse.setName("ClassDan");
				classCourse.setRelease(true);
				classCourse.setConstraint(new CourseData.CourseDataConstraint[] { CourseData.CourseDataConstraint.CLASS });
				danRes.setCourseData(classCourse);
				danRes.setCourseBMSModels(new BMSModel[] { classStage });
				set(main, MainController.class, "resource", danRes);

				BMSPlayer classPlayer = new BMSPlayer(main, danRes);
				ReplayData classPlayInfo = (ReplayData) getField(classPlayer, BMSPlayer.class, "playinfo");
				check(classPlayInfo.fixedLanePattern == null,
						"CLASS course suppresses live RandomTrainerConfig (fixedLanePattern == null)");
				checkEq(beforeNotes, snapshotModel(classStage),
						"CLASS course preserves original note lanes untouched");
				checkEq(Source.STANDARD, danRes.getPlayProvenance().source(),
						"CLASS course with suppressed live trainer resolves to STANDARD");
				check(danRes.isUpdateScore() && danRes.isUpdateCourseScore()
						&& danRes.isCourseLocalScoreEligible() && danRes.isCourseIrUploadEligible(),
						"CLASS course with suppressed live trainer remains score/IR eligible");
				// PlayerConfig.getRandomTrainer() MUST remain 100% unmodified!
				checkEq(ArrangementMode.MANUAL_FIXED, danPc.getRandomTrainer().getArrangementMode(),
						"PlayerConfig.getRandomTrainer().arrangementMode unmodified after CLASS course");
				checkArrayEq(custom7, danPc.getRandomTrainer().getFixedLanes1P(),
						"PlayerConfig.getRandomTrainer().fixedLanes1P unmodified after CLASS course");

				// Now inject a violating chartOption (custom7) into a MIRROR course -> BMSPlayer MUST revoke all 3 gates!
				BMSModel mirrorStage = makeHashModel("d4".repeat(32));
				CourseData mirrorCourse = new CourseData();
				mirrorCourse.setName("MirrorDan");
				mirrorCourse.setRelease(true);
				mirrorCourse.setConstraint(new CourseData.CourseDataConstraint[] { CourseData.CourseDataConstraint.MIRROR });
				danRes.setCourseData(mirrorCourse);
				danRes.setCourseBMSModels(new BMSModel[] { mirrorStage });
				set(danRes, PlayerResource.class, "model", mirrorStage);
				set(danRes, PlayerResource.class, "songdata", new SongData(mirrorStage, false));
				set(danRes, PlayerResource.class, "replay", new ReplayData());
				set(danRes, PlayerResource.class, "updateScore", true);
				set(danRes, PlayerResource.class, "updateCourseScore", true);
				ReplayData violatingOpt = new ReplayData();
				violatingOpt.arrangementMode = "MANUAL_FIXED";
				violatingOpt.fixedLanePattern = new int[][] { custom7 };
				danRes.setChartOption(violatingOpt);

				new BMSPlayer(main, danRes);
				check(!danRes.isUpdateScore() && !danRes.isUpdateCourseScore(),
						"MIRROR course violating chartOption revokes updateScore & updateCourseScore");
				checkEq(Source.TRAINING, danRes.getPlayProvenance().source(),
						"MIRROR course violation records TRAINING provenance");
				checkEq("courseConstraintViolated", danRes.getPlayProvenance().reason(),
						"MIRROR course violation records courseConstraintViolated reason");
				check(!danRes.isCourseLocalScoreEligible() && !danRes.isCourseAutoReplayEligible()
						&& !danRes.isCourseIrUploadEligible(),
						"MIRROR course violation revokes local, autoReplay, and IR eligibility");
				// PlayerConfig.getRandomTrainer() STILL 100% unmodified!
				checkEq(ArrangementMode.MANUAL_FIXED, danPc.getRandomTrainer().getArrangementMode(),
						"PlayerConfig.getRandomTrainer().arrangementMode unmodified after MIRROR course");
				checkArrayEq(custom7, danPc.getRandomTrainer().getFixedLanes1P(),
						"PlayerConfig.getRandomTrainer().fixedLanes1P unmodified after MIRROR course");
			}

			passedSections++;
		} finally {
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 6: Toolbox #774/#776 BMSPlayer Lifecycle, Group/Mirror/Move & All 8 Keymodes
	// ============================================================================================

	private static void testSection6ToolboxLifecycleGroupMirrorMoveAndAllKeymodes() throws Exception {
		// 6A. resolveTrainerPermutationDetailed pure/non-consuming for 鎖/組 with RANDOM vs non-RANDOM
		final int[] base3617425 = new int[] { 2, 5, 0, 6, 3, 1, 4 }; // 1-based "3617425"
		final int[] lockSlot1Key6 = new int[] { -1, 5, -1, -1, -1, -1, -1 }; // slot 1 -> key 5 (display "6")

		RandomTrainerConfig rtc = new RandomTrainerConfig();
		rtc.setArrangementMode(0, ArrangementMode.CONSTRAINED_RANDOM);
		rtc.setFixedLanes(0, base3617425);
		rtc.setLockedPositions(0, lockSlot1Key6);
		rtc.setLockRandom(0, true);
		rtc.setPendingManualOnce(0, true);
		final long armedVersion = rtc.getManualOnceVersion(0);
		check(armedVersion > 0L, "arming pendingManualOnce increments manualOnceVersion");

		// Non-RANDOM (IDENTITY=0, MIRROR=1, S-RAN=4) -> returns null AND preserves pendingManualOnce!
		for (int nonRandomOpt : new int[] { 0, 1, 4 }) {
			ReplayData rdNonRandom = new ReplayData();
			rdNonRandom.randomoption = nonRandomOpt;
			rdNonRandom.randomoptionseed = 1001L;
			BMSPlayer.TrainerPermutationResolution resNon = BMSPlayer.resolveTrainerPermutationDetailed(
					rtc, Mode.BEAT_7K, 0, false, 7, rdNonRandom);
			check(resNon == null, "toolbox 鎖 with non-RANDOM option " + nonRandomOpt + " returns null");
			check(rtc.isPendingManualOnce(0),
					"non-RANDOM option " + nonRandomOpt + " preserves pendingManualOnce");
		}

		// 組 alone with non-RANDOM also returns null; with RANDOM returns valid group permutation!
		RandomTrainerConfig groupOnlyRtc = new RandomTrainerConfig();
		groupOnlyRtc.setArrangementMode(0, ArrangementMode.CONSTRAINED_RANDOM);
		groupOnlyRtc.setFixedLanes(0, base3617425);
		groupOnlyRtc.setGroupColor(0, true);
		ReplayData rdId = new ReplayData();
		rdId.randomoption = 0;
		check(BMSPlayer.resolveTrainerPermutationDetailed(groupOnlyRtc, Mode.BEAT_7K, 0, false, 7, rdId) == null,
				"toolbox 組 with IDENTITY returns null");
		ReplayData rdSRan = new ReplayData();
		rdSRan.randomoption = 4;
		check(BMSPlayer.resolveTrainerPermutationDetailed(groupOnlyRtc, Mode.BEAT_7K, 0, false, 7, rdSRan) == null,
				"toolbox 組 with S-RAN returns null");
		ReplayData rdRan = new ReplayData();
		rdRan.randomoption = 2;
		rdRan.randomoptionseed = 7777L;
		BMSPlayer.TrainerPermutationResolution groupRes = BMSPlayer.resolveTrainerPermutationDetailed(
				groupOnlyRtc, Mode.BEAT_7K, 0, false, 7, rdRan);
		check(groupRes != null && !groupRes.usesPendingManualOnce() && groupRes.permutation() != null,
				"toolbox 組 with RANDOM returns non-null group permutation");

		// 鎖 with RANDOM: pure/non-consuming across repeated calls!
		ReplayData rdRandom = new ReplayData();
		rdRandom.randomoption = 2;
		rdRandom.randomoptionseed = 2026L;
		BMSPlayer.TrainerPermutationResolution planned1 = BMSPlayer.resolveTrainerPermutationDetailed(
				rtc, Mode.BEAT_7K, 0, false, 7, rdRandom);
		BMSPlayer.TrainerPermutationResolution planned2 = BMSPlayer.resolveTrainerPermutationDetailed(
				rtc, Mode.BEAT_7K, 0, false, 7, rdRandom);
		check(planned1 != null && planned1.usesPendingManualOnce(), "鎖+RANDOM plans pendingManualOnce");
		checkArrayEq(base3617425, planned1.permutation(), "鎖+RANDOM returns planned 3617425");
		checkEq(armedVersion, planned1.manualOnceVersion(), "planned resolution captures exact manualOnceVersion");
		check(planned2 != null && planned2.usesPendingManualOnce()
				&& Arrays.equals(base3617425, planned2.permutation()),
				"resolveTrainerPermutationDetailed is pure & repeatable");
		check(rtc.isPendingManualOnce(0), "resolveTrainerPermutationDetailed NEVER consumes pendingManualOnce");

		// 6B. 5K/7K lane-count mismatch preserves pendingManualOnce
		ReplayData rd5k = new ReplayData();
		rd5k.randomoption = 2;
		rd5k.randomoptionseed = 5050L;
		BMSPlayer.TrainerPermutationResolution mismatch5k = BMSPlayer.resolveTrainerPermutationDetailed(
				rtc, Mode.BEAT_5K, 0, false, 5, rd5k);
		check(mismatch5k == null || !mismatch5k.usesPendingManualOnce(),
				"5K chart with 7K stored fixedLanes does not use 7K pendingManualOnce");
		check(rtc.isPendingManualOnce(0), "5K/7K lane-count mismatch preserves pendingManualOnce");

		// 6C. Cancel before STATE_PLAY preserves pendingManualOnce; BMSPlayer.consumePlannedManualOnce consumes once
		BMSPlayer abortedPlayer = allocate(BMSPlayer.class);
		PlayerResource abortedRes = allocate(PlayerResource.class);
		PlayerConfig abortedPc = new PlayerConfig();
		abortedPc.setRandomTrainer(rtc);
		set(abortedRes, PlayerResource.class, "pconfig", abortedPc);
		set(abortedPlayer, MainState.class, "resource", abortedRes);
		set(abortedPlayer, BMSPlayer.class, "plannedManualOncePattern", new int[][] { base3617425.clone(), null });
		set(abortedPlayer, BMSPlayer.class, "plannedManualOnceVersion", new long[] { armedVersion, 0L });
		set(abortedPlayer, BMSPlayer.class, "manualOnceConsumed", false);
		check(abortedPlayer.hasPlannedManualOnce(0) && !abortedPlayer.hasPlannedManualOnce(1),
				"plannedManualOnce recorded for 1P only");
		// Cancel in STATE_PRELOAD/STATE_READY (never enters STATE_PLAY -> consumePlannedManualOnce not called)
		check(rtc.isPendingManualOnce(0), "cancel before STATE_PLAY preserves pendingManualOnce == true");

		// 6D. consumePlannedManualOnceForSide: once, idempotent, side-isolated (1P vs 2P), version-guarded re-arm
		RandomTrainerConfig dpRtc = new RandomTrainerConfig();
		dpRtc.setArrangementMode(0, ArrangementMode.CONSTRAINED_RANDOM);
		dpRtc.setArrangementMode(1, ArrangementMode.CONSTRAINED_RANDOM);
		dpRtc.setFixedLanes(0, base3617425);
		dpRtc.setFixedLanes(1, new int[] { 6, 5, 4, 3, 2, 1, 0 });
		dpRtc.setLockedPositions(0, lockSlot1Key6);
		dpRtc.setLockedPositions(1, new int[] { 6, -1, -1, -1, -1, -1, -1 });
		dpRtc.setLockRandom(0, true);
		dpRtc.setLockRandom(1, true);
		dpRtc.setPendingManualOnce(0, true);
		dpRtc.setPendingManualOnce(1, true);
		final long v1p = dpRtc.getManualOnceVersion(0);
		final long v2p = dpRtc.getManualOnceVersion(1);

		check(BMSPlayer.consumePlannedManualOnceForSide(dpRtc, 0, base3617425, v1p),
				"consumePlannedManualOnceForSide consumes 1P once (true)");
		check(!dpRtc.isPendingManualOnce(0), "1P pendingManualOnce is now false");
		check(dpRtc.isPendingManualOnce(1), "1P consumption is side-isolated (2P stays true)");
		check(!BMSPlayer.consumePlannedManualOnceForSide(dpRtc, 0, base3617425, v1p),
				"consumePlannedManualOnceForSide is idempotent on 2nd call");

		// Same-valued newer edit / re-arm on 2P (same array content, bumped manualOnceVersion!)
		final int[] pattern2P = dpRtc.getFixedLanes(1);
		dpRtc.setPendingManualOnce(1, false);
		dpRtc.setFixedLanes(1, pattern2P);
		dpRtc.setPendingManualOnce(1, true);
		final long v2pNewer = dpRtc.getManualOnceVersion(1);
		check(v2pNewer != v2p, "re-arming same pattern increments manualOnceVersion");
		check(!BMSPlayer.consumePlannedManualOnceForSide(dpRtc, 1, pattern2P, v2p),
				"old STATE_PLAY with stale manualOnceVersion cannot consume newer same-valued re-arm");
		check(dpRtc.isPendingManualOnce(1), "newer same-valued re-arm survives old STATE_PLAY");
		check(BMSPlayer.consumePlannedManualOnceForSide(dpRtc, 1, pattern2P, v2pNewer),
				"matching newer manualOnceVersion consumes 2P cleanly");
		check(!dpRtc.isPendingManualOnce(1), "2P pendingManualOnce now false");

		// Also verify instance BMSPlayer.consumePlannedManualOnce() once + idempotent on abortedPlayer -> STATE_PLAY
		check(abortedPlayer.consumePlannedManualOnce(), "BMSPlayer.consumePlannedManualOnce() consumes once");
		check(!rtc.isPendingManualOnce(0), "rtc pendingManualOnce cleared after STATE_PLAY entry");
		check(!abortedPlayer.consumePlannedManualOnce(), "BMSPlayer.consumePlannedManualOnce() is idempotent");

		// 6E. Following play redraws unlocked keys preserving locked slot 1 = key 5 ("6") across multiple seeds
		Set<String> observedDraws = new HashSet<>();
		for (long seed = 1L; seed <= 64L; seed++) {
			ReplayData rdNext = new ReplayData();
			rdNext.randomoption = 2;
			rdNext.randomoptionseed = seed * 997L + 13L;
			BMSPlayer.TrainerPermutationResolution draw = BMSPlayer.resolveTrainerPermutationDetailed(
					rtc, Mode.BEAT_7K, 0, false, 7, rdNext);
			check(draw != null && !draw.usesPendingManualOnce(), "following play draws constrained random (not manual-once)");
			int[] perm = draw.permutation();
			check(FixedLaneShuffleModifier.isValidPermutation(perm, 7), "following draw is valid 7K bijection");
			checkEq(5, perm[1], "following draw preserves locked slot 1 == key 5 (display '6') for seed " + seed);
			observedDraws.add(RandomTrainerConfig.formatLaneDigits(perm));
		}
		check(observedDraws.size() > 1,
				"following plays redraw unlocked keys across seeds (observed " + observedDraws.size() + " distinct patterns)");

		// 6F. RandomTrainerConfig helpers: generateGroupPermutation (WBWWBBW), mirrorLocks, moveLaneSkipLocked, transient version
		int[] cg7 = RandomTrainerConfig.keyColorGroups(Mode.BEAT_7K, 0, false); // {0,1,0,1,0,1,0}
		int[] expectedSig = new int[] { 0, 1, 0, 0, 1, 1, 0 }; // 3617425 -> W B W W B B W
		for (int i = 0; i < 7; i++) {
			checkEq(expectedSig[i], cg7[base3617425[i]], "3617425 screen color signature WBWWBBW at slot " + i);
		}
		Set<String> groupLockDraws = new HashSet<>();
		for (long seed = 1L; seed <= 64L; seed++) {
			int[] gp = RandomTrainerConfig.generateGroupPermutation(base3617425, lockSlot1Key6, cg7, seed * 313L);
			check(gp != null && FixedLaneShuffleModifier.isValidPermutation(gp, 7),
					"generateGroupPermutation valid bijection for seed " + seed);
			checkEq(5, gp[1], "generateGroupPermutation preserves locked slot 1 == 5 ('6')");
			for (int i = 0; i < 7; i++) {
				checkEq(expectedSig[i], cg7[gp[i]],
						"generateGroupPermutation preserves screen WBWWBBW at slot " + i + " seed " + seed);
			}
			groupLockDraws.add(RandomTrainerConfig.formatLaneDigits(gp));
		}
		check(groupLockDraws.size() > 1, "組+鎖 produces multiple distinct valid draws across seeds");

		// mirrorLocks involution
		int[] locksMulti = new int[] { 2, -1, 5, -1, -1, 0, -1 };
		int[] mirrored = RandomTrainerConfig.mirrorLocks(locksMulti, 7);
		checkArrayEq(new int[] { -1, 0, -1, -1, 5, -1, 2 }, mirrored, "mirrorLocks reverses lock slots");
		checkArrayEq(locksMulti, RandomTrainerConfig.mirrorLocks(mirrored, 7), "mirrorLocks is involutive");
		check(RandomTrainerConfig.mirrorLocks(new int[] { -1, -1, -1, -1, -1, -1, -1 }, 7) == null,
				"mirrorLocks of all-unlocked returns null");

		// moveLaneSkipLocked skips locked 6 (slot 1) and rejects dragging locked slot 1
		int[] movedSkip = RandomTrainerConfig.moveLaneSkipLocked(base3617425, lockSlot1Key6, 0, 3);
		checkArrayEq(new int[] { 0, 5, 6, 2, 3, 1, 4 }, movedSkip,
				"moveLaneSkipLocked(3617425, lock[1]=6, 0->3) => 1673425");
		check(RandomTrainerConfig.moveLaneSkipLocked(base3617425, lockSlot1Key6, 1, 3) == null,
				"moveLaneSkipLocked rejects dragging locked slot 1");

		// manualOnceVersion is transient (omitted from JSON, resets on deserialize, preserved in copy())
		RandomTrainerConfig verCfg = new RandomTrainerConfig();
		verCfg.setLockRandom(0, true);
		verCfg.setLockRandom(1, true);
		verCfg.setPendingManualOnce(0, true);
		verCfg.setPendingManualOnce(0, false);
		verCfg.setPendingManualOnce(0, true);
		verCfg.setPendingManualOnce(1, true);
		check(verCfg.getManualOnceVersion(0) >= 2L && verCfg.getManualOnceVersion(1) >= 1L,
				"manualOnceVersion increments per side");
		RandomTrainerConfig verCopy = verCfg.copy();
		checkEq(verCfg.getManualOnceVersion(0), verCopy.getManualOnceVersion(0), "copy() preserves manualOnceVersion1P");
		checkEq(verCfg.getManualOnceVersion(1), verCopy.getManualOnceVersion(1), "copy() preserves manualOnceVersion2P");
		Json json = new Json();
		String serialized = json.toJson(verCfg);
		check(!serialized.contains("manualOnceVersion"),
				"manualOnceVersion is transient and omitted from JSON: " + serialized);
		RandomTrainerConfig deserialized = json.fromJson(RandomTrainerConfig.class, serialized);
		checkEq(0L, deserialized.getManualOnceVersion(0), "JSON roundtrip resets transient manualOnceVersion1P to 0");
		checkEq(0L, deserialized.getManualOnceVersion(1), "JSON roundtrip resets transient manualOnceVersion2P to 0");

		// 6G. All 8 keymodes (BEAT_5K, BEAT_7K, BEAT_10K, BEAT_14K, POPN_5K, POPN_9K, KEYBOARD_24K, KEYBOARD_24K_DOUBLE incl. SC & WU/WD)
		Mode[] allModes = {
				Mode.BEAT_5K, Mode.BEAT_7K, Mode.BEAT_10K, Mode.BEAT_14K,
				Mode.POPN_5K, Mode.POPN_9K, Mode.KEYBOARD_24K, Mode.KEYBOARD_24K_DOUBLE
		};
		for (Mode mode : allModes) {
			boolean hasScratch = mode.scratchKey != null && mode.scratchKey.length > 0;
			boolean[] scratchOpts = hasScratch ? new boolean[] { false, true } : new boolean[] { false };
			for (boolean incScratch : scratchOpts) {
				for (int side = 0; side < mode.player; side++) {
					int n = FixedLaneShuffleModifier.expectedKeyCount(mode, side, incScratch);
					check(n > 0, "expectedKeyCount > 0 for " + mode + " side=" + side + " scr=" + incScratch);
					int[] colors = RandomTrainerConfig.keyColorGroups(mode, side, incScratch);
					checkEq(n, colors.length, "keyColorGroups length for " + mode + " side=" + side + " scr=" + incScratch);
					if (incScratch) {
						checkEq(2, colors[n - 1], "last key color group is 2 (SC/WD) for " + mode + " side=" + side);
						if (mode == Mode.KEYBOARD_24K || mode == Mode.KEYBOARD_24K_DOUBLE) {
							checkEq(26, n, mode + " + wheel has 26 keys");
							checkEq(2, colors[24], mode + " WU color group == 2");
							checkEq(2, colors[25], mode + " WD color group == 2");
						}
					}
					int[] base = RandomTrainerConfig.shiftPermutation(n, 1);
					int[] lock = new int[n];
					Arrays.fill(lock, -1);
					lock[1] = base[1];
					int[] grpPerm = RandomTrainerConfig.generateGroupPermutation(base, lock, colors, 4242L + n + side);
					check(grpPerm != null && FixedLaneShuffleModifier.isValidPermutation(grpPerm, n),
							"generateGroupPermutation valid for " + mode + " side=" + side + " scr=" + incScratch);
					checkEq(base[1], grpPerm[1], "locked slot 1 preserved for " + mode + " side=" + side);
					for (int i = 0; i < n; i++) {
						checkEq(colors[base[i]], colors[grpPerm[i]],
								"screen color preserved at slot " + i + " for " + mode + " side=" + side);
					}
					checkArrayEq(lock, RandomTrainerConfig.mirrorLocks(RandomTrainerConfig.mirrorLocks(lock, n), n),
							"mirrorLocks involutive for " + mode + " side=" + side);
					int[] moved = RandomTrainerConfig.moveLaneSkipLocked(base, lock, 0, Math.min(3, n - 1));
					check(moved != null && FixedLaneShuffleModifier.isValidPermutation(moved, n) && moved[1] == base[1],
							"moveLaneSkipLocked preserves lock for " + mode + " side=" + side);
					check(RandomTrainerConfig.moveLaneSkipLocked(base, lock, 1, 0) == null,
							"moveLaneSkipLocked rejects locked slot for " + mode + " side=" + side);
					verifyModePermutation(mode, side, incScratch, grpPerm);
				}
			}
		}

		passedSections++;
	}

	// ============================================================================================
	// Helpers
	// ============================================================================================

	private static void verifyModePermutation(Mode mode, int player, boolean includeScratch, int[] perm) {
		BMSModel original = buildSyntheticModel(mode);
		BMSModel modified = buildSyntheticModel(mode);
		FixedLaneShuffleModifier mod = new FixedLaneShuffleModifier(player, includeScratch, perm);
		checkEq(includeScratch ? AssistLevel.LIGHT_ASSIST : AssistLevel.NONE, mod.getAssistLevel(),
				"assist level for " + mode + " includeScratch=" + includeScratch);
		mod.modify(modified);
		check(mod.wasApplied(), "modifier applied for " + mode + " p=" + player + " scr=" + includeScratch);

		int[] keys = modifiableKeys(mode, player, includeScratch);
		checkEq(keys.length, FixedLaneShuffleModifier.expectedKeyCount(mode, player, includeScratch),
				"expectedKeyCount matches for " + mode);
		checkEq(keys.length, perm.length, "perm length matches modifiable keys for " + mode);

		int[] expectedSource = new int[mode.key];
		for (int i = 0; i < mode.key; i++) expectedSource[i] = i;
		for (int lane = 0; lane < keys.length; lane++) {
			expectedSource[keys[lane]] = keys[perm[lane]];
		}

		// Verify getRandomPattern(mode) matches expected mapping on target player side
		// (Upstream LaneShuffleModifier.getRandomPattern writes scratchKey[player] to repr[keys-1] when !includeScratch,
		// which differs on 24K/48K where each side has 2 wheel keys {24,25}; the actual chart note check below covers all lanes!)
		int[] repr = mod.getRandomPattern(mode);
		int keysPerSide = mode.key / mode.player;
		checkEq(keysPerSide, repr.length, "getRandomPattern length for " + mode);
		for (int j = 0; j < keysPerSide; j++) {
			if (!includeScratch && mode.scratchKey.length > mode.player && j == keysPerSide - 1) {
				continue;
			}
			checkEq(expectedSource[keysPerSide * player + j], repr[j],
					"getRandomPattern[" + j + "] matches for " + mode + " p=" + player);
		}

		// Verify every timeline: normal notes, jacks, LN start+end pairing, hidden notes, scratch & opposite DP side
		TimeLine[] origTls = original.getAllTimeLines();
		TimeLine[] modTls = modified.getAllTimeLines();
		checkEq(origTls.length, modTls.length, "timeline count unchanged");
		for (int t = 0; t < origTls.length; t++) {
			for (int dstLane = 0; dstLane < mode.key; dstLane++) {
				int srcLane = expectedSource[dstLane];
				Note origNote = origTls[t].getNote(srcLane);
				Note modNote = modTls[t].getNote(dstLane);
				checkEq(noteSignature(origNote), noteSignature(modNote),
						"note mismatch at t=" + t + " dst=" + dstLane + " src=" + srcLane + " for " + mode);
				if (modNote instanceof LongNote ln && !ln.isEnd()) {
					LongNote pair = ln.getPair();
					check(pair != null && pair.isEnd(), "LN start retains paired end for " + mode);
					// End note must reside on the exact same dstLane at timeline 3!
					check(modTls[3].getNote(dstLane) == pair,
							"LN start/end moved together to dstLane=" + dstLane + " for " + mode);
				}
				Note origHidden = origTls[t].getHiddenNote(srcLane);
				Note modHidden = modTls[t].getHiddenNote(dstLane);
				checkEq(noteSignature(origHidden), noteSignature(modHidden),
						"hidden note mismatch at t=" + t + " dst=" + dstLane + " for " + mode);
			}
		}
		// Explicitly verify jacks at t=0 & t=1 stayed unsplit on the same mapped lane!
		int jackDst = -1;
		for (int d = 0; d < mode.key; d++) {
			if (expectedSource[d] == keys[0]) {
				jackDst = d;
				break;
			}
		}
		check(jackDst >= 0 && modTls[0].getNote(jackDst) != null && modTls[1].getNote(jackDst) != null
				&& modTls[0].getNote(jackDst).getWav() == modTls[1].getNote(jackDst).getWav(),
				"jack remained unsplit on mapped lane " + jackDst + " for " + mode);
	}

	private static BMSModel buildSyntheticModel(Mode mode) {
		BMSModel m = new BMSModel();
		m.setMode(mode);
		m.setBpm(120.0);
		m.setJudgerank(2);
		TimeLine[] tls = new TimeLine[5];
		for (int i = 0; i < tls.length; i++) {
			tls[i] = new TimeLine(i, (i + 1) * 1_000_000L, mode.key);
			tls[i].setBPM(120.0);
		}
		for (int lane = 0; lane < mode.key; lane++) {
			// t=0: unique normal note on every lane (including scratch & both DP sides)
			tls[0].setNote(lane, new NormalNote(100 + lane));
			// t=1: jack on lane 0 & 2P's first lane
			if (lane == 0 || (mode.player == 2 && lane == mode.key / 2)) {
				tls[1].setNote(lane, new NormalNote(100 + lane));
			}
			// t=2..3: paired LN on every even lane
			if (lane % 2 == 0) {
				LongNote start = new LongNote(200 + lane);
				LongNote end = new LongNote(200 + lane);
				start.setSection(tls[2].getSection());
				end.setSection(tls[3].getSection());
				start.setPair(end);
				tls[2].setNote(lane, start);
				tls[3].setNote(lane, end);
			}
			// t=4: hidden note on every lane
			tls[4].setHiddenNote(lane, new NormalNote(300 + lane));
		}
		m.setAllTimeLine(tls);
		return m;
	}

	private static int[] modifiableKeys(Mode mode, int player, boolean includeScratch) {
		int keysPerSide = mode.key / mode.player;
		int start = keysPerSide * player;
		List<Integer> list = new ArrayList<>();
		for (int i = start; i < start + keysPerSide; i++) {
			if (includeScratch || !mode.isScratchKey(i)) {
				list.add(i);
			}
		}
		return list.stream().mapToInt(Integer::intValue).toArray();
	}

	private static String noteSignature(Note n) {
		if (n == null) return "null";
		if (n instanceof LongNote ln) {
			return "LN:" + ln.getWav() + ":" + (ln.isEnd() ? "E" : "S");
		}
		return "N:" + n.getWav();
	}

	private static String snapshotModel(BMSModel m) {
		StringBuilder sb = new StringBuilder();
		for (TimeLine tl : m.getAllTimeLines()) {
			sb.append(tl.getMilliTime()).append('{');
			for (int i = 0; i < m.getMode().key; i++) {
				sb.append(i).append('=').append(noteSignature(tl.getNote(i)))
						.append('/').append(noteSignature(tl.getHiddenNote(i))).append(';');
			}
			sb.append("}\n");
		}
		return sb.toString();
	}

	private static int countFixedPoints(int[] perm) {
		int c = 0;
		for (int i = 0; i < perm.length; i++) {
			if (perm[i] == i) c++;
		}
		return c;
	}

	private static boolean containsPattern(int[][] arr, int count, int[] candidate) {
		for (int i = 0; i < count; i++) {
			if (Arrays.equals(arr[i], candidate)) return true;
		}
		return false;
	}

	private static boolean[] accumulateDpSideModes(String[] sideModes) {
		boolean manual = false;
		boolean constrained = false;
		for (String sm : sideModes) {
			if (ArrangementMode.CONSTRAINED_RANDOM.name().equals(sm)) {
				constrained = true;
			} else if (ArrangementMode.MANUAL_FIXED.name().equals(sm)) {
				manual = true;
			}
		}
		return new boolean[] { manual, constrained };
	}

	private static Config makeProfileConfig(Path playerRoot) throws Exception {
		Files.createDirectories(playerRoot.resolve("player1"));
		Config cfg = new Config();
		cfg.setPlayerpath(playerRoot.toString());
		cfg.setPlayername("player1");
		cfg.setAudioConfig(new bms.player.beatoraja.AudioConfig());
		return cfg;
	}

	private static BMSModel makeHashModel(String sha256) {
		BMSModel m = buildSyntheticModel(Mode.BEAT_7K);
		m.setSHA256(sha256);
		m.setMD5(sha256.substring(0, 32));
		m.setTitle("TestChart");
		return m;
	}

	private static ScoreData makeScore(String sha256, int mode, int clear, int epg, int egr, int minbp, int combo, int notes) {
		ScoreData sd = new ScoreData();
		sd.setSha256(sha256);
		sd.setMode(mode);
		sd.setClear(clear);
		sd.setEpg(epg);
		sd.setEgr(egr);
		sd.setMinbp(minbp);
		sd.setCombo(combo);
		sd.setNotes(notes);
		sd.setPassnotes(notes);
		sd.setPlaycount(1);
		sd.setClearcount(clear > 1 ? 1 : 0);
		sd.setDate(System.currentTimeMillis() / 1000L);
		sd.setRule(BMSPlayerRule.Default);
		return sd;
	}

	private static PlayDataAccessor.ScoreAttempt makeLr2Attempt(
			String sha256, int mode, int clearId, int epg, int minbp, int combo, int notes, ScoreData meta) {
		List<Integer> counts = new ArrayList<>(12);
		counts.add(epg);
		counts.add(0);
		for (int i = 2; i < 12; i++) counts.add(0);
		return new PlayDataAccessor.ScoreAttempt(
				sha256,
				mode,
				clearId <= 1 ? PlayDataAccessor.ScoreOutcome.FAILED : PlayDataAccessor.ScoreOutcome.FINISHED,
				notes,
				notes,
				combo,
				minbp,
				bms.player.beatoraja.ClearType.getClearTypeByID(clearId),
				GrooveGauge.NORMAL,
				clearId <= 1 ? 0f : 80f,
				counts,
				epg * 2,
				notes * 2).withMetadata(meta);
	}

	private static boolean sqliteTableExists(Path dbPath, String tableName) throws Exception {
		try (Connection con = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
			 PreparedStatement ps = con.prepareStatement("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?")) {
			ps.setString(1, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next();
			}
		}
	}

	private static Set<String> sqliteTableColumns(Path dbPath, String tableName) throws Exception {
		Set<String> cols = new HashSet<>();
		try (Connection con = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
			 Statement st = con.createStatement();
			 ResultSet rs = st.executeQuery("PRAGMA table_info(" + tableName + ")")) {
			while (rs.next()) {
				cols.add(rs.getString("name"));
			}
		}
		return cols;
	}

	private static long sqliteQueryLong(Path dbPath, String sql, String param) throws Exception {
		try (Connection con = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
			 PreparedStatement ps = con.prepareStatement(sql)) {
			if (param != null) {
				ps.setString(1, param);
			}
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() ? rs.getLong(1) : 0L;
			}
		}
	}

	private static void installAbortTriggers(Path dbPath, String tableName) throws Exception {
		try (Connection con = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
			 Statement st = con.createStatement()) {
			st.executeUpdate("CREATE TRIGGER abort_ins_" + tableName + " BEFORE INSERT ON " + tableName
					+ " BEGIN SELECT RAISE(ABORT, 'forced_provenance_abort'); END;");
			st.executeUpdate("CREATE TRIGGER abort_upd_" + tableName + " BEFORE UPDATE ON " + tableName
					+ " BEGIN SELECT RAISE(ABORT, 'forced_provenance_abort'); END;");
		}
	}

	private static long firstNoteMillis(BMSModel model) {
		for (TimeLine tl : model.getAllTimeLines()) {
			for (int i = 0; i < model.getMode().key; i++) {
				if (tl.getNote(i) != null) {
					return tl.getMilliTime();
				}
			}
		}
		return -1L;
	}

	private static Object newIrScoreSelection(ScoreData score, ScoreData prev, boolean completed) throws Exception {
		Class<?> selCls = Class.forName("bms.player.beatoraja.result.MusicResult$IRScoreSelection");
		var ctor = selCls.getDeclaredConstructor(ScoreData.class, ScoreData.class, boolean.class);
		ctor.setAccessible(true);
		return ctor.newInstance(score, prev, completed);
	}

	private static boolean invokeShouldSendIRScore(MusicResult mr, Object irSelection, int policy) throws Exception {
		Class<?> selCls = Class.forName("bms.player.beatoraja.result.MusicResult$IRScoreSelection");
		Method m = MusicResult.class.getDeclaredMethod("shouldSendIRScore", selCls, int.class);
		m.setAccessible(true);
		return (Boolean) m.invoke(mr, irSelection, policy);
	}

	private static void waitForIrFinished(Object resultScreen, Class<?> cls) throws Exception {
		Field stateField = bms.player.beatoraja.result.AbstractResult.class.getDeclaredField("state");
		stateField.setAccessible(true);
		long deadline = System.currentTimeMillis() + 5000L;
		while (System.currentTimeMillis() < deadline) {
			int st = stateField.getInt(resultScreen);
			if (st != 1) { // STATE_IR_PROCESSING == 1
				return;
			}
			Thread.sleep(10L);
		}
		throw new AssertionError("Timed out waiting for IR thread to finish on " + cls.getSimpleName());
	}

	private static Object getField(Object target, Class<?> owner, String name) throws Exception {
		Field f = owner.getDeclaredField(name);
		f.setAccessible(true);
		return f.get(target);
	}

	private static void check(boolean cond, String msg) {
		if (!cond) {
			throw new AssertionError("FAILED: " + msg);
		}
	}

	private static void checkEq(Object expected, Object actual, String msg) {
		if (!Objects.equals(expected, actual)) {
			throw new AssertionError("FAILED: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
		}
	}

	private static void checkArrayEq(int[] expected, int[] actual, String msg) {
		if (!Arrays.equals(expected, actual)) {
			throw new AssertionError("FAILED: " + msg
					+ " (expected=" + Arrays.toString(expected) + ", actual=" + Arrays.toString(actual) + ")");
		}
	}
}
