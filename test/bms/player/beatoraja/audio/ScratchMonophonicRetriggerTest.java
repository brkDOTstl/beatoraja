package bms.player.beatoraja.audio;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import com.badlogic.gdx.audio.Sound;
import com.badlogic.gdx.utils.ObjectMap;

import bms.model.BMSModel;
import bms.model.Note;
import bms.player.beatoraja.AudioConfig;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ScoreDataProperty;
import bms.player.beatoraja.SystemSoundManager;
import bms.player.beatoraja.SystemSoundManager.SoundType;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor;
import bms.player.beatoraja.ir.IRProcessSupport;
import bms.player.beatoraja.select.BarManager;
import bms.player.beatoraja.select.BarRenderer;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.song.SongResource;
import sun.misc.Unsafe;

/**
 * Headless regression tests for SCRATCH-only monophonic retrigger:
 * 1) AudioMixer.replace(pcm, -1, ..., AudioBus.SYSTEM): strictly 1 active voice across rapid
 *    retriggers (no 2x/12x amplitude stacking or clipping), restarts cleanly from frame 0 with
 *    zero silent gap (including concurrent mix vs replace), while concurrent SYSTEM/BGM/KEY voices
 *    continue uninterrupted;
 * 2) AudioDriver default playMonophonic(String, ...) and AbstractAudioDriver.playMonophonic(...)
 *    stop-before-play contract + null/missing guards;
 * 3) PortAudioDriver.playMonophonic atomic replace on AudioBus.SYSTEM + stop/null guards;
 * 4) GdxAudioDeviceDriver.playMonophonic atomic replace + convertToDeviceFormat PCM identity;
 * 5) GdxSoundDriver.playMonophonic: stop() + clearSoundInstances + play()/loop() under lock,
 *    disposed==true guard (zero Sound touches), other Sounds untouched, and diagnostics recording;
 * 6) SystemSoundManager.play(SoundType, boolean): ONLY SoundType.SCRATCH with loop==false routes to
 *    playMonophonic; SCRATCH with loop==true and ALL other 21 SoundTypes route strictly to play();
 * 7) BarRenderer.input() multi-step same-frame scroll bursts advance all steps while triggering
 *    SCRATCH strictly once per non-zero frame (and 0 times when mov==0).
 */
public final class ScratchMonophonicRetriggerTest {

    private static final int RATE = 48_000;

    private ScratchMonophonicRetriggerTest() {
    }

    public static void main(String[] args) throws Exception {
        testAudioMixerSystemBusMonophonicReplaceAndConcurrentGapFree();
        testAudioDriverDefaultAndAbstractAudioDriverPlayMonophonic();
        testPortAudioDriverPlayMonophonicAtomicReplace();
        testGdxAudioDeviceDriverPlayMonophonicAtomicReplaceAndConversion();
        testGdxSoundDriverPlayMonophonicBothPathsAndDisposedGuard();
        testSystemSoundManagerRoutesOnlyNonLoopScratchToPlayMonophonic();
        testBarRendererMultiStepBurstCoalescesScratchToOncePerFrame();
        System.out.println("ScratchMonophonicRetriggerTest passed "
                + "(AudioMixer/PortAudio/GdxAudioDevice/GdxSound playMonophonic, SystemSoundManager SCRATCH-only routing, BarRenderer burst coalescing)");
    }

