package bms.player.beatoraja.play;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.player.beatoraja.BMSResource;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.input.KeyInputLog;

/** Run BMSPlayer's real startup states without starting a judge thread or opening an audio device. */
public final class PrePlayStartupProbe {
	public int judgeStarts;
	public int bgmStarts;

	public PrePlayStartupProbe(BMSPlayer player) throws Exception {
		var media = new BMSResource(null, player.resource.getConfig(), player.resource.getPlayerConfig());
		set(player.resource, PlayerResource.class, "bmsresource", media);
		set(player, BMSPlayer.class, "bga", media.getBGAProcessor());
		set(player, BMSPlayer.class, "playTimeTracker", new BMSPlayer.PlayTimeTracker());
		set(player, BMSPlayer.class, "playspeed", 100);
		set(player, BMSPlayer.class, "keyinput", new KeyInputProccessor(player, new LaneProperty(Mode.BEAT_7K)) {
			@Override public void input() {}
			@Override public void startJudge(BMSModel chart, KeyInputLog[] replay, long margin,
					int[] keys, int[] controllers, int[] mouse) {
				judgeStarts++;
			}
		});
		set(player, BMSPlayer.class, "keysound", new KeySoundProcessor(null, () -> 0L, () -> 0.0) {
			@Override public void startBGPlay(BMSModel chart, long offset) {
				bgmStarts++;
			}
		});
	}
}
