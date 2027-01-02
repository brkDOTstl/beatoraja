package bms.player.beatoraja.menu;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.IntIntMap;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.ClearType;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.IRConfig;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainController.IRStatus;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlaySide;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerInformation;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.RivalDataAccessor;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.SystemSoundManager;
import bms.player.beatoraja.TestFiles;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.ir.IRPlayerData;
import bms.player.beatoraja.ir.IRScoreData;
import bms.player.beatoraja.ir.RankingData;
import bms.player.beatoraja.ir.RankingDataCache;
import bms.player.beatoraja.play.GrooveGauge;
import bms.player.beatoraja.play.PlayProvenance;
import bms.player.beatoraja.play.PrimaryScoringSelection;
import bms.player.beatoraja.result.AbstractResult;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.result.MusicResultSkin;
import bms.player.beatoraja.select.MusicSelectSkin;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.ScoreDataCache;
import bms.player.beatoraja.skin.Skin;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinImage;
import bms.player.beatoraja.skin.SkinNumber;
import bms.player.beatoraja.skin.SkinObject;
import bms.player.beatoraja.skin.SkinProperty;
import bms.player.beatoraja.skin.SkinSlider;
import bms.player.beatoraja.skin.SkinText;
import bms.player.beatoraja.skin.SkinType;
import bms.player.beatoraja.skin.property.BooleanProperty;
import bms.player.beatoraja.skin.property.BooleanPropertyFactory;
import bms.player.beatoraja.skin.property.IntegerProperty;
import bms.player.beatoraja.skin.property.IntegerPropertyFactory;
import bms.player.beatoraja.skin.property.StringProperty;
import bms.player.beatoraja.skin.property.StringPropertyFactory;
import bms.player.beatoraja.song.SongData;

/**
 * Headless regression suite for Phase 7J:
 * - Track 1: FloatingPanelLayout scale curve, clamps, handle detection, independent Skin/Hotkey
 *   layout persistence, 3840->640->3840 cross-resolution restoration, and resetPanelLayout.
 * - Track 2: Engine-level cross-skin offline Rival (Select) + Result screen offline Local Ranking,
 *   RankingData.updateLocalScores, BooleanPropertyFactory 50/51 load gate, StringPropertyFactory 1020,
 *   Skin.prepare Select/Result rewrites & exclusions, and MusicResult lifecycle.
 */
public final class Phase7JOfflineRivalAndFloatingTest {

	private static int passedSections;
	private static int passedChecks;

	public static void main(String[] args) throws Exception {
		testSection1FloatingScaleAndHandles();
		testSection2FloatingControllersPersistenceAndReset();
		testSection3RankingDataUpdateLocalScores();
		testSection4IrPropertiesAndResultLoadGate();
		testSection5SelectSkinOfflineRivalRewriting();
		testSection6ResultSkinOfflineLocalRankingRewriting();
		testSection7MusicResultLocalRankingLifecycle();

		System.out.println("Phase7JOfflineRivalAndFloatingTest PASSED (" + passedSections + "/7 sections, "
				+ passedChecks + " checks: floating scale/handles/persistence/reset, RankingData local scores, "
				+ "50/51 load gate & 1020 LOCAL, Select offline Rival rewrite, Result local ranking rewrite, "
				+ "MusicResult local ranking lifecycle)");
	}

	// ============================================================================================
	// Section 1: FloatingPanelLayout Scale Curve, Clamps, Handle Detection
	// ============================================================================================

	private static void testSection1FloatingScaleAndHandles() {
		// Shared initial floating scale curve
		checkFloatEq(1.0f, FloatingPanelLayout.baseFloatingScale(640, 480), 0.0001f, "baseFloatingScale 640x480");
		checkFloatEq(1.0f, FloatingPanelLayout.baseFloatingScale(1280, 720), 0.0001f, "baseFloatingScale 1280x720");
		checkFloatEq(1.2f, FloatingPanelLayout.baseFloatingScale(1920, 1080), 0.0001f, "baseFloatingScale 1920x1080");
		checkFloatEq(1.6f, FloatingPanelLayout.baseFloatingScale(2560, 1440), 0.0001f, "baseFloatingScale 2560x1440");
		checkFloatEq(1.6f, FloatingPanelLayout.baseFloatingScale(3840, 2055), 0.0001f, "baseFloatingScale 3840x2055");
		checkFloatEq(1.0f, FloatingPanelLayout.baseFloatingScale(0, 1080), 0.0001f, "baseFloatingScale invalid width");
		checkFloatEq(1.0f, FloatingPanelLayout.baseFloatingScale(1920, -1), 0.0001f, "baseFloatingScale invalid height");

		// Centered ESC menu displayScale at 4K remains unchanged (> 2.0f)
		float escScale4k = InGameMenuOverlay.displayScale(3840, 2055);
		check(escScale4k > 2.0f && escScale4k <= 2.5f,
				"InGameMenuOverlay.displayScale(3840, 2055) must remain > 2.0f, got " + escScale4k);

		// clampUserScale: [0.65f, 1.85f] + NaN/Infinity/<=0 -> 1.0f
		checkFloatEq(0.65f, FloatingPanelLayout.clampUserScale(0.10f), 0.0001f, "clampUserScale min clamp");
		checkFloatEq(0.65f, FloatingPanelLayout.clampUserScale(0.65f), 0.0001f, "clampUserScale min boundary");
		checkFloatEq(1.25f, FloatingPanelLayout.clampUserScale(1.25f), 0.0001f, "clampUserScale mid value");
		checkFloatEq(1.85f, FloatingPanelLayout.clampUserScale(1.85f), 0.0001f, "clampUserScale max boundary");
		checkFloatEq(1.85f, FloatingPanelLayout.clampUserScale(4.00f), 0.0001f, "clampUserScale max clamp");
		checkFloatEq(1.0f, FloatingPanelLayout.clampUserScale(Float.NaN), 0.0001f, "clampUserScale NaN");
		checkFloatEq(1.0f, FloatingPanelLayout.clampUserScale(Float.POSITIVE_INFINITY), 0.0001f, "clampUserScale +Inf");
		checkFloatEq(1.0f, FloatingPanelLayout.clampUserScale(Float.NEGATIVE_INFINITY), 0.0001f, "clampUserScale -Inf");
		checkFloatEq(1.0f, FloatingPanelLayout.clampUserScale(0f), 0.0001f, "clampUserScale 0");
		checkFloatEq(1.0f, FloatingPanelLayout.clampUserScale(-0.5f), 0.0001f, "clampUserScale negative");

		// effectiveScale composition
		checkFloatEq(1.8f, FloatingPanelLayout.effectiveScale(1920, 1080, 1.5f), 0.0001f, "effectiveScale 1080p * 1.5");
		checkFloatEq(1.6f * 0.65f, FloatingPanelLayout.effectiveScale(3840, 2055, 0.2f), 0.0001f, "effectiveScale 4K * min");

		// detectHandle: 4 corners, 4 edges, interior, out-of-bounds, NaN
		float w = 440f;
		float h = 500f;
		checkEq(FloatingPanelLayout.Handle.BOTTOM_LEFT, FloatingPanelLayout.detectHandle(2f, 2f, w, h), "handle BOTTOM_LEFT");
		checkEq(FloatingPanelLayout.Handle.BOTTOM_RIGHT, FloatingPanelLayout.detectHandle(w - 2f, 2f, w, h), "handle BOTTOM_RIGHT");
		checkEq(FloatingPanelLayout.Handle.TOP_LEFT, FloatingPanelLayout.detectHandle(2f, h - 2f, w, h), "handle TOP_LEFT");
		checkEq(FloatingPanelLayout.Handle.TOP_RIGHT, FloatingPanelLayout.detectHandle(w - 2f, h - 2f, w, h), "handle TOP_RIGHT");
		check(FloatingPanelLayout.Handle.TOP_RIGHT.isCorner() && !FloatingPanelLayout.Handle.TOP_RIGHT.isEdge(),
				"corner handle flags");

		checkEq(FloatingPanelLayout.Handle.LEFT, FloatingPanelLayout.detectHandle(4f, h * 0.5f, w, h), "handle LEFT");
		checkEq(FloatingPanelLayout.Handle.RIGHT, FloatingPanelLayout.detectHandle(w - 4f, h * 0.5f, w, h), "handle RIGHT");
		checkEq(FloatingPanelLayout.Handle.BOTTOM, FloatingPanelLayout.detectHandle(w * 0.5f, 4f, w, h), "handle BOTTOM");
		checkEq(FloatingPanelLayout.Handle.TOP, FloatingPanelLayout.detectHandle(w * 0.5f, h - 4f, w, h), "handle TOP");
		check(FloatingPanelLayout.Handle.LEFT.isEdge() && !FloatingPanelLayout.Handle.LEFT.isCorner(),
				"edge handle flags");

		checkEq(FloatingPanelLayout.Handle.NONE, FloatingPanelLayout.detectHandle(w * 0.5f, h * 0.5f, w, h), "handle interior NONE");
		checkEq(FloatingPanelLayout.Handle.NONE, FloatingPanelLayout.detectHandle(-1f, 50f, w, h), "handle OOB left NONE");
		checkEq(FloatingPanelLayout.Handle.NONE, FloatingPanelLayout.detectHandle(w + 1f, 50f, w, h), "handle OOB right NONE");
		checkEq(FloatingPanelLayout.Handle.NONE, FloatingPanelLayout.detectHandle(Float.NaN, 50f, w, h), "handle NaN NONE");
		checkEq(FloatingPanelLayout.Handle.NONE, FloatingPanelLayout.detectHandle(10f, 10f, 0f, h), "handle zero width NONE");

		passedSections++;
	}

