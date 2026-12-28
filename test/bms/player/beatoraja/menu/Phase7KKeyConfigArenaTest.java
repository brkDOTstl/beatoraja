package bms.player.beatoraja.menu;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Graphics;
import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.PixmapIO;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Group;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.ui.Button;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.utils.Array;

import bms.model.Mode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.PlayModeConfig;
import bms.player.beatoraja.PlayModeConfig.ControllerConfig;
import bms.player.beatoraja.PlayModeConfig.MidiConfig;
import bms.player.beatoraja.PlaySide;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.SkinConfig;
import bms.player.beatoraja.TestFiles;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.config.KeyConfiguration;
import bms.player.beatoraja.config.KeyConfiguration.AssignmentOutcome;
import bms.player.beatoraja.config.KeyConfiguration.BindingConflict;
import bms.player.beatoraja.config.KeyConfigurationSkin;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor;
import bms.player.beatoraja.menu.KeyConfigurationArenaTheme.Variant;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinImage;
import bms.player.beatoraja.skin.SkinType;

/**
 * Real-GL + headless regression suite for Phase 7K Key 6 Native Arena UI:
 * - Default-skin-only gate, empty third-party fallback, valid third-party mutual exclusion, legacy flag;
 * - All 7/10 mode pages (156/207 targets), 1P/2P toggle, dynamic hasController2() slot visibility;
 * - Live BindingConflict detection, active capture rejection (#1136), outcome tracking;
 * - Dual-theme A/C Stage toggling, 60Hz interruptible gliding focus via real owner.render(),
 *   waiting protection, 48K ScrollPane focus-follow (#1133), Theme A 14K/48K right-rail zero cutoff,
 *   List View & Shortcut Editor round-trip;
 * - Framebuffer pixel audits (0 cyan/blue, 0 solid gradient bleed, Theme C black keycap white glyphs)
 *   and 4-resolution screenshot capture when -Dbeatoraja.phase7k.shotDir=<dir> is provided.
 */
public final class Phase7KKeyConfigArenaTest extends ApplicationAdapter {

	private static int passedSections;
	private static int passedChecks;
	private static int capturedPngs;
	private static Throwable failure;

	private final Path shotDir;

	public Phase7KKeyConfigArenaTest(Path shotDir) {
		this.shotDir = shotDir;
	}

	public static void main(String[] args) throws Exception {
		String prop = System.getProperty("beatoraja.phase7k.shotDir");
		if ((prop == null || prop.isBlank()) && args.length >= 1 && !args[0].isBlank()) {
			prop = args[0];
		}
		Path shotDir = (prop != null && !prop.isBlank()) ? Path.of(prop) : null;
		if (shotDir != null) {
			Files.createDirectories(shotDir);
		}
		Lwjgl3ApplicationConfiguration cfg = new Lwjgl3ApplicationConfiguration();
		cfg.setTitle("Phase 7K KeyConfig Arena Test");
		cfg.setInitialVisible(false);
		cfg.disableAudio(true);
		cfg.setWindowedMode(1280, 720);
		new Lwjgl3Application(new Phase7KKeyConfigArenaTest(shotDir), cfg);
		if (failure != null) {
			if (failure instanceof Error e) throw e;
			if (failure instanceof Exception e) throw e;
			throw new RuntimeException(failure);
		}
		System.out.println("Phase7KKeyConfigArenaTest PASSED (" + passedSections + "/5 sections, "
				+ passedChecks + " checks, pngs=" + capturedPngs
				+ (shotDir != null ? ", shotDir=" + shotDir : "") + ")");
	}

	@Override
	public void create() {
		Path tempDir = null;
		try {
			tempDir = Files.createTempDirectory("phase7k-arena-test-");
			testSection1DefaultSkinGateAndMutualExclusion(tempDir);
			testSection2ModesTargetsPlaySidesAndController2(tempDir);
			testSection3ConflictsOutcomesAndLiveCaptureRejection(tempDir);
			testSection4DualThemeMotionWaitingScrollRailListAndShortcuts(tempDir);
			testSection5PixelAuditsAndFourResCaptures(tempDir);
		} catch (Throwable t) {
			failure = t;
		} finally {
			if (tempDir != null) {
				try {
					TestFiles.deleteTree(tempDir);
				} catch (Exception ignored) {
				}
			}
			Gdx.app.exit();
		}
	}

	// ============================================================================================
	// Section 1: Default-Skin Gate & Strict Mutual Exclusion
	// ============================================================================================

	private void testSection1DefaultSkinGateAndMutualExclusion(Path tempDir) throws Exception {
		Method drawsLegacyView = KeyConfiguration.class.getDeclaredMethod("drawsLegacyView");
		drawsLegacyView.setAccessible(true);

		// 1A. Default configured path (SkinConfig.Default.KEYCONFIG.path) -> native Arena UI active
		try (Fixture fx = createFixture(tempDir, false)) {
			SkinConfig defCfg = new SkinConfig();
			defCfg.setPath(SkinConfig.Default.KEYCONFIG.path);
			fx.player.setSkinConfig(SkinType.KEY_CONFIG, PlaySide.P1, defCfg);
			KeyConfiguration kc = new KeyConfiguration(fx.main);
			kc.create();
			try {
				check(kc.isNativeArenaUiActive(), "1A default path: isNativeArenaUiActive() == true");
				check(!kc.drawsSkin(), "1A default path: drawsSkin() == false");
				check(kc.getStage() != null, "1A default path: getStage() != null");
				check(kc.getStage().getKeyboardFocus() == null, "1A default path: stage keyboardFocus == null");
				check(!(Boolean) drawsLegacyView.invoke(kc), "1A default path: drawsLegacyView() == false");
			} finally {
				kc.dispose();
			}
		}

		// 1B. Null/empty SkinConfig path -> native Arena UI active
		try (Fixture fx = createFixture(tempDir, false)) {
			SkinConfig emptyCfg = new SkinConfig();
			emptyCfg.setPath("");
			fx.player.setSkinConfig(SkinType.KEY_CONFIG, PlaySide.P1, emptyCfg);
			KeyConfiguration kc = new KeyConfiguration(fx.main);
			kc.create();
			try {
				check(kc.isNativeArenaUiActive(), "1B empty path: isNativeArenaUiActive() == true");
				check(!kc.drawsSkin(), "1B empty path: drawsSkin() == false");
				check(kc.getStage() != null, "1B empty path: getStage() != null");
			} finally {
				kc.dispose();
			}
		}

		// 1C. Empty-layout third-party KEY_CONFIG skin -> fallback to native Arena UI, user path untouched!
		Path thirdPartyDir = Files.createDirectories(tempDir.resolve("thirdparty-skins"));
		int kcTypeId = SkinType.KEY_CONFIG.getId();
		Path emptyLuaSkin = thirdPartyDir.resolve("empty_kc.luaskin");
		Files.writeString(emptyLuaSkin,
				"return { type = " + kcTypeId + ", name = 'Empty3P', w = 1280, h = 720, source = {}, image = {}, destination = {} }");
		try (Fixture fx = createFixture(tempDir, false)) {
			String thirdPartyEmpty = emptyLuaSkin.toAbsolutePath().toString();
			SkinConfig customCfg = new SkinConfig();
			customCfg.setPath(thirdPartyEmpty);
			fx.player.setSkinConfig(SkinType.KEY_CONFIG, PlaySide.P1, customCfg);
			KeyConfiguration kc = new KeyConfiguration(fx.main);
			kc.create();
			try {
				check(kc.isNativeArenaUiActive(), "1C empty 3rd-party skin: isNativeArenaUiActive() == true");
				check(!kc.drawsSkin(), "1C empty 3rd-party skin: drawsSkin() == false");
				checkEq(thirdPartyEmpty, fx.player.getSkinConfig(SkinType.KEY_CONFIG, PlaySide.P1).getPath(),
						"1C empty 3rd-party skin: PlayerConfig skin path preserved untouched");
			} finally {
				kc.dispose();
			}
		}

		// 1D. Valid third-party KEY_CONFIG skin (drawsKeyConfiguration() == true) -> native Arena OFF!
		Pixmap px = new Pixmap(4, 4, Pixmap.Format.RGBA8888);
		try {
			px.setColor(1f, 1f, 1f, 1f);
			px.fill();
			PixmapIO.writePNG(new FileHandle(thirdPartyDir.resolve("px.png").toFile()), px);
		} finally {
			px.dispose();
		}
		Path validLuaSkin = thirdPartyDir.resolve("valid_kc.luaskin");
		Files.writeString(validLuaSkin,
				"return { type = " + kcTypeId
						+ ", name = 'Valid3P', w = 1280, h = 720,"
						+ " source = {{ id = 's', path = 'px.png' }},"
						+ " image = {{ id = 'img', src = 's', x = 0, y = 0, w = 4, h = 4 }},"
						+ " destination = {{ id = 'img', dst = {{ time = 0, x = 0, y = 0, w = 100, h = 40 }} }} }");
		try (Fixture fx = createFixture(tempDir, false)) {
			String thirdPartyValid = validLuaSkin.toAbsolutePath().toString();
			SkinConfig customCfg = new SkinConfig();
			customCfg.setPath(thirdPartyValid);
			fx.player.setSkinConfig(SkinType.KEY_CONFIG, PlaySide.P1, customCfg);
			KeyConfiguration kc = new KeyConfiguration(fx.main);
			kc.create();
			try {
				check(!kc.isNativeArenaUiActive(), "1D valid 3rd-party skin: isNativeArenaUiActive() == false");
				check(kc.drawsSkin(), "1D valid 3rd-party skin: drawsSkin() == true");
				check(kc.getStage() == null, "1D valid 3rd-party skin: getStage() == null");
				checkEq(thirdPartyValid, fx.player.getSkinConfig(SkinType.KEY_CONFIG, PlaySide.P1).getPath(),
						"1D valid 3rd-party skin: PlayerConfig path untouched");
			} finally {
				kc.dispose();
			}
		}

		// 1E. -Dbeatoraja.keyconfig.legacySkin=true -> native Arena OFF even for default skin
		String prevFlag = System.getProperty("beatoraja.keyconfig.legacySkin");
		System.setProperty("beatoraja.keyconfig.legacySkin", "true");
		try (Fixture fx = createFixture(tempDir, false)) {
			KeyConfiguration kc = new KeyConfiguration(fx.main);
			kc.create();
			try {
				check(!kc.isNativeArenaUiActive(), "1E legacySkin=true: isNativeArenaUiActive() == false");
				check(kc.getStage() == null, "1E legacySkin=true: getStage() == null");
			} finally {
				kc.dispose();
			}
		} finally {
			if (prevFlag == null) {
				System.clearProperty("beatoraja.keyconfig.legacySkin");
			} else {
				System.setProperty("beatoraja.keyconfig.legacySkin", prevFlag);
			}
		}

		passedSections++;
	}

	// ============================================================================================
	// Section 2: All 7 / 10 Mode Pages (156 / 207 Targets), 1P/2P Toggle & Dynamic hasController2()
	// ============================================================================================

