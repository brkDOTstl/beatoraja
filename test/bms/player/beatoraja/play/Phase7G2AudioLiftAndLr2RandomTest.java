package bms.player.beatoraja.play;

import bms.model.BMSModel;
import bms.model.ChartInformation;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.TimeLine;
import bms.player.beatoraja.PlayConfig;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.audio.AudioBus;
import bms.player.beatoraja.audio.FloatPCM;
import bms.player.beatoraja.audio.PCM;
import bms.player.beatoraja.audio.ShortPCM;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.menu.PlaySettingKey;
import bms.player.beatoraja.menu.SettingTier;
import bms.player.beatoraja.menu.SettingsResolver;
import bms.player.beatoraja.pattern.FixedLaneShuffleModifier;
import bms.player.beatoraja.pattern.LR2Random;
import bms.player.beatoraja.pattern.LaneShuffleModifier;
import bms.player.beatoraja.pattern.PatternModifier;
import bms.player.beatoraja.pattern.Random;
import bms.player.beatoraja.pattern.RandomTrainerConfig;
import com.badlogic.gdx.utils.Json;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Phase 7G.2 (T771) headless parity tests:
 * 1) AudioMixer same-channel cross-PCM replacement & negative-channel SYSTEM isolation;
 * 2) Reversible LIFT/LaneCover overflow memory (LaneRenderer + cross-resolver SettingsResolver);
 * 3) LR2Random MT19937-1998 static RANDOM, replay compatibility, & DP mixed seed packing.
 */
public final class Phase7G2AudioLiftAndLr2RandomTest {

    private static final float EPS = 1e-4f;

    public static void main(String[] args) throws Exception {
        testAudioMixerSameChannelAndIsolation();
        testReversibleLiftAndLaneCoverMemory();
        testLr2RandomStaticAndDpMixedSeedPacking();
        System.out.println("Phase7G2AudioLiftAndLr2RandomTest passed (3/3 sections)");
    }

    // =========================================================================
    // Section 1: AudioMixer Same-Channel Cross-PCM & Isolation
    // =========================================================================

    private static void testAudioMixerSameChannelAndIsolation() throws Exception {
        var mixerClass = Class.forName("bms.player.beatoraja.audio.AudioMixer");
        var mixerHelper = new MixerProxy(mixerClass);

        PCM<?> pcmA = makeFloatPcm(0.25f, 32);
        PCM<?> pcmB = makeFloatPcm(0.75f, 32);
        PCM<?> pcmShortA = makeShortPcm((short) 4000, 32);
        PCM<?> pcmShortB = makeShortPcm((short) 12000, 32);

        // 1a) Same channel >= 0, different PCMs across BG -> KEY and KEY -> BG: atomic replacement.
        {
            Object mixer = mixerHelper.newInstance(8, 1);
            int ch = 42 * 256 + 128;
            long id1 = mixerHelper.put(mixer, pcmA, ch, 1.0f, 1.0f, false, AudioBus.BG);
            check(id1 >= 0 && mixerHelper.isPlaying(mixer, pcmA), "pcmA playing on BG");
            long id2 = mixerHelper.replace(mixer, pcmB, ch, 1.0f, 1.0f, false, AudioBus.KEY);
            check(id2 >= 0 && !mixerHelper.isPlaying(mixer, pcmA) && mixerHelper.isPlaying(mixer, pcmB),
                    "BG -> KEY replace on same channel >= 0 stops pcmA and starts pcmB");
            float[] out = new float[8];
            mixerHelper.mix(mixer, out, 8, 1.0f);
            checkFloat(0.75f, out[0], "mix emits pcmB immediately after BG -> KEY replace");

            // Reverse direction: KEY -> BG with ShortPCM.
            long id3 = mixerHelper.replace(mixer, pcmShortA, ch, 1.0f, 1.0f, false, AudioBus.BG);
            check(id3 >= 0 && !mixerHelper.isPlaying(mixer, pcmB) && mixerHelper.isPlaying(mixer, pcmShortA),
                    "KEY -> BG replace on same channel >= 0 stops pcmB and starts pcmShortA");
            mixerHelper.mix(mixer, out, 8, 1.0f);
            check(Math.abs(out[0] - (4000f / Short.MAX_VALUE)) < 1e-3f,
                    "mix emits pcmShortA immediately after KEY -> BG replace: got " + out[0]);
        }

        // 1b) Full mixer (sources=1 and sources=2 all occupied): replace(pcmB, ch, ...) succeeds atomically with zero silence gap.
        for (int sources : new int[]{1, 2}) {
            Object mixer = mixerHelper.newInstance(sources, 1);
            int ch = 7 * 256 + 128;
            int otherCh = 99 * 256 + 128;
            check(mixerHelper.put(mixer, pcmA, ch, 1.0f, 1.0f, false, AudioBus.BG) >= 0,
                    "occupy slot 0 (sources=" + sources + ")");
            if (sources == 2) {
                check(mixerHelper.put(mixer, pcmShortB, otherCh, 0.0f, 1.0f, false, AudioBus.KEY) >= 0,
                        "occupy slot 1 (sources=2)");
            }
            // Mixer is now 100% full; replace on ch MUST succeed atomically!
            long replacedId = mixerHelper.replace(mixer, pcmB, ch, 1.0f, 1.0f, false, AudioBus.KEY);
            check(replacedId >= 0, "full mixer (sources=" + sources + ") replace on occupied ch >= 0 succeeds");
            check(!mixerHelper.isPlaying(mixer, pcmA) && mixerHelper.isPlaying(mixer, pcmB),
                    "full mixer (sources=" + sources + "): pcmA gone and pcmB active");
            float[] out = new float[8];
            mixerHelper.mix(mixer, out, 8, 1.0f);
            checkFloat(0.75f, out[0], "full mixer (sources=" + sources + ") emits pcmB with zero silence gap");
            if (sources == 2) {
                check(mixerHelper.isPlaying(mixer, pcmShortB), "unrelated occupied slot remains active");
            }
        }

        // 1c) AudioBus.SYSTEM (channel == -1): distinct PCMs coexist; same PCM retriggers monophonically.
        {
            Object mixer = mixerHelper.newInstance(4, 1);
            PCM<?> selectBgm = makeFloatPcm(0.20f, 32);
            PCM<?> scratchRamp = makeFloatPcm(0.30f, 32);
            check(mixerHelper.replace(mixer, selectBgm, -1, 1.0f, 1.0f, true, AudioBus.SYSTEM) >= 0,
                    "start selectBgm on channel -1");
            check(mixerHelper.replace(mixer, scratchRamp, -1, 1.0f, 1.0f, false, AudioBus.SYSTEM) >= 0,
                    "start scratchRamp on channel -1");
            check(mixerHelper.isPlaying(mixer, selectBgm) && mixerHelper.isPlaying(mixer, scratchRamp),
                    "distinct SYSTEM PCMs on channel -1 coexist without stopping each other");
            float[] out = new float[4];
            mixerHelper.mix(mixer, out, 4, 1.0f);
            checkFloat(0.50f, out[0], "both SYSTEM PCMs mix together (0.20 + 0.30 = 0.50)");

            // Monophonic retrigger of same PCM on channel -1 replaces only itself (leaves selectBgm untouched).
            float[] rampSamples = new float[16];
            for (int i = 0; i < rampSamples.length; i++) rampSamples[i] = (i + 1) * 0.05f;
            PCM<?> ramp = makeFloatPcm(rampSamples);
            mixerHelper.stop(mixer, scratchRamp);
            check(mixerHelper.replace(mixer, ramp, -1, 1.0f, 1.0f, false, AudioBus.SYSTEM) >= 0, "start ramp");
            mixerHelper.mix(mixer, out, 4, 1.0f); // advances ramp to pos=4 (0.25 next)
            check(mixerHelper.replace(mixer, ramp, -1, 1.0f, 1.0f, false, AudioBus.SYSTEM) >= 0, "retrigger ramp");
            check(mixerHelper.isPlaying(mixer, selectBgm), "retriggering ramp on -1 keeps selectBgm playing");
            mixerHelper.mix(mixer, out, 4, 1.0f);
            checkFloat(0.20f + 0.05f, out[0], "same PCM on -1 retriggers from sample 0 (monophonic) while selectBgm stays active");
        }

        // 1d) Same PCM on distinct channel >= 0 IDs (id1*256+128 vs id2*256+128) are independent.
        {
            Object mixer = mixerHelper.newInstance(4, 1);
            int ch1 = 10 * 256 + 128;
            int ch2 = 11 * 256 + 128;
            check(mixerHelper.replace(mixer, pcmA, ch1, 1.0f, 1.0f, false, AudioBus.KEY) >= 0, "play ch1");
            check(mixerHelper.replace(mixer, pcmA, ch2, 1.0f, 1.0f, false, AudioBus.KEY) >= 0, "play ch2");
            float[] out = new float[4];
            mixerHelper.mix(mixer, out, 4, 1.0f);
            checkFloat(0.50f, out[0], "distinct channel IDs sum independently (0.25 + 0.25)");
            mixerHelper.stop(mixer, pcmB, ch1);
            mixerHelper.mix(mixer, out, 4, 1.0f);
            checkFloat(0.25f, out[0], "stopping ch1 leaves ch2 active");
        }

        // 1e) Same WAV ID on distinct pitches (id*256+p1+128 vs id*256+p2+128) are independent.
        {
            Object mixer = mixerHelper.newInstance(4, 1);
            int chPitch0 = 10 * 256 + 0 + 128;
            int chPitchUp = 10 * 256 + 2 + 128;
            check(mixerHelper.replace(mixer, pcmA, chPitch0, 1.0f, 1.0f, false, AudioBus.KEY) >= 0, "play pitch 0");
            check(mixerHelper.replace(mixer, pcmB, chPitchUp, 1.0f, 1.0f, false, AudioBus.KEY) >= 0, "play pitch +2");
            check(mixerHelper.isPlaying(mixer, pcmA) && mixerHelper.isPlaying(mixer, pcmB),
                    "same WAV ID on distinct pitches remain independent");
            float[] out = new float[4];
            mixerHelper.mix(mixer, out, 4, 1.0f);
            checkFloat(1.00f, out[0], "distinct pitches mix independently (0.25 + 0.75)");
        }

        // 1f) stop(pcmOther, ch) & setVolume(pcmOther, ch, vol) act on pcmA when ch >= 0 and do NOT affect pcmA when ch == -1.
        {
            Object mixer = mixerHelper.newInstance(4, 1);
            int chPos = 5 * 256 + 128;
            check(mixerHelper.put(mixer, pcmA, chPos, 1.0f, 1.0f, false, AudioBus.KEY) >= 0, "put pcmA on chPos");
            mixerHelper.setVolume(mixer, pcmB, chPos, 0.5f);
            float[] out = new float[4];
            mixerHelper.mix(mixer, out, 4, 1.0f);
            checkFloat(0.125f, out[0], "setVolume(pcmOther, ch>=0, 0.5) scales pcmA on same channel");
            mixerHelper.stop(mixer, pcmB, chPos);
            check(!mixerHelper.isPlaying(mixer, pcmA), "stop(pcmOther, ch>=0) stops pcmA on same channel");

            // Negative channel (-1): pcmOther MUST NOT scale or stop pcmA!
            check(mixerHelper.put(mixer, pcmA, -1, 1.0f, 1.0f, false, AudioBus.SYSTEM) >= 0, "put pcmA on -1");
            mixerHelper.setVolume(mixer, pcmB, -1, 0.1f);
            mixerHelper.mix(mixer, out, 4, 1.0f);
            checkFloat(0.25f, out[0], "setVolume(pcmOther, -1, 0.1) does NOT affect pcmA on -1");
            mixerHelper.stop(mixer, pcmB, -1);
            check(mixerHelper.isPlaying(mixer, pcmA), "stop(pcmOther, -1) does NOT stop pcmA on -1");
            mixerHelper.stop(mixer, pcmA, -1);
            check(!mixerHelper.isPlaying(mixer, pcmA), "stop(pcmA, -1) stops exact matching PCM on -1");
        }
    }