	// ============================================================================================
	// Section 2: Floating Controllers, Independent Persistence, 3840->640->3840, Reset
	// ============================================================================================

	private static void testSection2FloatingControllersPersistenceAndReset() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7j-floating-");
		try {
			Path playersDir = Files.createDirectories(tempDir.resolve("players"));
			Files.createDirectories(playersDir.resolve("P7J"));
			Config appConfig = new Config();
			appConfig.setPlayerpath(playersDir.toString());
			appConfig.setPlayername("P7J");

			PlayerConfig player = new PlayerConfig();
			player.setId("P7J");
			player.setName("P7J");
			PlayerConfig.write(playersDir.toString(), player);

			MainController main = allocate(MainController.class);
			set(main, MainController.class, "config", appConfig);
			set(main, MainController.class, "player", player);

			SkinSettingsController skinCtrl = new SkinSettingsController(main, List::of, id -> null);
			HotkeyMenuController hotkeyCtrl = new HotkeyMenuController(main);

			// 2A. Independent bounds + scale + JSON round-trip
			float w4k = 3840f / FloatingPanelLayout.baseFloatingScale(3840, 2055); // 2400
			float h4k = 2055f / FloatingPanelLayout.baseFloatingScale(3840, 2055); // 1284.375

			skinCtrl.setUserPanelBounds(1500f, 520f, 680f, 610f, w4k, h4k);
			skinCtrl.setPanelScale(1.30f);
			player.getSkinPanelLayout().setDockedWidth(461f);
			skinCtrl.commitPanelLayout();

			// Changing skin layout must NOT mutate hotkey layout
			check(!player.getHotkeyPanelLayout().isHasPosition(), "hotkey layout untouched by skin commit (pos)");
			check(!player.getHotkeyPanelLayout().isHasSize(), "hotkey layout untouched by skin commit (size)");
			checkFloatEq(1.0f, player.getHotkeyPanelLayout().getScale(), 0.0001f, "hotkey scale untouched by skin commit");

			hotkeyCtrl.setUserPanelBounds(220f, 140f, 520f, 490f, w4k, h4k);
			hotkeyCtrl.setPanelScale(0.85f);
			hotkeyCtrl.commitPanelLayout();

			// Reload from JSON on disk and verify both persisted independently
			PlayerConfig reloaded = PlayerConfig.readPlayerConfig(playersDir.toString(), "P7J");
			check(reloaded != null, "PlayerConfig JSON reloaded");
			FloatingPanelLayout.FloatingPanelPrefs skinPrefs = reloaded.getSkinPanelLayout();
			FloatingPanelLayout.FloatingPanelPrefs hkPrefs = reloaded.getHotkeyPanelLayout();
			check(skinPrefs.isHasPosition() && skinPrefs.isHasSize(), "reloaded skin hasPosition/hasSize");
			checkFloatEq(1500f, skinPrefs.getX(), 0.01f, "reloaded skin X");
			checkFloatEq(520f, skinPrefs.getY(), 0.01f, "reloaded skin Y");
			checkFloatEq(680f, skinPrefs.getWidth(), 0.01f, "reloaded skin W");
			checkFloatEq(461f, skinPrefs.getDockedWidth(), 0.01f, "docked width persists independently");
			checkFloatEq(0f, hkPrefs.getDockedWidth(), 0.01f, "skin dock does not resize hotkeys");
			checkFloatEq(610f, skinPrefs.getHeight(), 0.01f, "reloaded skin H");
			checkFloatEq(1.30f, skinPrefs.getScale(), 0.001f, "reloaded skin scale");

			check(hkPrefs.isHasPosition() && hkPrefs.isHasSize(), "reloaded hotkey hasPosition/hasSize");
			checkFloatEq(220f, hkPrefs.getX(), 0.01f, "reloaded hotkey X");
			checkFloatEq(140f, hkPrefs.getY(), 0.01f, "reloaded hotkey Y");
			checkFloatEq(520f, hkPrefs.getWidth(), 0.01f, "reloaded hotkey W");
			checkFloatEq(490f, hkPrefs.getHeight(), 0.01f, "reloaded hotkey H");
			checkFloatEq(0.85f, hkPrefs.getScale(), 0.001f, "reloaded hotkey scale");

			// FloatingPanelPrefs.validate() clamps invalid values safely
			FloatingPanelLayout.FloatingPanelPrefs dirtyPrefs = new FloatingPanelLayout.FloatingPanelPrefs();
			dirtyPrefs.setX(Float.NaN);
			dirtyPrefs.setY(Float.POSITIVE_INFINITY);
			dirtyPrefs.setWidth(9999f);
			dirtyPrefs.setHeight(50f);
			dirtyPrefs.setScale(9.0f);
			dirtyPrefs.setHasPosition(true);
			dirtyPrefs.setHasSize(true);
			dirtyPrefs.validate();
			check(!dirtyPrefs.isHasPosition(), "validate clears hasPosition on NaN/Inf");
			checkFloatEq(FloatingPanelLayout.MAX_PANEL_WIDTH, dirtyPrefs.getWidth(), 0.01f, "validate clamps max width");
			checkFloatEq(FloatingPanelLayout.MIN_PANEL_HEIGHT, dirtyPrefs.getHeight(), 0.01f, "validate clamps min height");
			checkFloatEq(FloatingPanelLayout.USER_SCALE_MAX, dirtyPrefs.getScale(), 0.001f, "validate clamps max scale");

			// 2B. Cross-resolution 3840 -> 640 -> 3840 without losing preferred geometry
			MainController main2 = allocate(MainController.class);
			set(main2, MainController.class, "config", appConfig);
			set(main2, MainController.class, "player", reloaded);
			SkinSettingsController skin2 = new SkinSettingsController(main2, List::of, id -> null);
			HotkeyMenuController hk2 = new HotkeyMenuController(main2);

			// Shrink to 640x480
			skin2.applyViewportLayout(640f, 480f, SkinSettingsController.DEFAULT_PANEL_WIDTH, SkinSettingsController.DEFAULT_PANEL_HEIGHT);
			check(skin2.getPanelX() >= 0f && skin2.getPanelX() + skin2.getPanelWidth() <= 640.01f,
					"skin clamped horizontally inside 640x480");
			check(skin2.getPanelY() >= 0f && skin2.getPanelY() + skin2.getPanelHeight() <= 480.01f,
					"skin clamped vertically inside 640x480");
			check(skin2.getPanelWidth() <= 628.01f && skin2.getPanelHeight() <= 468.01f,
					"skin size clamped to 640x480 margins");

			hk2.applyViewportLayout(640f, 480f, HotkeyMenuController.DEFAULT_PANEL_WIDTH, HotkeyMenuController.DEFAULT_PANEL_HEIGHT);
			check(hk2.getPanelX() >= 0f && hk2.getPanelX() + hk2.getPanelWidth() <= 640.01f,
					"hotkey clamped horizontally inside 640x480");
			check(hk2.getPanelY() >= 0f && hk2.getPanelY() + hk2.getPanelHeight() <= 480.01f,
					"hotkey clamped vertically inside 640x480");

			// Expand back to 3840x2055 logical world -> preferred coordinates & sizes restored!
			skin2.applyViewportLayout(w4k, h4k, SkinSettingsController.DEFAULT_PANEL_WIDTH, SkinSettingsController.DEFAULT_PANEL_HEIGHT);
			checkFloatEq(1500f, skin2.getPanelX(), 0.01f, "skin X restored on 3840 return");
			checkFloatEq(520f, skin2.getPanelY(), 0.01f, "skin Y restored on 3840 return");
			checkFloatEq(680f, skin2.getPanelWidth(), 0.01f, "skin W restored on 3840 return");
			checkFloatEq(610f, skin2.getPanelHeight(), 0.01f, "skin H restored on 3840 return");

			hk2.applyViewportLayout(w4k, h4k, HotkeyMenuController.DEFAULT_PANEL_WIDTH, HotkeyMenuController.DEFAULT_PANEL_HEIGHT);
			checkFloatEq(220f, hk2.getPanelX(), 0.01f, "hotkey X restored on 3840 return");
			checkFloatEq(140f, hk2.getPanelY(), 0.01f, "hotkey Y restored on 3840 return");
			checkFloatEq(520f, hk2.getPanelWidth(), 0.01f, "hotkey W restored on 3840 return");
			checkFloatEq(490f, hk2.getPanelHeight(), 0.01f, "hotkey H restored on 3840 return");

			// 2C. resetPanelLayout restores scale=1.0, clears user flags, restores right-edge docked drawer defaults
			skin2.resetPanelLayout(1600f, 900f);
			checkFloatEq(1.0f, skin2.getPanelScale(), 0.0001f, "skin reset scale == 1.0");
			check(!skin2.hasUserPosition() && !skin2.hasUserSize(), "skin reset clears user pos/size flags");
			check(skin2.isDockedDrawer(), "skin reset restores right-edge docked drawer mode");
			float expectedSkinW = SkinSettingsController.defaultDrawerWidth(1600f);
			checkFloatEq(expectedSkinW, skin2.getPanelWidth(), 0.01f, "skin reset W == defaultDrawerWidth");
			checkFloatEq(900f, skin2.getPanelHeight(), 0.01f, "skin reset H == viewportHeight");
			checkFloatEq(1600f - expectedSkinW, skin2.getPanelX(), 0.01f, "skin reset X == right-edge docked X");
			checkFloatEq(0f, skin2.getPanelY(), 0.01f, "skin reset Y == 0");
			checkFloatEq(0f, reloaded.getSkinPanelLayout().getDockedWidth(), 0.01f, "reset clears docked width");
			check(!reloaded.getSkinPanelLayout().isHasPosition() && !reloaded.getSkinPanelLayout().isHasSize(),
					"skin reset clears persisted prefs");

			hk2.resetPanelLayout(640f, 480f);
			checkFloatEq(1.0f, hk2.getPanelScale(), 0.0001f, "hotkey reset scale == 1.0");
			check(!hk2.hasUserPosition() && !hk2.hasUserSize(), "hotkey reset clears user pos/size flags");
			checkFloatEq(20f, hk2.getPanelX(), 0.01f, "hotkey reset X == 20");
			checkFloatEq(20f, hk2.getPanelY(), 0.01f, "hotkey reset Y == 20");
			check(!reloaded.getHotkeyPanelLayout().isHasPosition() && !reloaded.getHotkeyPanelLayout().isHasSize(),
					"hotkey reset clears persisted prefs");
		} finally {
			TestFiles.deleteTree(tempDir);
		}
		passedSections++;
	}

	// ============================================================================================
	// Section 3: RankingData.updateLocalScores(...)
	// ============================================================================================

	private static void testSection3RankingDataUpdateLocalScores() {
		// 3A. Dense tie ranks (832, 832, 641 -> 1, 1, 3) + explicit playertypes + sanitization + immutability
		ScoreData youScore = makeScore("sha-a", 416, 0, ClearType.Hard.id, 3); // EX = 832
		ScoreData rivalTie = makeScore("sha-a", 416, 0, ClearType.Normal.id, 2); // EX = 832
		ScoreData rivalLow = makeScore("sha-a", 320, 1, ClearType.Easy.id, 1); // EX = 641
		ScoreData prevBest = makeScore("sha-a", 300, 0, ClearType.Easy.id, 1); // EX = 600 (3 rivals ahead -> prevrank 4? wait: 2 rivals ahead -> 3)
		youScore.setPlayer("MyProfile");
		rivalTie.setPlayer("SourceTieName");
		rivalLow.setPlayer("SourceLowName");

		RankingData rd1 = new RankingData();
		rd1.updateLocalScores(List.of(
				new RankingData.LocalRankingEntry("custom-you", "MyProfile", RankingData.PLAYER_YOU, youScore),
				new RankingData.LocalRankingEntry("r1", "YOU", RankingData.PLAYER_RIVAL, rivalTie),
				new RankingData.LocalRankingEntry(" ", "   ", RankingData.PLAYER_RIVAL, rivalLow),
				new RankingData.LocalRankingEntry("r-null", "Unplayed", RankingData.PLAYER_RIVAL, null)
		), prevBest);

		check(rd1.isLocalOnly(), "rd1.isLocalOnly() == true");
		checkEq(RankingData.FINISH, rd1.getState(), "rd1 state == FINISH");
		checkEq(3, rd1.getTotalPlayer(), "rd1 totalPlayer == 3 (null score omitted)");
		checkEq(1, rd1.getScoreRanking(0), "dense tie rank[0] == 1");
		checkEq(1, rd1.getScoreRanking(1), "dense tie rank[1] == 1");
		checkEq(3, rd1.getScoreRanking(2), "dense tie rank[2] == 3");
		checkEq(1, rd1.getRank(), "YOU rank == 1");
		checkEq(1, rd1.getLocalRank(), "localRank == 1");
		// Rivals strictly ahead of prevBest (600): rivalTie (832) and rivalLow (641) -> 2 + 1 = 3
		checkEq(3, rd1.getPreviousRank(), "prevrank strictly from rivals ahead of previousBest == 3");

		// Explicit playertypes: strictly 1 PLAYER_YOU named "YOU", all rivals PLAYER_RIVAL (never 0)
		int youCount = 0;
		for (int i = 0; i < rd1.getTotalPlayer(); i++) {
			IRScoreData row = rd1.getScore(i);
			int type = rd1.getPlayerType(i);
			check(type == RankingData.PLAYER_YOU || type == RankingData.PLAYER_RIVAL,
					"playerType must never be PLAYER_NONE (0) at index " + i);
			if (type == RankingData.PLAYER_YOU) {
				youCount++;
				checkEq("YOU", row.player, "YOU row display name == YOU");
				checkEq("__LOCAL_YOU__", row.id, "YOU row id == __LOCAL_YOU__");
			}
		}
		checkEq(1, youCount, "strictly 1 PLAYER_YOU row");
		checkEq("YOU (Rival)", rd1.getScore(1).player, "rival named 'YOU' sanitized in memory");
		checkEq("Rival #2", rd1.getScore(2).player, "blank rival name sanitized to Rival #2");
		checkEq("local-rival-2", rd1.getScore(2).id, "blank rival id gets fallback");

		// Source ScoreData never mutated
		checkEq("MyProfile", youScore.getPlayer(), "source youScore.player untouched");
		checkEq("SourceTieName", rivalTie.getPlayer(), "source rivalTie.player untouched");
		checkEq("SourceLowName", rivalLow.getPlayer(), "source rivalLow.player untouched");

		// 3B. Multi-tie pattern (832, 832, 641, 641, 641, 500 -> 1, 1, 3, 3, 3, 6) + real 0-EX kept
		RankingData rd2 = new RankingData();
		ScoreData zeroExPlayed = makeScore("sha-b", 0, 0, ClearType.Failed.id, 1); // EX = 0, real play
		rd2.updateLocalScores(List.of(
				new RankingData.LocalRankingEntry("r1", "Alpha", RankingData.PLAYER_RIVAL, makeScore("sha-b", 416, 0, ClearType.FullCombo.id, 1)),
				new RankingData.LocalRankingEntry("r2", "you", RankingData.PLAYER_RIVAL, makeScore("sha-b", 416, 0, ClearType.Hard.id, 1)),
				new RankingData.LocalRankingEntry("you", "Me", RankingData.PLAYER_YOU, makeScore("sha-b", 320, 1, ClearType.Normal.id, 1)),
				new RankingData.LocalRankingEntry("r3", "Gamma", RankingData.PLAYER_RIVAL, makeScore("sha-b", 320, 1, ClearType.Normal.id, 1)),
				new RankingData.LocalRankingEntry("r4", "Delta", RankingData.PLAYER_RIVAL, makeScore("sha-b", 320, 1, ClearType.Easy.id, 1)),
				new RankingData.LocalRankingEntry("r5", "Eps", RankingData.PLAYER_RIVAL, makeScore("sha-b", 250, 0, ClearType.Easy.id, 1)),
				new RankingData.LocalRankingEntry("r6", "ZeroEx", RankingData.PLAYER_RIVAL, zeroExPlayed)
		), null);
		checkEq(7, rd2.getTotalPlayer(), "rd2 keeps all 7 entries including real 0-EX score");
		int[] expectedRanks = { 1, 1, 3, 3, 3, 6, 7 };
		for (int i = 0; i < expectedRanks.length; i++) {
			checkEq(expectedRanks[i], rd2.getScoreRanking(i), "rd2 dense rank[" + i + "]");
		}
		checkEq("you (Rival)", rd2.getScore(1).player, "lowercase 'you' sanitized to 'you (Rival)'");
		checkEq(0, rd2.getScore(6).getExscore(), "real 0-EX score retained at bottom");
		checkEq(ClearType.Failed, rd2.getScore(6).clear, "real 0-EX clear type preserved");
		checkEq(3, rd2.getRank(), "YOU rank == 3 in multi-tie");
		checkEq(0, rd2.getPreviousRank(), "prevrank == 0 when previousBest is null");

		// 3C. Online updateScore clears localOnly = false
		IRPlayerData onlinePlayer = new IRPlayerData("p-online", "OnlineMe", "");
		ScoreData onlineSource = makeScore("sha-b", 200, 0, ClearType.Normal.id, 1);
		onlineSource.setPlayer("OnlineMe");
		IRScoreData onlineRow = new IRScoreData(onlineSource);
		rd2.updateScore(onlinePlayer, new RivalDataAccessor(), new IRScoreData[] { onlineRow }, null);
		check(!rd2.isLocalOnly(), "online updateScore must clear isLocalOnly() to false");

		passedSections++;
	}

	// ============================================================================================
	// Section 4: BooleanPropertyFactory (50/51) & StringPropertyFactory (1020)
	// ============================================================================================

	private static void testSection4IrPropertiesAndResultLoadGate() throws Exception {
		BooleanProperty opOffline = BooleanPropertyFactory.getBooleanProperty(SkinProperty.OPTION_OFFLINE);
		BooleanProperty opOnline = BooleanPropertyFactory.getBooleanProperty(SkinProperty.OPTION_ONLINE);
		StringProperty strIrName = StringPropertyFactory.getStringProperty(SkinProperty.STRING_IR_NAME);
		check(opOffline != null && opOnline != null && strIrName != null, "properties 50/51/1020 resolved");

		// Build offline MusicResult fixture
		MainController main = allocate(MainController.class);
		set(main, MainController.class, "ir", new IRStatus[0]);
		MusicResult result = allocate(MusicResult.class);
		TimerManager timer = makeTimer(result);
		set(result, MainState.class, "main", main);
		set(result, MainState.class, "timer", timer);

		// Offline runtime without local ranking
		check(opOffline.get(result), "offline runtime: op 50 == true");
		check(!opOnline.get(result), "offline runtime: op 51 == false");
		check(!timer.isTimerOn(SkinProperty.TIMER_IR_CONNECT_BEGIN)
				&& !timer.isTimerOn(SkinProperty.TIMER_IR_CONNECT_SUCCESS)
				&& !timer.isTimerOn(SkinProperty.TIMER_IR_CONNECT_FAIL),
				"offline runtime: IR timers 172/173/174 OFF");
		checkEq("", strIrName.get(result), "offline without local ranking: irname (1020) == ''");

		// Attach a populated localOfflineRanking (>1 total player)
		RankingData local = new RankingData();
		local.updateLocalScores(List.of(
				new RankingData.LocalRankingEntry("y", "YOU", RankingData.PLAYER_YOU, makeScore("s", 100, 0, ClearType.Normal.id, 1)),
				new RankingData.LocalRankingEntry("r1", "RivalA", RankingData.PLAYER_RIVAL, makeScore("s", 90, 0, ClearType.Normal.id, 1))
		), null);
		set(result, MusicResult.class, "localOfflineRanking", local);
		check(result.hasLocalOfflineRanking(), "hasLocalOfflineRanking() == true");

		// Even with local ranking present, runtime 50/51 stay 100% truthful while loadGate == false
		check(opOffline.get(result), "offline runtime w/ local ranking: op 50 == true");
		check(!opOnline.get(result), "offline runtime w/ local ranking: op 51 == false");
		checkEq("LOCAL", strIrName.get(result), "offline w/ local ranking: irname (1020) == 'LOCAL'");

		// Narrow load gate active -> atomic flip 51=true, 50=false ONLY while active
		set(result, MusicResult.class, "localRankingLoadGate", true);
		check(result.isLocalRankingLoadGateActive(), "isLocalRankingLoadGateActive() == true");
		check(opOnline.get(result), "loadGate active: op 51 == true");
		check(!opOffline.get(result), "loadGate active: op 50 == false");
		check(!timer.isTimerOn(SkinProperty.TIMER_IR_CONNECT_BEGIN)
				&& !timer.isTimerOn(SkinProperty.TIMER_IR_CONNECT_SUCCESS)
				&& !timer.isTimerOn(SkinProperty.TIMER_IR_CONNECT_FAIL),
				"loadGate active: IR timers 172/173/174 remain OFF");

		// Close load gate -> immediately restored
		set(result, MusicResult.class, "localRankingLoadGate", false);
		check(!result.isLocalRankingLoadGateActive(), "isLocalRankingLoadGateActive() == false after close");
		check(!opOnline.get(result), "post-loadGate: op 51 == false");
		check(opOffline.get(result), "post-loadGate: op 50 == true");

		// Online IR -> 51=true, 50=false, irname (1020) returns real IR name (not "LOCAL")
		IRConfig irCfg = new IRConfig();
		irCfg.setIrname("MochaIR");
		PlayerConfig onlinePlayerCfg = new PlayerConfig();
		onlinePlayerCfg.setIrconfig(new IRConfig[] { irCfg });
		IRStatus onlineStatus = new IRStatus(irCfg, null, new IRPlayerData("id1", "P1", ""));
		set(main, MainController.class, "player", onlinePlayerCfg);
		set(main, MainController.class, "ir", new IRStatus[] { onlineStatus });
		check(opOnline.get(result), "online IR: op 51 == true");
		check(!opOffline.get(result), "online IR: op 50 == false");
		checkEq("MochaIR", strIrName.get(result), "online IR: irname (1020) == real IR name");

		passedSections++;
	}

	// ============================================================================================
	// Section 5: Select Skin.prepare(MusicSelector) Offline Rival Rewriting
	// ============================================================================================

	private static void testSection5SelectSkinOfflineRivalRewriting() throws Exception {
		Config cfg = new Config();
		MainController main = allocate(MainController.class);
		set(main, MainController.class, "config", cfg);
		set(main, MainController.class, "ir", new IRStatus[0]);

		RivalDataAccessor rivals = new RivalDataAccessor();
		set(main, MainController.class, "rivals", rivals);

		MusicSelector selector = allocate(MusicSelector.class);
		set(selector, MainState.class, "main", main);
		set(selector, MainState.class, "timer", makeTimer(selector));
		set(selector, MusicSelector.class, "rival", null);

		// Start with 1 registered local rival so hasLocalRivalAvailable() == true
		setSingleRival(rivals, "r-local-1", "LocalRival", makeScore("sha-sel", 500, 0, ClearType.Normal.id, 1));
		check(selector.hasLocalRivalAvailable(), "selector.hasLocalRivalAvailable() == true with 1 rival");

		SkinHeader header = makeSkinHeader(SkinType.MUSIC_SELECT);
		MusicSelectSkin skin = new MusicSelectSkin(header);
		IntIntMap opts = new IntIntMap();
		opts.put(917, 1); // custom option 917 enabled
		opts.put(918, 0); // custom option 918 disabled
		skin.setOption(opts);

		// --- Luxe_Flat patterns ---
		SkinObject luxeOp625 = makeImageObj(100, 100, 200, 40, 0, new int[] { 51, 625 });
		SkinObject luxeAct79 = makeImageObj(350, 100, 180, 40, 0, new int[] { 51 });
		luxeAct79.setClickevent(SkinProperty.BUTTON_RIVAL);
		SkinObject luxeOverlapBg = makeImageObj(340, 95, 200, 50, 0, new int[] { 51 }); // overlaps act=79
		SkinObject luxeRivalText = makeTextObj(SkinProperty.STRING_RIVAL, 360, 105, 160, 30, new int[] { 51 });
		SkinObject luxeNum271 = makeNumberObj(271, 100, 150, 80, 24, 0, 255, new int[] { 51 });
		SkinObject luxeNum283 = makeNumberObj(283, 200, 150, 80, 24, 0, 255, new int[] { 51 });
		SkinObject luxeNum284 = makeNumberObj(284, 300, 150, 80, 24, 0, 255, new int[] { 51 });

		// --- m_select pattern: non-fullscreen container {51, 2} enclosing 625 + enclosed title {51} ---
		SkinObject mSelectContainer = makeImageObj(50, 500, 400, 260, 0, new int[] { 51, 2 });
		SkinObject mSelectInner625 = makeImageObj(80, 540, 200, 40, 0, new int[] { 51, 625 });
		SkinObject mSelectTitle = makeImageObj(80, 710, 180, 30, 0, new int[] { 51 });

		// --- ECFN pattern: {51, 625} + custom option 917 (enabled) vs 918 (disabled) ---
		SkinObject ecfnKeep = makeImageObj(600, 100, 220, 40, 0, new int[] { 51, 625, 917 });
		SkinObject ecfnCull = makeImageObj(600, 160, 220, 40, 0, new int[] { 51, 625, 918 });

		// --- Strict exclusions ---
		SkinObject exOp50 = makeImageObj(900, 100, 120, 40, 0, new int[] { 50 });
		SkinObject exText1020 = makeTextObj(SkinProperty.STRING_IR_NAME, 900, 160, 160, 30, new int[] { 51 });
		SkinObject exText1021 = makeTextObj(SkinProperty.STRING_IR_USER_NAME, 900, 200, 160, 30, new int[] { 51 });
		SkinObject exText120 = makeTextObj(SkinProperty.STRING_RANKING1_NAME, 900, 240, 160, 30, new int[] { 51 });
		SkinObject exNum108 = makeNumberObj(108, 900, 280, 80, 24, 0, 255, new int[] { 51 });
		SkinObject exNum121 = makeNumberObj(121, 900, 320, 80, 24, 0, 255, new int[] { 51 });
		SkinObject exNum371 = makeNumberObj(371, 900, 360, 80, 24, 0, 255, new int[] { 51 });
		SkinObject exNum179 = makeNumberObj(SkinProperty.NUMBER_IR_RANK, 900, 400, 80, 24, 0, 255, new int[] { 51 });
		SkinObject exNum180 = makeNumberObj(SkinProperty.NUMBER_IR_TOTALPLAYER, 900, 440, 80, 24, 0, 255, new int[] { 51 });
		SkinObject exAct89 = makeImageObj(900, 480, 100, 30, 0, new int[] { 51 });
		exAct89.setClickevent(SkinProperty.BUTTON_FAVORITTE_SONG);
		SkinObject exAct90 = makeImageObj(900, 520, 100, 30, 0, new int[] { 51 });
		exAct90.setClickevent(SkinProperty.BUTTON_FAVORITTE_CHART);
		SkinObject exAct210 = makeImageObj(900, 560, 100, 30, 0, new int[] { 51 });
		exAct210.setClickevent(210);
		SkinObject exFullscreen = makeImageObj(0, 0, 1920, 1080, 0, new int[] { 51 });

		SkinObject[] all = {
				luxeOp625, luxeAct79, luxeOverlapBg, luxeRivalText, luxeNum271, luxeNum283, luxeNum284,
				mSelectContainer, mSelectInner625, mSelectTitle,
				ecfnKeep, ecfnCull,
				exOp50, exText1020, exText1021, exText120, exNum108, exNum121, exNum371, exNum179, exNum180,
				exAct89, exAct90, exAct210, exFullscreen
		};
		for (SkinObject o : all) {
			skin.add(o);
		}

		skin.prepare(selector);
		List<SkinObject> survived = Arrays.asList(skin.getAllSkinObjects());

		// Expected survivors
		check(survived.contains(luxeOp625), "Select: luxeOp625 survives offline");
		check(survived.contains(luxeAct79), "Select: luxeAct79 (BUTTON_RIVAL) survives offline");
		check(survived.contains(luxeOverlapBg), "Select: luxeOverlapBg overlapping act=79 survives offline");
		check(survived.contains(luxeRivalText), "Select: luxeRivalText (STRING_RIVAL) survives offline");
		check(survived.contains(luxeNum271), "Select: luxeNum271 survives offline");
		check(survived.contains(luxeNum283), "Select: luxeNum283 survives offline");
		check(survived.contains(luxeNum284), "Select: luxeNum284 survives offline");
		check(survived.contains(mSelectContainer), "Select: mSelectContainer {51,2} enclosing 625 survives offline");
		check(survived.contains(mSelectInner625), "Select: mSelectInner625 survives offline");
		check(survived.contains(mSelectTitle), "Select: mSelectTitle enclosed in Rival container survives offline");
		check(survived.contains(ecfnKeep), "Select: ecfnKeep with custom op 917=1 survives offline");
		check(survived.contains(exOp50), "Select: op=50 offline widget survives untouched");

		// Expected culled objects
		check(!survived.contains(ecfnCull), "Select: ecfnCull with custom op 918=0 culled");
		check(!survived.contains(exText1020), "Select: STRING_IR_NAME (1020) culled offline");
		check(!survived.contains(exText1021), "Select: STRING_IR_USER_NAME (1021) culled offline");
		check(!survived.contains(exText120), "Select: STRING_RANKING1_NAME (120) culled offline");
		check(!survived.contains(exNum108), "Select: generic SkinNumber 108 culled offline");
		check(!survived.contains(exNum121), "Select: generic SkinNumber 121 culled offline");
		check(!survived.contains(exNum371), "Select: generic SkinNumber 371 culled offline");
		check(!survived.contains(exNum179), "Select: NUMBER_IR_RANK 179 culled offline");
		check(!survived.contains(exNum180), "Select: NUMBER_IR_TOTALPLAYER 180 culled offline");
		check(!survived.contains(exAct89), "Select: BUTTON_FAVORITTE_SONG (89) culled offline");
		check(!survived.contains(exAct90), "Select: BUTTON_FAVORITTE_CHART (90) culled offline");
		check(!survived.contains(exAct210), "Select: EVENT_OPEN_IR (210) culled offline");
		check(!survived.contains(exFullscreen), "Select: fullscreen op=51 backdrop culled offline");

		// Dynamic evaluation follows selector.hasLocalRivalAvailable() live (true -> draw, false -> hide)
		check(evalAllDrawConditions(luxeAct79, selector), "Select dynamic: act=79 evaluates true when local rival present");
		check(evalAllDrawConditions(luxeRivalText, selector), "Select dynamic: STRING_RIVAL evaluates true when local rival present");
		check(evalAllDrawConditions(mSelectTitle, selector), "Select dynamic: mSelectTitle evaluates true when local rival present");

		clearRivals(rivals);
		check(!selector.hasLocalRivalAvailable(), "selector.hasLocalRivalAvailable() == false after clearing rivals");
		check(!evalAllDrawConditions(luxeAct79, selector), "Select dynamic: act=79 hides when no local rival available");
		check(!evalAllDrawConditions(luxeRivalText, selector), "Select dynamic: STRING_RIVAL hides when no local rival available");
		check(!evalAllDrawConditions(mSelectTitle, selector), "Select dynamic: mSelectTitle hides when no local rival available");

		passedSections++;
	}

	// ============================================================================================
	// Section 6: Result Skin.prepare(MusicResult) Offline Local Ranking Rewriting
	// ============================================================================================

	private static void testSection6ResultSkinOfflineLocalRankingRewriting() throws Exception {
		Config cfg = new Config();
		MainController main = allocate(MainController.class);
		set(main, MainController.class, "config", cfg);
		set(main, MainController.class, "ir", new IRStatus[0]);
		MusicResult result = allocate(MusicResult.class);
		TimerManager timer = makeTimer(result);
		set(result, MainState.class, "main", main);
		set(result, MainState.class, "timer", timer);

		RankingData local = new RankingData();
		local.updateLocalScores(List.of(
				new RankingData.LocalRankingEntry("y", "YOU", RankingData.PLAYER_YOU, makeScore("sha-res", 600, 0, ClearType.Normal.id, 1)),
				new RankingData.LocalRankingEntry("r1", "RivalOne", RankingData.PLAYER_RIVAL, makeScore("sha-res", 550, 0, ClearType.Normal.id, 1))
		), null);
		set(result, MusicResult.class, "localOfflineRanking", local);
		check(result.hasLocalOfflineRanking(), "Result fixture hasLocalOfflineRanking() == true");

		// 6A. With hasLocalOfflineRanking() == true
		SkinHeader header = makeSkinHeader(SkinType.RESULT);
		MusicResultSkin skin = new MusicResultSkin(header);
		IntIntMap opts = new IntIntMap();
		opts.put(917, 1);
		opts.put(918, 0);
		skin.setOption(opts);

		// Ranking widgets
		SkinObject txtRank1 = makeTextObj(SkinProperty.STRING_RANKING1_NAME, 120, 420, 200, 28, new int[] { 51 });
		SkinObject txtRank10 = makeTextObj(SkinProperty.STRING_RANKING10_NAME, 120, 160, 200, 28, new int[] { 51 });
		SkinObject txtIrName = makeTextObj(SkinProperty.STRING_IR_NAME, 120, 460, 180, 28, new int[] { 51 });
		SkinObject num179 = makeNumberObj(SkinProperty.NUMBER_IR_RANK, 340, 420, 60, 28, 0, 255, new int[] { 51 });
		SkinObject num180 = makeNumberObj(SkinProperty.NUMBER_IR_TOTALPLAYER, 410, 420, 60, 28, 0, 255, new int[] { 51 });
		SkinObject num200 = makeNumberObj(SkinProperty.NUMBER_IR_TOTALPLAYER2, 480, 420, 60, 28, 0, 255, new int[] { 51 });
		SkinObject num380 = makeNumberObj(SkinProperty.NUMBER_RANKING1_EXSCORE, 340, 380, 80, 28, 0, 255, new int[] { 51 });
		SkinObject img380 = makeImageWithRefObj(SkinProperty.NUMBER_RANKING1_EXSCORE, 340, 340, 40, 28, new int[] { 51 });
		SkinObject slider8 = makeSliderObj(SkinProperty.RATE_RANKING_POSITION, 550, 160, 16, 280, new int[] { 51 });

		// Non-fullscreen ranking container + enclosed label
		SkinObject rankContainer = makeImageObj(100, 140, 480, 370, 0, new int[] { 51 });
		SkinObject rankEnclosedLabel = makeImageObj(120, 490, 140, 18, 0, new int[] { 51 });

		// WMIIDX invisible 1x1 zero-alpha SkinNumber poller
		SkinObject wmiidxPoller = makeNumberObj(108, 0, 0, 1, 1, 0, 0, new int[] { 51 });

		// Custom option 917 (keep) vs 918 (cull) on ranking anchors
		SkinObject ecfnRankKeep = makeNumberObj(SkinProperty.NUMBER_RANKING1_EXSCORE + 1, 340, 300, 80, 28, 0, 255, new int[] { 51, 917 });
		SkinObject ecfnRankCull = makeNumberObj(SkinProperty.NUMBER_RANKING1_EXSCORE + 2, 340, 260, 80, 28, 0, 255, new int[] { 51, 918 });

		// Strict exclusions
		SkinObject exTimer172 = makeImageObj(800, 200, 180, 40, SkinProperty.TIMER_IR_CONNECT_BEGIN, new int[] { 51 });
		SkinObject exTimer173 = makeImageObj(800, 250, 180, 40, SkinProperty.TIMER_IR_CONNECT_SUCCESS, new int[] { 51 });
		SkinObject exTimer174 = makeImageObj(800, 300, 180, 40, SkinProperty.TIMER_IR_CONNECT_FAIL, new int[] { 51 });
		SkinImage exCustomDrawWait = new SkinImage(DUMMY_IMAGES, 0, 0);
		exCustomDrawWait.setDestination(0, 120, 200, 180, 30, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0,
				null, new int[] { 51 }, new BooleanProperty[] { new BooleanProperty() {
					@Override public boolean isStatic(MainState s) { return false; }
					@Override public boolean get(MainState s) { return true; }
				} });
		SkinObject exAct89 = makeImageObj(800, 360, 120, 30, 0, new int[] { 51 });
		exAct89.setClickevent(SkinProperty.BUTTON_FAVORITTE_SONG);
		SkinObject exAct90 = makeImageObj(800, 400, 120, 30, 0, new int[] { 51 });
		exAct90.setClickevent(SkinProperty.BUTTON_FAVORITTE_CHART);
		SkinObject exAct210 = makeImageObj(800, 440, 120, 30, 0, new int[] { 51 });
		exAct210.setClickevent(210);
		SkinObject exText1021 = makeTextObj(SkinProperty.STRING_IR_USER_NAME, 800, 480, 180, 28, new int[] { 51 });
		SkinObject exOp50 = makeImageObj(800, 520, 180, 28, 0, new int[] { 50 });

		SkinObject[] all = {
				txtRank1, txtRank10, txtIrName, num179, num180, num200, num380, img380, slider8,
				rankContainer, rankEnclosedLabel, wmiidxPoller, ecfnRankKeep, ecfnRankCull,
				exTimer172, exTimer173, exTimer174, exCustomDrawWait, exAct89, exAct90, exAct210, exText1021, exOp50
		};
		for (SkinObject o : all) {
			skin.add(o);
		}

		skin.prepare(result);
		List<SkinObject> survived = Arrays.asList(skin.getAllSkinObjects());

		// Expected survivors
		check(survived.contains(txtRank1), "Result: STRING_RANKING1_NAME survives");
		check(survived.contains(txtRank10), "Result: STRING_RANKING10_NAME survives");
		check(survived.contains(txtIrName), "Result: STRING_IR_NAME (1020) survives");
		check(survived.contains(num179), "Result: NUMBER_IR_RANK (179) survives");
		check(survived.contains(num180), "Result: NUMBER_IR_TOTALPLAYER (180) survives");
		check(survived.contains(num200), "Result: NUMBER_IR_TOTALPLAYER2 (200) survives");
		check(survived.contains(num380), "Result: NUMBER_RANKING1_EXSCORE (380) survives");
		check(survived.contains(img380), "Result: SkinImage 380 survives");
		check(survived.contains(slider8), "Result: SkinSlider 8 survives");
		check(survived.contains(rankContainer), "Result: non-fullscreen ranking container survives");
		check(survived.contains(rankEnclosedLabel), "Result: enclosed ranking label survives");
		check(survived.contains(wmiidxPoller), "Result: WMIIDX 1x1 zero-alpha poller survives");
		check(survived.contains(ecfnRankKeep), "Result: custom op 917=1 ranking object survives");
		check(survived.contains(exOp50), "Result: op=50 offline object survives untouched");

		// Expected culled exclusions
		check(!survived.contains(ecfnRankCull), "Result: custom op 918=0 ranking object culled");
		check(!survived.contains(exTimer172), "Result: timer 172 (irWait) culled");
		check(!survived.contains(exTimer173), "Result: timer 173 (irComp/irSuccess) culled");
		check(!survived.contains(exTimer174), "Result: timer 174 (irFail) culled");
		check(!survived.contains(exCustomDrawWait), "Result: custom-draw-closure non-anchor (ECFN ir_wait1) culled");
		check(!survived.contains(exAct89), "Result: act=89 culled");
		check(!survived.contains(exAct90), "Result: act=90 culled");
		check(!survived.contains(exAct210), "Result: act=210 (open_ir) culled");
		check(!survived.contains(exText1021), "Result: STRING_IR_USER_NAME (1021) culled");

		// Global 50/51 and timers 172/173/174 remain strictly truthful
		check(BooleanPropertyFactory.getBooleanProperty(SkinProperty.OPTION_OFFLINE).get(result), "Result runtime: global 50 == true");
		check(!BooleanPropertyFactory.getBooleanProperty(SkinProperty.OPTION_ONLINE).get(result), "Result runtime: global 51 == false");
		check(!timer.isTimerOn(SkinProperty.TIMER_IR_CONNECT_BEGIN)
				&& !timer.isTimerOn(SkinProperty.TIMER_IR_CONNECT_SUCCESS)
				&& !timer.isTimerOn(SkinProperty.TIMER_IR_CONNECT_FAIL),
				"Result runtime: timers 172/173/174 OFF");

		// 6B. With hasLocalOfflineRanking() == false -> all op=51 ranking widgets culled!
		set(result, MusicResult.class, "localOfflineRanking", null);
		check(!result.hasLocalOfflineRanking(), "Result fixture hasLocalOfflineRanking() == false");
		MusicResultSkin skinOff = new MusicResultSkin(makeSkinHeader(SkinType.RESULT));
		SkinObject offRankText = makeTextObj(SkinProperty.STRING_RANKING1_NAME, 120, 420, 200, 28, new int[] { 51 });
		SkinObject offRankNum = makeNumberObj(SkinProperty.NUMBER_IR_RANK, 340, 420, 60, 28, 0, 255, new int[] { 51 });
		SkinObject offSlider = makeSliderObj(SkinProperty.RATE_RANKING_POSITION, 550, 160, 16, 280, new int[] { 51 });
		skinOff.add(offRankText);
		skinOff.add(offRankNum);
		skinOff.add(offSlider);
		skinOff.prepare(result);
		List<SkinObject> offSurvived = Arrays.asList(skinOff.getAllSkinObjects());
		check(!offSurvived.contains(offRankText) && !offSurvived.contains(offRankNum) && !offSurvived.contains(offSlider),
				"Result without local ranking: all op=51 ranking widgets culled");

		passedSections++;
	}

	// ============================================================================================
	// Section 7: MusicResult Local Ranking Lifecycle (prepareLocalOfflineRanking / prepare / shutdown)
	// ============================================================================================

	private static void testSection7MusicResultLocalRankingLifecycle() throws Exception {
		Config cfg = new Config();
		cfg.setAudioConfig(new bms.player.beatoraja.AudioConfig());
		PlayerConfig playerCfg = new PlayerConfig();
		playerCfg.setId("P7J");
		playerCfg.setName("HeroPlayer");
		playerCfg.setLnmode(0);

		SongData song = new SongData();
		song.setSha256("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
		song.setTitle("Test Chart 7J");
		BMSModel model = new BMSModel();
		model.setSHA256(song.getSha256());
		model.setMode(Mode.BEAT_7K);

		ScoreData newScore = makeScore(song.getSha256(), 450, 0, ClearType.Hard.id, 2); // EX = 900
		ScoreData oldBest = makeScore(song.getSha256(), 350, 0, ClearType.Normal.id, 1); // EX = 700
		ScoreData rivalScore = makeScore(song.getSha256(), 400, 0, ClearType.Normal.id, 1); // EX = 800

		PlayerResource resource = allocate(PlayerResource.class);
		set(resource, PlayerResource.class, "config", cfg);
		set(resource, PlayerResource.class, "pconfig", playerCfg);
		set(resource, PlayerResource.class, "songdata", song);
		set(resource, PlayerResource.class, "model", model);
		set(resource, PlayerResource.class, "score", newScore);
		resource.setPlayMode(BMSPlayerMode.PLAY);
		set(resource, PlayerResource.class, "updateScore", true);
		set(resource, PlayerResource.class, "playProvenance", PlayProvenance.standard());
		set(resource, PlayerResource.class, "grooveGauge", allocate(GrooveGauge.class));
		set(resource, PlayerResource.class, "primaryScoringSelection", PrimaryScoringSelection.standard());

		RankingDataCache globalCache = new RankingDataCache();
		RivalDataAccessor rivals = new RivalDataAccessor();
		SystemSoundManager sound = allocate(SystemSoundManager.class);
		set(sound, SystemSoundManager.class, "soundmap", new com.badlogic.gdx.utils.ObjectMap<>());

		MainController main = allocate(MainController.class);
		set(main, MainController.class, "config", cfg);
		set(main, MainController.class, "player", playerCfg);
		set(main, MainController.class, "resource", resource);
		set(main, MainController.class, "ir", new IRStatus[0]);
		set(main, MainController.class, "rivals", rivals);
		set(main, MainController.class, "ircache", globalCache);
		set(main, MainController.class, "sound", sound);

		MusicResult result = allocate(MusicResult.class);
		TimerManager timer = makeTimer(result);
		set(result, MainState.class, "main", main);
		set(result, MainState.class, "resource", resource);
		set(result, MainState.class, "timer", timer);
		set(result, AbstractResult.class, "oldscore", oldBest);
		set(result, AbstractResult.class, "previousBestKnown", true);
		set(result, MusicResult.class, "alternateScores", List.of());
		set(result, MusicResult.class, "irSendStatus", new java.util.concurrent.CopyOnWriteArrayList<>());

		Method prepareLocal = MusicResult.class.getDeclaredMethod("prepareLocalOfflineRanking");
		prepareLocal.setAccessible(true);

		// 7A. 0 rival scores -> stays off
		prepareLocal.invoke(result);
		check(!result.hasLocalOfflineRanking(), "0 local rivals -> hasLocalOfflineRanking() == false");

		// 7B. Official score eligibility gating (#1083): trainingSpeed / updateScore=false / REPLAY / AUTOPLAY
		setSingleRival(rivals, "rival-hero", "HeroPlayer", rivalScore);
		ScoreData emptyOldScore = new ScoreData();

		// 7B-1: PLAY with trainingSpeed (!localScoreEligible())
		PlayProvenance trainingProv = PlayProvenance.resolve(null, false, false, false, 0, true, false, null);
		check(!trainingProv.localScoreEligible(), "trainingSpeed provenance must have localScoreEligible() == false");
		resource.setPlayMode(BMSPlayerMode.PLAY);
		set(resource, PlayerResource.class, "updateScore", true);
		set(resource, PlayerResource.class, "playProvenance", trainingProv);
		set(result, AbstractResult.class, "oldscore", emptyOldScore);
		prepareLocal.invoke(result);
		check(!result.hasLocalOfflineRanking(), "trainingSpeed + empty official DB -> NO local ranking");

		set(result, AbstractResult.class, "oldscore", oldBest); // EX 700, while current newScore is EX 900
		prepareLocal.invoke(result);
		check(result.hasLocalOfflineRanking(), "trainingSpeed + existing official best -> uses prior official best");
		checkEq(700, findYouScore(result.getRankingData()), "trainingSpeed YOU stays at prior official best 700 (never bumped to 900)");
		checkEq(0, result.getRankingData().getPreviousRank(), "trainingSpeed prevrank == 0");

		// 7B-2: PLAY with updateScore=false
		resource.setPlayMode(BMSPlayerMode.PLAY);
		set(resource, PlayerResource.class, "playProvenance", PlayProvenance.standard());
		set(resource, PlayerResource.class, "updateScore", false);
		set(result, AbstractResult.class, "oldscore", emptyOldScore);
		prepareLocal.invoke(result);
		check(!result.hasLocalOfflineRanking(), "updateScore=false + empty official DB -> NO local ranking");

		set(result, AbstractResult.class, "oldscore", oldBest);
		prepareLocal.invoke(result);
		check(result.hasLocalOfflineRanking(), "updateScore=false + existing official best -> uses prior official best");
		checkEq(700, findYouScore(result.getRankingData()), "updateScore=false YOU stays at prior official best 700 (never bumped to 900)");
		checkEq(0, result.getRankingData().getPreviousRank(), "updateScore=false prevrank == 0");

		// 7B-3: REPLAY & AUTOPLAY
		for (BMSPlayerMode nonPlayMode : new BMSPlayerMode[] { BMSPlayerMode.REPLAY_1, BMSPlayerMode.AUTOPLAY }) {
			resource.setPlayMode(nonPlayMode);
			set(resource, PlayerResource.class, "updateScore", true);
			set(resource, PlayerResource.class, "playProvenance", PlayProvenance.standard());
			set(result, AbstractResult.class, "oldscore", emptyOldScore);
			prepareLocal.invoke(result);
			check(!result.hasLocalOfflineRanking(), nonPlayMode.mode + " + empty official DB -> NO local ranking");

			set(result, AbstractResult.class, "oldscore", oldBest);
			prepareLocal.invoke(result);
			check(result.hasLocalOfflineRanking(), nonPlayMode.mode + " + existing official best -> uses prior official best");
			checkEq(700, findYouScore(result.getRankingData()), nonPlayMode.mode + " YOU stays at prior official best 700");
		}

		// 7C. Normal eligible PLAY (>=1 local rival, name colliding with player's own name) -> uses max(current, oldscore)
		resource.setPlayMode(BMSPlayerMode.PLAY);
		set(resource, PlayerResource.class, "updateScore", true);
		set(resource, PlayerResource.class, "playProvenance", PlayProvenance.standard());
		set(result, AbstractResult.class, "oldscore", oldBest);
		prepareLocal.invoke(result);
		check(result.hasLocalOfflineRanking(), "1 local rival -> hasLocalOfflineRanking() == true");
		RankingData rd = result.getRankingData();
		check(rd != null && rd.isLocalOnly(), "result.getRankingData() is populated and localOnly");
		checkEq(2, rd.getTotalPlayer(), "total players == 2 (YOU + HeroPlayer (Rival))");
		checkEq("YOU", rd.getScore(0).player, "rank 1 is YOU (900 EX)");
		checkEq(900, rd.getScore(0).getExscore(), "eligible PLAY YOU uses max(current 900, oldBest 700) == 900");
		checkEq("HeroPlayer (Rival)", rd.getScore(1).player, "player-name collision sanitized to 'HeroPlayer (Rival)'");
		checkEq(1, rd.getRank(), "YOU rank == 1");
		checkEq(2, rd.getPreviousRank(), "prevrank == 2 (rival 800 > oldBest 700)");

		// 7D. prepare() preserves localOfflineRanking, sets STATE_IR_FINISHED, exposes 179/180/200/182,
		// does NOT pollute global RankingDataCache, enqueues ZERO IR sends, leaves timers 172/173/174 OFF
		result.prepare();
		check(result.hasLocalOfflineRanking(), "prepare() preserves hasLocalOfflineRanking()");
		checkEq(AbstractResult.STATE_IR_FINISHED, result.getState(), "prepare() sets state == STATE_IR_FINISHED");
		check(result.getRankingData() == rd, "prepare() keeps localOfflineRanking as active ranking");

		IntegerProperty prop179 = IntegerPropertyFactory.getIntegerProperty(SkinProperty.NUMBER_IR_RANK);
		IntegerProperty prop180 = IntegerPropertyFactory.getIntegerProperty(SkinProperty.NUMBER_IR_TOTALPLAYER);
		IntegerProperty prop200 = IntegerPropertyFactory.getIntegerProperty(SkinProperty.NUMBER_IR_TOTALPLAYER2);
		IntegerProperty prop182 = IntegerPropertyFactory.getIntegerProperty(SkinProperty.NUMBER_IR_PREVRANK);
		checkEq(1, prop179.get(result), "NUMBER_IR_RANK (179) == 1");
		checkEq(2, prop180.get(result), "NUMBER_IR_TOTALPLAYER (180) == 2");
		checkEq(2, prop200.get(result), "NUMBER_IR_TOTALPLAYER2 (200) == 2");
		checkEq(2, prop182.get(result), "NUMBER_IR_PREVRANK (182) == 2");

		check(globalCache.get(song, 0) == null, "global RankingDataCache must NOT be polluted by local ranking");
		Field sendField = MusicResult.class.getDeclaredField("irSendStatus");
		sendField.setAccessible(true);
		List<?> sendQueue = (List<?>) sendField.get(result);
		checkEq(0, sendQueue.size(), "zero IR send entries enqueued offline");
		check(!timer.isTimerOn(SkinProperty.TIMER_IR_CONNECT_BEGIN)
				&& !timer.isTimerOn(SkinProperty.TIMER_IR_CONNECT_SUCCESS)
				&& !timer.isTimerOn(SkinProperty.TIMER_IR_CONNECT_FAIL),
				"prepare() leaves IR timers 172/173/174 OFF");

		// 7E. shutdown() clears local ranking and load gate
		result.shutdown();
		check(!result.hasLocalOfflineRanking(), "shutdown() clears hasLocalOfflineRanking()");
		check(!result.isLocalRankingLoadGateActive(), "shutdown() clears isLocalRankingLoadGateActive()");

		// 7F. Online IR path untouched: prepareLocalOfflineRanking() stays off when IRStatus.length > 0
		IRConfig irCfg = new IRConfig();
		irCfg.setIrname("MochaIR");
		set(main, MainController.class, "ir", new IRStatus[] {
				new IRStatus(irCfg, null, new IRPlayerData("p1", "Online", ""))
		});
		prepareLocal.invoke(result);
		check(!result.hasLocalOfflineRanking(), "online IR active -> prepareLocalOfflineRanking() stays off");

		passedSections++;
	}

	// ============================================================================================
	// Helpers
	// ============================================================================================

	private static TimerManager makeTimer(MainState state) {
		TimerManager timer = new TimerManager();
		timer.setMainState(state);
		return timer;
	}

	private static ScoreData makeScore(String sha256, int epg, int egr, int clearId, int playcount) {
		ScoreData s = new ScoreData();
		s.setSha256(sha256);
		s.setEpg(epg);
		s.setEgr(egr);
		s.setClear(clearId);
		s.setPlaycount(playcount);
		s.setDate(1700000000L);
		return s;
	}

	private static SkinHeader makeSkinHeader(SkinType type) {
		SkinHeader h = new SkinHeader();
		h.setSkinType(type);
		h.setSourceResolution(Resolution.FULLHD);
		h.setDestinationResolution(Resolution.FULLHD);
		return h;
	}

	private static final TextureRegion DUMMY_REGION = new TextureRegion();
	private static final TextureRegion[] DUMMY_IMAGES = new TextureRegion[] { DUMMY_REGION };
	private static final TextureRegion[][] DUMMY_NUMBER_IMAGES = new TextureRegion[][] {
			{ DUMMY_REGION, DUMMY_REGION, DUMMY_REGION, DUMMY_REGION, DUMMY_REGION,
					DUMMY_REGION, DUMMY_REGION, DUMMY_REGION, DUMMY_REGION, DUMMY_REGION }
	};

	private static SkinImage makeImageObj(float x, float y, float w, float h, int timer, int[] ops) {
		SkinImage img = new SkinImage(DUMMY_IMAGES, 0, 0);
		img.setDestination(0, x, y, w, h, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, timer, ops);
		return img;
	}

	private static SkinImage makeImageWithRefObj(int refId, float x, float y, float w, float h, int[] ops) {
		SkinImage img = new SkinImage(new TextureRegion[][] { DUMMY_IMAGES }, 0, 0, refId);
		img.setDestination(0, x, y, w, h, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, 0, ops);
		return img;
	}

	private static SkinNumber makeNumberObj(int refId, float x, float y, float w, float h, int timer, int alpha, int[] ops) {
		SkinNumber num = new SkinNumber(DUMMY_NUMBER_IMAGES, 0, 0, 4, 0, 0, refId, 0);
		num.setDestination(0, x, y, w, h, 0, alpha, 255, 255, 255, 0, 0, 0, 0, 0, timer, ops);
		return num;
	}

	private static SkinSlider makeSliderObj(int type, float x, float y, float w, float h, int[] ops) {
		SkinSlider slider = new SkinSlider(DUMMY_IMAGES, 0, 0, 2, 200, type, false);
		slider.setDestination(0, x, y, w, h, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, 0, ops);
		return slider;
	}

	private static SkinText makeTextObj(int stringId, float x, float y, float w, float h, int[] ops) {
		SkinText text = new DummySkinText(stringId);
		text.setDestination(0, x, y, w, h, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, 0, ops);
		return text;
	}

	private static final class DummySkinText extends SkinText {
		DummySkinText(int id) {
			super(id);
		}

		@Override public void prepareFont(String text) {
		}

		@Override protected void prepareText(String text) {
		}

		@Override public void draw(Skin.SkinObjectRenderer sprite, float offsetX, float offsetY) {
		}

		@Override public void dispose() {
			setDisposed();
		}
	}

	private static int findYouScore(RankingData rd) {
		if (rd == null) {
			return -1;
		}
		for (int i = 0; i < rd.getTotalPlayer(); i++) {
			if (rd.getPlayerType(i) == RankingData.PLAYER_YOU) {
				return rd.getScore(i).getExscore();
			}
		}
		return -1;
	}

	private static boolean evalAllDrawConditions(SkinObject obj, MainState state) {
		for (BooleanProperty bp : obj.getDrawCondition()) {
			if (bp != null && !bp.get(state)) {
				return false;
			}
		}
		return true;
	}

	private static void setSingleRival(RivalDataAccessor accessor, String id, String name, ScoreData score) throws Exception {
		PlayerInformation info = new PlayerInformation();
		info.setId(id);
		info.setName(name);
		ScoreDataCache cache = new ScoreDataCache() {
			@Override
			protected ScoreData readScoreDatasFromSource(SongData song, int lnmode) {
				return song != null && Objects.equals(song.getSha256(), score.getSha256()) ? score : null;
			}

			@Override
			protected void readScoreDatasFromSource(bms.player.beatoraja.ScoreDatabaseAccessor.ScoreDataCollector collector,
					SongData[] songs, int lnmode) {
				for (SongData s : songs) {
					collector.collect(s, readScoreDatasFromSource(s, lnmode));
				}
			}
		};
		Class<?> rivalDataCls = Class.forName("bms.player.beatoraja.RivalDataAccessor$RivalData");
		Constructor<?> ctor = rivalDataCls.getDeclaredConstructor(PlayerInformation.class, ScoreDataCache.class);
		ctor.setAccessible(true);
		Object entry = ctor.newInstance(info, cache);
		Object arr = java.lang.reflect.Array.newInstance(rivalDataCls, 1);
		java.lang.reflect.Array.set(arr, 0, entry);
		set(accessor, RivalDataAccessor.class, "rivals", arr);
	}

	private static void clearRivals(RivalDataAccessor accessor) throws Exception {
		Class<?> rivalDataCls = Class.forName("bms.player.beatoraja.RivalDataAccessor$RivalData");
		Object arr = java.lang.reflect.Array.newInstance(rivalDataCls, 0);
		set(accessor, RivalDataAccessor.class, "rivals", arr);
	}

	private static void check(boolean cond, String msg) {
		if (!cond) {
			throw new AssertionError("FAILED: " + msg);
		}
		passedChecks++;
	}

	private static void checkEq(Object expected, Object actual, String msg) {
		if (!Objects.equals(expected, actual)) {
			throw new AssertionError("FAILED: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
		}
		passedChecks++;
	}

	private static void checkFloatEq(float expected, float actual, float eps, String msg) {
		if (!Float.isFinite(actual) || Math.abs(expected - actual) > eps) {
			throw new AssertionError("FAILED: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
		}
		passedChecks++;
	}
}