	private void testSection2ModesTargetsPlaySidesAndController2(Path tempDir) throws Exception {
		// 2A. Split OFF (independentPlaySides = false): 7 pages, 156 targets, canTogglePlaySide() == false
		try (Fixture fx = createFixture(tempDir, false)) {
			fx.player.setIndependentPlaySides(false);
			KeyConfiguration kc = new KeyConfiguration(fx.main);
			kc.create();
			try {
				KeyConfigurationArenaOverlay overlay = getArenaOverlay(kc);
				checkEq(7, kc.getModeCount(), "2A split OFF: 7 mode pages");
				int[] expectedCounts = { 10, 12, 12, 17, 21, 29, 55 };
				boolean[] expectedCtrl2 = { false, false, false, true, true, false, true };
				int totalTargets = 0;
				for (int slot = 0; slot < 7; slot++) {
					setMode(kc, slot);
					int keyCount = kc.getKeyCount();
					checkEq(expectedCounts[slot], keyCount, "2A mode slot " + slot + " key count");
					totalTargets += keyCount;
					boolean expectToggle = (slot == 0 || slot == 1 || slot == 5); // 5K, 7K, 24K
					checkEq(expectToggle, kc.canTogglePlaySide(), "2A split OFF: canTogglePlaySide() on slot " + slot);
					checkEq(expectedCtrl2[slot], kc.hasController2(), "2A hasController2() on slot " + slot);

					// Last 3 rows MUST be START, SELECT, FUNCTION
					checkEq("START", kc.getKeyLabel(keyCount - 3), "2A slot " + slot + " row N-3 == START");
					checkEq("SELECT", kc.getKeyLabel(keyCount - 2), "2A slot " + slot + " row N-2 == SELECT");
					checkEq("FUNCTION", kc.getKeyLabel(keyCount - 1), "2A slot " + slot + " row N-1 == FUNCTION");

					// Verify KC6_SLOT_2 & KC6_SIDE_TOGGLE presence/absence in BOTH Theme A & C
					for (Variant v : new Variant[] { Variant.DARK_MONOCHROME, Variant.LIGHT_PAPER_INK }) {
						overlay.setThemeVariant(v);
						overlay.syncFromState();
						Actor slot2 = findByName(kc.getStage().getRoot(), "KC6_SLOT_2");
						if (expectedCtrl2[slot]) {
							check(slot2 != null, "2A " + v + " slot " + slot + " MUST show KC6_SLOT_2");
						} else {
							check(slot2 == null, "2A " + v + " slot " + slot + " MUST omit KC6_SLOT_2");
						}
						Actor sideToggle = findByName(kc.getStage().getRoot(), "KC6_SIDE_TOGGLE");
						if (expectToggle) {
							check(sideToggle != null && sideToggle.isVisible(),
									"2A " + v + " slot " + slot + " MUST show KC6_SIDE_TOGGLE");
						} else {
							check(sideToggle == null,
									"2A " + v + " slot " + slot + " MUST omit KC6_SIDE_TOGGLE");
						}
					}
				}
				checkEq(156, totalTargets, "2A split OFF total targets == 156");
				check(!fx.player.isIndependentPlaySides(), "2A independentPlaySides remains false");

				// 2C. Phase 7K.1 Dual-Side Cabinet (5K/7K) & Cross-Side Isolation with independentPlaySides == false
				PlayModeConfig p1Mode7 = fx.player.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P1);
				PlayModeConfig p2Mode7 = fx.player.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P2);
				p1Mode7.getKeyboardConfig().getKeyAssign()[0] = Keys.Z;
				p2Mode7.getKeyboardConfig().getKeyAssign()[0] = Keys.U;

				setMode(kc, 1); // 7 KEYS (1P)
				check(!kc.isEditingRightSide(), "2C starts on 1P");
				checkEq("Z", kc.getKeyTextForSide(0, KeyConfiguration.SLOT_KEYBOARD, false),
						"2C getKeyTextForSide(0, KB, 1P) == Z");
				checkEq("U", kc.getKeyTextForSide(0, KeyConfiguration.SLOT_KEYBOARD, true),
						"2C getKeyTextForSide(0, KB, 2P) == U");
				check(!fx.player.isIndependentPlaySides(), "2C getKeyTextForSide never mutates independentPlaySides");

				// Verify both KC6_HALF_1P & KC6_HALF_2P, active/inactive naming & alpha, and real opposite binding text
				Stage stage = kc.getStage();
				overlay.setReducedMotion(true);
				for (int slot : new int[] { 0, 1 }) { // 5K, 7K
					setMode(kc, slot);
					moveCursorTo(kc, 0);
					for (Variant v : new Variant[] { Variant.DARK_MONOCHROME, Variant.LIGHT_PAPER_INK }) {
						overlay.setThemeVariant(v);
						overlay.syncFromState();
						Actor h1 = findByName(stage.getRoot(), "KC6_HALF_1P");
						Actor h2 = findByName(stage.getRoot(), "KC6_HALF_2P");
						check(h1 != null && h1.isVisible() && h2 != null && h2.isVisible(),
								"2C dual-side halves visible on slot " + slot + " " + v);
						Actor activeKey0 = findByName(stage.getRoot(), "KC6_KEY_0");
						Actor inactiveKey0 = findByName(stage.getRoot(), "KC6_INACTIVE_KEY_0");
						check(activeKey0 != null && inactiveKey0 != null,
								"2C active KC6_KEY_0 & inactive KC6_INACTIVE_KEY_0 both exist on slot " + slot + " " + v);
						check(effectiveAlpha(activeKey0) >= 0.99f,
								"2C active half keycap alpha == 1.0 on slot " + slot + " " + v);
						check(effectiveAlpha(inactiveKey0) <= 0.45f,
								"2C inactive half keycap dimmed (alpha <= 0.45) on slot " + slot + " " + v
										+ ", got " + effectiveAlpha(inactiveKey0));
						if (slot == 1) {
							String oppText = collectVisibleText(inactiveKey0);
							check(oppText.contains("U"),
									"2C 7K dimmed 2P KC6_INACTIVE_KEY_0 must show real 2P binding 'U', got: " + oppText);
						}
					}
				}

				// Same-row cross-side click safety (#888 + #1153): 1P cursor 0 -> click dimmed KC6_INACTIVE_KEY_0
				setMode(kc, 1);
				moveCursorTo(kc, 0);
				overlay.setThemeVariant(Variant.DARK_MONOCHROME);
				overlay.syncFromState();
				clickByName(stage, "KC6_INACTIVE_KEY_0");
				overlay.syncFromState();
				check(kc.isEditingRightSide(), "2C same-row cross-side click switched 1P -> 2P");
				checkEq(0, kc.getCursor(), "2C same-row cross-side click kept cursor == 0");
				check(!kc.isWaitingInput(), "2C #888/#1153 same-row cross-side click MUST NOT enter waiting capture");
				check(!fx.player.isIndependentPlaySides(), "2C setEditingRightSide never mutates independentPlaySides");

				// Different-row cross-side click back to 1P row 2
				clickByName(stage, "KC6_INACTIVE_KEY_2");
				overlay.syncFromState();
				check(!kc.isEditingRightSide(), "2C cross-side click switched 2P -> 1P");
				checkEq(2, kc.getCursor(), "2C cross-side click selected row 2");
				check(!kc.isWaitingInput(), "2C different-row cross-side click MUST NOT enter waiting capture");

				// Waiting-state cross-side click block
				kc.startSlotAssign(KeyConfiguration.SLOT_KEYBOARD);
				overlay.syncFromState();
				check(kc.isWaitingInput(), "2C entered waiting capture on 1P");
				Actor dimmedWhileWait = findByName(stage.getRoot(), "KC6_INACTIVE_KEY_0");
				check(dimmedWhileWait != null, "2C KC6_INACTIVE_KEY_0 present while waiting");
				Vector2 waitClickScr = dimmedWhileWait.localToScreenCoordinates(
						new Vector2(dimmedWhileWait.getWidth() * 0.5f, dimmedWhileWait.getHeight() * 0.5f));
				stage.touchDown(Math.round(waitClickScr.x), Math.round(waitClickScr.y), 0, 0);
				stage.touchUp(Math.round(waitClickScr.x), Math.round(waitClickScr.y), 0, 0);
				overlay.syncFromState();
				check(!kc.isEditingRightSide(), "2C waiting-state click on inactive half MUST NOT switch side");
				check(kc.isWaitingInput(), "2C waiting-state click on inactive half MUST stay in waiting capture");
				kc.cancel();
				overlay.syncFromState();

				// Cross-cabinet 90ms focus glide on 7K (1P -> 2P via clicking KC6_INACTIVE_KEY_2)
				Field fGlideElapsed = KeyConfigurationArenaOverlay.class.getDeclaredField("focusGlideElapsed");
				Field fStartX = KeyConfigurationArenaOverlay.class.getDeclaredField("focusStartX");
				Field fCurX = KeyConfigurationArenaOverlay.class.getDeclaredField("focusCurX");
				Field fTargetX = KeyConfigurationArenaOverlay.class.getDeclaredField("focusTargetX");
				fGlideElapsed.setAccessible(true);
				fStartX.setAccessible(true);
				fCurX.setAccessible(true);
				fTargetX.setAccessible(true);
				withProxiedGraphics(1280, 720, 1f / 60f, () -> {
					overlay.setReducedMotion(false);
					moveCursorTo(kc, 0);
					for (int i = 0; i < 12; i++) {
						kc.render();
					}
					clickByName(stage, "KC6_INACTIVE_KEY_2");
					kc.render();
					kc.render(); // ~33ms mid-glide across cabinet
					float elapsed = fGlideElapsed.getFloat(overlay);
					float startX = fStartX.getFloat(overlay);
					float curX = fCurX.getFloat(overlay);
					float targetX = fTargetX.getFloat(overlay);
					check(elapsed > 0.015f && elapsed < 0.090f,
							"2C cross-cabinet glide 0 < focusGlideElapsed < 0.090s, got " + elapsed);
					check(targetX > startX + 100f,
							"2C cross-cabinet targetX strictly across right half (start=" + startX + ", target=" + targetX + ")");
					check(curX > startX + 5f && curX < targetX - 5f,
							"2C cross-cabinet focusCurX smoothly interpolated across cabinet (start="
									+ startX + ", cur=" + curX + ", target=" + targetX + ")");
				});

				// 2D. Phase 7K.2 Per-Side System Keys (5K & SP/7K) + Symmetrical Arcade Mode Naming
				overlay.setReducedMotion(true);
				PlayModeConfig p1Mode5 = fx.player.getPlayInputConfig(Mode.BEAT_5K, PlaySide.P1);
				PlayModeConfig p2Mode5 = fx.player.getPlayInputConfig(Mode.BEAT_5K, PlaySide.P2);
				p1Mode5.getKeyboardConfig().setStart(Keys.Q);
				p1Mode5.getKeyboardConfig().setSelect(Keys.W);
				p1Mode5.getKeyboardConfig().setFunction(Keys.R);
				p2Mode5.getKeyboardConfig().setStart(Keys.U);
				p2Mode5.getKeyboardConfig().setSelect(Keys.I);
				p2Mode5.getKeyboardConfig().setFunction(Keys.O);
				p1Mode7.getKeyboardConfig().setStart(Keys.Q);
				p1Mode7.getKeyboardConfig().setSelect(Keys.W);
				p1Mode7.getKeyboardConfig().setFunction(Keys.R);
				p2Mode7.getKeyboardConfig().setStart(Keys.U);
				p2Mode7.getKeyboardConfig().setSelect(Keys.I);
				p2Mode7.getKeyboardConfig().setFunction(Keys.O);

				for (int slot : new int[] { 0, 1 }) { // 5K (sys 7,8,9), SP/7K (sys 9,10,11)
					setMode(kc, slot);
					int sysStart = kc.getKeyCount() - 3;
					for (boolean rightSide : new boolean[] { false, true }) {
						kc.setEditingRightSide(rightSide);
						moveCursorTo(kc, 0);
						for (Variant v : new Variant[] { Variant.DARK_MONOCHROME, Variant.LIGHT_PAPER_INK }) {
							overlay.setThemeVariant(v);
							overlay.syncFromState();
							Actor activeHalf = findByName(stage.getRoot(), rightSide ? "KC6_HALF_2P" : "KC6_HALF_1P");
							Actor inactiveHalf = findByName(stage.getRoot(), rightSide ? "KC6_HALF_1P" : "KC6_HALF_2P");
							check(activeHalf != null && inactiveHalf != null,
									"2D halves present slot=" + slot + " right=" + rightSide + " " + v);
							String[] expectedOppBinds = rightSide
									? new String[] { "Q", "W", "R" }
									: new String[] { "U", "I", "O" };
							for (int k = 0; k < 3; k++) {
								int sysRow = sysStart + k;
								Actor actSys = findByName(activeHalf, "KC6_KEY_" + sysRow);
								Actor inactSys = findByName(inactiveHalf, "KC6_INACTIVE_KEY_" + sysRow);
								check(actSys != null && actSys.isVisible(),
										"2D active half contains KC6_KEY_" + sysRow + " slot=" + slot + " right=" + rightSide + " " + v);
								check(inactSys != null && inactSys.isVisible(),
										"2D inactive half contains KC6_INACTIVE_KEY_" + sysRow + " slot=" + slot + " right=" + rightSide + " " + v);
								check(effectiveAlpha(actSys) >= 0.99f,
										"2D active sys key alpha >= 0.99 row=" + sysRow + " " + v);
								check(effectiveAlpha(inactSys) <= 0.45f,
										"2D inactive sys key alpha <= 0.45 row=" + sysRow + " " + v
												+ ", got " + effectiveAlpha(inactSys));
								String oppTxt = collectVisibleText(inactSys);
								check(oppTxt.contains(expectedOppBinds[k]),
										"2D inactive sys key " + sysRow + " shows real opposite binding '"
												+ expectedOppBinds[k] + "', got: " + oppTxt);
							}
						}
					}
				}

				// Same-row cross-side click safety on START (7K row 9)
				setMode(kc, 1);
				kc.setEditingRightSide(false);
				moveCursorTo(kc, 9);
				overlay.setThemeVariant(Variant.DARK_MONOCHROME);
				overlay.syncFromState();
				clickByName(stage, "KC6_INACTIVE_KEY_9");
				overlay.syncFromState();
				check(kc.isEditingRightSide(), "2D same-row START click switched 1P -> 2P");
				checkEq(9, kc.getCursor(), "2D same-row START click preserved cursor == 9");
				check(!kc.isWaitingInput(), "2D same-row START click MUST NOT enter waiting capture");
				check(!fx.player.isIndependentPlaySides(), "2D START cross-side click never mutates independentPlaySides");

				// Different-row cross-side clicks on SELECT (10) & FUNCTION (11)
				clickByName(stage, "KC6_INACTIVE_KEY_10");
				overlay.syncFromState();
				check(!kc.isEditingRightSide(), "2D SELECT cross-side click switched 2P -> 1P");
				checkEq(10, kc.getCursor(), "2D SELECT cross-side click selected row 10");
				check(!kc.isWaitingInput(), "2D SELECT cross-side click MUST NOT enter waiting capture");

				clickByName(stage, "KC6_INACTIVE_KEY_11");
				overlay.syncFromState();
				check(kc.isEditingRightSide(), "2D FUNCTION cross-side click switched 1P -> 2P");
				checkEq(11, kc.getCursor(), "2D FUNCTION cross-side click selected row 11");
				check(!kc.isWaitingInput(), "2D FUNCTION cross-side click MUST NOT enter waiting capture");

				// Waiting-state block on dimmed START
				kc.setEditingRightSide(false);
				moveCursorTo(kc, 9);
				kc.startSlotAssign(KeyConfiguration.SLOT_KEYBOARD);
				overlay.syncFromState();
				Actor dimmedStart = findByName(stage.getRoot(), "KC6_INACTIVE_KEY_9");
				check(dimmedStart != null, "2D KC6_INACTIVE_KEY_9 present while waiting");
				Vector2 dsScr = dimmedStart.localToScreenCoordinates(
						new Vector2(dimmedStart.getWidth() * 0.5f, dimmedStart.getHeight() * 0.5f));
				stage.touchDown(Math.round(dsScr.x), Math.round(dsScr.y), 0, 0);
				stage.touchUp(Math.round(dsScr.x), Math.round(dsScr.y), 0, 0);
				overlay.syncFromState();
				check(!kc.isEditingRightSide() && kc.isWaitingInput(),
						"2D waiting-state click on dimmed START MUST NOT switch side and MUST stay waiting");
				kc.cancel();
				overlay.syncFromState();

				// Same-row cross-cabinet 90ms focus glide on START (1P row 9 -> 2P row 9)
				withProxiedGraphics(1280, 720, 1f / 60f, () -> {
					overlay.setReducedMotion(false);
					kc.setEditingRightSide(false);
					moveCursorTo(kc, 9);
					for (int i = 0; i < 12; i++) {
						kc.render();
					}
					clickByName(stage, "KC6_INACTIVE_KEY_9");
					kc.render();
					kc.render(); // ~33ms mid-glide across cabinet
					float elapsed = fGlideElapsed.getFloat(overlay);
					float startX = fStartX.getFloat(overlay);
					float curX = fCurX.getFloat(overlay);
					float targetX = fTargetX.getFloat(overlay);
					check(elapsed > 0.015f && elapsed < 0.090f,
							"2D same-row START cross-cabinet glide 0 < focusGlideElapsed < 0.090s, got " + elapsed);
					check(targetX > startX + 100f,
							"2D same-row START targetX strictly across right half (start=" + startX + ", target=" + targetX + ")");
					check(curX > startX + 5f && curX < targetX - 5f,
							"2D same-row START focusCurX smoothly interpolated across cabinet (start="
									+ startX + ", cur=" + curX + ", target=" + targetX + ")");
				});
				overlay.setReducedMotion(true);

				// Non-dual-side modes (9K, 10K, DP, 24K, 48K): top-level system keys exist, ZERO KC6_INACTIVE_KEY_*
				for (int slot : new int[] { 2, 3, 4, 5, 6 }) {
					setMode(kc, slot);
					overlay.syncFromState();
					int sysStart = kc.getKeyCount() - 3;
					for (int k = 0; k < 3; k++) {
						check(findByName(stage.getRoot(), "KC6_KEY_" + (sysStart + k)) != null,
								"2D non-dual slot=" + slot + " has top-level KC6_KEY_" + (sysStart + k));
					}
					check(findByNamePrefix(stage.getRoot(), "KC6_INACTIVE_KEY_") == null,
							"2D non-dual slot=" + slot + " has ZERO KC6_INACTIVE_KEY_* actors");
				}

				// Symmetrical Arcade Mode Naming across ALL 7 modes x {1280x720, 640x480} & ALL 3 surfaces + upstream getModeName()
				Object[][] modeCases = {
						{ 0, false, "5K (1P)", "5 KEYS" },
						{ 0, true, "5K (2P)", "5 KEYS (2P)" },
						{ 1, false, "SP (1P)", "7 KEYS" },
						{ 1, true, "SP (2P)", "7 KEYS (2P)" },
						{ 2, false, "9K", "9 KEYS" },
						{ 3, false, "10K", "10 KEYS" },
						{ 4, false, "DP", "14 KEYS" },
						{ 5, false, "24K (1P)", "24 KEYS" },
						{ 5, true, "24K (2P)", "24 KEYS (2P)" },
						{ 6, false, "48K", "24 KEYS DOUBLE" }
				};
				for (int[] res : new int[][] { { 1280, 720 }, { 640, 480 } }) {
					withProxiedGraphics(res[0], res[1], 1f / 60f, () -> {
						overlay.resize(res[0], res[1]);
						for (Object[] mc : modeCases) {
							int slot = (Integer) mc[0];
							boolean right = (Boolean) mc[1];
							String expectedArena = (String) mc[2];
							String expectedUpstream = (String) mc[3];
							setMode(kc, slot);
							if (kc.canTogglePlaySide()) {
								kc.setEditingRightSide(right);
							}
							checkEq(expectedUpstream, kc.getModeName(),
									"2D upstream kc.getModeName() preserved for slot=" + slot + " right=" + right);

							// Deck view: KC6_MODE_LABEL, KC6_DECK_TITLE, KC6_DECK_META
							overlay.setListView(false);
							overlay.syncFromState();
							Label modeLbl = (Label) findByName(stage.getRoot(), "KC6_MODE_LABEL");
							Label deckTitle = (Label) findByName(stage.getRoot(), "KC6_DECK_TITLE");
							Label deckMeta = (Label) findByName(stage.getRoot(), "KC6_DECK_META");
							check(modeLbl != null && deckTitle != null && deckMeta != null,
									"2D mode/title/meta labels exist at " + res[0] + "x" + res[1] + " " + expectedArena);
							checkEq(expectedArena, modeLbl.getText().toString(),
									"2D KC6_MODE_LABEL exact text at " + res[0] + "x" + res[1]);
							check(modeLbl.getPrefWidth() <= modeLbl.getWidth() + 0.5f,
									"2D KC6_MODE_LABEL zero ellipsis at " + res[0] + "x" + res[1] + " (" + expectedArena
											+ "): prefW=" + modeLbl.getPrefWidth() + " w=" + modeLbl.getWidth());
							check(deckTitle.getText().toString().contains(expectedArena),
									"2D Deck KC6_DECK_TITLE contains '" + expectedArena + "', got: " + deckTitle.getText());
							check(deckMeta.getText().toString().contains(expectedArena),
									"2D Deck KC6_DECK_META contains '" + expectedArena + "', got: " + deckMeta.getText());

							// List view: KC6_DECK_TITLE contains exact mode name
							overlay.setListView(true);
							overlay.syncFromState();
							Label listTitle = (Label) findByName(stage.getRoot(), "KC6_DECK_TITLE");
							check(listTitle != null && listTitle.getText().toString().contains(expectedArena),
									"2D List KC6_DECK_TITLE contains '" + expectedArena + "', got: "
											+ (listTitle != null ? listTitle.getText() : "null"));
							overlay.setListView(false);
						}
					});
				}
				// Verify Music Select Input button formats SP/9K/DP while upstream getMusicSelectInputName() stays 7/9/14 KEYS
				withProxiedGraphics(1280, 720, 1f / 60f, () -> {
					overlay.resize(1280, 720);
					setMode(kc, 1);
					String[][] selCases = { { "7 KEYS", "SP" }, { "9 KEYS", "9K" }, { "14 KEYS", "DP" } };
					for (int i = 0; i < selCases.length; i++) {
						fx.player.setMusicselectinput(i);
						overlay.syncFromState();
						checkEq(selCases[i][0], kc.getMusicSelectInputName(), "2D upstream getMusicSelectInputName(" + i + ")");
						Actor selBtn = findByName(stage.getRoot(), "KC6_SELECT_INPUT");
						check(selBtn != null, "2D KC6_SELECT_INPUT exists");
						String btnTxt = collectVisibleText(selBtn);
						check(btnTxt.contains(selCases[i][1]),
								"2D KC6_SELECT_INPUT displays '" + selCases[i][1] + "', got: " + btnTxt);
					}
					fx.player.setMusicselectinput(0);
				});
			} finally {
				kc.dispose();
			}
		}

		// 2B. Split ON (independentPlaySides = true): 10 pages, 207 targets, 1P/2P toggle ONLY on 5K/7K/24K
		try (Fixture fx = createFixture(tempDir, false)) {
			fx.player.setIndependentPlaySides(true);
			KeyConfiguration kc = new KeyConfiguration(fx.main);
			kc.create();
			try {
				checkEq(10, kc.getModeCount(), "2B split ON: 10 mode pages");
				int totalTargets = 0;
				for (int slot = 0; slot < 10; slot++) {
					setMode(kc, slot);
					totalTargets += kc.getKeyCount();
					String base = kc.getBaseModeName();
					boolean expectToggle = "5 KEYS".equals(base) || "7 KEYS".equals(base) || "24 KEYS".equals(base);
					checkEq(expectToggle, kc.canTogglePlaySide(),
							"2B split ON canTogglePlaySide() on slot " + slot + " (" + base + ")");
				}
				checkEq(207, totalTargets, "2B split ON total targets == 207");

				// Verify togglePlaySide() flips 1P <-> 2P on 7K preserving cursorpos
				setMode(kc, 2); // 7 KEYS (1P) in independent order {0,7,1,8,2,3,4,5,12,6}
				checkEq("7 KEYS", kc.getBaseModeName(), "2B slot 2 is 7 KEYS");
				check(!kc.isEditingRightSide(), "2B starts on 1P");
				moveCursorTo(kc, 4);
				checkEq(4, kc.getCursor(), "2B cursor at 4");
				kc.togglePlaySide();
				check(kc.isEditingRightSide(), "2B toggled to 2P");
				checkEq("7 KEYS", kc.getBaseModeName(), "2B still 7 KEYS after toggle");
				checkEq(4, kc.getCursor(), "2B cursor preserved across 1P->2P toggle");
				kc.togglePlaySide();
				check(!kc.isEditingRightSide(), "2B toggled back to 1P");
				checkEq(4, kc.getCursor(), "2B cursor preserved across 2P->1P toggle");
			} finally {
				kc.dispose();
			}
		}

		passedSections++;
	}

	// ============================================================================================
	// Section 3: Live Conflict, Outcomes, & Real-GL Active Capture Rejection (#1136)
	// ============================================================================================

	private void testSection3ConflictsOutcomesAndLiveCaptureRejection(Path tempDir) throws Exception {
		try (Fixture fx = createFixture(tempDir, false)) {
			KeyConfiguration kc = new KeyConfiguration(fx.main);
			kc.create();
			try {
				KeyConfigurationArenaOverlay overlay = getArenaOverlay(kc);
				setMode(kc, 4); // 14 KEYS (has Controller 1 & Controller 2)
				PlayModeConfig pmc = fx.player.getPlayInputConfig(Mode.BEAT_14K, PlaySide.P1);

				// Clean baseline -> no conflict on row 0
				check(kc.findBindingConflict(0) == null, "3A clean default 14K row 0 has no conflict");

				// 3A-1. Keyboard duplicate conflict
				int kbOrig1 = pmc.getKeyboardConfig().getKeyAssign()[1];
				pmc.getKeyboardConfig().getKeyAssign()[1] = pmc.getKeyboardConfig().getKeyAssign()[0];
				BindingConflict kbConflict = kc.findBindingConflict(0);
				check(kbConflict != null && kbConflict.slot == KeyConfiguration.SLOT_KEYBOARD,
						"3A keyboard duplicate detected on SLOT_KEYBOARD");
				pmc.getKeyboardConfig().getKeyAssign()[1] = kbOrig1;
				check(kc.findBindingConflict(0) == null, "3A keyboard conflict cleared");

				// 3A-2. Controller 1 duplicate conflict
				ControllerConfig c0 = pmc.getController()[0];
				int c0Orig1 = c0.getKeyAssign()[1];
				c0.getKeyAssign()[0] = 5;
				c0.getKeyAssign()[1] = 5;
				BindingConflict c1Conflict = kc.findBindingConflict(0);
				check(c1Conflict != null && c1Conflict.slot == KeyConfiguration.SLOT_CONTROLLER1,
						"3A controller 1 duplicate detected on SLOT_CONTROLLER1");
				c0.getKeyAssign()[1] = c0Orig1;

				// 3A-3. Controller 2 duplicate conflict
				ControllerConfig c1 = pmc.getController()[1];
				int c1Orig9 = c1.getKeyAssign()[9];
				int c1Orig10 = c1.getKeyAssign()[10];
				c1.getKeyAssign()[9] = 12;
				c1.getKeyAssign()[10] = 12;
				BindingConflict c2Conflict = kc.findBindingConflict(9);
				check(c2Conflict != null && c2Conflict.slot == KeyConfiguration.SLOT_CONTROLLER2,
						"3A controller 2 duplicate detected on SLOT_CONTROLLER2");
				c1.getKeyAssign()[9] = c1Orig9;
				c1.getKeyAssign()[10] = c1Orig10;

				// 3A-4. MIDI duplicate conflict
				MidiConfig midi = pmc.getMidiConfig();
				midi.setKeyAssign(0, new MidiConfig.Input(MidiConfig.Input.Type.NOTE, 60));
				midi.setKeyAssign(1, new MidiConfig.Input(MidiConfig.Input.Type.NOTE, 60));
				BindingConflict midiConflict = kc.findBindingConflict(0);
				check(midiConflict != null && midiConflict.slot == KeyConfiguration.SLOT_MIDI,
						"3A MIDI duplicate detected on SLOT_MIDI");
				midi.setKeyAssign(1, null);
				check(kc.findBindingConflict(0) == null, "3A MIDI conflict cleared");

				// 3B. Outcome sequence & enum progression (ASSIGNED, CONFLICT, CANCELLED, DELETED, RESET)
				setMode(kc, 1); // 7 KEYS
				moveCursorTo(kc, 2); // 3 KEY (default X)
				String beforeBind = kc.getKeyAssign(2);
				check(beforeBind != null && !beforeBind.isEmpty(), "3B row 2 has initial binding: " + beforeBind);

				// Real-GL Active Capture Rejection (#1136): inject Keys.F1 (Toggle FPS display)
				long seq0 = kc.getOutcomeSequence();
				kc.startSlotAssign(KeyConfiguration.SLOT_KEYBOARD);
				check(kc.isWaitingInput(), "3B startSlotAssign enters waiting state");
				fx.keyboard.setLastPressedKey(Keys.F1);
				kc.render();
				check(kc.isWaitingInput(), "3B #1136 rejected F1 keeps isWaitingInput() == true");
				checkEq(beforeBind, kc.getKeyAssign(2), "3B #1136 rejected F1 preserves original binding");
				check(kc.getOutcomeSequence() > seq0, "3B outcomeSequence incremented on CONFLICT");
				checkEq(AssignmentOutcome.CONFLICT, kc.getLastOutcome(), "3B lastOutcome == CONFLICT");
				check(kc.getLastOutcomeMessage().contains("Toggle FPS display"),
						"3B lastOutcomeMessage mentions Toggle FPS display, got: " + kc.getLastOutcomeMessage());

				// Verify Stage labels show rejection reason in BOTH Theme A and Theme C!
				for (Variant v : new Variant[] { Variant.DARK_MONOCHROME, Variant.LIGHT_PAPER_INK }) {
					overlay.setThemeVariant(v);
					overlay.syncFromState();
					String allVisibleText = collectVisibleText(kc.getStage().getRoot());
					check(allVisibleText.contains("Toggle FPS display"),
							"3B #1136 " + v + " visible Stage labels must show 'Toggle FPS display'");
				}

				// CANCELLED
				long seqCancel = kc.getOutcomeSequence();
				kc.cancel();
				check(!kc.isWaitingInput(), "3B cancel exits waiting state");
				check(kc.getOutcomeSequence() > seqCancel, "3B outcomeSequence incremented on CANCELLED");
				checkEq(AssignmentOutcome.CANCELLED, kc.getLastOutcome(), "3B lastOutcome == CANCELLED");
				overlay.syncFromState();
				String afterCancelText = collectVisibleText(kc.getStage().getRoot());
				check(!afterCancelText.contains("Toggle FPS display"),
						"3B cancel clears active capture rejection banner");

				// ASSIGNED (valid unused key, e.g. Keys.J)
				long seqAssign = kc.getOutcomeSequence();
				kc.startSlotAssign(KeyConfiguration.SLOT_KEYBOARD);
				fx.keyboard.setLastPressedKey(Keys.J);
				kc.render();
				check(!kc.isWaitingInput(), "3B valid key exits waiting state");
				check(kc.getOutcomeSequence() > seqAssign, "3B outcomeSequence incremented on ASSIGNED");
				checkEq(AssignmentOutcome.ASSIGNED, kc.getLastOutcome(), "3B lastOutcome == ASSIGNED");

				// DELETED
				long seqDel = kc.getOutcomeSequence();
				kc.deleteAssign();
				check(kc.getOutcomeSequence() > seqDel, "3B outcomeSequence incremented on DELETED");
				checkEq(AssignmentOutcome.DELETED, kc.getLastOutcome(), "3B lastOutcome == DELETED");

				// RESET
				long seqReset = kc.getOutcomeSequence();
				kc.restoreDefault(KeyConfiguration.SLOT_KEYBOARD);
				check(kc.getOutcomeSequence() > seqReset, "3B outcomeSequence incremented on RESET");
				checkEq(AssignmentOutcome.RESET, kc.getLastOutcome(), "3B lastOutcome == RESET");
			} finally {
				kc.dispose();
			}
		}

		passedSections++;
	}

	// ============================================================================================
	// Section 4: Dual-Theme Stage, 60Hz Motion, Waiting Protection, 48K Scroll, Rail, List, Shortcuts
	// ============================================================================================

	private void testSection4DualThemeMotionWaitingScrollRailListAndShortcuts(Path tempDir) throws Exception {
		// 4A. Initial theme follows PlayerConfig.isLightMenuTheme()
		try (Fixture fxLight = createFixture(tempDir, true)) {
			KeyConfiguration kcLight = new KeyConfiguration(fxLight.main);
			kcLight.create();
			try {
				checkEq(Variant.LIGHT_PAPER_INK, getArenaOverlay(kcLight).getThemeVariant(),
						"4A lightMenuTheme=true initializes Variant.LIGHT_PAPER_INK");
			} finally {
				kcLight.dispose();
			}
		}

		try (Fixture fx = createFixture(tempDir, false)) {
			KeyConfiguration kc = new KeyConfiguration(fx.main);
			kc.create();
			try {
				KeyConfigurationArenaOverlay overlay = getArenaOverlay(kc);
				Stage stage = kc.getStage();
				checkEq(Variant.DARK_MONOCHROME, overlay.getThemeVariant(),
						"4A lightMenuTheme=false initializes Variant.DARK_MONOCHROME");

				// 4B. KC6_THEME_TOGGLE A <-> C preserves modeSlot, cursorpos, deviceSelectionSlot
				setMode(kc, 1); // 7 KEYS
				moveCursorTo(kc, 3);
				overlay.syncFromState();
				clickByName(stage, "KC6_THEME_TOGGLE");
				overlay.syncFromState();
				checkEq(Variant.LIGHT_PAPER_INK, overlay.getThemeVariant(), "4B theme toggled A -> C");
				checkEq(1, kc.getModeSlot(), "4B modeSlot preserved across A -> C");
				checkEq(3, kc.getCursor(), "4B cursor preserved across A -> C");
				checkEq(-1, kc.getDeviceSelectionSlot(), "4B deviceSelectionSlot preserved across A -> C");

				clickByName(stage, "KC6_THEME_TOGGLE");
				overlay.syncFromState();
				checkEq(Variant.DARK_MONOCHROME, overlay.getThemeVariant(), "4B theme toggled C -> A");
				checkEq(1, kc.getModeSlot(), "4B modeSlot preserved across C -> A");
				checkEq(3, kc.getCursor(), "4B cursor preserved across C -> A");

				// 4C. Real owner.render() 60Hz deterministic stepping + interruptible mid-glide reverse + no double-tick dt
				Field fGlideElapsed = KeyConfigurationArenaOverlay.class.getDeclaredField("focusGlideElapsed");
				Field fStartX = KeyConfigurationArenaOverlay.class.getDeclaredField("focusStartX");
				Field fCurX = KeyConfigurationArenaOverlay.class.getDeclaredField("focusCurX");
				Field fTargetX = KeyConfigurationArenaOverlay.class.getDeclaredField("focusTargetX");
				fGlideElapsed.setAccessible(true);
				fStartX.setAccessible(true);
				fCurX.setAccessible(true);
				fTargetX.setAccessible(true);

				withProxiedGraphics(1280, 720, 1f / 60f, () -> {
					overlay.setReducedMotion(false);
					moveCursorTo(kc, 0);
					for (int i = 0; i < 12; i++) {
						kc.render();
					}
					float x0 = fCurX.getFloat(overlay);
					moveCursorTo(kc, 4);
					kc.render(); // frame 1 (~16.7ms)
					float elapsed1 = fGlideElapsed.getFloat(overlay);
					check(elapsed1 > 0.010f && elapsed1 < 0.025f,
							"4C single 60Hz frame advances focusGlideElapsed by ~1/60s (no double-tick!), got " + elapsed1);
					kc.render(); // frame 2 (~33.3ms < 90ms)
					float elapsed2 = fGlideElapsed.getFloat(overlay);
					float midX = fCurX.getFloat(overlay);
					float startX = fStartX.getFloat(overlay);
					float targetX = fTargetX.getFloat(overlay);
					check(elapsed2 > 0.025f && elapsed2 < 0.050f,
							"4C 2 frames at 60Hz -> 0 < focusGlideElapsed < 0.090s, got " + elapsed2);
					check(targetX > startX + 20f, "4C key 4 targetX strictly right of key 0 startX");
					check(midX > startX + 2f && midX < targetX - 2f,
							"4C intermediate focusCurX strictly between start and target (start="
									+ startX + ", mid=" + midX + ", target=" + targetX + ")");

					// Rapid mid-glide reverse back to key 0 -> re-targets from current interpolated rect (no snap-back!)
					moveCursorTo(kc, 0);
					kc.render();
					float reverseStartX = fStartX.getFloat(overlay);
					check(Math.abs(reverseStartX - midX) < 1.5f,
							"4C mid-glide reverse starts from current interpolated X (mid="
									+ midX + ", reverseStart=" + reverseStartX + ")");
					for (int i = 0; i < 8; i++) {
						kc.render();
					}
					float settledX = fCurX.getFloat(overlay);
					check(Math.abs(settledX - x0) < 1.5f,
							"4C reverse glide settles cleanly back at key 0 (x0=" + x0 + ", settled=" + settledX + ")");
				});

				// 4D. Waiting state protection: non-cancel buttons disabled, KC6_CANCEL enabled, keyboardFocus null
				kc.startSlotAssign(KeyConfiguration.SLOT_KEYBOARD);
				overlay.syncFromState();
				String[] disabledWhenWaiting = {
						"KC6_MODE_PREV", "KC6_MODE_NEXT", "KC6_THEME_TOGGLE", "KC6_VIEW_TOGGLE",
						"KC6_SHORTCUTS", "KC6_SAVE_BACK", "KC6_ASSIGN", "KC6_DELETE"
				};
				for (String name : disabledWhenWaiting) {
					Actor a = findByName(stage.getRoot(), name);
					check(a instanceof Button b && b.isDisabled(),
							"4D waiting protection: " + name + " must be disabled during capture");
				}
				Actor cancelBtn = findByName(stage.getRoot(), "KC6_CANCEL");
				check(cancelBtn instanceof Button b && !b.isDisabled(),
						"4D waiting protection: KC6_CANCEL must remain enabled");
				check(stage.getKeyboardFocus() == null, "4D waiting protection: stage.getKeyboardFocus() == null");
				kc.cancel();
				overlay.syncFromState();

				// 4E. 48K ScrollPane focus-follow (#1133) at 1280x720 AND 640x480 in Theme A & Theme C
				Field fDeck48Scroll = KeyConfigurationArenaOverlay.class.getDeclaredField("deck48ScrollPane");
				fDeck48Scroll.setAccessible(true);
				setMode(kc, 6); // 24 KEYS DOUBLE (48K)
				int[][] resList = { { 1280, 720 }, { 640, 480 } };
				for (int[] res : resList) {
					withProxiedGraphics(res[0], res[1], 1f / 60f, () -> {
						overlay.resize(res[0], res[1]);
						for (Variant v : new Variant[] { Variant.DARK_MONOCHROME, Variant.LIGHT_PAPER_INK }) {
							overlay.setThemeVariant(v);
							moveCursorTo(kc, 0);
							overlay.syncFromState();
							ScrollPane sp48 = (ScrollPane) fDeck48Scroll.get(overlay);
							check(sp48 != null, "4E 48K deck48ScrollPane must exist (" + res[0] + "x" + res[1] + " " + v + ")");
							for (int row : new int[] { 26, 49, 51 }) {
								moveCursorTo(kc, row);
								overlay.syncFromState();
								Actor keyActor = findByName(stage.getRoot(), "KC6_KEY_" + row);
								check(keyActor != null, "4E KC6_KEY_" + row + " exists");
								Vector2 spBL = sp48.localToStageCoordinates(new Vector2(0f, 0f));
								Vector2 spTR = sp48.localToStageCoordinates(new Vector2(sp48.getWidth(), sp48.getHeight()));
								Vector2 kBL = keyActor.localToStageCoordinates(new Vector2(0f, 0f));
								Vector2 kTR = keyActor.localToStageCoordinates(new Vector2(keyActor.getWidth(), keyActor.getHeight()));
								check(kBL.y >= spBL.y - 2f && kTR.y <= spTR.y + 2f,
										"4E #1133 KC6_KEY_" + row + " scrolled into deck48ScrollPane (" + res[0] + "x" + res[1]
												+ " " + v + "): keyY=[" + kBL.y + "," + kTR.y + "] spY=[" + spBL.y + "," + spTR.y + "]");
								float cx = (kBL.x + kTR.x) * 0.5f;
								float cy = (kBL.y + kTR.y) * 0.5f;
								Actor hit = stage.hit(cx, cy, true);
								check(hit != null && isSelfOrDescendant(hit, keyActor),
										"4E #1133 KC6_KEY_" + row + " must be hit-testable via stage.hit (" + res[0] + "x" + res[1]
												+ " " + v + "), got hit=" + hit);
							}
						}
					});
				}

				// 4F. Square Bold Contrast (#1146/#1147), Concise 640x480 Footer (#1177), and Right-rail + top-bar zero-cutoff
				// Across 1280x720 (EN) AND 640x480 across ALL 3 languages (EN, ZH, JA) x Theme A & C x {7K, 14K, 48K}
				Field fDarkTheme = KeyConfigurationArenaOverlay.class.getDeclaredField("darkTheme");
				Field fLightTheme = KeyConfigurationArenaOverlay.class.getDeclaredField("lightTheme");
				fDarkTheme.setAccessible(true);
				fLightTheme.setAccessible(true);
				KeyConfigurationArenaTheme darkT = (KeyConfigurationArenaTheme) fDarkTheme.get(overlay);
				KeyConfigurationArenaTheme lightT = (KeyConfigurationArenaTheme) fLightTheme.get(overlay);
				check(darkT.cMuted.r >= 0.72f, "4F #1147 Theme A cMuted bright (>= 0.72), got r=" + darkT.cMuted.r);
				check(lightT.cMuted.r <= 0.36f, "4F #1147 Theme C cMuted deep (<= 0.36), got r=" + lightT.cMuted.r);

				Field fFooter = KeyConfigurationArenaOverlay.class.getDeclaredField("footerLegendLabel");
				fFooter.setAccessible(true);
				String[] railBtns = {
						"KC6_ASSIGN", "KC6_DELETE", "KC6_CANCEL",
						"KC6_NEXT_DEV_1", "KC6_PRESS_DEV_1", "KC6_SELECT_INPUT",
						"KC6_RESTORE_KB", "KC6_RESTORE_CTRL", "KC6_RESTORE_MIDI", "KC6_RESTORE_SHORTCUTS"
				};
				String[] topBtns = {
						"KC6_MODE_PREV", "KC6_MODE_NEXT", "KC6_VIEW_TOGGLE",
						"KC6_THEME_TOGGLE", "KC6_SHORTCUTS", "KC6_SAVE_BACK"
				};
				String prevLang = fx.player.getMenuLanguage();
				try {
					for (int[] res : new int[][] { { 1280, 720 }, { 640, 480 } }) {
						String[] langs = res[0] == 640 ? new String[] { "EN", "ZH", "JA" } : new String[] { "EN" };
						int[] modeSlots = res[0] == 640 ? new int[] { 0, 1, 4, 6 } : new int[] { 4, 6 };
						withProxiedGraphics(res[0], res[1], 1f / 60f, () -> {
							overlay.resize(res[0], res[1]);
							for (String lang : langs) {
								fx.player.setMenuLanguage(lang);
								for (Variant v : new Variant[] { Variant.DARK_MONOCHROME, Variant.LIGHT_PAPER_INK }) {
									overlay.setThemeVariant(v);
									for (int slot : modeSlots) {
										setMode(kc, slot);
										overlay.syncFromState();
										Label footerLbl = (Label) fFooter.get(overlay);
										check(footerLbl != null, "4F footerLegendLabel exists");
										float footerTop = footerLbl.localToStageCoordinates(new Vector2(0f, footerLbl.getHeight())).y;
										float stageW = stage.getWidth();
										String ctx = res[0] + "x" + res[1] + " " + lang + " " + v + " mode=" + slot;
										if (res[0] == 640) {
											check(footerLbl.getPrefWidth() <= 620f,
													"4F #1177 concise 640x480 footer zero-ellipsis (" + ctx
															+ "): prefW=" + footerLbl.getPrefWidth());
										}
										Label modeLbl = (Label) findByName(stage.getRoot(), "KC6_MODE_LABEL");
										check(modeLbl != null, "4F KC6_MODE_LABEL exists (" + ctx + ")");
										Vector2 mlBL = modeLbl.localToStageCoordinates(new Vector2(0f, 0f));
										Vector2 mlTR = modeLbl.localToStageCoordinates(new Vector2(modeLbl.getWidth(), modeLbl.getHeight()));
										check(mlBL.x >= -0.5f && mlTR.x <= stageW + 0.5f
														&& modeLbl.getPrefWidth() <= modeLbl.getWidth() + 0.5f,
												"4F KC6_MODE_LABEL zero clip/ellipsis (" + ctx + "): prefW="
														+ modeLbl.getPrefWidth() + " w=" + modeLbl.getWidth());
										if (slot == 0 || slot == 1) {
											int sysStart = kc.getKeyCount() - 3;
											for (String halfName : new String[] { "KC6_HALF_1P", "KC6_HALF_2P" }) {
												Actor half = findByName(stage.getRoot(), halfName);
												check(half != null, "4F " + halfName + " exists (" + ctx + ")");
												Vector2 hBL = half.localToStageCoordinates(new Vector2(0f, 0f));
												Vector2 hTR = half.localToStageCoordinates(new Vector2(half.getWidth(), half.getHeight()));
												check(hBL.x >= -0.5f && hTR.x <= stageW + 0.5f && hBL.y >= footerTop - 0.5f,
														"4F " + halfName + " bounds (" + ctx + "): x=[" + hBL.x + "," + hTR.x
																+ "] y=" + hBL.y + " footerTop=" + footerTop);
											}
											for (int k = 0; k < 3; k++) {
												int r = sysStart + k;
												for (String sysName : new String[] { "KC6_KEY_" + r, "KC6_INACTIVE_KEY_" + r }) {
													Actor sysBtn = findByName(stage.getRoot(), sysName);
													check(sysBtn != null, "4F " + sysName + " exists (" + ctx + ")");
													Vector2 sBL = sysBtn.localToStageCoordinates(new Vector2(0f, 0f));
													Vector2 sTR = sysBtn.localToStageCoordinates(new Vector2(sysBtn.getWidth(), sysBtn.getHeight()));
													check(sBL.x >= -0.5f && sTR.x <= stageW + 0.5f && sBL.y >= footerTop - 0.5f,
															"4F " + sysName + " bounds (" + ctx + "): x=[" + sBL.x + "," + sTR.x
																	+ "] y=" + sBL.y + " footerTop=" + footerTop);
												}
											}
										}
										for (String btnName : topBtns) {
											Actor btn = findByName(stage.getRoot(), btnName);
											check(btn != null, "4F top button " + btnName + " exists (" + ctx + ")");
											Vector2 bl = btn.localToStageCoordinates(new Vector2(0f, 0f));
											Vector2 tr = btn.localToStageCoordinates(new Vector2(btn.getWidth(), btn.getHeight()));
											check(bl.x >= -0.5f && tr.x <= stageW + 0.5f,
													"4F #1151 top " + btnName + " horizontal overflow (" + ctx
															+ "): x=[" + bl.x + "," + tr.x + "] stageW=" + stageW);
										}
										for (String btnName : railBtns) {
											Actor btn = findByName(stage.getRoot(), btnName);
											check(btn != null, "4F rail button " + btnName + " exists (" + ctx + ")");
											Vector2 bl = btn.localToStageCoordinates(new Vector2(0f, 0f));
											Vector2 tr = btn.localToStageCoordinates(new Vector2(btn.getWidth(), btn.getHeight()));
											check(bl.x >= -0.5f && tr.x <= stageW + 0.5f,
													"4F #1147/#1151 " + btnName + " horizontal overflow (" + ctx
															+ "): x=[" + bl.x + "," + tr.x + "] stageW=" + stageW);
											check(bl.y >= footerTop - 0.5f,
													"4F #1132/#1151 " + btnName + " vertical cutoff (" + ctx
															+ "): btnBottom=" + bl.y + " footerTop=" + footerTop);
										}
									}
								}
							}
						});
					}
				} finally {
					fx.player.setMenuLanguage(prevLang != null ? prevLang : "EN");
				}

				// 4G. List View (KC6_VIEW_TOGGLE) & Shortcut Editor (KC6_SHORTCUTS) round-trip
				overlay.resize(1280, 720);
				overlay.setThemeVariant(Variant.DARK_MONOCHROME);
				setMode(kc, 1); // 7 KEYS
				overlay.syncFromState();
				check(!overlay.isListView(), "4G starts in Deck view");
				clickByName(stage, "KC6_VIEW_TOGGLE");
				overlay.syncFromState();
				check(overlay.isListView(), "4G toggled to List view");
				check(findByName(stage.getRoot(), "KC6_KEY_0") != null, "4G List view shows KC6_KEY_0");
				clickByName(stage, "KC6_VIEW_TOGGLE");
				overlay.syncFromState();
				check(!overlay.isListView(), "4G toggled back to Deck view");

				clickByName(stage, "KC6_SHORTCUTS");
				overlay.syncFromState();
				check(kc.isEditingShortcuts(), "4G KC6_SHORTCUTS opens shortcut editor");
				check(findByName(stage.getRoot(), "KC6_SHORTCUT_ROW_0") != null, "4G shortcut row 0 visible");
				for (String scBtn : new String[] {
						"KC6_SC_ASSIGN", "KC6_SC_DISABLE", "KC6_SC_DEFAULT", "KC6_SC_RESET_ALL", "KC6_SC_CANCEL", "KC6_SC_BACK"
				}) {
					check(findByName(stage.getRoot(), scBtn) != null, "4G shortcut action exists: " + scBtn);
				}
				clickByName(stage, "KC6_SC_ASSIGN");
				overlay.syncFromState();
				check(kc.isCapturingShortcut(), "4G KC6_SC_ASSIGN starts shortcut capture");
				clickByName(stage, "KC6_SC_CANCEL");
				overlay.syncFromState();
				check(!kc.isCapturingShortcut(), "4G KC6_SC_CANCEL exits shortcut capture");
				clickByName(stage, "KC6_SC_BACK");
				overlay.syncFromState();
				check(!kc.isEditingShortcuts(), "4G KC6_SC_BACK returns to main arena");
			} finally {
				kc.dispose();
			}
		}

		passedSections++;
	}

	// ============================================================================================
	// Section 5: Real-GL Framebuffer Pixel Audits & 4-Resolution Screenshot Capture
	// ============================================================================================

	private void testSection5PixelAuditsAndFourResCaptures(Path tempDir) throws Exception {
		try (Fixture fx = createFixture(tempDir, false)) {
			KeyConfiguration kc = new KeyConfiguration(fx.main);
			kc.create();
			try {
				KeyConfigurationArenaOverlay overlay = getArenaOverlay(kc);
				overlay.setReducedMotion(true);
				setMode(kc, 1); // 7 KEYS
				moveCursorTo(kc, 0);

				// 5A. Pixel audit Theme A 1280x720 (0 cyan/blue) + optional capture A_7K_Selected_1280.png
				overlay.setThemeVariant(Variant.DARK_MONOCHROME);
				renderAndAudit(kc, overlay, 1280, 720, "A_7K_Selected_1280.png", (pix, stage) -> {
					int cyan = countCyanPixels(pix);
					checkEq(0, cyan, "5A Theme A 1280x720 must have ZERO cyan/blue accent pixels");
				});

				// 5B. Pixel audit Theme C 1280x720 (0 cyan/blue, 0 solid gradient bleed, crisp white text on black keycap)
				overlay.setThemeVariant(Variant.LIGHT_PAPER_INK);
				renderAndAudit(kc, overlay, 1280, 720, "C_7K_Selected_1280.png", (pix, stage) -> {
					int cyan = countCyanPixels(pix);
					checkEq(0, cyan, "5B Theme C 1280x720 must have ZERO cyan/blue accent pixels");

					// Zero solid gradient bleed (#1131): sample flat #F6F4EF deck backdrop pixels across left/center/right
					// Sample near bottom of deck workspace above the horizontal strip where backdrop is flat #F6F4EF
					int[] sampleXs = { 100, 400, 700 };
					int sampleY = pix.getHeight() - 250; // GL Y-up -> bottom area of upper deck
					int refR = -1, refG = -1, refB = -1;
					// Actually find flat #F6F4EF pixels in the open workspace row to avoid hitting any text/keycap
					List<int[]> paperSamples = new ArrayList<>();
					for (int x : new int[] { 20, 480, 920 }) {
						// Top-bar right-ish / workspace gutter left margin (x=20) or flat bottom strip margins
						int rgba = pix.getPixel(x, 600);
						int r = (rgba >>> 24) & 0xFF;
						int g = (rgba >>> 16) & 0xFF;
						int b = (rgba >>> 8) & 0xFF;
						if (r > 235 && g > 232 && b > 225) {
							paperSamples.add(new int[] { r, g, b });
						}
					}
					// Also sample a vertical column inside the flat right-side margin (x = 4, 8, 12 along left gutter)
					int gutterY1 = pix.getHeight() / 4;
					int gutterY2 = pix.getHeight() / 2;
					int gutterY3 = (pix.getHeight() * 3) / 4;
					int[] g1 = rgbAt(pix, 4, gutterY1);
					int[] g2 = rgbAt(pix, 4, gutterY2);
					int[] g3 = rgbAt(pix, 4, gutterY3);
					check(Math.abs(g1[0] - 0xF6) <= 3 && Math.abs(g1[1] - 0xF4) <= 3 && Math.abs(g1[2] - 0xEF) <= 3,
							"5B Theme C left gutter top matches flat #F6F4EF, got rgb=(" + g1[0] + "," + g1[1] + "," + g1[2] + ")");
					check(maxChannelDrift(g1, g2) <= 2 && maxChannelDrift(g1, g3) <= 2,
							"5B #1131 zero solid gradient bleed across Theme C background (drift <= 2): "
									+ Arrays.toString(g1) + " vs " + Arrays.toString(g2) + " vs " + Arrays.toString(g3));

					// Theme C black keycap (KC6_KEY_1 = 2 KEY) has dark #141413 fill AND crisp bright white glyphs (>200)
					Actor blackKey = findByName(stage.getRoot(), "KC6_KEY_1");
					check(blackKey != null, "5B KC6_KEY_1 exists in Theme C 7K");
					Vector2 bl = blackKey.localToScreenCoordinates(new Vector2(0f, 0f));
					Vector2 tr = blackKey.localToScreenCoordinates(new Vector2(blackKey.getWidth(), blackKey.getHeight()));
					int x0 = Math.max(0, Math.round(Math.min(bl.x, tr.x)));
					int x1 = Math.min(pix.getWidth() - 1, Math.round(Math.max(bl.x, tr.x)));
					int y0 = Math.max(0, pix.getHeight() - 1 - Math.round(Math.max(bl.y, tr.y)));
					int y1 = Math.min(pix.getHeight() - 1, pix.getHeight() - 1 - Math.round(Math.min(bl.y, tr.y)));
					int darkPixels = 0;
					int whiteGlyphPixels = 0;
					for (int py = y0 + 3; py <= y1 - 3; py++) {
						for (int px = x0 + 3; px <= x1 - 3; px++) {
							int[] c = rgbAt(pix, px, py);
							if (c[0] < 35 && c[1] < 35 && c[2] < 35) {
								darkPixels++;
							} else if (c[0] > 200 && c[1] > 200 && c[2] > 200) {
								whiteGlyphPixels++;
							}
						}
					}
					check(darkPixels > 200, "5B #1131 Theme C black keycap has carbon #141413 fill (darkPixels=" + darkPixels + ")");
					check(whiteGlyphPixels >= 15,
							"5B #1131 Theme C black keycap renders crisp pure white text (whiteGlyphPixels=" + whiteGlyphPixels + ")");
				});

				// 5C. Capture remaining Phase 7K shots when -Dbeatoraja.phase7k.shotDir is set
				if (shotDir != null) {
					// Waiting (7K) - Theme A & C
					setMode(kc, 1);
					moveCursorTo(kc, 2);
					kc.startSlotAssign(KeyConfiguration.SLOT_KEYBOARD);
					overlay.setThemeVariant(Variant.DARK_MONOCHROME);
					renderAndAudit(kc, overlay, 1280, 720, "A_7K_Waiting_1280.png", null);
					overlay.setThemeVariant(Variant.LIGHT_PAPER_INK);
					renderAndAudit(kc, overlay, 1280, 720, "C_7K_Waiting_1280.png", null);

					// Capture Reject (#1136) - inject F1 while waiting
					fx.keyboard.setLastPressedKey(Keys.F1);
					kc.render();
					overlay.setThemeVariant(Variant.DARK_MONOCHROME);
					renderAndAudit(kc, overlay, 1280, 720, "A_7K_Reject_1280.png", null);
					overlay.setThemeVariant(Variant.LIGHT_PAPER_INK);
					renderAndAudit(kc, overlay, 1280, 720, "C_7K_Reject_1280.png", null);
					kc.cancel();

					// 14K Conflict - duplicate KB binding on 14K rows 0 & 1
					setMode(kc, 4);
					PlayModeConfig pmc14 = fx.player.getPlayInputConfig(Mode.BEAT_14K, PlaySide.P1);
					int orig14 = pmc14.getKeyboardConfig().getKeyAssign()[1];
					pmc14.getKeyboardConfig().getKeyAssign()[1] = pmc14.getKeyboardConfig().getKeyAssign()[0];
					moveCursorTo(kc, 0);
					overlay.setThemeVariant(Variant.DARK_MONOCHROME);
					renderAndAudit(kc, overlay, 1280, 720, "A_14K_Conflict_1280.png", null);
					overlay.setThemeVariant(Variant.LIGHT_PAPER_INK);
					renderAndAudit(kc, overlay, 1280, 720, "C_14K_Conflict_1280.png", null);
					pmc14.getKeyboardConfig().getKeyAssign()[1] = orig14;

					// 48K Nav 2P (row 26) - Theme A & C
					setMode(kc, 6);
					moveCursorTo(kc, 26);
					overlay.setThemeVariant(Variant.DARK_MONOCHROME);
					renderAndAudit(kc, overlay, 1280, 720, "A_48K_Nav2P_1280.png", null);
					overlay.setThemeVariant(Variant.LIGHT_PAPER_INK);
					renderAndAudit(kc, overlay, 1280, 720, "C_48K_Nav2P_1280.png", null);

					// 9K Pop'n - Theme C
					setMode(kc, 2);
					moveCursorTo(kc, 4);
					overlay.setThemeVariant(Variant.LIGHT_PAPER_INK);
					renderAndAudit(kc, overlay, 1280, 720, "C_9K_1280.png", null);

					// List View - Theme A & C (7K)
					setMode(kc, 1);
					moveCursorTo(kc, 2);
					overlay.setListView(true);
					overlay.setThemeVariant(Variant.DARK_MONOCHROME);
					renderAndAudit(kc, overlay, 1280, 720, "A_List_1280.png", null);
					overlay.setThemeVariant(Variant.LIGHT_PAPER_INK);
					renderAndAudit(kc, overlay, 1280, 720, "C_List_1280.png", null);
					overlay.setListView(false);

					// Shortcuts View - Theme A & C
					kc.openShortcuts();
					overlay.setThemeVariant(Variant.DARK_MONOCHROME);
					renderAndAudit(kc, overlay, 1280, 720, "A_Shortcuts_1280.png", null);
					overlay.setThemeVariant(Variant.LIGHT_PAPER_INK);
					renderAndAudit(kc, overlay, 1280, 720, "C_Shortcuts_1280.png", null);
					kc.closeShortcuts();

					// 640x480: A_7K_640, C_14K_640, C_48K_Nav2P_640
					setMode(kc, 1);
					moveCursorTo(kc, 0);
					overlay.setThemeVariant(Variant.DARK_MONOCHROME);
					renderAndAudit(kc, overlay, 640, 480, "A_7K_640.png", null);

					setMode(kc, 4);
					moveCursorTo(kc, 0);
					overlay.setThemeVariant(Variant.LIGHT_PAPER_INK);
					renderAndAudit(kc, overlay, 640, 480, "C_14K_640.png", null);

					setMode(kc, 6);
					moveCursorTo(kc, 26);
					overlay.setThemeVariant(Variant.LIGHT_PAPER_INK);
					renderAndAudit(kc, overlay, 640, 480, "C_48K_Nav2P_640.png", null);

					// 1920x1080: A_7K_1920, C_7K_1920
					setMode(kc, 1);
					moveCursorTo(kc, 0);
					overlay.setThemeVariant(Variant.DARK_MONOCHROME);
					renderAndAudit(kc, overlay, 1920, 1080, "A_7K_1920.png", null);
					overlay.setThemeVariant(Variant.LIGHT_PAPER_INK);
					renderAndAudit(kc, overlay, 1920, 1080, "C_7K_1920.png", null);

					// 3840x2055 (4K): A_7K_4K, C_7K_4K
					overlay.setThemeVariant(Variant.DARK_MONOCHROME);
					renderAndAudit(kc, overlay, 3840, 2055, "A_7K_4K.png", null);
					overlay.setThemeVariant(Variant.LIGHT_PAPER_INK);
					renderAndAudit(kc, overlay, 3840, 2055, "C_7K_4K.png", null);

					// Phase 7K.1 / 7K.2 ZH Dual-Side Showcase PNGs (6 extra -> 28 PNGs total)
					String origLang = fx.player.getMenuLanguage();
					var kb7P1 = fx.player.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P1).getKeyboardConfig();
					var kb7P2 = fx.player.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P2).getKeyboardConfig();
					var kb5P1 = fx.player.getPlayInputConfig(Mode.BEAT_5K, PlaySide.P1).getKeyboardConfig();
					var kb5P2 = fx.player.getPlayInputConfig(Mode.BEAT_5K, PlaySide.P2).getKeyboardConfig();
					int[] saved7P1 = { kb7P1.getStart(), kb7P1.getSelect(), kb7P1.getFunction() };
					int[] saved7P2 = { kb7P2.getStart(), kb7P2.getSelect(), kb7P2.getFunction(), kb7P2.getKeyAssign()[0] };
					int[] saved5P1 = { kb5P1.getStart(), kb5P1.getSelect(), kb5P1.getFunction() };
					int[] saved5P2 = { kb5P2.getStart(), kb5P2.getSelect(), kb5P2.getFunction(), kb5P2.getKeyAssign()[0] };
					try {
						fx.player.setMenuLanguage("ZH");
						// Distinct 1P (Q/W/R) vs 2P (U/I/O) system keys + distinct non-conflicting 2P key 0 (M) on 7K & 5K
						kb7P1.setStart(Keys.Q); kb7P1.setSelect(Keys.W); kb7P1.setFunction(Keys.R);
						kb7P2.setStart(Keys.U); kb7P2.setSelect(Keys.I); kb7P2.setFunction(Keys.O);
						kb7P2.getKeyAssign()[0] = Keys.M;
						kb5P1.setStart(Keys.Q); kb5P1.setSelect(Keys.W); kb5P1.setFunction(Keys.R);
						kb5P2.setStart(Keys.U); kb5P2.setSelect(Keys.I); kb5P2.setFunction(Keys.O);
						kb5P2.getKeyAssign()[0] = Keys.M;

						setMode(kc, 1); // SP/7K
						kc.setEditingRightSide(false);
						moveCursorTo(kc, 0);
						overlay.setThemeVariant(Variant.DARK_MONOCHROME);
						renderAndAudit(kc, overlay, 1280, 720, "A_7K_1P_ZH_1280.png", null);
						overlay.setThemeVariant(Variant.LIGHT_PAPER_INK);
						renderAndAudit(kc, overlay, 1280, 720, "C_7K_1P_ZH_1280.png", null);

						kc.setEditingRightSide(true);
						moveCursorTo(kc, 0);
						overlay.setThemeVariant(Variant.DARK_MONOCHROME);
						renderAndAudit(kc, overlay, 1280, 720, "A_7K_2P_ZH_1280.png", null);
						overlay.setThemeVariant(Variant.LIGHT_PAPER_INK);
						renderAndAudit(kc, overlay, 1280, 720, "C_7K_2P_ZH_1280.png", null);

						setMode(kc, 0); // 5K
						kc.setEditingRightSide(true);
						moveCursorTo(kc, 0);
						overlay.setThemeVariant(Variant.DARK_MONOCHROME);
						renderAndAudit(kc, overlay, 1280, 720, "A_5K_2P_ZH_1280.png", null);

						setMode(kc, 1); // SP/7K ZH 640x480
						kc.setEditingRightSide(false);
						moveCursorTo(kc, 0);
						overlay.setThemeVariant(Variant.DARK_MONOCHROME);
						renderAndAudit(kc, overlay, 640, 480, "A_7K_ZH_640.png", null);
					} finally {
						kb7P1.setStart(saved7P1[0]); kb7P1.setSelect(saved7P1[1]); kb7P1.setFunction(saved7P1[2]);
						kb7P2.setStart(saved7P2[0]); kb7P2.setSelect(saved7P2[1]); kb7P2.setFunction(saved7P2[2]);
						kb7P2.getKeyAssign()[0] = saved7P2[3];
						kb5P1.setStart(saved5P1[0]); kb5P1.setSelect(saved5P1[1]); kb5P1.setFunction(saved5P1[2]);
						kb5P2.setStart(saved5P2[0]); kb5P2.setSelect(saved5P2[1]); kb5P2.setFunction(saved5P2[2]);
						kb5P2.getKeyAssign()[0] = saved5P2[3];
						fx.player.setMenuLanguage(origLang != null ? origLang : "EN");
					}
				}
			} finally {
				kc.dispose();
			}
		}

		passedSections++;
	}

	// ============================================================================================
	// Rendering, Pixel & Reflection Helpers
	// ============================================================================================

	@FunctionalInterface
	private interface PixmapAuditor {
		void audit(Pixmap rawBottomUp, Stage stage) throws Exception;
	}

	@FunctionalInterface
	private interface ThrowingRunnable {
		void run() throws Exception;
	}

	private void renderAndAudit(
			KeyConfiguration kc,
			KeyConfigurationArenaOverlay overlay,
			int width,
			int height,
			String pngName,
			PixmapAuditor auditor) throws Exception {
		withProxiedGraphics(width, height, 1f / 60f, () -> {
			FrameBuffer fbo = new FrameBuffer(Pixmap.Format.RGBA8888, width, height, false);
			try {
				fbo.begin();
				Gdx.gl.glViewport(0, 0, width, height);
				Gdx.gl.glClearColor(0f, 0f, 0f, 1f);
				Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
				overlay.resize(width, height);
				kc.render();
				kc.getStage().act(1f / 60f);
				kc.getStage().draw();
				Pixmap raw = Pixmap.createFromFrameBuffer(0, 0, width, height);
				try {
					if (auditor != null) {
						auditor.audit(raw, kc.getStage());
					}
					if (shotDir != null && pngName != null) {
						Pixmap flipped = new Pixmap(width, height, raw.getFormat());
						try {
							for (int y = 0; y < height; y++) {
								flipped.drawPixmap(raw, 0, y, 0, height - 1 - y, width, 1);
							}
							Path outFile = shotDir.resolve(pngName);
							PixmapIO.writePNG(new FileHandle(outFile.toFile()), flipped);
							assertPngIhdr(outFile, width, height);
							capturedPngs++;
						} finally {
							flipped.dispose();
						}
					}
				} finally {
					raw.dispose();
				}
				fbo.end();
			} finally {
				fbo.dispose();
			}
		});
	}

	private static void withProxiedGraphics(int width, int height, float dt, ThrowingRunnable action) throws Exception {
		Graphics real = Gdx.graphics;
		Graphics proxy = (Graphics) Proxy.newProxyInstance(
				Graphics.class.getClassLoader(),
				new Class<?>[] { Graphics.class },
				(p, method, args) -> switch (method.getName()) {
					case "getWidth", "getBackBufferWidth" -> width;
					case "getHeight", "getBackBufferHeight" -> height;
					case "getDeltaTime" -> dt;
					default -> method.invoke(real, args);
				});
		Gdx.graphics = proxy;
		try {
			action.run();
		} finally {
			Gdx.graphics = real;
		}
	}

	private static int countCyanPixels(Pixmap pix) {
		int count = 0;
		int w = pix.getWidth();
		int h = pix.getHeight();
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				int rgba = pix.getPixel(x, y);
				int r = (rgba >>> 24) & 0xFF;
				int g = (rgba >>> 16) & 0xFF;
				int b = (rgba >>> 8) & 0xFF;
				if (b > 170 && g > 130 && r < 90) {
					count++;
				}
			}
		}
		return count;
	}

	private static int[] rgbAt(Pixmap pix, int x, int y) {
		int rgba = pix.getPixel(x, y);
		return new int[] { (rgba >>> 24) & 0xFF, (rgba >>> 16) & 0xFF, (rgba >>> 8) & 0xFF };
	}

	private static int maxChannelDrift(int[] a, int[] b) {
		return Math.max(Math.abs(a[0] - b[0]), Math.max(Math.abs(a[1] - b[1]), Math.abs(a[2] - b[2])));
	}

	private static void assertPngIhdr(Path file, int expectedW, int expectedH) throws Exception {
		byte[] bytes = Files.readAllBytes(file);
		check(bytes.length > 24, "PNG non-empty: " + file.getFileName());
		ByteBuffer bb = ByteBuffer.wrap(bytes, 16, 8);
		int actualW = bb.getInt();
		int actualH = bb.getInt();
		checkEq(expectedW, actualW, "PNG width " + file.getFileName());
		checkEq(expectedH, actualH, "PNG height " + file.getFileName());
	}

	private static final class Fixture implements AutoCloseable {
		final MainController main;
		final Config config;
		final PlayerConfig player;
		final BMSPlayerInputProcessor input;
		final KeyBoardInputProcesseor keyboard;

		Fixture(MainController main, Config config, PlayerConfig player,
				BMSPlayerInputProcessor input, KeyBoardInputProcesseor keyboard) {
			this.main = main;
			this.config = config;
			this.player = player;
			this.input = input;
			this.keyboard = keyboard;
		}

		@Override
		public void close() {
			try {
				input.dispose();
			} catch (Exception ignored) {
			}
		}
	}

	private static Fixture createFixture(Path tempDir, boolean lightTheme) throws Exception {
		Path playersDir = Files.createDirectories(tempDir.resolve("players"));
		Files.createDirectories(playersDir.resolve("P7K"));
		Config cfg = new Config();
		cfg.setPlayerpath(playersDir.toString());
		cfg.setPlayername("P7K");
		cfg.setResolution(Resolution.HD);

		PlayerConfig pc = new PlayerConfig();
		pc.setId("P7K");
		pc.setName("P7K");
		pc.setMenuLanguage("EN");
		pc.setMenuTheme(lightTheme ? "LIGHT" : "DARK");
		PlayerConfig.write(playersDir.toString(), pc);

		BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(cfg, pc, new Array<>());
		KeyBoardInputProcesseor keyboard = input.getKeyBoardInputProcesseor();

		PlayerResource res = allocate(PlayerResource.class);
		set(res, PlayerResource.class, "config", cfg);
		set(res, PlayerResource.class, "pconfig", pc);

		MainController main = allocate(MainController.class);
		set(main, MainController.class, "config", cfg);
		set(main, MainController.class, "player", pc);
		set(main, MainController.class, "resource", res);
		set(main, MainController.class, "input", input);
		set(main, MainController.class, "timer", new TimerManager());
		return new Fixture(main, cfg, pc, input, keyboard);
	}

	private static KeyConfigurationArenaOverlay getArenaOverlay(KeyConfiguration kc) throws Exception {
		Field f = KeyConfiguration.class.getDeclaredField("arenaOverlay");
		f.setAccessible(true);
		KeyConfigurationArenaOverlay o = (KeyConfigurationArenaOverlay) f.get(kc);
		check(o != null, "arenaOverlay must be non-null when native Arena UI is active");
		return o;
	}

	private static void moveCursorTo(KeyConfiguration kc, int row) {
		if (kc.getCursor() != row) {
			kc.selectKey(row);
		}
	}

	private static void setMode(KeyConfiguration kc, int slot) throws Exception {
		Method m = KeyConfiguration.class.getDeclaredMethod("setMode", int.class);
		m.setAccessible(true);
		m.invoke(kc, slot);
	}

	private static Actor findByNamePrefix(Actor root, String prefix) {
		if (root == null) return null;
		if (root.getName() != null && root.getName().startsWith(prefix)) return root;
		if (root instanceof Group g) {
			for (Actor child : g.getChildren()) {
				Actor found = findByNamePrefix(child, prefix);
				if (found != null) return found;
			}
		}
		return null;
	}

	private static Actor findByName(Actor root, String name) {
		if (root == null) return null;
		if (name.equals(root.getName())) return root;
		if (root instanceof Group g) {
			for (Actor child : g.getChildren()) {
				Actor found = findByName(child, name);
				if (found != null) return found;
			}
		}
		return null;
	}

	private static float effectiveAlpha(Actor actor) {
		float a = 1f;
		for (Actor cur = actor; cur != null; cur = cur.getParent()) {
			a *= cur.getColor().a;
		}
		return a;
	}

	private static boolean isSelfOrDescendant(Actor actor, Actor ancestor) {
		for (Actor cur = actor; cur != null; cur = cur.getParent()) {
			if (cur == ancestor) return true;
		}
		return false;
	}

	private static String collectVisibleText(Actor root) {
		StringBuilder sb = new StringBuilder();
		collectVisibleTextRec(root, sb);
		return sb.toString();
	}

	private static void collectVisibleTextRec(Actor actor, StringBuilder sb) {
		if (actor == null || !actor.isVisible()) return;
		if (actor instanceof Label l && l.getText() != null) {
			sb.append(l.getText()).append('\n');
		}
		if (actor instanceof Group g) {
			for (Actor c : g.getChildren()) {
				collectVisibleTextRec(c, sb);
			}
		}
	}

	private static void clickByName(Stage stage, String name) {
		Actor target = findByName(stage.getRoot(), name);
		check(target != null && target.isVisible(), "clickByName missing visible actor: " + name);
		Vector2 scr = target.localToScreenCoordinates(new Vector2(target.getWidth() * 0.5f, target.getHeight() * 0.5f));
		check(stage.touchDown(Math.round(scr.x), Math.round(scr.y), 0, 0), "touchDown failed on " + name);
		check(stage.touchUp(Math.round(scr.x), Math.round(scr.y), 0, 0), "touchUp failed on " + name);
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
}
