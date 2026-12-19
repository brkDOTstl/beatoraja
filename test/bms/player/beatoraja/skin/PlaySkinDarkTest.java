package bms.player.beatoraja.skin;

import static bms.player.beatoraja.skin.SkinProperty.*;
import static bms.player.beatoraja.skin.PlaySkinDark.Visibility.*;

import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.math.Rectangle;
import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.play.PlaySkin;
import bms.player.beatoraja.play.SkinJudge;
import bms.player.beatoraja.play.SkinBGA;
import bms.player.beatoraja.play.SkinGauge;
import bms.player.beatoraja.play.SkinNote;
import bms.player.beatoraja.skin.property.IntegerPropertyFactory;

/** Load-time semantics shared by LR2, JSON and Lua play skins; no display needed. */
public final class PlaySkinDarkTest {
	private static final TextureRegion[] PIXELS = {new TextureRegion()};

	private static SkinImage image(int source, int destination, int offset) {
		SkinImage obj = new SkinImage(PIXELS, source, 0);
		obj.setDestination(0, 20, 100, 120, 50, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, destination, 0, 0, 0, offset);
		return obj;
	}

	private static void expect(PlaySkin skin, SkinObject obj, PlaySkinDark.Visibility expected, String label) {
		obj.setVisualGroup(SkinVisualGroupClassifier.classify(obj, skin));
		var actual = PlaySkinDark.classify(obj, skin);
		if (actual != expected) throw new AssertionError(label + ": " + actual + " vs " + expected);
	}

	public static void main(String[] args) {
		var h = new SkinHeader();
		h.setSkinType(SkinType.PLAY_14KEYS);
		h.setSourceResolution(Resolution.HD);
		h.setDestinationResolution(Resolution.HD);
		var skin = new PlaySkin(h);
		skin.setLaneRegion(new Rectangle[]{new Rectangle(12, 25, 90, 520)});
		expect(skin, image(0, 0, 0), DECORATION, "static image");
		expect(skin, image(0, TIMER_PLAY, 0), HUD, "timer-driven HUD");
		expect(skin, image(0, SkinPropertyMapper.keyOnTimerId(1, 17), 0), HUD, "extended key beam");
		expect(skin, new SkinJudge(0, false), KEEP, "judge and combo");
		expect(skin, new SkinBGA(0), KEEP, "BGA");
		expect(skin, new SkinGauge(new TextureRegion[][]{PIXELS}, 0, 0, 50, 0, 0, 1), KEEP, "gauge");
		expect(skin, new SkinNote(new SkinSource[0], new SkinSource[0][], new SkinSource[0]), KEEP, "notes");
		var board = new SkinImage(PIXELS, 0, 0);
		board.setOffsetID(new int[]{OFFSET_LIFT, OFFSET_LANECOVER_2P});
		expect(skin, board, COVER, "SUDDEN+ following LIFT is still a board");
		for (int id : new int[]{2, 3, 42, 43, 44, 45, 48, 49, 50, 69, 70, 89,
				SkinPropertyMapper.bombTimerId(0, 15), SkinPropertyMapper.holdTimerId(1, 15),
				SkinPropertyMapper.hcnActiveTimerId(0, 14), SkinPropertyMapper.hcnDamageTimerId(1, 24)}) {
			expect(skin, image(id, TIMER_PLAY, 0), KEEP, "source timer " + id);
			expect(skin, image(TIMER_PLAY, id, 0), KEEP, "destination timer " + id);
		}
		for (int id : new int[]{42, -45, 63, 66, 230, 240, 250, -260, 1046, 1047, 1240}) {
			var helper = image(0, 0, 0);
			helper.setDrawCondition(new int[]{id});
			helper.setOption(new int[0]);
			expect(skin, helper, KEEP, "gauge helper " + id);
		}
		var line = image(0, 0, 0);
		line.markJudgeLine();
		expect(skin, line, KEEP, "LR2 JUDGELINE");
		var compatibility = image(0, 0, 0);
		compatibility.getAllDestination()[0].region.set(12, 24, 90, 4);
		expect(skin, compatibility, KEEP, "static judge line at lane base");
		for (int id : new int[]{14, 15, 313, 314, 315, 316, 20}) {
			var frames = new TextureRegion[][]{PIXELS};
			expect(skin, new SkinNumber(frames, 0, 0, 3, 0, 0, id, 0), id == 20 ? HUD : KEEP, "readout " + id);
			expect(skin, new SkinNumber(frames, 0, 0, 3, 0, 0, IntegerPropertyFactory.getIntegerProperty(id), 0),
					id == 20 ? HUD : KEEP, "property readout " + id);
		}
		for (int id : new int[]{OFFSET_NOTES_1P, OFFSET_NOTES_2P, OFFSET_LANECOVER, OFFSET_LANECOVER_2P, OFFSET_LANECOVER_OBSOLETE}) {
			var obj = image(0, 0, id);
			skin.add(obj);
			SkinVisualGroupClassifier.classifySkin(skin);
			if (!obj.laneElement) throw new AssertionError("lane offset " + id);
			expect(skin, obj, id == OFFSET_NOTES_1P || id == OFFSET_NOTES_2P ? KEEP : COVER, "offset " + id);
		}
		// Opening animation starts as a 3-pixel line but becomes the entire lane background.
		var laneBg = new SkinImage(PIXELS, 0, 0);
		laneBg.setDestination(1400, 12, 25, 90, 3, 0, 0, 255, 255, 255, 0, 0, 0, 0, 1800, 0, 0, 0, 0, 0);
		laneBg.setDestination(1800, 12, 25, 90, 520, 0, 255, 255, 255, 255, 0, 0, 0, 0, 1800, 0, 0, 0, 0, 0);
		expect(skin, laneBg, DECORATION, "expanded lane is not a judge line");
		laneBg.getAllDestination()[0].color.a = 1f;
		expect(skin, laneBg, DECORATION, "thin visible first frame is insufficient");
		for (int timer : new int[]{0, TIMER_RHYTHM}) {
			var beat = image(timer, timer == 0 ? TIMER_RHYTHM : 0, 0);
			beat.getAllDestination()[0].region.set(12, 213, 90, 3);
			expect(skin, beat, KEEP, "in-lane beat line on either timer");
			beat.getAllDestination()[0].region.set(720, 700, 182, 35);
			expect(skin, beat, DECORATION, "off-lane difficulty glow");
		}
		var halo = image(0, TIMER_RHYTHM, OFFSET_LIFT);
		halo.getAllDestination()[0].region.set(12, 25, 432, 39);
		expect(skin, halo, DECORATION, "rhythmic halo on LIFT");
		var gauge = new SkinGauge(new TextureRegion[][]{PIXELS}, 0, 0, 50, 0, 0, 1);
		gauge.setDestination(0, 24, 15, 600, 27, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
		skin.add(gauge);
		for (int timer : new int[]{42, 43, 44, 45}) {
			var lamp = image(0, timer, 0);
			lamp.getAllDestination()[0].region.set(630, 11, 14, 64);
			expect(skin, lamp, KEEP, "lamp beside gauge " + timer);
			var pulse = image(timer, 0, 0);
			pulse.getAllDestination()[0].region.set(-2, 37, 256, 256);
			expect(skin, pulse, DECORATION, "turntable pulse sharing gauge timer " + timer);
		}
		System.out.println("PlaySkinDarkTest OK");
	}
}
