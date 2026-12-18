package bms.player.beatoraja.menu;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;

import com.badlogic.gdx.utils.Json;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.PlayConfig;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.SkinConfig;
import bms.player.beatoraja.input.controller.ControllerBackend;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.LaneRenderer;
import bms.player.beatoraja.skin.SkinType;
import sun.misc.Unsafe;

/**
 * Headless Wave 1 (W1-B) regression suite covering:
 * <ol>
 *   <li>4-tier resolution ({@code DEFAULT -> GLOBAL -> MODE -> SKIN(explicit opt-in ONLY) -> SESSION}) and legacy JSON compatibility.</li>
 *   <li>3 custom presets ({@link CustomPresetSlot}) save/apply/clear/JSON round-trip.</li>
 *   <li>HARD writeback isolation ({@link SettingsResolver#writeBackFromPlay} and {@link SettingsResolver#writeBackChanged}
 *       for all 3 cover toggles + heights + BATTLE 2P + replay SESSION + JSON restart dropping SESSION).</li>
 *   <li>HARD player profile switch isolation ({@link PlayerProfileSwitchHelper} A -&gt; B -&gt; A + invalid/missing ID rejection).</li>
 * </ol>
 */
public final class HierarchicalSettingsIsolationTest {

	private static final String SKIN_A = "skin/alpha/play7.json";
	private static final String SKIN_B = "skin/beta/play7.json";
	private static int passedSections = 0;

	public static void main(String[] args) throws Exception {
		testLegacyJsonCompatibility();
		testFourTierResolutionAndMetadata();
		testCustomPresets();
		testWriteBackIsolationAndBattle2P();
		testJsonPersistenceAndSessionDropOnRestart();
		testPlayerProfileSwitchIsolation();
		testMainControllerPendingSwitchAndFailurePreservesSession();
		testRealBmsPlayerSessionLifecycleAcrossSongsAndMenus();
		System.out.println("HierarchicalSettingsIsolationTest PASSED (" + passedSections
				+ " sections: legacy compat, 4-tier resolution & sibling-safe resetToDefault, 3 presets, "
				+ "HARD writeback isolation + BATTLE 2P, JSON round-trip dropping SESSION, "
				+ "A->B->A player switch, MainController zero-split-brain pending switch, "
				+ "real BMSPlayer SESSION lifecycle across finish/fail/retry/menu)");
	}

	private static void testLegacyJsonCompatibility() throws Exception {
		Path tempRoot = Files.createTempDirectory("hierarchical-legacy-");
		try {
			// Legacy config_player.json with NO hierarchicalSettings and NO escAbortPressDuration
			Path playerDir = tempRoot.resolve("legacy1");
			Files.createDirectories(playerDir);
			String legacyJson = """
					{
					  "id": "legacy1",
					  "name": "LegacyPlayer",
					  "judgetiming": -7,
					  "notesDisplayTimingAutoAdjust": true,
					  "mode7": {
					    "playconfig": {
					      "hispeed": 3.25,
					      "duration": 420,
					      "fixhispeed": 2,
					      "hispeedMargin": 0.5,
					      "lanecover": 0.31,
					      "enablelanecover": true,
					      "lift": 0.14,
					      "enablelift": true,
					      "hidden": 0.08,
					      "enablehidden": false,
					      "lanecovermarginlow": 0.002,
					      "lanecovermarginhigh": 0.02,
					      "lanecoverswitchduration": 400,
					      "enableConstant": true,
					      "constantFadeinTime": 150,
					      "noteVisibility": 2,
					      "hispeedAutoAdjust": true,
					      "analogScratchHispeed": true
					    }
					  }
					}
					""";
			Files.writeString(playerDir.resolve("config_player.json"), legacyJson, StandardCharsets.UTF_8);

			PlayerConfig loaded = PlayerConfig.readPlayerConfig(tempRoot.toString(), "legacy1", ControllerBackend.JINPUT);
			check(loaded != null, "legacy player config loaded");
			checkEq(1000, loaded.getEscAbortPressDuration(), "legacy JSON defaults escAbortPressDuration=1000");
			checkEq(HierarchicalSettingsConfig.CURRENT_SCHEMA_VERSION,
					loaded.getHierarchicalSettings().getSchemaVersion(), "schemaVersion defaults to CURRENT_SCHEMA_VERSION");
			checkEq(SettingTier.MODE, loaded.getHierarchicalSettings().getDefaultSaveTarget(),
					"defaultSaveTarget defaults to MODE");

			SettingsResolver resolver = new SettingsResolver(loaded);
			PlayConfig legacyPc = loaded.getMode7().getPlayconfig();
			PlayConfig resolvedPc = resolver.resolvePlayConfig(Mode.BEAT_7K, null);

			// Every PlaySettingKey must resolve bit-identically to legacy PlayModeConfig.playconfig / PlayerConfig
			for (PlaySettingKey key : PlaySettingKey.values()) {
				if (key.isPlayConfigKey()) {
					Object expected = key.read(legacyPc);
					Object actual = resolver.effectiveValue(key, Mode.BEAT_7K, null);
					check(key.sameValue(expected, actual),
							"legacy bit-identical resolution failed for " + key + ": expected=" + expected + ", actual=" + actual);
					check(key.sameValue(expected, key.read(resolvedPc)),
							"resolvePlayConfig bit-identical check failed for " + key);
				} else {
					Object expected = key.read(loaded);
					Object actual = resolver.effectiveValue(key, Mode.BEAT_7K, null);
					check(key.sameValue(expected, actual),
							"legacy player key mismatch for " + key + ": expected=" + expected + ", actual=" + actual);
				}
			}
			checkEq(1000, resolver.effectiveValue(PlaySettingKey.ESC_ABORT_PRESS_DURATION, Mode.BEAT_7K, null),
					"resolved ESC_ABORT_PRESS_DURATION == 1000");
		} finally {
			deleteTree(tempRoot);
		}
		passedSections++;
	}

	private static void testFourTierResolutionAndMetadata() {
		PlayerConfig player = new PlayerConfig();
		SettingsResolver resolver = new SettingsResolver(player);
		HierarchicalSettingsConfig h = player.getHierarchicalSettings();

		// 1. Built-in default metadata & applyTiming:
		// Legacy dense PlayModeConfig supplies MODE by default; enabling followGlobal with no GLOBAL override resolves from DEFAULT.
		ResolvedSetting<Object> denseModeCover = resolver.resolve(PlaySettingKey.LANECOVER, Mode.BEAT_7K, null);
		checkEq(SettingTier.MODE, denseModeCover.sourceTier(), "fresh dense mode lanecover resolves from MODE");
		checkEq(ApplyTiming.IMMEDIATE, denseModeCover.applyTiming(), "LANECOVER applyTiming is IMMEDIATE");
		check(!denseModeCover.differsFromDefault(), "fresh lanecover equals built-in default");
		check(!denseModeCover.isTransient(), "MODE is not transient");

		h.setModeFollowsGlobal(Mode.BEAT_7K, PlaySettingKey.LANECOVER, true);
		ResolvedSetting<Object> defCover = resolver.resolve(PlaySettingKey.LANECOVER, Mode.BEAT_7K, null);
		checkEq(SettingTier.DEFAULT, defCover.sourceTier(), "followGlobal with unset GLOBAL resolves from DEFAULT");
		checkEq(SettingTier.GLOBAL, defCover.saveTarget(), "DEFAULT while following GLOBAL has saveTarget == GLOBAL");
		check(!defCover.differsFromDefault(), "DEFAULT does not differ from default");
		check(!defCover.isTransient(), "DEFAULT is not transient");
		checkEq(ApplyTiming.NEXT_PLAY,
				resolver.resolve(PlaySettingKey.FIX_HISPEED, Mode.BEAT_7K, null).applyTiming(),
				"FIX_HISPEED applyTiming is NEXT_PLAY");
		checkEq(ApplyTiming.NEXT_PLAY,
				resolver.resolve(PlaySettingKey.JUDGETIMING, Mode.BEAT_7K, null).applyTiming(),
				"JUDGETIMING applyTiming is NEXT_PLAY");
		checkEq(SettingTier.GLOBAL,
				resolver.resolve(PlaySettingKey.ESC_ABORT_PRESS_DURATION, Mode.BEAT_7K, null).saveTarget(),
				"ESC_ABORT_PRESS_DURATION saveTarget is always GLOBAL");

		// 2. GLOBAL propagates to modes following global; explicit MODE edit detaches; resetToInherit re-attaches
		h.setModeFollowsGlobal(Mode.BEAT_7K, PlaySettingKey.LANECOVER, true);
		h.setModeFollowsGlobal(Mode.BEAT_14K, PlaySettingKey.LANECOVER, true);
		resolver.set(PlaySettingKey.LANECOVER, 0.28f, SettingTier.GLOBAL, Mode.BEAT_7K, null);

		ResolvedSetting<Object> r7k = resolver.resolve(PlaySettingKey.LANECOVER, Mode.BEAT_7K, null);
		ResolvedSetting<Object> r14k = resolver.resolve(PlaySettingKey.LANECOVER, Mode.BEAT_14K, null);
		checkFloat(0.28f, (Float) r7k.effectiveValue(), "7K inherits GLOBAL 0.28");
		checkEq(SettingTier.GLOBAL, r7k.sourceTier(), "7K sourceTier == GLOBAL");
		checkEq(SettingTier.GLOBAL, r7k.saveTarget(), "7K following global has saveTarget == GLOBAL");
		check(r7k.hasGlobalOverride() && !r7k.hasModeOverride(), "7K hasGlobalOverride && !hasModeOverride");
		checkFloat(0.28f, (Float) r14k.effectiveValue(), "14K also inherits GLOBAL 0.28");
		checkFloat(0.28f, player.getMode14().getPlayconfig().getLanecover(), "legacy dense 14K PlayConfig materialized");

		// Explicit MODE edit on 7K stops following global, 14K keeps following global
		resolver.set(PlaySettingKey.LANECOVER, 0.33f, SettingTier.MODE, Mode.BEAT_7K, null);
		check(!h.isModeFollowingGlobal(Mode.BEAT_7K, PlaySettingKey.LANECOVER), "7K no longer follows GLOBAL");
		check(h.isModeFollowingGlobal(Mode.BEAT_14K, PlaySettingKey.LANECOVER), "14K still follows GLOBAL");
		ResolvedSetting<Object> r7kMode = resolver.resolve(PlaySettingKey.LANECOVER, Mode.BEAT_7K, null);
		checkFloat(0.33f, (Float) r7kMode.effectiveValue(), "7K uses MODE 0.33");
		checkEq(SettingTier.MODE, r7kMode.sourceTier(), "7K sourceTier == MODE");
		checkEq(SettingTier.MODE, r7kMode.saveTarget(), "7K saveTarget == MODE");
		check(r7kMode.hasModeOverride() && r7kMode.hasGlobalOverride(), "7K reports both mode & global overrides");
		checkFloat(0.28f, (Float) resolver.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_14K, null),
				"14K unaffected by 7K MODE edit");