    private static void testAudioMixerSystemBusMonophonicReplaceAndConcurrentGapFree() throws Exception {
        FloatPCM selectBgm = constantStereoPcm(4096, 0.40f);
        FloatPCM keyVoice = constantStereoPcm(4096, 0.05f);
        FloatPCM scratchRamp = rampStereoPcm(1024, 0.50f, -0.0004f);

        // 1) Deterministic rapid retrigger: strictly 1 active scratch voice, restarts from frame 0,
        //    zero clipping (<1.0f), and BGM + KEY voices untouched.
        AudioMixer mixer = new AudioMixer(32, 2);
        try {
            mixer.put(selectBgm, -1, 1.0f, 1.0f, true, AudioBus.SYSTEM);
            mixer.put(keyVoice, 1, 1.0f, 1.0f, true, AudioBus.KEY);

            float[] out = new float[128 * 2];
            for (int tick = 0; tick < 20; tick++) {
                long slotId = mixer.replace(scratchRamp, -1, 1.0f, 1.0f, false, AudioBus.SYSTEM);
                check(slotId >= 0, "replace must return valid slot id, got " + slotId);
                check(countActiveVoices(mixer, scratchRamp) == 1,
                        "scratch must keep strictly 1 active voice on tick " + tick);
                check(countActiveVoices(mixer, selectBgm) == 1,
                        "SELECT BGM must remain active and untouched on tick " + tick);
                check(countActiveVoices(mixer, keyVoice) == 1,
                        "KEY voice must remain active and untouched on tick " + tick);

                mixer.mix(out, 128, 1.0f, RATE);
                // Frame 0 right after retrigger MUST be BGM(0.40) + KEY(0.05) + scratch[0](0.50) = 0.95
                check(Math.abs(out[0] - 0.95f) < 1e-5f && Math.abs(out[1] - 0.95f) < 1e-5f,
                        "retrigger must restart scratch at frame 0 without stacking, got L=" + out[0] + " R=" + out[1]);
                for (float s : out) {
                    check(Math.abs(s) < 1.0f, "monophonic scratch + BGM must not clip, got " + s);
                }
            }
        } finally {
            mixer.close();
        }

        // 2) Concurrent AudioMixer.mix() vs AudioMixer.replace(scratch, -1, ..., AudioBus.SYSTEM):
        //    zero silent notch (never drops to 0.40f) and zero double-voice overlap (never spikes to 1.40f)
        FloatPCM constantScratch = constantStereoPcm(4096, 0.50f);
        AudioMixer concurrentMixer = new AudioMixer(32, 2);
        try {
            concurrentMixer.put(selectBgm, -1, 1.0f, 1.0f, true, AudioBus.SYSTEM);
            concurrentMixer.replace(constantScratch, -1, 1.0f, 1.0f, true, AudioBus.SYSTEM);

            AtomicBoolean done = new AtomicBoolean(false);
            AtomicReference<Throwable> failure = new AtomicReference<>();
            CountDownLatch startGate = new CountDownLatch(1);

            Thread retriggerer = new Thread(() -> {
                try {
                    startGate.await(2, TimeUnit.SECONDS);
                    for (int i = 0; i < 2000; i++) {
                        concurrentMixer.replace(constantScratch, -1, 1.0f, 1.0f, true, AudioBus.SYSTEM);
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                } finally {
                    done.set(true);
                }
            }, "scratch-retrigger-stress");

            Thread reader = new Thread(() -> {
                try {
                    startGate.await(2, TimeUnit.SECONDS);
                    float[] buf = new float[256 * 2];
                    while (!done.get()) {
                        concurrentMixer.mix(buf, 256, 1.0f, RATE);
                        for (int i = 0; i < buf.length; i++) {
                            if (Math.abs(buf[i] - 0.90f) > 1e-4f) {
                                throw new AssertionError("Silent gap or double-voice overlap detected: sample="
                                        + buf[i] + " (expected 0.90)");
                            }
                        }
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            }, "scratch-mix-stress");

            retriggerer.start();
            reader.start();
            startGate.countDown();
            retriggerer.join(10_000);
            reader.join(10_000);
            check(!retriggerer.isAlive() && !reader.isAlive(), "concurrent stress threads must complete");
            check(failure.get() == null, "concurrent replace/mix failure: " + failure.get());
            check(countActiveVoices(concurrentMixer, constantScratch) == 1 && countActiveVoices(concurrentMixer, selectBgm) == 1,
                    "post-stress active voice counts must remain 1 scratch + 1 BGM");
        } finally {
            concurrentMixer.close();
        }
    }

    private static void testAudioDriverDefaultAndAbstractAudioDriverPlayMonophonic() throws Exception {
        // 1) AudioDriver default method calls stop(path) then play(path, volume, loop)
        List<String> ifaceCalls = new ArrayList<>();
        AudioDriver defaultDriver = new RecordingAudioDriver(ifaceCalls, false);
        defaultDriver.playMonophonic("dummy/scratch.wav", 0.7f, false);
        check(ifaceCalls.equals(List.of("stop:dummy/scratch.wav", "play:dummy/scratch.wav:0.7:false")),
                "AudioDriver.playMonophonic default must call stop(path) then play(path): " + ifaceCalls);

        // 2) AbstractAudioDriver.playMonophonic(String, ...) resolves via getSound and stops before play
        List<String> abstractCalls = new ArrayList<>();
        record FakeSound(String name) {}
        AbstractAudioDriver<FakeSound> abstractDriver = new AbstractAudioDriver<>(16) {
            @Override protected FakeSound getKeySound(Path p) {
                return p.toString().contains("missing") ? null : new FakeSound(p.getFileName().toString());
            }
            @Override protected FakeSound getKeySound(SongResource resource) { return null; }
            @Override protected FakeSound getKeySound(PCM pcm) { return null; }
            @Override protected void disposeKeySound(FakeSound pcm) {}
            @Override protected void play(FakeSound id, int channel, float volume, float pitch, AudioBus bus) {}
            @Override protected void play(AudioElement<FakeSound> id, float volume, boolean loop) {
                abstractCalls.add("play:" + id.audio.name() + ":" + volume + ":" + loop);
            }
            @Override protected void setVolume(AudioElement<FakeSound> id, float volume) {}
            @Override protected boolean isPlaying(FakeSound id) { return false; }
            @Override protected void stop(FakeSound id) {
                abstractCalls.add("stop:" + id.name());
            }
            @Override protected void stop(FakeSound id, int channel) {}
            @Override protected void setVolume(FakeSound id, int channel, float volume) {}
        };
        // Pre-seed soundmap so getSound(path) does not require a file on disk
        @SuppressWarnings("unchecked")
        ObjectMap<String, AbstractAudioDriver.AudioElement<FakeSound>> soundMap =
                readFieldUnchecked(abstractDriver, AbstractAudioDriver.class, "soundmap");
        AbstractAudioDriver.AudioElement<FakeSound> scratchElem =
                new AbstractAudioDriver.AudioElement<>(new FakeSound("scratch.wav"));
        soundMap.put("dummy/scratch.wav", scratchElem);

        abstractDriver.playMonophonic("dummy/scratch.wav", 0.6f, false);
        check(abstractCalls.equals(List.of("stop:scratch.wav", "play:scratch.wav:0.6:false")),
                "AbstractAudioDriver.playMonophonic must stop(id.audio) then play(id): " + abstractCalls);

        abstractCalls.clear();
        abstractDriver.playMonophonic((String) null, 0.6f, false);
        abstractDriver.playMonophonic("", 0.6f, false);
        abstractDriver.playMonophonic("nonexistent/missing.wav", 0.6f, false);
        abstractDriver.playMonophonic((AbstractAudioDriver.AudioElement<FakeSound>) null, 0.6f, false);
        abstractDriver.playMonophonic(new AbstractAudioDriver.AudioElement<FakeSound>(null), 0.6f, false);
        check(abstractCalls.isEmpty(), "null/blank/missing paths and null AudioElements must be no-ops: " + abstractCalls);
    }

    private static void testPortAudioDriverPlayMonophonicAtomicReplace() throws Exception {
        PortAudioDriver driver = allocate(PortAudioDriver.class);
        AudioMixer mixer = new AudioMixer(32, 2);
        try {
            setField(driver, PortAudioDriver.class, "inputs", mixer);
            setField(driver, PortAudioDriver.class, "stop", false);

            FloatPCM bgmPcm = constantStereoPcm(4096, 0.40f);
            FloatPCM scratchPcm = constantStereoPcm(4096, 0.50f);
            mixer.put(bgmPcm, -1, 1.0f, 1.0f, true, AudioBus.SYSTEM);

            AbstractAudioDriver.AudioElement<PCM> elem = new AbstractAudioDriver.AudioElement<>(scratchPcm);

            for (int i = 0; i < 12; i++) {
                driver.playMonophonic(elem, 1.0f, false);
                check(elem.id >= 0, "PortAudioDriver.playMonophonic must assign valid slot id");
            }
            check(countActiveVoices(mixer, scratchPcm) == 1,
                    "PortAudioDriver.playMonophonic x12 must keep strictly 1 active scratch voice, got "
                            + countActiveVoices(mixer, scratchPcm));
            check(countActiveVoices(mixer, bgmPcm) == 1,
                    "PortAudioDriver.playMonophonic must leave SELECT BGM untouched");

            float[] out = new float[64 * 2];
            mixer.mix(out, 64, 1.0f, RATE);
            check(Math.abs(out[0] - 0.90f) < 1e-5f,
                    "PortAudioDriver mixed output must be 0.40+0.50=0.90 (never 12x stacked), got " + out[0]);

            // stop==true and null guards
            setField(driver, PortAudioDriver.class, "stop", true);
            long prevId = elem.id;
            driver.playMonophonic(elem, 0.2f, false);
            check(elem.id == prevId, "stop==true must be a no-op");
            driver.playMonophonic((AbstractAudioDriver.AudioElement<PCM>) null, 1.0f, false);
            driver.playMonophonic(new AbstractAudioDriver.AudioElement<PCM>(null), 1.0f, false);
        } finally {
            mixer.close();
        }
    }

    private static void testGdxAudioDeviceDriverPlayMonophonicAtomicReplaceAndConversion() throws Exception {
        GdxAudioDeviceDriver driver = allocate(GdxAudioDeviceDriver.class);
        AudioMixer mixer = new AudioMixer(32, 2);
        try {
            setField(driver, GdxAudioDeviceDriver.class, "inputs", mixer);
            setField(driver, GdxAudioDeviceDriver.class, "stop", false);
            setField(driver, AbstractAudioDriver.class, "sampleRate", RATE);
            setField(driver, AbstractAudioDriver.class, "channels", 2);

            FloatPCM bgmPcm = constantStereoPcm(4096, 0.40f);
            FloatPCM scratchStereo48k = constantStereoPcm(4096, 0.50f);
            mixer.put(bgmPcm, -1, 1.0f, 1.0f, true, AudioBus.SYSTEM);

            // Case 1: device-matching 48kHz stereo PCM
            AbstractAudioDriver.AudioElement<PCM> elem = new AbstractAudioDriver.AudioElement<>(scratchStereo48k);
            for (int i = 0; i < 12; i++) {
                driver.playMonophonic(elem, 1.0f, false);
                check(elem.id >= 0, "GdxAudioDeviceDriver.playMonophonic must assign valid slot id");
            }
            check(countActiveVoices(mixer, scratchStereo48k) == 1,
                    "GdxAudioDeviceDriver.playMonophonic x12 must keep strictly 1 active voice");
            check(countActiveVoices(mixer, bgmPcm) == 1,
                    "GdxAudioDeviceDriver.playMonophonic must leave SELECT BGM untouched");

            float[] out = new float[64 * 2];
            mixer.mix(out, 64, 1.0f, RATE);
            check(Math.abs(out[0] - 0.90f) < 1e-5f,
                    "GdxAudioDeviceDriver mixed output must be 0.90 (no stacking), got " + out[0]);

            // Case 2: non-matching 24kHz mono PCM converted once via getKeySound(PCM) -> identity preserved
            float[] monoSamples = new float[512];
            Arrays.fill(monoSamples, 0.25f);
            FloatPCM rawMono24k = new FloatPCM(1, 24_000, 0, monoSamples.length, monoSamples);
            PCM converted = driver.getKeySound(rawMono24k);
            check(converted != null && converted.channels == 2 && converted.sampleRate == RATE,
                    "getKeySound(PCM) must convert to device format 48kHz stereo");
            AbstractAudioDriver.AudioElement<PCM> convertedElem = new AbstractAudioDriver.AudioElement<>(converted);
            for (int i = 0; i < 8; i++) {
                driver.playMonophonic(convertedElem, 1.0f, false);
            }
            check(countActiveVoices(mixer, converted) == 1,
                    "converted PCM must retain identity so inputs.replace keeps strictly 1 active voice");

            // stop==true and null guards
            setField(driver, GdxAudioDeviceDriver.class, "stop", true);
            long prevId = convertedElem.id;
            driver.playMonophonic(convertedElem, 0.2f, false);
            check(convertedElem.id == prevId, "stop==true must be a no-op");
            driver.playMonophonic((AbstractAudioDriver.AudioElement<PCM>) null, 1.0f, false);
            driver.playMonophonic(new AbstractAudioDriver.AudioElement<PCM>(null), 1.0f, false);
        } finally {
            mixer.close();
        }
    }

    private static void testGdxSoundDriverPlayMonophonicBothPathsAndDisposedGuard() throws Exception {
        // Part A: default non-soundthread path
        GdxSoundDriver driver = allocate(GdxSoundDriver.class);
        AudioDiagnostics diag = new AudioDiagnostics("gdx-sound-mono", RATE, 256, 60_000);
        try {
            Class<?> soundInstanceClass = Class.forName("bms.player.beatoraja.audio.GdxSoundDriver$SoundInstance");
            Constructor<?> siCtor = soundInstanceClass.getDeclaredConstructor();
            siCtor.setAccessible(true);
            Object soundsArr = Array.newInstance(soundInstanceClass, 8);
            for (int i = 0; i < 8; i++) {
                Array.set(soundsArr, i, siCtor.newInstance());
            }

            setField(driver, GdxSoundDriver.class, "lock", new Object());
            setField(driver, GdxSoundDriver.class, "sounds", soundsArr);
            setField(driver, GdxSoundDriver.class, "diagnostics", diag);
            setField(driver, GdxSoundDriver.class, "disposed", false);
            setField(driver, GdxSoundDriver.class, "soundthread", false);

            List<String> scratchCalls = new ArrayList<>();
            List<String> otherCalls = new ArrayList<>();
            AtomicLong nextId = new AtomicLong(100);
            Sound scratchSound = recordingSound(scratchCalls, nextId);
            Sound otherSound = recordingSound(otherCalls, nextId);

            // Seed sounds[0] with scratch and sounds[1] with other to verify clearSoundInstances targets only scratch
            Object si0 = Array.get(soundsArr, 0);
            setField(si0, soundInstanceClass, "sound", scratchSound);
            setField(si0, soundInstanceClass, "id", 7L);
            setField(si0, soundInstanceClass, "channel", 0);

            Object si1 = Array.get(soundsArr, 1);
            setField(si1, soundInstanceClass, "sound", otherSound);
            setField(si1, soundInstanceClass, "id", 8L);
            setField(si1, soundInstanceClass, "channel", 0);

            AbstractAudioDriver.AudioElement<Sound> elem = new AbstractAudioDriver.AudioElement<>(scratchSound);

            // Non-looping playMonophonic
            driver.playMonophonic(elem, 0.75f, false);
            check(scratchCalls.equals(List.of("stop()", "play(0.75)")),
                    "GdxSoundDriver.playMonophonic(loop=false) must call stop() then play(vol): " + scratchCalls);
            check(elem.id == 101L, "elem.id must capture returned Sound play id, got " + elem.id);
            check(readFieldUnchecked(si0, soundInstanceClass, "sound") == null,
                    "clearSoundInstances must clear matching scratch SoundInstance");
            check(readFieldUnchecked(si1, soundInstanceClass, "sound") == otherSound && otherCalls.isEmpty(),
                    "other SoundInstance and Sound must remain completely untouched");
            check(diag.snapshot().playAttempts() == 1L && diag.snapshot().playExceptions() == 0L,
                    "diagnostics must record monophonic play attempt: " + diag.snapshot());

            // Looping playMonophonic
            scratchCalls.clear();
            driver.playMonophonic(elem, 0.5f, true);
            check(scratchCalls.equals(List.of("stop()", "loop(0.5)")),
                    "GdxSoundDriver.playMonophonic(loop=true) must call stop() then loop(vol): " + scratchCalls);
            check(elem.id == 102L, "elem.id must capture returned Sound loop id, got " + elem.id);

            // disposed == true guard: must NOT touch Sound at all
            scratchCalls.clear();
            setField(driver, GdxSoundDriver.class, "disposed", true);
            driver.playMonophonic(elem, 0.75f, false);
            check(scratchCalls.isEmpty(), "disposed GdxSoundDriver must not touch Sound: " + scratchCalls);

            // null guards
            driver.playMonophonic((AbstractAudioDriver.AudioElement<Sound>) null, 0.5f, false);
            driver.playMonophonic(new AbstractAudioDriver.AudioElement<Sound>(null), 0.5f, false);
        } finally {
            diag.close();
        }
    }

    private static void testSystemSoundManagerRoutesOnlyNonLoopScratchToPlayMonophonic() throws Exception {
        List<String> calls = new ArrayList<>();
        AudioDriver recordingDriver = new RecordingAudioDriver(calls, true);

        Config config = new Config();
        AudioConfig audioConfig = new AudioConfig();
        audioConfig.setSystemvolume(0.65f);
        config.setAudioConfig(audioConfig);

        MainController main = allocate(MainController.class);
        setField(main, MainController.class, "config", config);
        setField(main, MainController.class, "audio", recordingDriver);

        SystemSoundManager manager = allocate(SystemSoundManager.class);
        setField(manager, SystemSoundManager.class, "main", main);
        ObjectMap<SoundType, String> soundmap = new ObjectMap<>();
        for (SoundType type : SoundType.values()) {
            soundmap.put(type, "dummy/" + type.path);
        }
        setField(manager, SystemSoundManager.class, "soundmap", soundmap);

        // 1) SoundType.SCRATCH with loop == false -> MUST route to playMonophonic
        manager.play(SoundType.SCRATCH, false);
        check(calls.equals(List.of("playMonophonic:dummy/scratch.wav:0.65:false")),
                "SCRATCH (loop=false) must route strictly to playMonophonic: " + calls);

        // 2) SoundType.SCRATCH with loop == true -> MUST route to play (not playMonophonic)
        calls.clear();
        manager.play(SoundType.SCRATCH, true);
        check(calls.equals(List.of("play:dummy/scratch.wav:0.65:true")),
                "SCRATCH (loop=true) must stay on play(): " + calls);

        // 3) ALL other 21 SoundTypes (for both loop=false and loop=true) -> MUST route strictly to play()
        int nonScratchChecked = 0;
        for (SoundType type : SoundType.values()) {
            if (type == SoundType.SCRATCH) continue;
            nonScratchChecked++;
            for (boolean loop : new boolean[]{false, true}) {
                calls.clear();
                manager.play(type, loop);
                String expected = "play:dummy/" + type.path + ":0.65:" + loop;
                check(calls.equals(List.of(expected)),
                        type + " (loop=" + loop + ") must route strictly to play(), got " + calls);
            }
        }
        check(nonScratchChecked == SoundType.values().length - 1 && nonScratchChecked == 21,
                "expected to check all 21 non-SCRATCH SoundTypes, checked " + nonScratchChecked);
    }

    private static void testBarRendererMultiStepBurstCoalescesScratchToOncePerFrame() throws Exception {
        List<String> calls = new ArrayList<>();
        AudioDriver recordingDriver = new RecordingAudioDriver(calls, true);

        Config config = new Config();
        AudioConfig audioConfig = new AudioConfig();
        audioConfig.setSystemvolume(0.5f);
        config.setAudioConfig(audioConfig);

        MainController main = allocate(MainController.class);
        setField(main, MainController.class, "config", config);
        setField(main, MainController.class, "audio", recordingDriver);

        SystemSoundManager soundManager = allocate(SystemSoundManager.class);
        setField(soundManager, SystemSoundManager.class, "main", main);
        ObjectMap<SoundType, String> soundmap = new ObjectMap<>();
        soundmap.put(SoundType.SCRATCH, "dummy/scratch.wav");
        setField(soundManager, SystemSoundManager.class, "soundmap", soundmap);
        setField(main, MainController.class, "sound", soundManager);

        KeyBoardInputProcesseor kb = allocate(KeyBoardInputProcesseor.class);
        setField(kb, KeyBoardInputProcesseor.class, "keystate", new boolean[256]);
        BMSPlayerInputProcessor input = allocate(BMSPlayerInputProcessor.class);
        setField(input, BMSPlayerInputProcessor.class, "kbinput", kb);
        setField(input, BMSPlayerInputProcessor.class, "keystate", new boolean[256]);
        setField(input, BMSPlayerInputProcessor.class, "isAnalog", new boolean[256]);
        setField(main, MainController.class, "input", input);

        PlayerConfig playerConfig = allocate(PlayerConfig.class);
        PlayerResource resource = allocate(PlayerResource.class);
        setField(resource, PlayerResource.class, "pconfig", playerConfig);

        MusicSelector selector = allocate(MusicSelector.class);
        setField(selector, MainState.class, "main", main);
        setField(selector, MainState.class, "resource", resource);
        setField(selector, MainState.class, "score", new ScoreDataProperty());

        BarManager barManager = allocate(BarManager.class);
        Bar[] dummyBars = new Bar[10];
        for (int i = 0; i < dummyBars.length; i++) {
            final int idx = i;
            dummyBars[i] = new Bar() {
                @Override public String getTitle() { return "Bar-" + idx; }
                @Override public int getLamp(boolean isPlayer) { return 0; }
            };
        }
        setField(barManager, BarManager.class, "select", selector);
        setField(barManager, BarManager.class, "currentsongs", dummyBars);
        setField(barManager, BarManager.class, "selectedindex", 0);

        BarRenderer renderer = allocate(BarRenderer.class);
        setField(renderer, BarRenderer.class, "select", selector);
        setField(renderer, BarRenderer.class, "manager", barManager);
        setField(renderer, BarRenderer.class, "durationlow", 300);
        setField(renderer, BarRenderer.class, "durationhigh", 50);
        setField(renderer, BarRenderer.class, "analogTicksPerScroll", 1);

        // 1) Multi-step forward burst: scrollY = +4 -> mov = +4 -> advances 4 bars, plays SCRATCH ONCE via playMonophonic
        setField(input, BMSPlayerInputProcessor.class, "scrollY", 4.0f);
        renderer.input();
        int idxAfterForward = readFieldUnchecked(barManager, BarManager.class, "selectedindex");
        check(idxAfterForward == 4, "forward burst mov=+4 must advance selectedindex to 4, got " + idxAfterForward);
        check(calls.equals(List.of("playMonophonic:dummy/scratch.wav:0.5:false")),
                "forward burst mov=+4 must trigger SCRATCH strictly once via playMonophonic: " + calls);

        // 2) Multi-step backward burst: scrollY = -3 -> mov = -3 -> moves 4 -> 1, plays SCRATCH ONCE
        calls.clear();
        setField(input, BMSPlayerInputProcessor.class, "scrollY", -3.0f);
        renderer.input();
        int idxAfterBack = readFieldUnchecked(barManager, BarManager.class, "selectedindex");
        check(idxAfterBack == 1, "backward burst mov=-3 must move selectedindex 4->1, got " + idxAfterBack);
        check(calls.equals(List.of("playMonophonic:dummy/scratch.wav:0.5:false")),
                "backward burst mov=-3 must trigger SCRATCH strictly once via playMonophonic: " + calls);

        // 3) Zero movement frame: scrollY = 0 -> 0 SCRATCH calls
        calls.clear();
        setField(input, BMSPlayerInputProcessor.class, "scrollY", 0.0f);
        renderer.input();
        check(calls.isEmpty(), "zero-movement frame must not trigger SCRATCH: " + calls);
    }

    private static int countActiveVoices(AudioMixer mixer, PCM target) throws Exception {
        Object inputsArr = readFieldUnchecked(mixer, AudioMixer.class, "inputs");
        int len = Array.getLength(inputsArr);
        Class<?> inputClass = inputsArr.getClass().getComponentType();
        Field pcmField = inputClass.getDeclaredField("pcm");
        Field posField = inputClass.getDeclaredField("pos");
        pcmField.setAccessible(true);
        posField.setAccessible(true);
        int count = 0;
        for (int i = 0; i < len; i++) {
            Object elem = Array.get(inputsArr, i);
            if (elem != null && posField.getInt(elem) != -1 && pcmField.get(elem) == target) {
                count++;
            }
        }
        return count;
    }

    private static FloatPCM constantStereoPcm(int frames, float value) {
        float[] samples = new float[frames * 2];
        Arrays.fill(samples, value);
        return new FloatPCM(2, RATE, 0, samples.length, samples);
    }

    private static FloatPCM rampStereoPcm(int frames, float start, float step) {
        float[] samples = new float[frames * 2];
        for (int f = 0; f < frames; f++) {
            float v = start + f * step;
            samples[f * 2] = v;
            samples[f * 2 + 1] = v;
        }
        return new FloatPCM(2, RATE, 0, samples.length, samples);
    }

    private static Sound recordingSound(List<String> calls, AtomicLong nextId) {
        return (Sound) Proxy.newProxyInstance(
                Sound.class.getClassLoader(),
                new Class<?>[]{Sound.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("stop".equals(name)) {
                        if (args == null || args.length == 0) {
                            calls.add("stop()");
                        } else {
                            calls.add("stop(" + args[0] + ")");
                        }
                        return null;
                    }
                    if ("play".equals(name)) {
                        calls.add("play(" + (args != null && args.length > 0 ? args[0] : "") + ")");
                        return nextId.incrementAndGet();
                    }
                    if ("loop".equals(name)) {
                        calls.add("loop(" + (args != null && args.length > 0 ? args[0] : "") + ")");
                        return nextId.incrementAndGet();
                    }
                    if ("toString".equals(name)) {
                        return "RecordingSound";
                    }
                    if ("hashCode".equals(name)) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(name)) {
                        return proxy == args[0];
                    }
                    return null;
                });
    }

    private static final class RecordingAudioDriver implements AudioDriver {
        private final List<String> calls;
        private final boolean overridePlayMonophonic;

        RecordingAudioDriver(List<String> calls, boolean overridePlayMonophonic) {
            this.calls = calls;
            this.overridePlayMonophonic = overridePlayMonophonic;
        }

        @Override public void play(String path, float volume, boolean loop) {
            calls.add("play:" + path + ":" + volume + ":" + loop);
        }

        @Override public void play(SongResource resource, float volume, boolean loop) {}

        @Override public void playMonophonic(String path, float volume, boolean loop) {
            if (overridePlayMonophonic) {
                calls.add("playMonophonic:" + path + ":" + volume + ":" + loop);
            } else {
                AudioDriver.super.playMonophonic(path, volume, loop);
            }
        }

        @Override public void setVolume(String path, float volume) {}
        @Override public void setVolume(SongResource resource, float volume) {}
        @Override public boolean isPlaying(String path) { return false; }
        @Override public boolean isPlaying(SongResource resource) { return false; }
        @Override public void stop(String path) { calls.add("stop:" + path); }
        @Override public void stop(SongResource resource) {}
        @Override public void dispose(String path) {}
        @Override public void dispose(SongResource resource) {}
        @Override public void setModel(BMSModel model, float stretchRate) {}
        @Override public void setAdditionalKeySound(int judge, boolean fast, String path) {}
        @Override public void abort() {}
        @Override public float getProgress() { return 0; }
        @Override public void play(Note n, float volume, int pitch) {}
        @Override public void play(int judge, boolean fast) {}
        @Override public void stop(Note n) {}
        @Override public void setVolume(Note n, float volume) {}
        @Override public void setGlobalPitch(float pitch) {}
        @Override public float getGlobalPitch() { return 1.0f; }
        @Override public void disposeOld() {}
        @Override public void dispose() {}
    }

    @SuppressWarnings("unchecked")
    private static <T> T allocate(Class<T> type) throws Exception {
        Field theUnsafe = Unsafe.class.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        return (T) ((Unsafe) theUnsafe.get(null)).allocateInstance(type);
    }

    private static void setField(Object target, Class<?> owner, String name, Object value) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    @SuppressWarnings("unchecked")
    private static <T> T readFieldUnchecked(Object target, Class<?> owner, String name) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(target);
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