    // =========================================================================
    // Section 2: Reversible LIFT/LaneCover Overflow Memory (LaneRenderer + SettingsResolver)
    // =========================================================================

    private static void testReversibleLiftAndLaneCoverMemory() throws Exception {
        // 2a) D2Lr2Mechanics vector on Unsafe.allocateInstance(LaneRenderer.class):
        //     L=400, C=100 -> L=700 -> 600 -> 400 => C=0, 0, 100
        {
            var lr = allocateLaneRenderer(true, 0.400f, true, 0.100f);
            lr.setLiftRegion(0.700f);
            checkFloat(0.000f, lr.getLanecover(), "Unsafe LaneRenderer L=700 -> C=0");
            lr.setLiftRegion(0.600f);
            checkFloat(0.000f, lr.getLanecover(), "Unsafe LaneRenderer L=600 -> C=0 (paying debt)");
            lr.setLiftRegion(0.400f);
            checkFloat(0.100f, lr.getLanecover(), "Unsafe LaneRenderer L=400 -> C=100 (debt repaid + restored)");

            // 2b) Boundary no-ops at C=0, L=700 retain debt; actual cover edit clears debt while preserving credit.
            lr.setLiftRegion(0.700f);
            checkFloat(0.000f, lr.getLanecover(), "back to L=700, C=0 (debt=-0.200)");
            lr.setLanecover(0.0f);
            lr.setLanecover(-0.01f);
            lr.setLiftRegion(0.500f);
            checkFloat(0.000f, lr.getLanecover(), "boundary no-op setLanecover(0/-0.01) retains debt -> L=500 yields C=0");
            lr.setLiftRegion(0.700f); // debt back to -0.200
            lr.setLanecover(0.100f);  // real cover edit clears debt while preserving pastCover/credit!
            lr.setLiftRegion(0.400f);
            checkFloat(0.400f, lr.getLanecover(), "actual setLanecover(0.100) clears debt & preserves credit -> L=400 yields C=0.400");
            lr.setLiftRegion(0.000f);
            checkFloat(0.600f, lr.getLanecover(), "lowering L->0 stops at remaining credit -> C=0.600");
        }

        // 2c) Truly disabled cover (enableLanecover=false, NOT START-hidden): LIFT never mutates lanecover and advances pastCover.
        {
            var lr = allocateLaneRenderer(true, 0.000f, false, 0.300f);
            lr.setLiftRegion(0.500f);
            checkFloat(0.300f, lr.getLanecover(), "disabled cover unchanged on lift raise");
            lr.setLiftRegion(0.400f);
            checkFloat(0.300f, lr.getLanecover(), "disabled cover unchanged on lift lower");
            // pastCover == +0.400 == prevL, so credit == 0 when cover is re-enabled and lift lowers back to 0.
            lr.setEnableLanecover(true);
            lr.setLiftRegion(0.000f);
            checkFloat(0.300f, lr.getLanecover(), "pastCover tracked unlinked lift delta so lowering to 0 adds no phantom cover");
        }

        // 2d) START-hidden (toggleCoverFromStart) Option A: reversible debt repayment & window preservation while START-hidden.
        {
            var toggle = LaneRenderer.class.getDeclaredMethod("toggleCoverFromStart");
            toggle.setAccessible(true);

            var lr1 = allocateLaneRenderer(true, 0.400f, true, 0.100f);
            toggle.invoke(lr1);
            check(!lr1.isEnableLanecover(), "START hides cover");
            lr1.setLiftRegion(0.700f);
            lr1.setLiftRegion(0.600f);
            lr1.setLiftRegion(0.400f);
            toggle.invoke(lr1);
            check(lr1.isEnableLanecover(), "START restores cover");
            checkFloat(0.100f, lr1.getLanecover(), "START-hidden Option A: L=400->700->600->400 restores C=0.100");

            var lr2 = allocateLaneRenderer(true, 0.100f, true, 0.400f);
            toggle.invoke(lr2);
            lr2.setLiftRegion(0.200f);
            lr2.setLiftRegion(0.100f);
            toggle.invoke(lr2);
            checkFloat(0.400f, lr2.getLanecover(), "START-hidden Option A: L=100->200->100 restores C=0.400");
        }

        // 2e) Fresh new SettingsResolver(player) on EVERY edit across BEAT_7K / BEAT_14K x GLOBAL / MODE / SKIN / SESSION.
        float[][] steps = {{0.15f, 0.15f}, {0.50f, 0.00f}, {0.15f, 0.15f}};
        for (Mode mode : new Mode[]{Mode.BEAT_7K, Mode.BEAT_14K}) {
            for (SettingTier tier : new SettingTier[]{SettingTier.GLOBAL, SettingTier.MODE, SettingTier.SKIN, SettingTier.SESSION}) {
                PlayerConfig pc = new PlayerConfig();
                String skin = tier == SettingTier.SKIN ? "skin/one/blue.json" : null;
                if (tier == SettingTier.GLOBAL) {
                    var rr = new SettingsResolver(pc);
                    for (PlaySettingKey k : new PlaySettingKey[]{
                            PlaySettingKey.ENABLE_LIFT, PlaySettingKey.ENABLE_LANECOVER,
                            PlaySettingKey.LIFT, PlaySettingKey.LANECOVER}) {
                        rr.resetToInherit(k, SettingTier.MODE, mode, null);
                    }
                }
                if (tier == SettingTier.SKIN) {
                    var skinOverride = pc.getHierarchicalSettings().getOrCreateSkin(mode, skin);
                    skinOverride.setEnabled(true);
                }
                SettingTier seedTier = tier == SettingTier.SESSION ? SettingTier.MODE : tier;
                var init = new SettingsResolver(pc);
                init.set(PlaySettingKey.ENABLE_LIFT, true, seedTier, mode, skin);
                init.set(PlaySettingKey.ENABLE_LANECOVER, true, seedTier, mode, skin);
                init.set(PlaySettingKey.LIFT, 0.10f, seedTier, mode, skin);
                init.set(PlaySettingKey.LANECOVER, 0.20f, seedTier, mode, skin);
                for (float[] step : steps) {
                    var fresh = new SettingsResolver(pc);
                    fresh.adjust(PlaySettingKey.LIFT, step[0], tier, mode, skin);
                    var resolved = new SettingsResolver(pc).resolvePlayConfig(mode, skin);
                    checkFloat(step[0], resolved.getLift(),
                            "fresh SettingsResolver " + mode + "/" + tier + " L=" + step[0]);
                    checkFloat(step[1], resolved.getLanecover(),
                            "fresh SettingsResolver " + mode + "/" + tier + " S=" + step[1]);
                }
            }
        }

        // 2f) Isolation: Player A vs B, BEAT_7K vs BEAT_14K, GLOBAL shared across inheriting modes,
        //     normalized skin path equivalence, skinA vs skinB.
        {
            PlayerConfig playerA = new PlayerConfig();
            PlayerConfig playerB = new PlayerConfig();
            for (PlayerConfig p : new PlayerConfig[]{playerA, playerB}) {
                var r = new SettingsResolver(p);
                r.set(PlaySettingKey.ENABLE_LIFT, true, SettingTier.MODE, Mode.BEAT_7K, null);
                r.set(PlaySettingKey.ENABLE_LANECOVER, true, SettingTier.MODE, Mode.BEAT_7K, null);
                r.set(PlaySettingKey.LIFT, 0.40f, SettingTier.MODE, Mode.BEAT_7K, null);
                r.set(PlaySettingKey.LANECOVER, 0.10f, SettingTier.MODE, Mode.BEAT_7K, null);
            }
            new SettingsResolver(playerA).adjust(PlaySettingKey.LIFT, 0.70f, SettingTier.MODE, Mode.BEAT_7K, null);
            new SettingsResolver(playerB).adjust(PlaySettingKey.LIFT, 0.60f, SettingTier.MODE, Mode.BEAT_7K, null);
            new SettingsResolver(playerA).adjust(PlaySettingKey.LIFT, 0.50f, SettingTier.MODE, Mode.BEAT_7K, null);
            new SettingsResolver(playerB).adjust(PlaySettingKey.LIFT, 0.50f, SettingTier.MODE, Mode.BEAT_7K, null);
            checkFloat(0.00f, new SettingsResolver(playerA).resolvePlayConfig(Mode.BEAT_7K, null).getLanecover(),
                    "Player A debt (-0.20) absorbs 0.70->0.50 -> C=0.00");
            checkFloat(0.00f, new SettingsResolver(playerB).resolvePlayConfig(Mode.BEAT_7K, null).getLanecover(),
                    "Player B debt (-0.10) absorbs 0.60->0.50 -> C=0.00");
            new SettingsResolver(playerB).adjust(PlaySettingKey.LIFT, 0.40f, SettingTier.MODE, Mode.BEAT_7K, null);
            checkFloat(0.10f, new SettingsResolver(playerB).resolvePlayConfig(Mode.BEAT_7K, null).getLanecover(),
                    "Player B isolated from Player A restores C=0.10 at L=0.40");

            // BEAT_7K vs BEAT_14K MODE isolation
            PlayerConfig modeIso = new PlayerConfig();
            for (Mode m : new Mode[]{Mode.BEAT_7K, Mode.BEAT_14K}) {
                var r = new SettingsResolver(modeIso);
                r.set(PlaySettingKey.ENABLE_LIFT, true, SettingTier.MODE, m, null);
                r.set(PlaySettingKey.ENABLE_LANECOVER, true, SettingTier.MODE, m, null);
                r.set(PlaySettingKey.LIFT, 0.40f, SettingTier.MODE, m, null);
                r.set(PlaySettingKey.LANECOVER, 0.10f, SettingTier.MODE, m, null);
            }
            new SettingsResolver(modeIso).adjust(PlaySettingKey.LIFT, 0.70f, SettingTier.MODE, Mode.BEAT_7K, null);
            new SettingsResolver(modeIso).adjust(PlaySettingKey.LIFT, 0.40f, SettingTier.MODE, Mode.BEAT_14K, null); // no-op on 14K
            new SettingsResolver(modeIso).adjust(PlaySettingKey.LIFT, 0.60f, SettingTier.MODE, Mode.BEAT_7K, null);
            checkFloat(0.00f, new SettingsResolver(modeIso).resolvePlayConfig(Mode.BEAT_7K, null).getLanecover(),
                    "7K MODE debt untouched by 14K");
            new SettingsResolver(modeIso).adjust(PlaySettingKey.LIFT, 0.40f, SettingTier.MODE, Mode.BEAT_7K, null);
            checkFloat(0.10f, new SettingsResolver(modeIso).resolvePlayConfig(Mode.BEAT_7K, null).getLanecover(),
                    "7K MODE restores C=0.10");

            // GLOBAL shared across inheriting modes (adjust via BEAT_7K, lower via BEAT_14K).
            PlayerConfig globalShared = new PlayerConfig();
            var gr = new SettingsResolver(globalShared);
            for (Mode m : new Mode[]{Mode.BEAT_7K, Mode.BEAT_14K}) {
                for (PlaySettingKey k : new PlaySettingKey[]{
                        PlaySettingKey.ENABLE_LIFT, PlaySettingKey.ENABLE_LANECOVER,
                        PlaySettingKey.LIFT, PlaySettingKey.LANECOVER}) {
                    gr.resetToInherit(k, SettingTier.MODE, m, null);
                }
            }
            gr.set(PlaySettingKey.ENABLE_LIFT, true, SettingTier.GLOBAL, Mode.BEAT_7K, null);
            gr.set(PlaySettingKey.ENABLE_LANECOVER, true, SettingTier.GLOBAL, Mode.BEAT_7K, null);
            gr.set(PlaySettingKey.LIFT, 0.40f, SettingTier.GLOBAL, Mode.BEAT_7K, null);
            gr.set(PlaySettingKey.LANECOVER, 0.10f, SettingTier.GLOBAL, Mode.BEAT_7K, null);
            new SettingsResolver(globalShared).adjust(PlaySettingKey.LIFT, 0.70f, SettingTier.GLOBAL, Mode.BEAT_7K, null);
            new SettingsResolver(globalShared).adjust(PlaySettingKey.LIFT, 0.60f, SettingTier.GLOBAL, Mode.BEAT_14K, null);
            checkFloat(0.00f, new SettingsResolver(globalShared).resolvePlayConfig(Mode.BEAT_14K, null).getLanecover(),
                    "GLOBAL memory shared across inheriting modes (7K -> 14K debt)");
            new SettingsResolver(globalShared).adjust(PlaySettingKey.LIFT, 0.40f, SettingTier.GLOBAL, Mode.BEAT_14K, null);
            checkFloat(0.10f, new SettingsResolver(globalShared).resolvePlayConfig(Mode.BEAT_7K, null).getLanecover(),
                    "GLOBAL memory shared across inheriting modes restores C=0.10");

            // Normalized skin path equivalence ("skin/one/blue.json" vs "./SKIN//One/BLUE.JSON") & skinA vs skinB isolation.
            PlayerConfig skinIso = new PlayerConfig();
            String skinA1 = "skin/one/blue.json";
            String skinA2 = "./SKIN//One/BLUE.JSON";
            String skinB = "skin/two/red.json";
            skinIso.getHierarchicalSettings().getOrCreateSkin(Mode.BEAT_7K, skinA1).setEnabled(true);
            skinIso.getHierarchicalSettings().getOrCreateSkin(Mode.BEAT_7K, skinB).setEnabled(true);
            for (String s : new String[]{skinA1, skinB}) {
                var sr = new SettingsResolver(skinIso);
                sr.set(PlaySettingKey.ENABLE_LIFT, true, SettingTier.SKIN, Mode.BEAT_7K, s);
                sr.set(PlaySettingKey.ENABLE_LANECOVER, true, SettingTier.SKIN, Mode.BEAT_7K, s);
                sr.set(PlaySettingKey.LIFT, 0.40f, SettingTier.SKIN, Mode.BEAT_7K, s);
                sr.set(PlaySettingKey.LANECOVER, 0.10f, SettingTier.SKIN, Mode.BEAT_7K, s);
            }
            new SettingsResolver(skinIso).adjust(PlaySettingKey.LIFT, 0.70f, SettingTier.SKIN, Mode.BEAT_7K, skinA1);
            new SettingsResolver(skinIso).adjust(PlaySettingKey.LIFT, 0.60f, SettingTier.SKIN, Mode.BEAT_7K, skinA2);
            checkFloat(0.00f, new SettingsResolver(skinIso).resolvePlayConfig(Mode.BEAT_7K, skinA1).getLanecover(),
                    "normalized skin path shares debt across casing/slash variants");
            new SettingsResolver(skinIso).adjust(PlaySettingKey.LIFT, 0.40f, SettingTier.SKIN, Mode.BEAT_7K, skinA2);
            checkFloat(0.10f, new SettingsResolver(skinIso).resolvePlayConfig(Mode.BEAT_7K, skinA1).getLanecover(),
                    "normalized skin path restores C=0.10");
            checkFloat(0.10f, new SettingsResolver(skinIso).resolvePlayConfig(Mode.BEAT_7K, skinB).getLanecover(),
                    "sibling skinB untouched by skinA adjustments");
        }

        // 2g) Cleanup/reset hooks + non-cover set(HISPEED) preserves history.
        {
            // Non-cover set(HISPEED, ...) preserves overflow debt.
            PlayerConfig pc = initModeCoverLift(Mode.BEAT_7K, 0.40f, 0.10f);
            new SettingsResolver(pc).adjust(PlaySettingKey.LIFT, 0.70f, SettingTier.MODE, Mode.BEAT_7K, null);
            new SettingsResolver(pc).set(PlaySettingKey.HISPEED, 3.25f, SettingTier.MODE, Mode.BEAT_7K, null);
            new SettingsResolver(pc).adjust(PlaySettingKey.LIFT, 0.60f, SettingTier.MODE, Mode.BEAT_7K, null);
            checkFloat(0.00f, new SettingsResolver(pc).resolvePlayConfig(Mode.BEAT_7K, null).getLanecover(),
                    "non-cover set(HISPEED) preserves LIFT/LANECOVER debt");

            // Explicit set(LIFT/LANECOVER, ...) even with IDENTICAL value clears debt!
            for (PlaySettingKey clearKey : new PlaySettingKey[]{PlaySettingKey.LIFT, PlaySettingKey.LANECOVER}) {
                PlayerConfig p2 = initModeCoverLift(Mode.BEAT_7K, 0.40f, 0.10f);
                new SettingsResolver(p2).adjust(PlaySettingKey.LIFT, 0.70f, SettingTier.MODE, Mode.BEAT_7K, null);
                float sameVal = clearKey == PlaySettingKey.LIFT ? 0.70f : 0.00f;
                new SettingsResolver(p2).set(clearKey, sameVal, SettingTier.MODE, Mode.BEAT_7K, null);
                new SettingsResolver(p2).adjust(PlaySettingKey.LIFT, 0.60f, SettingTier.MODE, Mode.BEAT_7K, null);
                // With debt cleared (and pastCover=0), lowering 0.70 -> 0.60 immediately adds +0.10!
                checkFloat(0.10f, new SettingsResolver(p2).resolvePlayConfig(Mode.BEAT_7K, null).getLanecover(),
                        "explicit set(" + clearKey + ", sameVal) clears overflow memory");
            }

            // undoSession(mode) clears SESSION memory.
            PlayerConfig pUndoAll = initModeCoverLift(Mode.BEAT_7K, 0.40f, 0.10f);
            new SettingsResolver(pUndoAll).adjust(PlaySettingKey.LIFT, 0.70f, SettingTier.SESSION, Mode.BEAT_7K, null);
            new SettingsResolver(pUndoAll).undoSession(Mode.BEAT_7K);
            new SettingsResolver(pUndoAll).adjust(PlaySettingKey.LIFT, 0.30f, SettingTier.SESSION, Mode.BEAT_7K, null);
            checkFloat(0.20f, new SettingsResolver(pUndoAll).resolvePlayConfig(Mode.BEAT_7K, null).getLanecover(),
                    "undoSession(mode) clears SESSION memory");

            // undoSession(LIFT, mode) clears SESSION memory.
            PlayerConfig pUndoKey = initModeCoverLift(Mode.BEAT_7K, 0.40f, 0.10f);
            new SettingsResolver(pUndoKey).adjust(PlaySettingKey.LIFT, 0.70f, SettingTier.SESSION, Mode.BEAT_7K, null);
            new SettingsResolver(pUndoKey).undoSession(PlaySettingKey.LIFT, Mode.BEAT_7K);
            new SettingsResolver(pUndoKey).undoSession(PlaySettingKey.LANECOVER, Mode.BEAT_7K);
            new SettingsResolver(pUndoKey).adjust(PlaySettingKey.LIFT, 0.30f, SettingTier.SESSION, Mode.BEAT_7K, null);
            checkFloat(0.20f, new SettingsResolver(pUndoKey).resolvePlayConfig(Mode.BEAT_7K, null).getLanecover(),
                    "undoSession(LIFT, mode) clears SESSION memory");

            // resetToInherit clears scope memory.
            PlayerConfig pReset = initModeCoverLift(Mode.BEAT_7K, 0.40f, 0.10f);
            new SettingsResolver(pReset).set(PlaySettingKey.ENABLE_LIFT, true, SettingTier.GLOBAL, Mode.BEAT_7K, null);
            new SettingsResolver(pReset).set(PlaySettingKey.ENABLE_LANECOVER, true, SettingTier.GLOBAL, Mode.BEAT_7K, null);
            new SettingsResolver(pReset).set(PlaySettingKey.LIFT, 0.70f, SettingTier.GLOBAL, Mode.BEAT_7K, null);
            new SettingsResolver(pReset).set(PlaySettingKey.LANECOVER, 0.00f, SettingTier.GLOBAL, Mode.BEAT_7K, null);
            new SettingsResolver(pReset).adjust(PlaySettingKey.LIFT, 0.70f, SettingTier.MODE, Mode.BEAT_7K, null);
            new SettingsResolver(pReset).resetToInherit(PlaySettingKey.LIFT, SettingTier.MODE, Mode.BEAT_7K, null);
            new SettingsResolver(pReset).adjust(PlaySettingKey.LIFT, 0.60f, SettingTier.MODE, Mode.BEAT_7K, null);
            checkFloat(0.10f, new SettingsResolver(pReset).resolvePlayConfig(Mode.BEAT_7K, null).getLanecover(),
                    "resetToInherit clears MODE memory");

            // applyPreset with identical (L=0.70, C=0.00) pair forgets prior overflow debt!
            PlayerConfig pPreset = initModeCoverLift(Mode.BEAT_7K, 0.40f, 0.10f);
            new SettingsResolver(pPreset).adjust(PlaySettingKey.LIFT, 0.70f, SettingTier.MODE, Mode.BEAT_7K, null);
            new SettingsResolver(pPreset).savePreset(0, "p0", Mode.BEAT_7K, null);
            new SettingsResolver(pPreset).applyPreset(0, SettingTier.MODE, Mode.BEAT_7K, null);
            new SettingsResolver(pPreset).adjust(PlaySettingKey.LIFT, 0.60f, SettingTier.MODE, Mode.BEAT_7K, null);
            checkFloat(0.10f, new SettingsResolver(pPreset).resolvePlayConfig(Mode.BEAT_7K, null).getLanecover(),
                    "applyPreset with same pair forgets overflow debt");

            // applyReplaySession with identical (L=0.70, C=0.00) values forgets prior SESSION debt!
            PlayerConfig pReplay = initModeCoverLift(Mode.BEAT_7K, 0.40f, 0.10f);
            new SettingsResolver(pReplay).adjust(PlaySettingKey.LIFT, 0.70f, SettingTier.SESSION, Mode.BEAT_7K, null);
            PlayConfig snap = new SettingsResolver(pReplay).resolvePlayConfig(Mode.BEAT_7K, null);
            new SettingsResolver(pReplay).applyReplaySession(Mode.BEAT_7K, snap);
            new SettingsResolver(pReplay).adjust(PlaySettingKey.LIFT, 0.60f, SettingTier.SESSION, Mode.BEAT_7K, null);
            checkFloat(0.10f, new SettingsResolver(pReplay).resolvePlayConfig(Mode.BEAT_7K, null).getLanecover(),
                    "applyReplaySession with same values forgets SESSION overflow debt");

            // writeBackFromPlay clears memory via set(...) for changed LIFT/LANECOVER.
            PlayerConfig pWriteBack = initModeCoverLift(Mode.BEAT_7K, 0.40f, 0.10f);
            PlayConfig startCfg = new SettingsResolver(pWriteBack).resolvePlayConfig(Mode.BEAT_7K, null);
            new SettingsResolver(pWriteBack).adjust(PlaySettingKey.LIFT, 0.70f, SettingTier.MODE, Mode.BEAT_7K, null);
            PlayConfig endCfg = startCfg.clone();
            endCfg.setLift(0.70f);
            endCfg.setLanecover(0.00f);
            new SettingsResolver(pWriteBack).writeBackFromPlay(Mode.BEAT_7K, null, startCfg, endCfg);
            new SettingsResolver(pWriteBack).adjust(PlaySettingKey.LIFT, 0.60f, SettingTier.MODE, Mode.BEAT_7K, null);
            checkFloat(0.10f, new SettingsResolver(pWriteBack).resolvePlayConfig(Mode.BEAT_7K, null).getLanecover(),
                    "writeBackFromPlay clears overflow memory");
        }

        // 2h) Combined menu SESSION lift -> lr.syncLivePlayConfigKey(LIFT/LANECOVER, ...) -> live lr.setLiftRegion(.6f/.4f)
        //     gives 0 -> 0 -> 100 on both BEAT_7K and BEAT_14K.
        for (Mode mode : new Mode[]{Mode.BEAT_7K, Mode.BEAT_14K}) {
            PlayerConfig pc = initModeCoverLift(mode, 0.40f, 0.10f);
            var lr = allocateLaneRenderer(true, 0.40f, true, 0.10f);
            new SettingsResolver(pc).adjust(PlaySettingKey.LIFT, 0.70f, SettingTier.SESSION, mode, null);
            PlayConfig resolved = new SettingsResolver(pc).resolvePlayConfig(mode, null);
            lr.syncLivePlayConfigKey(PlaySettingKey.LIFT, resolved.getLift());
            lr.syncLivePlayConfigKey(PlaySettingKey.LANECOVER, resolved.getLanecover());
            checkFloat(0.00f, lr.getLanecover(), mode + " synced menu SESSION L=0.70 -> C=0.00");
            lr.setLiftRegion(0.60f);
            checkFloat(0.00f, lr.getLanecover(), mode + " live L=0.60 after menu sync -> C=0.00");
            lr.setLiftRegion(0.40f);
            checkFloat(0.10f, lr.getLanecover(), mode + " live L=0.40 after menu sync -> C=0.10");
        }
    }