		// resetToInherit(MODE) re-enables following global
		resolver.resetToInherit(PlaySettingKey.LANECOVER, SettingTier.MODE, Mode.BEAT_7K, null);
		check(h.isModeFollowingGlobal(Mode.BEAT_7K, PlaySettingKey.LANECOVER), "resetToInherit re-enables followGlobal");
		checkFloat(0.28f, (Float) resolver.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, null),
				"7K reverts to GLOBAL 0.28");
		// Put an explicit 7K MODE value back for SKIN/SESSION tests
		resolver.set(PlaySettingKey.LANECOVER, 0.22f, SettingTier.MODE, Mode.BEAT_7K, null);

		// 3. SKIN override with enabled=false is IGNORED even with values present; enabling activates ONLY that skin
		SkinSettingsOverride skinA = h.getOrCreateSkin(Mode.BEAT_7K, SKIN_A);
		check(skinA != null && !skinA.isEnabled(), "newly created skin override starts disabled");
		skinA.getValues().set(PlaySettingKey.LANECOVER, 0.45f);
		checkFloat(0.22f, (Float) resolver.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A),
				"disabled SKIN override is IGNORED even when value is present");
		checkEq(SettingTier.MODE, resolver.resolve(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A).sourceTier(),
				"disabled SKIN resolves from MODE");

		// Enable Skin A -> activates 0.45 for Skin A ONLY; Skin B & non-overridden keys fall through to MODE
		check(h.setSkinOverrideEnabled(Mode.BEAT_7K, SKIN_A, true), "enabling Skin A returns true");
		ResolvedSetting<Object> rSkinA = resolver.resolve(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A);
		checkFloat(0.45f, (Float) rSkinA.effectiveValue(), "enabled Skin A activates 0.45");
		checkEq(SettingTier.SKIN, rSkinA.sourceTier(), "Skin A sourceTier == SKIN");
		checkEq(SettingTier.SKIN, rSkinA.saveTarget(), "Skin A saveTarget == SKIN");
		check(rSkinA.hasSkinOverride() && !rSkinA.hasSessionOverride(), "Skin A metadata flags");
		// Non-overridden key on Skin A still falls through to MODE (not SKIN)
		ResolvedSetting<Object> liftOnSkinA = resolver.resolve(PlaySettingKey.LIFT, Mode.BEAT_7K, SKIN_A);
		checkEq(SettingTier.MODE, liftOnSkinA.sourceTier(), "non-overridden key on Skin A falls through to MODE");
		check(!liftOnSkinA.hasSkinOverride(), "non-overridden key on Skin A has hasSkinOverride=false");
		// Skin B sees clean MODE (0.22)
		checkFloat(0.22f, (Float) resolver.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_B),
				"Skin B unaffected by Skin A");

		// Disabling Skin A reverts cleanly WITHOUT losing stored value
		check(h.setSkinOverrideEnabled(Mode.BEAT_7K, SKIN_A, false), "disabling Skin A returns true");
		checkFloat(0.22f, (Float) resolver.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A),
				"disabling Skin A reverts to MODE");
		check(h.setSkinOverrideEnabled(Mode.BEAT_7K, SKIN_A, true), "re-enabling Skin A");
		checkFloat(0.45f, (Float) resolver.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A),
				"re-enabling Skin A restores stored 0.45");

		// 4. SESSION overrides SKIN/MODE/GLOBAL; undoSession restores parent tier
		resolver.set(PlaySettingKey.LANECOVER, 0.55f, SettingTier.SESSION, Mode.BEAT_7K, SKIN_A);
		resolver.set(PlaySettingKey.JUDGETIMING, 12, SettingTier.SESSION, Mode.BEAT_7K, SKIN_A);
		ResolvedSetting<Object> rSess = resolver.resolve(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A);
		checkFloat(0.55f, (Float) rSess.effectiveValue(), "SESSION overrides SKIN/MODE/GLOBAL");
		checkEq(SettingTier.SESSION, rSess.sourceTier(), "sourceTier == SESSION");
		check(rSess.isTransient() && rSess.hasSessionOverride() && rSess.hasSkinOverride(), "SESSION metadata flags");
		checkEq(12, resolver.effectiveValue(PlaySettingKey.JUDGETIMING, Mode.BEAT_7K, SKIN_A),
				"PLAYER-scoped SESSION override applies");
		checkEq(0, player.getJudgetiming(), "PLAYER-scoped SESSION does NOT mutate persistent PlayerConfig");

		resolver.undoSession(PlaySettingKey.LANECOVER, Mode.BEAT_7K);
		checkFloat(0.45f, (Float) resolver.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A),
				"undoSession(key) restores SKIN tier");
		resolver.set(PlaySettingKey.LANECOVER, 0.60f, SettingTier.SESSION, Mode.BEAT_7K, SKIN_A);
		resolver.undoSession(Mode.BEAT_7K);
		checkFloat(0.45f, (Float) resolver.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A),
				"undoSession(mode) restores SKIN tier");

		// 5. Scoped resetToDefault protects sibling skins, parent MODE/GLOBAL, and disabled skin overrides (D2 finding #1)
		{
			// 5a. Skin A has SKIN 0.65, Skin B follows MODE 0.35 -> resetToDefault on Skin A ONLY resets Skin A to 0.20
			PlayerConfig p1 = new PlayerConfig();
			SettingsResolver r1 = new SettingsResolver(p1);
			HierarchicalSettingsConfig h1 = p1.getHierarchicalSettings();
			r1.set(PlaySettingKey.LANECOVER, 0.35f, SettingTier.MODE, Mode.BEAT_7K, null);
			h1.setSkinOverrideEnabled(Mode.BEAT_7K, SKIN_A, true);
			r1.set(PlaySettingKey.LANECOVER, 0.65f, SettingTier.SKIN, Mode.BEAT_7K, SKIN_A);
			checkEq(SettingTier.SKIN, r1.resetToDefault(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A),
					"resetToDefault on Skin A targets SKIN tier");
			checkFloat(0.20f, (Float) r1.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A),
					"Skin A reset to built-in default 0.20");
			checkFloat(0.35f, (Float) r1.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_B),
					"sibling Skin B MUST stay on MODE 0.35");
			checkFloat(0.35f, p1.getPlayConfig(Mode.BEAT_7K).getPlayconfig().getLanecover(),
					"MODE PlayConfig MUST stay 0.35");

			// 5b. Skin A has SKIN 0.65, MODE follows GLOBAL 0.42, Skin B follows GLOBAL -> resetToDefault on Skin A MUST NOT touch GLOBAL or Skin B
			PlayerConfig p2 = new PlayerConfig();
			SettingsResolver r2 = new SettingsResolver(p2);
			HierarchicalSettingsConfig h2 = p2.getHierarchicalSettings();
			h2.setModeFollowsGlobal(Mode.BEAT_7K, PlaySettingKey.LANECOVER, true);
			r2.set(PlaySettingKey.LANECOVER, 0.42f, SettingTier.GLOBAL, Mode.BEAT_7K, null);
			h2.setSkinOverrideEnabled(Mode.BEAT_7K, SKIN_A, true);
			r2.set(PlaySettingKey.LANECOVER, 0.65f, SettingTier.SKIN, Mode.BEAT_7K, SKIN_A);
			checkEq(SettingTier.SKIN, r2.resetToDefault(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A),
					"resetToDefault on Skin A under GLOBAL targets SKIN tier");
			checkFloat(0.20f, (Float) r2.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A),
					"Skin A reset to 0.20");
			checkFloat(0.42f, (Float) r2.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_B),
					"sibling Skin B MUST stay on GLOBAL 0.42");
			checkFloat(0.42f, (Float) h2.getGlobal().get(PlaySettingKey.LANECOVER),
					"GLOBAL MUST stay 0.42");

			// 5c. Disabled skin override (0.65) is NOT deleted when resetting MODE to default
			PlayerConfig p3 = new PlayerConfig();
			SettingsResolver r3 = new SettingsResolver(p3);
			HierarchicalSettingsConfig h3 = p3.getHierarchicalSettings();
			r3.set(PlaySettingKey.LANECOVER, 0.35f, SettingTier.MODE, Mode.BEAT_7K, null);
			r3.set(PlaySettingKey.LANECOVER, 0.65f, SettingTier.SKIN, Mode.BEAT_7K, SKIN_A);
			h3.setSkinOverrideEnabled(Mode.BEAT_7K, SKIN_A, false);
			checkEq(SettingTier.MODE, r3.resetToDefault(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A),
					"disabled Skin A resolves saveTarget=MODE");
			checkFloat(0.20f, (Float) r3.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A),
					"MODE reset to 0.20");
			h3.setSkinOverrideEnabled(Mode.BEAT_7K, SKIN_A, true);
			checkFloat(0.65f, (Float) r3.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A),
					"disabled Skin A stored value 0.65 preserved and restored on re-enable");

			// 5d. Explicit 4-arg targetTier overload: resetting SESSION leaves SKIN/MODE/GLOBAL untouched; resetting MODE clears SESSION but preserves SKIN
			r1.set(PlaySettingKey.LANECOVER, 0.71f, SettingTier.SKIN, Mode.BEAT_7K, SKIN_A);
			r1.set(PlaySettingKey.LANECOVER, 0.88f, SettingTier.SESSION, Mode.BEAT_7K, SKIN_A);
			checkEq(SettingTier.SESSION, r1.resetToDefault(PlaySettingKey.LANECOVER, SettingTier.SESSION, Mode.BEAT_7K, SKIN_A),
					"explicit SESSION reset");
			checkFloat(0.20f, (Float) r1.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A), "SESSION now 0.20");
			r1.undoSession(PlaySettingKey.LANECOVER, Mode.BEAT_7K);
			checkFloat(0.71f, (Float) r1.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A),
					"SKIN A 0.71 untouched by SESSION reset");
			checkEq(SettingTier.MODE, r1.resetToDefault(PlaySettingKey.LANECOVER, SettingTier.MODE, Mode.BEAT_7K, SKIN_A),
					"explicit MODE reset");
			checkFloat(0.20f, (Float) r1.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_B), "Skin B sees MODE 0.20");
			checkFloat(0.71f, (Float) r1.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A),
					"Skin A explicit 0.71 untouched by MODE reset");
		}

		passedSections++;
	}

	private static void testCustomPresets() {
		PlayerConfig player = new PlayerConfig();
		SettingsResolver resolver = new SettingsResolver(player);
		HierarchicalSettingsConfig h = player.getHierarchicalSettings();

		checkEq(3, HierarchicalSettingsConfig.PRESET_COUNT, "exactly 3 preset slots");
		boolean threwOob = false;
		try {
			h.getPreset(3);
		} catch (IndexOutOfBoundsException expected) {
			threwOob = true;
		}
		check(threwOob, "slot 3 throws IndexOutOfBoundsException");

		// Empty slot apply returns false
		check(!resolver.applyPreset(0, SettingTier.MODE, Mode.BEAT_7K, null), "empty preset apply returns false");

		// Save slot 0, 1, 2 with distinct configs
		resolver.set(PlaySettingKey.DURATION, 310, SettingTier.MODE, Mode.BEAT_7K, null);
		resolver.set(PlaySettingKey.LANECOVER, 0.35f, SettingTier.MODE, Mode.BEAT_7K, null);
		resolver.set(PlaySettingKey.ENABLE_LIFT, true, SettingTier.MODE, Mode.BEAT_7K, null);
		resolver.set(PlaySettingKey.LIFT, 0.18f, SettingTier.MODE, Mode.BEAT_7K, null);
		resolver.savePreset(0, "Fast7K", Mode.BEAT_7K, null);

		resolver.set(PlaySettingKey.DURATION, 550, SettingTier.MODE, Mode.BEAT_7K, null);
		resolver.set(PlaySettingKey.LANECOVER, 0.12f, SettingTier.MODE, Mode.BEAT_7K, null);
		resolver.set(PlaySettingKey.ENABLE_HIDDEN, true, SettingTier.MODE, Mode.BEAT_7K, null);
		resolver.set(PlaySettingKey.HIDDEN, 0.25f, SettingTier.MODE, Mode.BEAT_7K, null);
		resolver.savePreset(1, "HiddenSlow", Mode.BEAT_7K, null);

		resolver.set(PlaySettingKey.DURATION, 420, SettingTier.MODE, Mode.BEAT_7K, null);
		resolver.savePreset(2, "Balanced", Mode.BEAT_7K, null);

		// Apply slot 0 -> MODE on BEAT_14K
		check(resolver.applyPreset(0, SettingTier.MODE, Mode.BEAT_14K, null), "apply slot 0 to 14K MODE");
		checkEq(310, resolver.effectiveValue(PlaySettingKey.DURATION, Mode.BEAT_14K, null), "14K got slot 0 duration");
		checkFloat(0.35f, (Float) resolver.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_14K, null), "14K got slot 0 lanecover");
		checkEq(true, resolver.effectiveValue(PlaySettingKey.ENABLE_LIFT, Mode.BEAT_14K, null), "14K got slot 0 enableLift");

		// Apply slot 1 -> SKIN on BEAT_7K Skin A (enabled)
		h.setSkinOverrideEnabled(Mode.BEAT_7K, SKIN_A, true);
		check(resolver.applyPreset(1, SettingTier.SKIN, Mode.BEAT_7K, SKIN_A), "apply slot 1 to Skin A");
		checkEq(550, resolver.effectiveValue(PlaySettingKey.DURATION, Mode.BEAT_7K, SKIN_A), "Skin A got slot 1 duration");
		checkEq(true, resolver.effectiveValue(PlaySettingKey.ENABLE_HIDDEN, Mode.BEAT_7K, SKIN_A), "Skin A got slot 1 enableHidden");
		checkEq(420, resolver.effectiveValue(PlaySettingKey.DURATION, Mode.BEAT_7K, SKIN_B), "Skin B unaffected by Skin A preset apply");

		// Apply slot 0 -> SESSION on BEAT_7K Skin A (overrides Skin A transiently)
		check(resolver.applyPreset(0, SettingTier.SESSION, Mode.BEAT_7K, SKIN_A), "apply slot 0 to SESSION");
		checkEq(310, resolver.effectiveValue(PlaySettingKey.DURATION, Mode.BEAT_7K, SKIN_A), "SESSION got slot 0 duration");
		resolver.undoSession(Mode.BEAT_7K);
		checkEq(550, resolver.effectiveValue(PlaySettingKey.DURATION, Mode.BEAT_7K, SKIN_A), "undoSession restores Skin A");

		// Clear slot 2 and JSON round-trip all 3 slots
		resolver.clearPreset(2);
		check(h.getPreset(2).isEmpty(), "slot 2 empty after clear");
		check(!resolver.applyPreset(2, SettingTier.MODE, Mode.BEAT_7K, null), "cleared slot 2 apply returns false");

		Json json = new Json();
		json.setUsePrototypes(false);
		PlayerConfig roundTripped = json.fromJson(PlayerConfig.class, json.toJson(player));
		roundTripped.validate();
		checkEq("Fast7K", roundTripped.getHierarchicalSettings().getPreset(0).getName(), "slot 0 name round-tripped");
		checkEq(310, roundTripped.getHierarchicalSettings().getPreset(0).getValues().get(PlaySettingKey.DURATION), "slot 0 value round-tripped");
		checkEq("HiddenSlow", roundTripped.getHierarchicalSettings().getPreset(1).getName(), "slot 1 name round-tripped");
		check(roundTripped.getHierarchicalSettings().getPreset(2).isEmpty(), "cleared slot 2 stayed empty on round-trip");

		passedSections++;
	}

	private static void testWriteBackIsolationAndBattle2P() throws Exception {
		// 1. defaultSaveTarget = SESSION: all play-writable changes go ONLY to SESSION; MODE/GLOBAL/SKIN untouched
		{
			PlayerConfig player = new PlayerConfig();
			SettingsResolver resolver = new SettingsResolver(player);
			HierarchicalSettingsConfig h = player.getHierarchicalSettings();

			resolver.set(PlaySettingKey.LANECOVER, 0.20f, SettingTier.MODE, Mode.BEAT_7K, null);
			resolver.set(PlaySettingKey.LIFT, 0.10f, SettingTier.MODE, Mode.BEAT_7K, null);
			resolver.set(PlaySettingKey.HIDDEN, 0.05f, SettingTier.MODE, Mode.BEAT_7K, null);
			resolver.set(PlaySettingKey.ENABLE_LANECOVER, true, SettingTier.MODE, Mode.BEAT_7K, null);
			resolver.set(PlaySettingKey.ENABLE_LIFT, false, SettingTier.MODE, Mode.BEAT_7K, null);
			resolver.set(PlaySettingKey.ENABLE_HIDDEN, false, SettingTier.MODE, Mode.BEAT_7K, null);
			resolver.set(PlaySettingKey.DURATION, 500, SettingTier.MODE, Mode.BEAT_7K, null);
			resolver.set(PlaySettingKey.FIX_HISPEED, PlayConfig.FIX_HISPEED_MAINBPM, SettingTier.MODE, Mode.BEAT_7K, null);

			h.setDefaultSaveTarget(SettingTier.SESSION);

			PlayConfig start = resolver.resolvePlayConfig(Mode.BEAT_7K, SKIN_A);
			PlayConfig end = start.clone();
			end.setLanecover(0.37f);
			end.setLift(0.22f);
			end.setHidden(0.16f);
			end.setEnablelanecover(false);
			end.setEnablelift(true);
			end.setEnablehidden(true);
			end.setDuration(445);
			end.setHispeed(3.5f); // fixed hispeed is ON -> DURATION written, HISPEED skipped

			SettingsResolver.WriteBackResult wb = resolver.writeBackFromPlay(Mode.BEAT_7K, SKIN_A, start, end);
			checkEq(7, wb.written().size(), "all 3 heights + 3 toggles + duration written (hispeed skipped while fixed)");
			for (PlaySettingKey k : wb.written().keySet()) {
				checkEq(SettingTier.SESSION, wb.written().get(k), "key " + k + " written ONLY to SESSION");
			}
			check(!wb.written().containsKey(PlaySettingKey.HISPEED), "HISPEED skipped when fixhispeed != OFF");

			// MODE untouched!
			PlayConfig modePc = player.getMode7().getPlayconfig();
			checkFloat(0.20f, modePc.getLanecover(), "MODE lanecover untouched");
			checkFloat(0.10f, modePc.getLift(), "MODE lift untouched");
			checkFloat(0.05f, modePc.getHidden(), "MODE hidden untouched");
			check(modePc.isEnablelanecover(), "MODE enablelanecover untouched");
			check(!modePc.isEnablelift(), "MODE enablelift untouched");
			check(!modePc.isEnablehidden(), "MODE enablehidden untouched");
			checkEq(500, modePc.getDuration(), "MODE duration untouched");

			// Effective values now reflect SESSION edits
			checkFloat(0.37f, (Float) resolver.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A), "SESSION lanecover active");
			checkEq(true, resolver.effectiveValue(PlaySettingKey.ENABLE_LIFT, Mode.BEAT_7K, SKIN_A), "SESSION enableLift active");
			checkEq(true, resolver.effectiveValue(PlaySettingKey.ENABLE_HIDDEN, Mode.BEAT_7K, SKIN_A), "SESSION enableHidden active");

			// Also verify free hispeed (FIX_HISPEED_OFF) writes HISPEED and skips DURATION
			PlayConfig freeStart = resolver.resolvePlayConfig(Mode.BEAT_7K, SKIN_A);
			freeStart.setFixhispeed(PlayConfig.FIX_HISPEED_OFF);
			PlayConfig freeEnd = freeStart.clone();
			freeEnd.setHispeed(2.75f);
			freeEnd.setDuration(999);
			SettingsResolver.WriteBackResult freeWb = resolver.writeBackFromPlay(Mode.BEAT_7K, SKIN_A, freeStart, freeEnd);
			check(freeWb.written().containsKey(PlaySettingKey.HISPEED), "free HS writes HISPEED");
			check(!freeWb.written().containsKey(PlaySettingKey.DURATION), "free HS skips DURATION");
			checkEq(SettingTier.SESSION, freeWb.written().get(PlaySettingKey.HISPEED), "free HS written to SESSION");
		}

		// 2. Enabled SKIN A override: changing lanecover + enableHidden writes ONLY to Skin A; Skin B stays clean!
		{
			PlayerConfig player = new PlayerConfig();
			SettingsResolver resolver = new SettingsResolver(player);
			HierarchicalSettingsConfig h = player.getHierarchicalSettings();

			resolver.set(PlaySettingKey.LANECOVER, 0.20f, SettingTier.MODE, Mode.BEAT_7K, null);
			resolver.set(PlaySettingKey.ENABLE_HIDDEN, false, SettingTier.MODE, Mode.BEAT_7K, null);
			h.setSkinOverrideEnabled(Mode.BEAT_7K, SKIN_A, true);
			h.setDefaultSaveTarget(SettingTier.SKIN);
			resolver.set(PlaySettingKey.LANECOVER, 0.35f, SettingTier.SKIN, Mode.BEAT_7K, SKIN_A);

			PlayConfig start = resolver.resolvePlayConfig(Mode.BEAT_7K, SKIN_A);
			PlayConfig end = start.clone();
			end.setLanecover(0.41f);
			end.setEnablehidden(true);

			SettingsResolver.WriteBackResult wb = resolver.writeBackFromPlay(Mode.BEAT_7K, SKIN_A, start, end);
			checkEq(2, wb.written().size(), "only 2 changed keys written");
			checkEq(SettingTier.SKIN, wb.written().get(PlaySettingKey.LANECOVER), "lanecover written to SKIN A");
			checkEq(SettingTier.SKIN, wb.written().get(PlaySettingKey.ENABLE_HIDDEN), "enableHidden written to SKIN A");

			// Switch to Skin B (inherit / no override) -> sees clean MODE (ZERO bleed!)
			checkFloat(0.20f, (Float) resolver.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_B),
					"Skin B sees clean MODE lanecover 0.20 (zero bleed)");
			checkEq(false, resolver.effectiveValue(PlaySettingKey.ENABLE_HIDDEN, Mode.BEAT_7K, SKIN_B),
					"Skin B sees clean MODE enableHidden=false (zero bleed)");
			checkFloat(0.20f, player.getMode7().getPlayconfig().getLanecover(), "MODE lanecover still 0.20");
			check(!player.getMode7().getPlayconfig().isEnablehidden(), "MODE enableHidden still false");

			// Switch back to Skin A -> Skin A edits preserved!
			checkFloat(0.41f, (Float) resolver.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A),
					"Skin A lanecover 0.41 preserved");
			checkEq(true, resolver.effectiveValue(PlaySettingKey.ENABLE_HIDDEN, Mode.BEAT_7K, SKIN_A),
					"Skin A enableHidden=true preserved");
		}

		// 3. Unchanged fields on end-of-song/retry: Skin A=0.35, Mode=0.20, player changes nothing -> 0 keys written!
		{
			PlayerConfig player = new PlayerConfig();
			SettingsResolver resolver = new SettingsResolver(player);
			HierarchicalSettingsConfig h = player.getHierarchicalSettings();

			resolver.set(PlaySettingKey.LANECOVER, 0.20f, SettingTier.MODE, Mode.BEAT_7K, null);
			h.setSkinOverrideEnabled(Mode.BEAT_7K, SKIN_A, true);
			resolver.set(PlaySettingKey.LANECOVER, 0.35f, SettingTier.SKIN, Mode.BEAT_7K, SKIN_A);

			PlayConfig start = resolver.resolvePlayConfig(Mode.BEAT_7K, SKIN_A);
			PlayConfig end = start.clone();
			SettingsResolver.WriteBackResult wb = resolver.writeBackFromPlay(Mode.BEAT_7K, SKIN_A, start, end);
			check(wb.written().isEmpty(), "unchanged end-of-song writes 0 keys");
			checkFloat(0.20f, player.getMode7().getPlayconfig().getLanecover(), "MODE remains 0.20");
			checkFloat(0.35f, (Float) resolver.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A), "Skin A remains 0.35");
		}

		// 4. All 3 toggles + all 3 heights write back cleanly to MODE target too
		{
			PlayerConfig player = new PlayerConfig();
			SettingsResolver resolver = new SettingsResolver(player);
			PlayConfig start = resolver.resolvePlayConfig(Mode.BEAT_7K, null);
			PlayConfig end = start.clone();
			end.setEnablelanecover(!start.isEnablelanecover());
			end.setEnablelift(!start.isEnablelift());
			end.setEnablehidden(!start.isEnablehidden());
			end.setLanecover(0.42f);
			end.setLift(0.24f);
			end.setHidden(0.19f);

			SettingsResolver.WriteBackResult wb = resolver.writeBackFromPlay(Mode.BEAT_7K, null, start, end);
			checkEq(6, wb.written().size(), "all 3 toggles + 3 heights written to MODE");
			PlayConfig modePc = player.getMode7().getPlayconfig();
			checkEq(end.isEnablelanecover(), modePc.isEnablelanecover(), "MODE enablelanecover updated");
			checkEq(end.isEnablelift(), modePc.isEnablelift(), "MODE enablelift updated");
			checkEq(end.isEnablehidden(), modePc.isEnablehidden(), "MODE enablehidden updated");
			checkFloat(0.42f, modePc.getLanecover(), "MODE lanecover updated");
			checkFloat(0.24f, modePc.getLift(), "MODE lift updated");
			checkFloat(0.19f, modePc.getHidden(), "MODE hidden updated");
		}

		// 5. BATTLE 2P writeBackChanged writes ONLY changed 2P fields
		{
			PlayConfig target2P = new PlayConfig();
			target2P.setLanecover(0.15f);
			target2P.setLift(0.05f);
			target2P.setHidden(0.03f);
			target2P.setEnablelanecover(true);
			target2P.setEnablelift(false);
			target2P.setEnablehidden(false);
			target2P.setDuration(480);

			PlayConfig start2P = target2P.clone();
			// Pretend a skin/session override altered lift during start2P without user changing it during play
			start2P.setLift(0.30f);
			PlayConfig end2P = start2P.clone();
			end2P.setLanecover(0.29f);
			end2P.setEnablehidden(true);
			end2P.setHidden(0.11f);
			// lift stays 0.30 (unchanged between start2P & end2P) -> MUST NOT overwrite target2P's 0.05!

			int written = SettingsResolver.writeBackChanged(target2P, start2P, end2P);
			checkEq(3, written, "BATTLE 2P wrote exactly 3 changed fields");
			checkFloat(0.29f, target2P.getLanecover(), "2P lanecover updated");
			check(target2P.isEnablehidden(), "2P enableHidden updated");
			checkFloat(0.11f, target2P.getHidden(), "2P hidden updated");
			checkFloat(0.05f, target2P.getLift(), "2P unchanged lift NOT clobbered");
			checkEq(480, target2P.getDuration(), "2P unchanged duration NOT clobbered");
		}

		// 6. applyReplaySession keeps replay overrides strictly in SESSION
		{
			PlayerConfig player = new PlayerConfig();
			SettingsResolver resolver = new SettingsResolver(player);
			resolver.set(PlaySettingKey.DURATION, 450, SettingTier.MODE, Mode.BEAT_7K, null);

			PlayConfig replayCfg = new PlayConfig();
			replayCfg.setDuration(777);
			replayCfg.setLanecover(0.61f);
			resolver.applyReplaySession(Mode.BEAT_7K, replayCfg);

			checkEq(777, resolver.effectiveValue(PlaySettingKey.DURATION, Mode.BEAT_7K, null), "replay duration in SESSION");
			checkEq(450, player.getMode7().getPlayconfig().getDuration(), "MODE duration untouched by replay");
			resolver.undoSession(Mode.BEAT_7K);
			checkEq(450, resolver.effectiveValue(PlaySettingKey.DURATION, Mode.BEAT_7K, null), "undoSession restores MODE after replay");
		}

		passedSections++;
	}

	private static void testJsonPersistenceAndSessionDropOnRestart() throws Exception {
		Path tempRoot = Files.createTempDirectory("hierarchical-persist-");
		try {
			PlayerConfig p = new PlayerConfig();
			p.setId("persist1");
			p.setName("PersistTester");
			p.setEscAbortPressDuration(2200);
			SettingsResolver r = new SettingsResolver(p);
			HierarchicalSettingsConfig h = p.getHierarchicalSettings();

			h.setDefaultSaveTarget(SettingTier.SESSION);
			h.setModeFollowsGlobal(Mode.BEAT_7K, PlaySettingKey.DURATION, true);
			r.set(PlaySettingKey.DURATION, 390, SettingTier.GLOBAL, Mode.BEAT_7K, null);
			r.set(PlaySettingKey.LANECOVER, 0.27f, SettingTier.MODE, Mode.BEAT_7K, null);
			h.setSkinOverrideEnabled(Mode.BEAT_7K, SKIN_A, true);
			r.set(PlaySettingKey.LIFT, 0.19f, SettingTier.SKIN, Mode.BEAT_7K, SKIN_A);
			r.set(PlaySettingKey.ENABLE_LIFT, true, SettingTier.SKIN, Mode.BEAT_7K, SKIN_A);
			r.savePreset(0, "P0", Mode.BEAT_7K, SKIN_A);
			r.savePreset(1, "P1", Mode.BEAT_14K, null);
			r.savePreset(2, "P2", Mode.BEAT_7K, null);

			// Add SESSION values that MUST vanish across save/reload!
			r.set(PlaySettingKey.LANECOVER, 0.88f, SettingTier.SESSION, Mode.BEAT_7K, SKIN_A);
			r.set(PlaySettingKey.JUDGETIMING, 25, SettingTier.SESSION, Mode.BEAT_7K, SKIN_A);
			check(h.hasSessionValues(), "session values present before save");

			Files.createDirectories(tempRoot.resolve("persist1"));
			check(PlayerConfig.writeWithResult(tempRoot.toString(), p), "PlayerConfig.writeWithResult succeeded");

			PlayerConfig reloaded = PlayerConfig.readPlayerConfig(tempRoot.toString(), "persist1", ControllerBackend.JINPUT);
			check(reloaded != null, "reloaded player config non-null");
			HierarchicalSettingsConfig rh = reloaded.getHierarchicalSettings();
			SettingsResolver rr = new SettingsResolver(reloaded);

			checkEq(HierarchicalSettingsConfig.CURRENT_SCHEMA_VERSION, rh.getSchemaVersion(), "schemaVersion=1 persisted");
			checkEq(2200, reloaded.getEscAbortPressDuration(), "escAbortPressDuration persisted");
			checkEq(SettingTier.SESSION, rh.getDefaultSaveTarget(), "defaultSaveTarget persisted");
			check(!rh.hasSessionValues(), "SESSION vanished on restart");
			check(rh.isModeFollowingGlobal(Mode.BEAT_7K, PlaySettingKey.DURATION), "modes[].followGlobal persisted");
			checkEq(390, rr.effectiveValue(PlaySettingKey.DURATION, Mode.BEAT_7K, SKIN_A), "GLOBAL duration persisted");
			checkFloat(0.27f, (Float) rr.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A),
					"MODE lanecover 0.27 restored (SESSION 0.88 dropped)");
			checkEq(0, rr.effectiveValue(PlaySettingKey.JUDGETIMING, Mode.BEAT_7K, SKIN_A),
					"PLAYER SESSION judgetiming dropped");
			checkFloat(0.19f, (Float) rr.effectiveValue(PlaySettingKey.LIFT, Mode.BEAT_7K, SKIN_A), "SKIN lift persisted");
			checkEq(true, rr.effectiveValue(PlaySettingKey.ENABLE_LIFT, Mode.BEAT_7K, SKIN_A), "SKIN enableLift persisted");
			checkEq("P0", rh.getPreset(0).getName(), "preset 0 persisted");
			checkEq("P1", rh.getPreset(1).getName(), "preset 1 persisted");
			checkEq("P2", rh.getPreset(2).getName(), "preset 2 persisted");
		} finally {
			deleteTree(tempRoot);
		}
		passedSections++;
	}

	private static void testPlayerProfileSwitchIsolation() throws Exception {
		Path tempRoot = Files.createTempDirectory("hierarchical-switch-");
		Path sysConfigPath = tempRoot.resolve("config_sys.json");
		try {
			Config config = new Config();
			config.setPlayerpath(tempRoot.toString());
			config.setPlayername("alice");

			// Create Player A ("alice")
			Files.createDirectories(tempRoot.resolve("alice"));
			Files.createDirectories(tempRoot.resolve("bob"));
			PlayerConfig alice = new PlayerConfig();
			alice.setId("alice");
			alice.setName("Alice");
			alice.setEscAbortPressDuration(800);
			SettingsResolver rA = new SettingsResolver(alice);
			alice.getHierarchicalSettings().setModeFollowsGlobal(Mode.BEAT_7K, PlaySettingKey.DURATION, true);
			rA.set(PlaySettingKey.DURATION, 320, SettingTier.GLOBAL, Mode.BEAT_7K, null);
			rA.set(PlaySettingKey.LANECOVER, 0.25f, SettingTier.MODE, Mode.BEAT_7K, null);
			alice.getHierarchicalSettings().setSkinOverrideEnabled(Mode.BEAT_7K, SKIN_A, true);
			rA.set(PlaySettingKey.LIFT, 0.15f, SettingTier.SKIN, Mode.BEAT_7K, SKIN_A);
			rA.savePreset(0, "AlicePreset", Mode.BEAT_7K, SKIN_A);
			// Active transient SESSION on Alice: preserved in-memory during prepare, NEVER persisted to disk
			rA.set(PlaySettingKey.LANECOVER, 0.77f, SettingTier.SESSION, Mode.BEAT_7K, SKIN_A);
			check(PlayerConfig.writeWithResult(tempRoot.toString(), alice), "wrote Alice profile");

			// Create Player B ("bob")
			PlayerConfig bobInit = new PlayerConfig();
			bobInit.setId("bob");
			bobInit.setName("Bob");
			bobInit.setEscAbortPressDuration(2400);
			SettingsResolver rBInit = new SettingsResolver(bobInit);
			bobInit.getHierarchicalSettings().setModeFollowsGlobal(Mode.BEAT_7K, PlaySettingKey.DURATION, true);
			rBInit.set(PlaySettingKey.DURATION, 640, SettingTier.GLOBAL, Mode.BEAT_7K, null);
			rBInit.set(PlaySettingKey.LANECOVER, 0.44f, SettingTier.MODE, Mode.BEAT_7K, null);
			bobInit.getHierarchicalSettings().setSkinOverrideEnabled(Mode.BEAT_7K, SKIN_B, true);
			rBInit.set(PlaySettingKey.HIDDEN, 0.21f, SettingTier.SKIN, Mode.BEAT_7K, SKIN_B);
			rBInit.savePreset(0, "BobPreset", Mode.BEAT_7K, SKIN_B);
			check(PlayerConfig.writeWithResult(tempRoot.toString(), bobInit), "wrote Bob profile");

			// 1. Switch A -> B via prepare + commitToPath (isolated temp config_sys.json, zero repo writes!)
			PlayerProfileSwitchHelper.SwitchResult toB = PlayerProfileSwitchHelper.prepare(config, alice, "bob");
			check(toB.ok(), "prepare A->B ok: " + toB.problems());
			checkEq("alice", toB.fromId(), "fromId == alice");
			checkEq("bob", toB.toId(), "toId == bob");
			check(toB.problems().isEmpty(), "zero switch problems");
			check(alice.getHierarchicalSettings().hasSessionValues(),
					"Alice in-memory SESSION draft preserved during prepare (never lost before commit!)");

			PlayerConfig bob = toB.target();
			check(bob != null, "loaded Bob target non-null");
			List<String> isolationAB = PlayerProfileSwitchHelper.verifyIsolation(alice, bob);
			check(isolationAB.isEmpty(), "verifyIsolation(A, B) must be EMPTY, got: " + isolationAB);
			check(!PlayerProfileSwitchHelper.verifyIsolation(bob, bob).isEmpty(),
					"verifyIsolation(B, B) detects shared instance");

			PlayerProfileSwitchHelper.CommitResult committedB = PlayerProfileSwitchHelper.commitToPath(config, toB, sysConfigPath);
			check(committedB.isSuccess(), "commitToPath A->B succeeded");
			checkEq(PlayerProfileSwitchHelper.CommitStatus.APPLIED_IMMEDIATELY, committedB.status(), "offline commit status");
			checkEq("bob", config.getPlayername(), "config.playername updated to bob");
			check(Files.exists(sysConfigPath), "temp config_sys.json written by commitToPath");
			String persistedSys = Files.readString(sysConfigPath, StandardCharsets.UTF_8);
			check(persistedSys.contains("\"bob\""), "temp config_sys.json persists playername=bob");

			// Verify Bob's exact loaded state (zero Alice bleed)
			SettingsResolver rB = new SettingsResolver(bob);
			checkEq(2400, bob.getEscAbortPressDuration(), "Bob escAbortPressDuration == 2400");
			checkEq(640, rB.effectiveValue(PlaySettingKey.DURATION, Mode.BEAT_7K, SKIN_B), "Bob GLOBAL duration == 640");
			checkFloat(0.44f, (Float) rB.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_B), "Bob MODE lanecover == 0.44");
			checkFloat(0.21f, (Float) rB.effectiveValue(PlaySettingKey.HIDDEN, Mode.BEAT_7K, SKIN_B), "Bob SKIN_B hidden == 0.21");
			checkEq("BobPreset", bob.getHierarchicalSettings().getPreset(0).getName(), "Bob preset intact");
			check(!bob.getHierarchicalSettings().hasSessionValues(), "Bob starts with zero SESSION");

			// 2. Heavily mutate Bob (Global, Mode, Skin, Preset, Session, escAbortPressDuration)
			bob.setEscAbortPressDuration(3100);
			rB.set(PlaySettingKey.DURATION, 700, SettingTier.GLOBAL, Mode.BEAT_7K, null);
			rB.set(PlaySettingKey.LANECOVER, 0.52f, SettingTier.MODE, Mode.BEAT_7K, null);
			bob.getHierarchicalSettings().setSkinOverrideEnabled(Mode.BEAT_7K, SKIN_A, true);
			rB.set(PlaySettingKey.LIFT, 0.49f, SettingTier.SKIN, Mode.BEAT_7K, SKIN_A);
			rB.savePreset(0, "BobMutated", Mode.BEAT_7K, SKIN_A);
			rB.set(PlaySettingKey.LANECOVER, 0.91f, SettingTier.SESSION, Mode.BEAT_7K, SKIN_A);

			// 3. Switch B -> A via prepare + commitToPath
			PlayerProfileSwitchHelper.SwitchResult toA = PlayerProfileSwitchHelper.prepare(config, bob, "alice");
			check(toA.ok(), "prepare B->A ok: " + toA.problems());
			PlayerConfig aliceReloaded = toA.target();
			check(PlayerProfileSwitchHelper.verifyIsolation(bob, aliceReloaded).isEmpty(), "verifyIsolation(B, A') EMPTY");
			check(PlayerProfileSwitchHelper.verifyIsolation(alice, aliceReloaded).isEmpty(), "A' is a fresh instance");
			check(PlayerProfileSwitchHelper.commitToPath(config, toA, sysConfigPath).isSuccess(), "commitToPath B->A succeeded");
			checkEq("alice", config.getPlayername(), "config.playername restored to alice");

			// Verify Alice reloaded cleanly with ZERO Bob contamination and ZERO stale Alice SESSION!
			SettingsResolver rAReloaded = new SettingsResolver(aliceReloaded);
			checkEq(800, aliceReloaded.getEscAbortPressDuration(), "Alice escAbortPressDuration == 800");
			checkEq(320, rAReloaded.effectiveValue(PlaySettingKey.DURATION, Mode.BEAT_7K, SKIN_A), "Alice GLOBAL duration == 320");
			checkFloat(0.25f, (Float) rAReloaded.effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A),
					"Alice MODE lanecover == 0.25 (stale 0.77 session dropped on disk, Bob 0.52 absent)");
			checkFloat(0.15f, (Float) rAReloaded.effectiveValue(PlaySettingKey.LIFT, Mode.BEAT_7K, SKIN_A),
					"Alice SKIN_A lift == 0.15 (Bob 0.49 absent)");
			checkEq("AlicePreset", aliceReloaded.getHierarchicalSettings().getPreset(0).getName(), "Alice preset intact");
			check(!aliceReloaded.getHierarchicalSettings().hasSessionValues(), "Alice reloaded with ZERO stale SESSION");

			// 4. Invalid and missing player IDs rejected cleanly without touching config or active profile SESSION draft
			rAReloaded.set(PlaySettingKey.LIFT, 0.66f, SettingTier.SESSION, Mode.BEAT_7K, SKIN_A);
			for (String badId : new String[] { null, "", "../escape", "nonexistent_player" }) {
				PlayerProfileSwitchHelper.SwitchResult bad = PlayerProfileSwitchHelper.prepare(config, aliceReloaded, badId);
				check(!bad.ok(), "bad id rejected: " + badId);
				check(bad.target() == null, "bad id target is null");
				check(!bad.problems().isEmpty(), "bad id reports problem");
				checkEq("alice", config.getPlayername(), "config.playername unchanged on failed switch");
				checkFloat(0.66f, (Float) rAReloaded.effectiveValue(PlaySettingKey.LIFT, Mode.BEAT_7K, SKIN_A),
						"active profile SESSION draft preserved on failed prepare: " + badId);
				check(!PlayerProfileSwitchHelper.commitToPath(config, bad, sysConfigPath).isSuccess(),
						"commitToPath rejects failed SwitchResult");
			}
			checkEq(800, aliceReloaded.getEscAbortPressDuration(), "active profile Alice intact after rejected switches");
		} finally {
			deleteTree(tempRoot);
		}
		passedSections++;
	}

	private static void testMainControllerPendingSwitchAndFailurePreservesSession() throws Exception {
		Path tempRoot = Files.createTempDirectory("maincontroller-switch-");
		Path sysConfigPath = tempRoot.resolve("config_sys.json");
		Path unwritableDirPath = tempRoot.resolve("unwritable_dir_as_file");
		Files.createDirectories(unwritableDirPath);
		try {
			Files.createDirectories(tempRoot.resolve("alice"));
			Files.createDirectories(tempRoot.resolve("bob"));

			Config config = new Config();
			config.setPlayerpath(tempRoot.toString());
			config.setPlayername("alice");

			PlayerConfig alice = new PlayerConfig();
			alice.setId("alice");
			alice.setName("Alice");
			SettingsResolver rAlice = new SettingsResolver(alice);
			rAlice.set(PlaySettingKey.LIFT, 0.16f, SettingTier.MODE, Mode.BEAT_7K, null);
			check(PlayerConfig.writeWithResult(tempRoot.toString(), alice), "wrote alice");

			PlayerConfig bob = new PlayerConfig();
			bob.setId("bob");
			bob.setName("Bob");
			SettingsResolver rBob = new SettingsResolver(bob);
			rBob.set(PlaySettingKey.LIFT, 0.42f, SettingTier.MODE, Mode.BEAT_7K, null);
			check(PlayerConfig.writeWithResult(tempRoot.toString(), bob), "wrote bob");

			// Active in-memory SESSION draft on Alice that must survive failed switch attempts
			rAlice.set(PlaySettingKey.LIFT, 0.77f, SettingTier.SESSION, Mode.BEAT_7K, null);

			MainController main = allocate(MainController.class);
			setField(main, MainController.class, "config", config);
			setField(main, MainController.class, "player", alice);
			invokePackageMethod(main, MainController.class, "setSystemConfigPathForTest",
					new Class<?>[] { Path.class }, unwritableDirPath);

			// 1. Failing disk write MUST return FAILED / false, NEVER split-brain, NEVER drop Alice's SESSION draft
			PlayerProfileSwitchHelper.SwitchResult prep = main.preparePlayerProfileSwitch("bob");
			check(prep.ok(), "prepare alice->bob ok");
			PlayerProfileSwitchHelper.CommitResult failedCommit = main.requestPlayerProfileSwitch(prep);
			checkEq(PlayerProfileSwitchHelper.CommitStatus.FAILED, failedCommit.status(), "unwritable config_sys fails cleanly");
			check(!failedCommit.isSuccess(), "failedCommit.isSuccess() == false");
			check(!main.commitPlayerProfileSwitch(prep), "commitPlayerProfileSwitch returns false on IO failure");
			checkEq("alice", config.getPlayername(), "live config.playername stays alice on IO failure");
			checkEq("alice", main.getPlayerConfig().getId(), "getPlayerConfig() stays alice on IO failure");
			checkEq("alice", main.createSettingsResolver().player().getId(), "createSettingsResolver() stays alice on IO failure");
			checkEq(null, main.getPendingPlayerSwitchId(), "pendingPlayerSwitchId stays null on IO failure");
			checkFloat(0.77f, (Float) rAlice.effectiveValue(PlaySettingKey.LIFT, Mode.BEAT_7K, null),
					"Alice SESSION draft 0.77 preserved after commit IO failure");

			// 2. Valid temp config_sys.json path -> PENDING_RESTART with ZERO split-brain
			invokePackageMethod(main, MainController.class, "setSystemConfigPathForTest",
					new Class<?>[] { Path.class }, sysConfigPath);
			PlayerProfileSwitchHelper.CommitResult staged = main.requestPlayerProfileSwitch(prep);
			checkEq(PlayerProfileSwitchHelper.CommitStatus.PENDING_RESTART, staged.status(), "staged as PENDING_RESTART");
			check(staged.isSuccess() && staged.isRestartRequired(), "staged isSuccess & isRestartRequired");
			checkEq("alice", staged.activePlayerId(), "activePlayerId stays alice");
			checkEq("bob", staged.pendingPlayerId(), "pendingPlayerId is bob");
			// Consistency invariant (D2 finding #2): ALL live accessors remain consistently alice!
			checkEq("alice", config.getPlayername(), "live config.playername remains alice (no split-brain)");
			checkEq("alice", main.getPlayerConfig().getId(), "live getPlayerConfig().getId() remains alice");
			checkEq("alice", main.createSettingsResolver().player().getId(), "live createSettingsResolver() remains alice");
			checkEq("bob", main.getPendingPlayerSwitchId(), "pendingPlayerSwitchId == bob");
			check(Files.readString(sysConfigPath, StandardCharsets.UTF_8).contains("\"bob\""),
					"persisted temp config_sys.json points next launch to bob");

			// 3. Shutdown saveConfigAndReportPlayerResult() saves Alice to Alice's folder AND keeps next-launch config_sys on bob!
			rAlice.set(PlaySettingKey.LANECOVER, 0.33f, SettingTier.MODE, Mode.BEAT_7K, null);
			check(main.saveConfigAndReportPlayerResult(), "shutdown saveConfig succeeded");
			checkEq("alice", config.getPlayername(), "live config still alice after shutdown save");
			check(Files.readString(sysConfigPath, StandardCharsets.UTF_8).contains("\"bob\""),
					"shutdown saveConfig preserves pending next-launch playername=bob on disk");
			PlayerConfig aliceDisk = PlayerConfig.readPlayerConfig(tempRoot.toString(), "alice", config.getControllerBackend());
			PlayerConfig bobDisk = PlayerConfig.readPlayerConfig(tempRoot.toString(), "bob", config.getControllerBackend());
			checkFloat(0.33f, aliceDisk.getPlayConfig(Mode.BEAT_7K).getPlayconfig().getLanecover(),
					"Alice's 0.33 saved to Alice's own profile");
			checkFloat(0.42f, bobDisk.getPlayConfig(Mode.BEAT_7K).getPlayconfig().getLift(),
					"Bob's profile untouched by Alice's shutdown save");

			// 4. Cancel pending switch restores config_sys.json back to alice
			check(main.cancelPendingPlayerProfileSwitch(), "cancel pending switch ok");
			checkEq(null, main.getPendingPlayerSwitchId(), "pendingPlayerSwitchId cleared");
			check(Files.readString(sysConfigPath, StandardCharsets.UTF_8).contains("\"alice\""),
					"persisted config_sys.json restored to alice after cancel");

			// 5. Corrupt target JSON (unmatched brace) MUST fail strictly at prepare, create NO config_backup.json,
			//    and preserve existing pending switch, config_sys.json, active player, and Alice's SESSION draft!
			Files.createDirectories(tempRoot.resolve("carol"));
			PlayerConfig carol = new PlayerConfig();
			carol.setId("carol");
			carol.setName("Carol");
			check(PlayerConfig.writeWithResult(tempRoot.toString(), carol), "wrote valid carol");
			PlayerProfileSwitchHelper.SwitchResult prepCarol = main.preparePlayerProfileSwitch("carol");
			check(prepCarol.ok(), "prepare alice->carol ok");
			check(main.requestPlayerProfileSwitch(prepCarol).isSuccess(), "stage valid pending=carol");
			checkEq("carol", main.getPendingPlayerSwitchId(), "pendingPlayerSwitchId == carol before corrupt bob test");

			Path bobConfigPath = tempRoot.resolve("bob").resolve("config_player.json");
			byte[] validBobBytes = Files.readAllBytes(bobConfigPath);
			Files.writeString(bobConfigPath, "{\"id\":\"bob\",\"name\":\"Broken\"", StandardCharsets.UTF_8);

			PlayerProfileSwitchHelper.SwitchResult badBobPrep = main.preparePlayerProfileSwitch("bob");
			check(!badBobPrep.ok(), "corrupt bob JSON MUST fail prepare strictly");
			check(badBobPrep.target() == null, "corrupt bob target is null");
			check(!Files.exists(tempRoot.resolve("bob").resolve("config_backup.json")),
					"strict switch load MUST NOT create config_backup.json in bob/");
			PlayerProfileSwitchHelper.CommitResult badBobCommit = main.requestPlayerProfileSwitch(badBobPrep);
			checkEq(PlayerProfileSwitchHelper.CommitStatus.FAILED, badBobCommit.status(), "commit of failed badBobPrep fails");
			checkEq("carol", badBobCommit.pendingPlayerId(), "failed commit preserves prior pending=carol in CommitResult");
			checkEq("carol", main.getPendingPlayerSwitchId(), "failed commit preserves main.pendingPlayerSwitchId=carol");
			check(Files.readString(sysConfigPath, StandardCharsets.UTF_8).contains("\"carol\""),
					"config_sys.json untouched on corrupt target");
			checkEq("alice", config.getPlayername(), "live config stays alice");
			checkFloat(0.77f, (Float) rAlice.effectiveValue(PlaySettingKey.LIFT, Mode.BEAT_7K, null),
					"Alice SESSION draft 0.77 preserved on corrupt bob");

			// 6. Post-prepare invalidation: bob valid at prepare, then corrupted (and deleted) BEFORE commit -> commit MUST fail!
			Files.write(bobConfigPath, validBobBytes);
			PlayerProfileSwitchHelper.SwitchResult validBobPrep = main.preparePlayerProfileSwitch("bob");
			check(validBobPrep.ok(), "re-prepared valid bob ok");
			Files.writeString(bobConfigPath, "{\"id\":\"bob\",", StandardCharsets.UTF_8);
			PlayerProfileSwitchHelper.CommitResult postCorruptCommit = main.requestPlayerProfileSwitch(validBobPrep);
			checkEq(PlayerProfileSwitchHelper.CommitStatus.FAILED, postCorruptCommit.status(),
					"post-prepare corruption MUST block commit");
			check(!main.commitPlayerProfileSwitch(validBobPrep), "commitPlayerProfileSwitch returns false after post-prepare corruption");
			checkEq("carol", main.getPendingPlayerSwitchId(), "prior pending=carol preserved after post-prepare corruption");
			check(Files.readString(sysConfigPath, StandardCharsets.UTF_8).contains("\"carol\""),
					"config_sys.json stays carol after post-prepare corruption");
			check(!Files.exists(tempRoot.resolve("bob").resolve("config_backup.json")),
					"post-prepare recheck MUST NOT create config_backup.json");

			Files.deleteIfExists(bobConfigPath);
			PlayerProfileSwitchHelper.CommitResult postDeleteCommit = main.requestPlayerProfileSwitch(validBobPrep);
			checkEq(PlayerProfileSwitchHelper.CommitStatus.FAILED, postDeleteCommit.status(),
					"post-prepare deleted config MUST block commit");
			checkEq("carol", main.getPendingPlayerSwitchId(), "prior pending=carol preserved after post-prepare deletion");
			checkFloat(0.77f, (Float) rAlice.effectiveValue(PlaySettingKey.LIFT, Mode.BEAT_7K, null),
					"Alice SESSION draft 0.77 still intact");

			// 7. Valid legacy config.json profile (no config_player.json) succeeds cleanly!
			Files.createDirectories(tempRoot.resolve("dave"));
			Files.writeString(tempRoot.resolve("dave").resolve("config.json"),
					"{\"name\":\"LegacyDave\",\"judgetiming\":14}", StandardCharsets.UTF_8);
			PlayerProfileSwitchHelper.SwitchResult legacyPrep = main.preparePlayerProfileSwitch("dave");
			check(legacyPrep.ok(), "valid legacy config.json profile prepares ok: " + legacyPrep.problems());
			checkEq("dave", legacyPrep.target().getId(), "legacy target id == dave");
			checkEq("LegacyDave", legacyPrep.target().getName(), "legacy target name loaded");
			checkEq(14, legacyPrep.target().getJudgetiming(), "legacy target judgetiming loaded");
			PlayerProfileSwitchHelper.CommitResult legacyCommit = main.requestPlayerProfileSwitch(legacyPrep);
			checkEq(PlayerProfileSwitchHelper.CommitStatus.PENDING_RESTART, legacyCommit.status(),
					"valid legacy config.json stages PENDING_RESTART");
			checkEq("dave", main.getPendingPlayerSwitchId(), "pendingPlayerSwitchId == dave");
			check(Files.readString(sysConfigPath, StandardCharsets.UTF_8).contains("\"dave\""),
					"config_sys.json updated to dave");

			// 8. Corrupt legacy config.json fails strictly without modifying pending=dave
			Files.createDirectories(tempRoot.resolve("badlegacy"));
			Files.writeString(tempRoot.resolve("badlegacy").resolve("config.json"), "{broken", StandardCharsets.UTF_8);
			PlayerProfileSwitchHelper.SwitchResult badLegacyPrep = main.preparePlayerProfileSwitch("badlegacy");
			check(!badLegacyPrep.ok(), "corrupt legacy config.json fails strictly");
			checkEq("dave", main.getPendingPlayerSwitchId(), "pending=dave preserved after corrupt legacy attempt");

			// 9. Regular startup PlayerConfig.readPlayerConfig STILL preserves legacy fallback on corrupt JSON
			Files.writeString(bobConfigPath, "{\"id\":\"bob\",", StandardCharsets.UTF_8);
			PlayerConfig startupFallback = PlayerConfig.readPlayerConfig(tempRoot.toString(), "bob", config.getControllerBackend());
			check(startupFallback != null && "bob".equals(startupFallback.getId()),
					"regular startup readPlayerConfig fallback remains intact");
		} finally {
			deleteTree(tempRoot);
		}
		passedSections++;
	}

	private static void testRealBmsPlayerSessionLifecycleAcrossSongsAndMenus() throws Exception {
		// Exact D2 finding #4 reproduction using headless BMSPlayer instances (no GL/window)
		PlayerConfig player = new PlayerConfig();
		player.setId("session_lifecycle");
		SkinConfig play7Skin = new SkinConfig(SKIN_A);
		player.getSkin()[SkinType.PLAY_7KEYS.getId()] = play7Skin;
		SettingsResolver resolver = new SettingsResolver(player);
		resolver.set(PlaySettingKey.LIFT, 0.16f, SettingTier.MODE, Mode.BEAT_7K, null);
		player.getHierarchicalSettings().setDefaultSaveTarget(SettingTier.SESSION);

		MainController main = allocate(MainController.class);
		setField(main, MainController.class, "player", player);

		// Case A: Normal finish (STATE_FINISHED) -> menu open/close during same play keeps SESSION; saveConfig(0) + shutdown + dispose clears SESSION for Song 2
		BMSPlayer song1 = createHeadlessBmsPlayer(main, player, Mode.BEAT_7K, BMSPlayer.STATE_PLAY);
		PlayConfig song1Play = (PlayConfig) invokePackageMethod(song1, BMSPlayer.class, "resolvePlayConfig", new Class<?>[] { int.class }, 0);
		attachHeadlessLaneRenderer(song1, song1Play);
		checkFloat(0.16f, song1Play.getLift(), "Song 1 starts with MODE LIFT 0.16");

		// Simulate in-play adjustment to 0.81 and menu open/close cycles within the SAME play
		song1Play.setLift(0.81f);
		resolver.set(PlaySettingKey.LIFT, 0.81f, SettingTier.SESSION, Mode.BEAT_7K, SKIN_A);
		song1.toggleInGameMenu();
		check(main.getInGameMenuState().isLivePlayMenu(), "Song 1 opened LIVE_PLAY_MENU");
		checkFloat(0.81f, (Float) resolver.effectiveValue(PlaySettingKey.LIFT, Mode.BEAT_7K, SKIN_A),
				"opening menu MUST NOT clear same-play SESSION");
		song1.toggleInGameMenu();
		check(!main.getInGameMenuState().isOpen(), "Song 1 closed LIVE_PLAY_MENU");
		checkFloat(0.81f, (Float) resolver.effectiveValue(PlaySettingKey.LIFT, Mode.BEAT_7K, SKIN_A),
				"closing menu MUST NOT clear same-play SESSION");

		// Finish Song 1: saveConfig(0) -> shutdown() -> dispose()
		setField(song1, BMSPlayer.class, "state", BMSPlayer.STATE_FINISHED);
		invokePackageMethod(song1, BMSPlayer.class, "saveConfig", new Class<?>[] { int.class }, 0);
		checkFloat(0.16f, player.getPlayConfig(Mode.BEAT_7K).getPlayconfig().getLift(),
				"saveConfig(0) MUST NOT leak SESSION 0.81 into MODE");
		song1.shutdown();
		song1.dispose();

		// Song 2 on same PlayerConfig MUST NOT inherit Song 1's SESSION 0.81!
		BMSPlayer song2 = createHeadlessBmsPlayer(main, player, Mode.BEAT_7K, BMSPlayer.STATE_PRELOAD);
		PlayConfig song2Play = (PlayConfig) invokePackageMethod(song2, BMSPlayer.class, "resolvePlayConfig", new Class<?>[] { int.class }, 0);
		check(!player.getHierarchicalSettings().hasSessionValues(), "hasSessionValues == false after Song 1 exit");
		checkFloat(0.16f, song2Play.getLift(), "Song 2 resolves clean MODE LIFT 0.16 (NOT stale 0.81)");
		checkFloat(0.16f, player.getPlayConfig(Mode.BEAT_7K).getPlayconfig().getLift(), "MODE LIFT remains 0.16");

		// Case B: Failed/aborted play (STATE_FAILED) -> saveConfig(0) -> shutdown() -> next song starts clean
		attachHeadlessLaneRenderer(song2, song2Play);
		song2Play.setLift(0.72f);
		setField(song2, BMSPlayer.class, "state", BMSPlayer.STATE_FAILED);
		invokePackageMethod(song2, BMSPlayer.class, "saveConfig", new Class<?>[] { int.class }, 0);
		check(player.getHierarchicalSettings().hasSessionValues(), "saveConfig(0) wrote 0.72 to SESSION before exit");
		song2.shutdown();
		check(!player.getHierarchicalSettings().hasSessionValues(), "shutdown() clears SESSION after failed play");

		// Case C: Pre-set SESSION on Select for Song 3 BEFORE MainController disposes old Song 2 -> old Song 2 dispose() MUST NOT wipe Song 3's fresh SESSION!
		resolver.set(PlaySettingKey.LIFT, 0.55f, SettingTier.SESSION, Mode.BEAT_7K, SKIN_A);
		song2.dispose();
		check(player.getHierarchicalSettings().hasSessionValues(),
				"already-shutdown Song 2 dispose() MUST NOT wipe Song 3 pre-set SESSION");
		BMSPlayer song3 = createHeadlessBmsPlayer(main, player, Mode.BEAT_7K, BMSPlayer.STATE_PRELOAD);
		PlayConfig song3Play = (PlayConfig) invokePackageMethod(song3, BMSPlayer.class, "resolvePlayConfig", new Class<?>[] { int.class }, 0);
		checkFloat(0.55f, song3Play.getLift(), "Song 3 receives its own pre-set SESSION 0.55");

		// Case D: Quick Retry (PLAY -> PLAY where dispose() runs directly before new BMSPlayer) clears Song 3's SESSION
		song3.dispose();
		check(!player.getHierarchicalSettings().hasSessionValues(), "quick-retry dispose() clears previous attempt SESSION");
		BMSPlayer retry = createHeadlessBmsPlayer(main, player, Mode.BEAT_7K, BMSPlayer.STATE_PRELOAD);
		PlayConfig retryPlay = (PlayConfig) invokePackageMethod(retry, BMSPlayer.class, "resolvePlayConfig", new Class<?>[] { int.class }, 0);
		checkFloat(0.16f, retryPlay.getLift(), "quick-retry starts fresh at MODE 0.16");
		retry.dispose();

		passedSections++;
	}

	private static BMSPlayer createHeadlessBmsPlayer(MainController main, PlayerConfig player, Mode mode, int state) throws Exception {
		BMSModel model = new BMSModel();
		model.setMode(mode);
		PlayerResource resource = allocate(PlayerResource.class);
		setField(resource, PlayerResource.class, "pconfig", player);
		setField(resource, PlayerResource.class, "model", model);

		BMSPlayer bmsPlayer = allocate(BMSPlayer.class);
		setField(bmsPlayer, bms.player.beatoraja.MainState.class, "main", main);
		setField(bmsPlayer, bms.player.beatoraja.MainState.class, "resource", resource);
		setField(bmsPlayer, BMSPlayer.class, "model", model);
		setField(bmsPlayer, BMSPlayer.class, "state", state);
		setField(bmsPlayer, BMSPlayer.class, "players", java.lang.reflect.Array.newInstance(
				Class.forName("bms.player.beatoraja.play.BMSPlayer$PlayerProperty"), 1));
		return bmsPlayer;
	}

	private static void attachHeadlessLaneRenderer(BMSPlayer bmsPlayer, PlayConfig playConfig) throws Exception {
		LaneRenderer lr = allocate(LaneRenderer.class);
		setField(lr, LaneRenderer.class, "playconfig", playConfig);
		Class<?> ppClass = Class.forName("bms.player.beatoraja.play.BMSPlayer$PlayerProperty");
		Object pp = allocate(ppClass);
		setField(pp, ppClass, "lanerender", lr);
		Field playersField = BMSPlayer.class.getDeclaredField("players");
		playersField.setAccessible(true);
		Object[] players = (Object[]) playersField.get(bmsPlayer);
		players[0] = pp;
	}

	@SuppressWarnings("unchecked")
	private static <T> T allocate(Class<T> type) throws Exception {
		Field f = Unsafe.class.getDeclaredField("theUnsafe");
		f.setAccessible(true);
		Unsafe unsafe = (Unsafe) f.get(null);
		return (T) unsafe.allocateInstance(type);
	}

	private static void setField(Object target, Class<?> owner, String name, Object value) throws Exception {
		Field f = owner.getDeclaredField(name);
		f.setAccessible(true);
		f.set(target, value);
	}

	private static Object invokePackageMethod(Object target, Class<?> owner, String name, Class<?>[] paramTypes, Object... args) throws Exception {
		Method m = owner.getDeclaredMethod(name, paramTypes);
		m.setAccessible(true);
		return m.invoke(target, args);
	}

	private static void deleteTree(Path root) throws IOException {
		if (root == null || !Files.exists(root)) {
			return;
		}
		Files.walkFileTree(root, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
				Files.deleteIfExists(file);
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
				Files.deleteIfExists(dir);
				return FileVisitResult.CONTINUE;
			}
		});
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

	private static void checkFloat(float expected, float actual, String message) {
		if (Float.floatToIntBits(expected) != Float.floatToIntBits(actual) && Math.abs(expected - actual) > 1e-6f) {
			throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
		}
	}
}