    // =========================================================================
    // Section 3: LR2Random, Static RANDOM, & DP Mixed Seed Packing
    // =========================================================================

    private static void testLr2RandomStaticAndDpMixedSeedPacking() throws Exception {
        // 3a) Exact 7K vectors + 5K + 9K + DP 14K independent 1P & 2P sides (scratch lanes never moved!).
        check("7263514".equals(LR2Random.lanePatternString(12345, 7)),
                "LR2Random 7K seed 12345 -> 7263514, got " + LR2Random.lanePatternString(12345, 7));
        check("4253167".equals(LR2Random.lanePatternString(27582, 7)),
                "LR2Random 7K seed 27582 -> 4253167, got " + LR2Random.lanePatternString(27582, 7));

        for (int lanes : new int[]{5, 7, 9}) {
            int[] perm = LR2Random.lanePermutation(12345, lanes);
            checkValidPermutation(perm, lanes, "LR2Random " + lanes + "K perm");
            check(Arrays.equals(perm, LR2Random.lanePermutation(12345, lanes)),
                    "LR2Random " + lanes + "K deterministic");
        }

        // DP 14K: independent 1P (seed 12345) & 2P (seed 27582); scratch lanes 7 and 15 MUST stay fixed!
        {
            BMSModel dpModel = makeSingleChordModel(Mode.BEAT_14K);
            PlayerConfig pc = new PlayerConfig();
            PatternModifier mod1P = PatternModifier.create(optionId(Random.RANDOM), 0, Mode.BEAT_14K, pc, true);
            PatternModifier mod2P = PatternModifier.create(optionId(Random.RANDOM), 1, Mode.BEAT_14K, pc, true);
            mod1P.setSeed(12345L);
            mod2P.setSeed(27582L);
            mod1P.modify(dpModel);
            mod2P.modify(dpModel);

            TimeLine tl = dpModel.getAllTimeLines()[0];
            int[] expected1P = LR2Random.lanePermutation(12345, 7);
            int[] expected2P = LR2Random.lanePermutation(27582, 7);
            for (int lane = 0; lane < 7; lane++) {
                check(tl.getNote(lane).getWav() == expected1P[lane] + 1,
                        "DP 1P lane " + lane + " expected wav " + (expected1P[lane] + 1) + ", got " + tl.getNote(lane).getWav());
                check(tl.getNote(8 + lane).getWav() == 8 + expected2P[lane] + 1,
                        "DP 2P lane " + (8 + lane) + " expected wav " + (8 + expected2P[lane] + 1)
                                + ", got " + tl.getNote(8 + lane).getWav());
            }
            check(tl.getNote(7).getWav() == 8, "DP 1P scratch lane 7 never moved");
            check(tl.getNote(15).getWav() == 16, "DP 2P scratch lane 15 never moved");
        }

        // 3b) 32-bit edge seeds (0, 1, Integer.MAX_VALUE, 0x80000001).
        for (int edgeSeed : new int[]{0, 1, Integer.MAX_VALUE, 0x80000001}) {
            int[] perm = LR2Random.lanePermutation(edgeSeed, 7);
            checkValidPermutation(perm, 7, "edge seed " + edgeSeed);
            // Verify unsigned multiply-shift never returns negative or >= max.
            var rng = new LR2Random(edgeSeed);
            for (int i = 0; i < 64; i++) {
                int v = rng.nextInt(7);
                check(v >= 0 && v < 7, "nextInt(7) in bounds for seed " + edgeSeed + ": " + v);
            }
        }

        // 3c) 24-bit per-side seed packing/unpacking across U = 16777216 (U-1 = 16777215) boundary
        //     + BMSPlayer.packScoreSeed DP mixed fixed + RANDOM + 1P cases!
        final long U = LR2Random.SEED_PACK_MODULUS;
        check(U == 16_777_216L, "SEED_PACK_MODULUS == 16777216");
        long[][] dpCases = {
                {12345L, 27582L, 27582L * U + 12345L, 12345L, 27582L},
                {0L, 0L, 0L, 0L, 0L},
                {U - 1, U - 1, (U - 1) * U + (U - 1), U - 1, U - 1},
                {U - 1, 0L, U - 1, U - 1, 0L},
                {0L, U - 1, (U - 1) * U, 0L, U - 1},
                {-1L, 27582L, 27582L * U, 0L, 27582L},
                {12345L, -1L, 12345L, 12345L, 0L},
                {-1L, U - 1, (U - 1) * U, 0L, U - 1},
                {U - 1, -1L, U - 1, U - 1, 0L}
        };
        for (long[] c : dpCases) {
            long s1 = c[0], s2 = c[1], expectedPacked = c[2], expUnpack1 = c[3], expUnpack2 = c[4];
            long packed = BMSPlayer.packScoreSeed(2, s1, s2);
            check(packed == expectedPacked,
                    "packScoreSeed(2, " + s1 + ", " + s2 + ") expected " + expectedPacked + ", got " + packed);
            long unpack1 = packed % U;
            long unpack2 = packed / U;
            check(unpack1 == expUnpack1 && unpack2 == expUnpack2,
                    "unpack(" + s1 + "," + s2 + ") expected (" + expUnpack1 + "," + expUnpack2 + "), got (" + unpack1 + "," + unpack2 + ")");
        }
        // Both sides -1 in DP keeps legacy negative sentinel (-1 * U + -1).
        check(BMSPlayer.packScoreSeed(2, -1L, -1L) == -U - 1L,
                "packScoreSeed(2, -1, -1) preserves legacy negative sentinel");
        // 1P returns seed1 verbatim.
        check(BMSPlayer.packScoreSeed(1, 12345L, -1L) == 12345L, "packScoreSeed(1, 12345, -1) == 12345");
        check(BMSPlayer.packScoreSeed(1, -1L, -1L) == -1L, "packScoreSeed(1, -1, -1) == -1");

        // ReplayData retains -1 on manually fixed side while packScoreSeed clamps only the packed score seed!
        {
            ReplayData rd = new ReplayData();
            rd.randomoptionseed = -1L;
            rd.randomoption2seed = 27582L;
            rd.randomAlgorithm = LR2Random.ALGORITHM_LR2_MT19937;
            rd.validate();
            check(rd.randomoptionseed == -1L && rd.randomoption2seed == 27582L,
                    "ReplayData retains -1 on fixed side after validate()");
            check(BMSPlayer.packScoreSeed(2, rd.randomoptionseed, rd.randomoption2seed) == 27582L * U,
                    "packScoreSeed does not corrupt 2P seed when 1P is fixed (-1)");
        }

        // 3d) Legacy .brd (randomAlgorithm == null) vs tagged .brd ("lr2_mt19937") via libGDX Json round-trip
        //     + PatternModifier.create(..., useLr2Random) + RandomTrainerConfig.extractReplayPermutation.
        {
            Json json = new Json();
            json.setIgnoreUnknownFields(true);

            ReplayData legacy = new ReplayData();
            legacy.randomoption = optionId(Random.RANDOM);
            legacy.randomoptionseed = 12345L;
            legacy.randomAlgorithm = null;
            ReplayData legacyRt = json.fromJson(ReplayData.class, json.toJson(legacy));
            legacyRt.validate();
            check(legacyRt.randomAlgorithm == null, "legacy .brd round-trips randomAlgorithm == null");

            ReplayData blankAlgo = new ReplayData();
            blankAlgo.randomAlgorithm = "   ";
            blankAlgo.validate();
            check(blankAlgo.randomAlgorithm == null, "blank randomAlgorithm normalizes to null");

            ReplayData tagged = new ReplayData();
            tagged.randomoption = optionId(Random.RANDOM);
            tagged.randomoptionseed = 12345L;
            tagged.randomAlgorithm = LR2Random.ALGORITHM_LR2_MT19937;
            ReplayData taggedRt = json.fromJson(ReplayData.class, json.toJson(tagged));
            taggedRt.validate();
            check(LR2Random.ALGORITHM_LR2_MT19937.equals(taggedRt.randomAlgorithm),
                    "tagged .brd round-trips randomAlgorithm == lr2_mt19937");

            // Compare actual modifier output vs RandomTrainerConfig.extractReplayPermutation for both!
            PlayerConfig pc = new PlayerConfig();
            BMSModel legacyModel = makeSingleChordModel(Mode.BEAT_7K);
            PatternModifier legacyMod = PatternModifier.create(optionId(Random.RANDOM), 0, Mode.BEAT_7K, pc, false);
            legacyMod.setSeed(12345L);
            legacyMod.modify(legacyModel);
            int[] legacyActual = extract7kLaneOrder(legacyModel);
            var legacyExtracted = RandomTrainerConfig.extractReplayPermutation(legacyRt, Mode.BEAT_7K, 0);
            check(legacyExtracted != null && Arrays.equals(legacyActual, legacyExtracted.permutation()),
                    "legacy .brd uses Java Random matching PatternModifier(useLr2Random=false)");

            BMSModel lr2Model = makeSingleChordModel(Mode.BEAT_7K);
            PatternModifier lr2Mod = PatternModifier.create(optionId(Random.RANDOM), 0, Mode.BEAT_7K, pc, true);
            lr2Mod.setSeed(12345L);
            lr2Mod.modify(lr2Model);
            int[] lr2Actual = extract7kLaneOrder(lr2Model);
            var lr2Extracted = RandomTrainerConfig.extractReplayPermutation(taggedRt, Mode.BEAT_7K, 0);
            int[] expectedLr2 = LR2Random.lanePermutation(12345, 7);
            check(Arrays.equals(lr2Actual, expectedLr2),
                    "PatternModifier.create(RANDOM, ..., true) matches LR2Random(12345)");
            check(lr2Extracted != null && Arrays.equals(lr2Extracted.permutation(), expectedLr2),
                    "RandomTrainerConfig.extractReplayPermutation(tagged) matches LR2Random(12345)");
            check(!Arrays.equals(legacyActual, lr2Actual),
                    "legacy Java Random and LR2 MT19937 produce distinct 7K permutations for seed 12345");
        }

        // 3e) BMSPlayer.shouldUseLr2StaticRandom(...) matrix.
        {
            var lr2Sel = new PrimaryScoringSelection(SecondaryScoringRule.LR2, SecondaryScoringRule.LR2, "");
            var stdSel = PrimaryScoringSelection.standard();
            var courseFallback = new PrimaryScoringSelection(SecondaryScoringRule.LR2, SecondaryScoringRule.BEATORAJA, "course");
            var autoplayFallback = new PrimaryScoringSelection(SecondaryScoringRule.LR2, SecondaryScoringRule.BEATORAJA, "autoplay");

            check(BMSPlayer.shouldUseLr2StaticRandom(false, null, null, lr2Sel),
                    "LR2 live play without key-mode convert uses LR2 static RANDOM");
            check(!BMSPlayer.shouldUseLr2StaticRandom(false, null, Mode.BEAT_5K, lr2Sel),
                    "KeyModeConvert (targetMode != null) falls back to standard Java Random");
            check(!BMSPlayer.shouldUseLr2StaticRandom(false, null, null, stdSel),
                    "standard beatoraja play uses Java Random");
            check(!BMSPlayer.shouldUseLr2StaticRandom(false, null, null, courseFallback),
                    "course fallback selection uses Java Random");
            check(!BMSPlayer.shouldUseLr2StaticRandom(false, null, null, autoplayFallback),
                    "autoplay fallback selection uses Java Random");
            check(BMSPlayer.shouldUseLr2StaticRandom(true, LR2Random.ALGORITHM_LR2_MT19937, null, stdSel),
                    "same-chart retry / replay tagged lr2_mt19937 uses LR2 MT19937");
            check(!BMSPlayer.shouldUseLr2StaticRandom(true, null, null, lr2Sel),
                    "same-chart retry / legacy replay untagged (null) uses Java Random even under LR2 selection");
            // Different-chart retry resets seedRestored=false and randomAlgorithm=null -> re-evaluates live selection.
            check(BMSPlayer.shouldUseLr2StaticRandom(false, null, null, lr2Sel),
                    "different-chart retry reset under LR2 uses LR2 MT19937");
            check(!BMSPlayer.shouldUseLr2StaticRandom(false, null, null, stdSel),
                    "different-chart retry reset under standard beatoraja uses Java Random");
        }

        // 3f) Non-RANDOM options (S-RAN, H-RAN, RANDOM_EX, ROTATE, MIRROR) unaffected by useLr2Random = true.
        {
            PlayerConfig pc = new PlayerConfig();
            for (Random opt : new Random[]{Random.S_RANDOM, Random.H_RANDOM, Random.RANDOM_EX, Random.ROTATE, Random.MIRROR}) {
                BMSModel mFalse = makeMultiChordModel(Mode.BEAT_7K);
                BMSModel mTrue = makeMultiChordModel(Mode.BEAT_7K);
                PatternModifier pFalse = PatternModifier.create(optionId(opt), 0, Mode.BEAT_7K, pc, false);
                PatternModifier pTrue = PatternModifier.create(optionId(opt), 0, Mode.BEAT_7K, pc, true);
                pFalse.setSeed(12345L);
                pTrue.setSeed(12345L);
                pFalse.modify(mFalse);
                pTrue.modify(mTrue);
                check(sameNoteWavs(mFalse, mTrue),
                        "non-RANDOM option " + opt + " identical for useLr2Random=false vs true");
                if (pTrue instanceof LaneShuffleModifier.LaneRandomShuffleModifier lrm) {
                    check(!lrm.isLr2Mt19937(), opt + " must NOT set isLr2Mt19937()");
                }
            }
            // RandomTrainerConfig.extractStandardRandomPermutation also leaves RANDOM_EX on legacy RNG.
            var exStd = RandomTrainerConfig.extractStandardRandomPermutation(
                    Mode.BEAT_7K, 0, optionId(Random.RANDOM_EX), 12345L, null);
            var exTagged = RandomTrainerConfig.extractStandardRandomPermutation(
                    Mode.BEAT_7K, 0, optionId(Random.RANDOM_EX), 12345L, LR2Random.ALGORITHM_LR2_MT19937);
            check(exStd != null && exTagged != null && Arrays.equals(exStd.permutation(), exTagged.permutation()),
                    "RANDOM_EX extraction ignores lr2_mt19937 tag");
        }

        // 3g) Manual RandomTrainer (FixedLaneShuffleModifier) overrides static RANDOM independently.
        {
            int[] customPerm = {6, 5, 4, 3, 2, 1, 0};
            BMSModel fixedModel = makeSingleChordModel(Mode.BEAT_7K);
            var fixed = new FixedLaneShuffleModifier(0, false, customPerm);
            fixed.modify(fixedModel);
            check(Arrays.equals(extract7kLaneOrder(fixedModel), customPerm),
                    "FixedLaneShuffleModifier applies exact manual permutation independently of LR2 RANDOM");
            check(fixedModel.getAllTimeLines()[0].getNote(7).getWav() == 8,
                    "FixedLaneShuffleModifier(includeScratch=false) leaves scratch untouched");
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private static LaneRenderer allocateLaneRenderer(boolean enableLift, float lift, boolean enableCover, float cover) throws Exception {
        PlayConfig pc = new PlayConfig();
        pc.setEnablelift(enableLift);
        pc.setLift(lift);
        pc.setEnablelanecover(enableCover);
        pc.setLanecover(cover);
        pc.setFixhispeed(PlayConfig.FIX_HISPEED_OFF);
        LaneRenderer lr = KeyboardQueueTestSupport.allocate(LaneRenderer.class);
        KeyboardQueueTestSupport.set(lr, LaneRenderer.class, "playconfig", pc);
        return lr;
    }

    private static PlayerConfig initModeCoverLift(Mode mode, float lift, float cover) {
        PlayerConfig pc = new PlayerConfig();
        var r = new SettingsResolver(pc);
        r.set(PlaySettingKey.ENABLE_LIFT, true, SettingTier.MODE, mode, null);
        r.set(PlaySettingKey.ENABLE_LANECOVER, true, SettingTier.MODE, mode, null);
        r.set(PlaySettingKey.LIFT, lift, SettingTier.MODE, mode, null);
        r.set(PlaySettingKey.LANECOVER, cover, SettingTier.MODE, mode, null);
        return pc;
    }

    private static BMSModel makeSingleChordModel(Mode mode) {
        BMSModel model = new BMSModel();
        model.setMode(mode);
        model.setBpm(120);
        model.setSHA256("b".repeat(64));
        model.setChartInformation(new ChartInformation(Path.of("phase7g2-random.bms"),
                BMSModel.LNTYPE_LONGNOTE, new int[0]));
        TimeLine tl = new TimeLine(1.0, 2_000_000L, mode.key);
        for (int i = 0; i < mode.key; i++) {
            tl.setNote(i, new NormalNote(i + 1));
        }
        model.setAllTimeLine(new TimeLine[]{tl});
        return model;
    }

    private static BMSModel makeMultiChordModel(Mode mode) {
        BMSModel model = new BMSModel();
        model.setMode(mode);
        model.setBpm(120);
        model.setSHA256("c".repeat(64));
        model.setChartInformation(new ChartInformation(Path.of("phase7g2-multi.bms"),
                BMSModel.LNTYPE_LONGNOTE, new int[0]));
        TimeLine[] tls = new TimeLine[4];
        for (int r = 0; r < tls.length; r++) {
            tls[r] = new TimeLine(1.0 + r * 0.25, 2_000_000L + r * 500_000L, mode.key);
            for (int lane = 0; lane < mode.key; lane++) {
                tls[r].setNote(lane, new NormalNote(r * 100 + lane + 1));
            }
        }
        model.setAllTimeLine(tls);
        return model;
    }

    private static int[] extract7kLaneOrder(BMSModel model) {
        TimeLine tl = model.getAllTimeLines()[0];
        int[] order = new int[7];
        for (int lane = 0; lane < 7; lane++) {
            order[lane] = tl.getNote(lane).getWav() - 1;
        }
        return order;
    }

    private static boolean sameNoteWavs(BMSModel a, BMSModel b) {
        TimeLine[] ta = a.getAllTimeLines();
        TimeLine[] tb = b.getAllTimeLines();
        if (ta.length != tb.length) return false;
        int keys = a.getMode().key;
        for (int i = 0; i < ta.length; i++) {
            for (int lane = 0; lane < keys; lane++) {
                var na = ta[i].getNote(lane);
                var nb = tb[i].getNote(lane);
                int wa = na != null ? na.getWav() : -1;
                int wb = nb != null ? nb.getWav() : -1;
                if (wa != wb) return false;
            }
        }
        return true;
    }

    private static void checkValidPermutation(int[] perm, int n, String label) {
        check(perm.length == n, label + ": length expected " + n + ", got " + perm.length);
        boolean[] seen = new boolean[n];
        for (int v : perm) {
            check(v >= 0 && v < n && !seen[v], label + ": invalid permutation " + Arrays.toString(perm));
            seen[v] = true;
        }
    }

    private static PCM<?> makeFloatPcm(float constantValue, int frames) throws Exception {
        float[] samples = new float[frames];
        Arrays.fill(samples, constantValue);
        return makeFloatPcm(samples);
    }

    private static PCM<?> makeFloatPcm(float[] samples) throws Exception {
        Constructor<FloatPCM> ctor = FloatPCM.class.getDeclaredConstructor(int.class, int.class, int.class, int.class, float[].class);
        ctor.setAccessible(true);
        return ctor.newInstance(1, 44100, 0, samples.length, samples);
    }

    private static PCM<?> makeShortPcm(short constantValue, int frames) throws Exception {
        short[] samples = new short[frames];
        Arrays.fill(samples, constantValue);
        Constructor<ShortPCM> ctor = ShortPCM.class.getDeclaredConstructor(int.class, int.class, int.class, int.class, short[].class);
        ctor.setAccessible(true);
        return ctor.newInstance(1, 44100, 0, samples.length, samples);
    }

    private static final class MixerProxy {
        private final Constructor<?> ctor;
        private final Method put;
        private final Method replace;
        private final Method setVolume;
        private final Method isPlaying;
        private final Method stopPcm;
        private final Method stopPcmChannel;
        private final Method mix;

        MixerProxy(Class<?> cls) throws Exception {
            ctor = cls.getDeclaredConstructor(int.class, int.class);
            ctor.setAccessible(true);
            put = cls.getDeclaredMethod("put", PCM.class, int.class, float.class, float.class, boolean.class, AudioBus.class);
            put.setAccessible(true);
            replace = cls.getDeclaredMethod("replace", PCM.class, int.class, float.class, float.class, boolean.class, AudioBus.class);
            replace.setAccessible(true);
            setVolume = cls.getDeclaredMethod("setVolume", PCM.class, int.class, float.class);
            setVolume.setAccessible(true);
            isPlaying = cls.getDeclaredMethod("isPlaying", PCM.class);
            isPlaying.setAccessible(true);
            stopPcm = cls.getDeclaredMethod("stop", PCM.class);
            stopPcm.setAccessible(true);
            stopPcmChannel = cls.getDeclaredMethod("stop", PCM.class, int.class);
            stopPcmChannel.setAccessible(true);
            mix = cls.getDeclaredMethod("mix", float[].class, int.class, float.class);
            mix.setAccessible(true);
        }

        Object newInstance(int sources, int channels) throws Exception {
            return ctor.newInstance(sources, channels);
        }

        long put(Object mixer, PCM<?> pcm, int channel, float volume, float pitch, boolean loop, AudioBus bus) throws Exception {
            return (Long) put.invoke(mixer, pcm, channel, volume, pitch, loop, bus);
        }

        long replace(Object mixer, PCM<?> pcm, int channel, float volume, float pitch, boolean loop, AudioBus bus) throws Exception {
            return (Long) replace.invoke(mixer, pcm, channel, volume, pitch, loop, bus);
        }

        void setVolume(Object mixer, PCM<?> pcm, int channel, float volume) throws Exception {
            setVolume.invoke(mixer, pcm, channel, volume);
        }

        boolean isPlaying(Object mixer, PCM<?> pcm) throws Exception {
            return (Boolean) isPlaying.invoke(mixer, pcm);
        }

        void stop(Object mixer, PCM<?> pcm) throws Exception {
            stopPcm.invoke(mixer, pcm);
        }

        void stop(Object mixer, PCM<?> pcm, int channel) throws Exception {
            stopPcmChannel.invoke(mixer, pcm, channel);
        }

        void mix(Object mixer, float[] out, int frames, float globalPitch) throws Exception {
            mix.invoke(mixer, out, frames, globalPitch);
        }
    }

    private static int optionId(Random target) {
        for (int i = 0; i < Random.OPTION_GENERAL.length; i++) {
            if (Random.OPTION_GENERAL[i] == target) return i;
        }
        throw new IllegalArgumentException("Unknown OPTION_GENERAL: " + target);
    }

    private static void checkFloat(float expected, float actual, String message) {
        if (Math.abs(expected - actual) > EPS) {
            throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
