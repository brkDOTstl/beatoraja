package bms.player.beatoraja.play;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.utils.Json;
import com.badlogic.gdx.utils.JsonWriter.OutputType;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.ClearType;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.CourseData;
import bms.player.beatoraja.CourseData.CourseDataConstraint;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.MessageRenderer;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayDataAccessor.ScoreAttempt;
import bms.player.beatoraja.PlayDataAccessor.ScoreOutcome;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.BMSResource;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.input.KeyInputLog;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.pattern.KeyModeConvert;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.BarManager;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.GradeBar;
import bms.player.beatoraja.select.bar.SongBar;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.song.SongResource;

/**
 * Stage 1 regression: Pulsus / raindrop / Bemuse / Angolmois scoring rules are physically removed while
 * BEATORAJA and LR2 survive, and legacy configs, databases, replays and LR2 score files stay safe.
 */
public final class Stage1ScoringRuleRemovalAndLegacyCompatTest {
    private static final String[] REMOVED_IDS = {"pulsus", "angolmois", "raindrop", "bemuse", "custom_removed"};
    private static final Pattern REMOVED_NAME = Pattern.compile("(?i)pulsus|raindrop|bemuse|angolmois");
    private static final String HASH = "1".repeat(64);
    private static final String HASH2 = "2".repeat(64);

    private static final List<AutoCloseable> OPEN = new ArrayList<>();

    private Stage1ScoringRuleRemovalAndLegacyCompatTest() { }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("stage1-scoring-removal-");
        try {
            ruleRemovalInvariants();
            legacyPlayerConfig(Files.createDirectory(root.resolve("config")));
            replayClassification();
            removedRuleReplayEndToEnd(Files.createDirectory(root.resolve("replay")));
            bmsPlayerDefensiveGuard();
            legacyScoreLogRowsDoNotCrash(Files.createDirectory(root.resolve("legacy-log")));
            lr2LegacyOnly(Files.createDirectory(root.resolve("lr2-a")));
            lr2Coexistence(Files.createDirectory(root.resolve("lr2-b")));
            lr2InterruptedMigration(Files.createDirectory(root.resolve("lr2-c")));
            lr2DoubleLaunch(Files.createDirectory(root.resolve("lr2-d")));
        } finally {
            closeTracked();
            deleteTree(root);
        }
        System.out.println("Stage1ScoringRuleRemovalAndLegacyCompatTest passed (rule removal, legacy config pruning, "
                + "removed-rule replay rejection e2e + BMSPlayer guard, LR2 legacy migration a/b/c/d, clean temp deletion)");
    }

    // ---------------------------------------------------------------------------------------------
    // 1. Rule removal invariants
    // ---------------------------------------------------------------------------------------------
    private static void ruleRemovalInvariants() throws Exception {
        Set<String> secondary = new TreeSet<>();
        for (var rule : SecondaryScoringRule.values()) secondary.add(rule.name());
        check(secondary.equals(Set.of("LR2", "BEATORAJA")), "SecondaryScoringRule must be exactly {LR2, BEATORAJA}: " + secondary);
        check(SecondaryScoringRule.byId("lr2") == SecondaryScoringRule.LR2
                && SecondaryScoringRule.byId("beatoraja") == SecondaryScoringRule.BEATORAJA, "Surviving ids resolve");
        for (String id : REMOVED_IDS) check(SecondaryScoringRule.byId(id) == null, "Removed id must not resolve: " + id);
        check(SecondaryScoringRule.LR2.supportsGaugeGraph(AbstractGrooveGauge.NORMAL), "LR2 gauge graph");
        check(SecondaryScoringRule.BEATORAJA.supportsGaugeGraph(AbstractGrooveGauge.NORMAL), "BEATORAJA gauge graph");

        Set<String> rules = new TreeSet<>();
        for (var rule : BMSPlayerRule.values()) rules.add(rule.name());
        check(rules.equals(Set.of("Beatoraja_5", "Beatoraja_7", "Beatoraja_9", "Beatoraja_24", "Beatoraja_Other",
                "LunaticRave2", "Default")), "BMSPlayerRule constants: " + rules);

        for (Class<?> type : List.of(SecondaryScoringRule.class, BMSPlayerRule.class, JudgeProperty.class,
                GaugeProperty.class, GaugeProperty.GaugeElementProperty.class)) {
            for (Object constant : type.getEnumConstants()) {
                check(!REMOVED_NAME.matcher(constant.toString()).find() && !REMOVED_NAME.matcher(((Enum<?>) constant).name()).find(),
                        type.getSimpleName() + " still has a removed-rule constant: " + constant);
            }
        }
        for (String removed : List.of("AngolmoisChart", "AngolmoisEngine", "AngolmoisGrooveGauge", "AngolmoisJudgeManager",
                "AngolmoisSecondary", "PulsusGrooveGauge", "PulsusNoteRules")) {
            try {
                Class.forName("bms.player.beatoraja.play." + removed);
                throw new AssertionError("Removed class is still present: " + removed);
            } catch (ClassNotFoundException expected) {
                // physically removed
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 2. Legacy config_player.json
    // ---------------------------------------------------------------------------------------------
    private static final String LEGACY_CONFIG = """
            {
              "id": "p1",
              "name": "legacy",
              "unknownFutureField": 123,
              "primaryScoringRuleIds": {"BEAT_7K": "pulsus", "BEAT_14K": "lr2", "POPN_9K": "angolmois",
                                         "BEAT_5K": "raindrop", "BEAT_10K": "bemuse"},
              "secondaryScoringRuleIds": ["pulsus", "raindrop", "bemuse", "angolmois", "lr2"]
            }
            """;

    private static void legacyPlayerConfig(Path playersDir) throws Exception {
        // (a) The libGDX Json used by Config/PlayerConfig readers (ignoreUnknownFields=true).
        var json = new Json();
        json.setIgnoreUnknownFields(true);
        PlayerConfig direct = json.fromJson(PlayerConfig.class, LEGACY_CONFIG);
        direct.validate();
        assertLegacyConfigPruned(direct, "Json + validate()");

        // (b) The real file path: PlayerConfig.readPlayerConfig calls validate() itself.
        Path profile = Files.createDirectories(playersDir.resolve("p1"));
        Files.writeString(profile.resolve("config_player.json"), LEGACY_CONFIG, StandardCharsets.UTF_8);
        PlayerConfig loaded = PlayerConfig.readPlayerConfig(playersDir.toString(), "p1");
        check(loaded != null, "legacy config must load");
        assertLegacyConfigPruned(loaded, "readPlayerConfig");

        // (c) Removed ids are purged from the file at the next save.
        check(PlayerConfig.writeWithResult(playersDir.toString(), loaded), "config can be saved");
        String saved = Files.readString(profile.resolve("config_player.json"), StandardCharsets.UTF_8);
        check(!REMOVED_NAME.matcher(saved).find(), "saved config must not contain removed rule ids");
        PlayerConfig reloaded = PlayerConfig.readPlayerConfig(playersDir.toString(), "p1");
        assertLegacyConfigPruned(reloaded, "round trip");
    }

    @SuppressWarnings("unchecked")
    private static void assertLegacyConfigPruned(PlayerConfig config, String label) throws Exception {
        check(Arrays.equals(config.getSecondaryScoringRuleIds(), new String[]{"lr2"}),
                label + ": secondary ids must be only lr2: " + Arrays.toString(config.getSecondaryScoringRuleIds()));
        check(config.isLr2Mode() && config.isSyncScoring(), label + ": legacy BEAT_14K=lr2 migrates to global lr2Mode=true, syncScoring=true");
        check(config.getPrimaryScoringRule(Mode.BEAT_14K) == SecondaryScoringRule.LR2, label + ": BEAT_14K keeps lr2");
        for (Mode mode : List.of(Mode.BEAT_7K, Mode.POPN_9K, Mode.BEAT_5K, Mode.BEAT_10K)) {
            check(config.getPrimaryScoringRule(mode) == SecondaryScoringRule.LR2,
                    label + ": global lr2Mode applies to " + mode);
        }
        var field = PlayerConfig.class.getDeclaredField("primaryScoringRuleIds");
        field.setAccessible(true);
        Map<String, String> primary = (Map<String, String>) field.get(config);
        check(primary.equals(Map.of("BEAT_14K", "lr2")), label + ": primary map pruned to lr2 only: " + primary);
    }

    // ---------------------------------------------------------------------------------------------
    // 3a. Replay classification (pure)
    // ---------------------------------------------------------------------------------------------
    private static void replayClassification() throws Exception {
        for (String legacy : new String[]{null, "", "  "}) {
            var replay = replay(legacy);
            check(PrimaryScoringSelection.isReplaySupported(replay) && PrimaryScoringSelection.unsupportedReplayRule(replay) == null,
                    "legacy blank/null id is supported: '" + legacy + "'");
            var selection = PrimaryScoringSelection.resolveReplay(replay, new BMSModel(), null);
            check(selection.effective() == SecondaryScoringRule.BEATORAJA && selection.requested() == SecondaryScoringRule.BEATORAJA
                    && selection.reason().isEmpty(), "legacy replay resolves to plain BEATORAJA: '" + legacy + "'");
        }
        check(PrimaryScoringSelection.isReplaySupported(replay("beatoraja")), "beatoraja replay supported");
        var lr2 = replay("lr2");
        check(PrimaryScoringSelection.isReplaySupported(lr2) && PrimaryScoringSelection.unsupportedReplayRule(lr2) == null,
                "lr2 replay supported");
        var lr2Selection = PrimaryScoringSelection.resolveReplay(lr2, new BMSModel(), KeyboardQueueTestSupport.allocate(PlayerResource.class));
        check(lr2Selection.requested() == SecondaryScoringRule.LR2, "lr2 replay is recognised as LR2, not dropped");

        for (String removed : REMOVED_IDS) {
            var replay = replay(removed);
            check(!PrimaryScoringSelection.isReplaySupported(replay), removed + " must be unsupported");
            check(removed.equals(PrimaryScoringSelection.unsupportedReplayRule(replay)), removed + " reported with its exact id");
            var selection = PrimaryScoringSelection.resolveReplay(replay, new BMSModel(), null);
            check(selection.effective() == SecondaryScoringRule.BEATORAJA && !selection.reason().isBlank()
                            && selection.reason().contains(removed),
                    removed + " must never resolve silently to standard(): '" + selection.reason() + "'");
            check(PrimaryScoringSelection.unsupportedReplayMessage(removed).contains(removed), "message names the rule");
        }
        check(PrimaryScoringSelection.isReplaySupported(null), "null replay is not a rejected replay");
    }

    private static ReplayData replay(String ruleId) {
        var replay = new ReplayData();
        replay.primaryScoringRuleId = ruleId;
        replay.keylog = new KeyInputLog[]{new KeyInputLog(1000, 0, true), new KeyInputLog(2000, 0, false)};
        return replay;
    }

    // ---------------------------------------------------------------------------------------------
    // 3b. MusicSelector.readChart end-to-end
    // ---------------------------------------------------------------------------------------------
    private static void removedRuleReplayEndToEnd(Path dir) throws Exception {
        Path songs = Files.createDirectory(dir.resolve("songs"));
        Path chart = songs.resolve("gate.bms");
        Files.writeString(chart, "#PLAYER 1\n#TITLE Replay Gate\n#ARTIST t\n#BPM 120\n#PLAYLEVEL 1\n#TOTAL 200\n"
                + "#WAV01 hit.wav\n#00111:01\n#00112:01\n", StandardCharsets.UTF_8);
        Path players = Files.createDirectory(dir.resolve("players"));
        Files.createDirectories(players.resolve("p1"));

        var config = new Config();
        config.setPlayerpath(players.toString());
        config.setPlayername("p1");
        config.setTablepath(Files.createDirectory(dir.resolve("table")).toString());
        config.setTableURL(new String[0]);
        var pconfig = new PlayerConfig();

        var resource = new PlayerResource(null, config, pconfig);
        KeyboardQueueTestSupport.set(resource, PlayerResource.class, "bmsresource", KeyboardQueueTestSupport.allocate(NoOpBmsResource.class));
        BMSModel model = resource.loadBMSModel(chart, 0);
        check(model != null && model.getSHA256() != null, "synthetic chart decodes");

        var playdata = track(new PlayDataAccessor(config));
        var messages = recorder();
        var main = KeyboardQueueTestSupport.allocate(MainController.class);
        KeyboardQueueTestSupport.set(main, MainController.class, "playdata", playdata);
        KeyboardQueueTestSupport.set(main, MainController.class, "messageRenderer", messages);
        KeyboardQueueTestSupport.set(main, MainController.class, "player", pconfig);
        KeyboardQueueTestSupport.set(main, MainController.class, "config", null);
        KeyboardQueueTestSupport.set(main, MainController.class, "ircache", new bms.player.beatoraja.ir.RankingDataCache());

        var select = KeyboardQueueTestSupport.allocate(TestSelector.class);
        KeyboardQueueTestSupport.set(select, MainState.class, "main", main);
        KeyboardQueueTestSupport.set(select, MainState.class, "resource", resource);
        KeyboardQueueTestSupport.set(select, MusicSelector.class, "config", pconfig);
        KeyboardQueueTestSupport.set(select, MusicSelector.class, "manager", new BarManager(select));

        var song = new SongData();
        song.setTitle("Replay Gate");
        song.setSha256(model.getSHA256());
        song.setMd5(model.getMD5());
        song.setPath(chart.toString());
        Bar current = new SongBar(song);
        Method readChart = MusicSelector.class.getDeclaredMethod("readChart", SongData.class, Bar.class);
        readChart.setAccessible(true);

        // Removed-rule replays: blocked before changeState(DECIDE), warning shown, .brd untouched, zero scores.
        Path legacyReplayDir = players.resolve("p1").resolve("replay");
        Path singleLegacyBrd = legacyReplayDir.resolve(model.getSHA256() + ".brd");
        for (String removed : REMOVED_IDS) {
            clearTestBrds(players);
            var rd = replay(removed);
            rd.sha256 = model.getSHA256();
            rd.randomoption = 3;
            rd.randomoptionseed = 1234;
            writeLegacyBrdFixture(singleLegacyBrd, rd);
            playdata.getReplayStore().refreshIndex();
            Path brd = singleBrd(players);
            byte[] before = Files.readAllBytes(brd);
            String digest = sha256(before);
            messages.clear();
            select.selectSong(BMSPlayerMode.REPLAY_1);

            readChart.invoke(select, song, current); // an invocation exception here would mean changeState was reached

            check(messages.messages.size() == 1 && messages.messages.get(0).contains(removed)
                            && messages.messages.get(0).equals(PrimaryScoringSelection.unsupportedReplayMessage(removed)),
                    "exactly one clear warning for " + removed + ": " + messages.messages);
            check(Files.exists(brd) && sha256(Files.readAllBytes(brd)).equals(digest), ".brd untouched for " + removed);
            check(resource.getChartOption() == null, "no chart option adopted from a rejected replay (" + removed + ")");
            check(playdata.readScoreData(model, 0) == null && playdata.readPlayerData().getPlaycount() == 0,
                    "zero scores written for " + removed);
            check(playdata.readLunaticRave2Best(model.getSHA256(), 0) == null, "no LR2 score written for " + removed);
            var modeField = MusicSelector.class.getDeclaredField("play");
            modeField.setAccessible(true);
            check(modeField.get(select) == BMSPlayerMode.REPLAY_1, "selector never falls back to PLAY for " + removed);
        }

        // Empty-keylog removed-rule replays (#leads #233): inspectReplayData catches primaryScoringRuleId BEFORE
        // ReplayData.validate() drops the empty keylog, so readChart still blocks before DECIDE with exact rule notice.
        for (String removed : new String[]{"pulsus", "angolmois"}) {
            clearTestBrds(players);
            var emptyRemoved = new ReplayData();
            emptyRemoved.primaryScoringRuleId = removed;
            emptyRemoved.sha256 = model.getSHA256();
            emptyRemoved.keylog = new KeyInputLog[0];
            writeLegacyBrdFixture(singleLegacyBrd, emptyRemoved);
            playdata.getReplayStore().refreshIndex();
            Path brd = singleBrd(players);
            String digest = sha256(Files.readAllBytes(brd));
            check(playdata.readReplayData(model, 0, 0) == null, "legacy readReplayData returns null on empty keylog");
            var inspected = playdata.inspectReplayData(model, 0, 0);
            check(inspected.status() == PlayDataAccessor.ReplayLoadStatus.UNSUPPORTED_RULE
                    && removed.equals(inspected.unsupportedRule()), "inspectReplayData identifies removed rule: " + inspected);
            messages.clear();
            select.selectSong(BMSPlayerMode.REPLAY_1);

            readChart.invoke(select, song, current); // must NOT reach changeState(DECIDE)

            check(messages.messages.size() == 1
                            && messages.messages.get(0).equals(PrimaryScoringSelection.unsupportedReplayMessage(removed)),
                    "empty-keylog removed rule warning for " + removed + ": " + messages.messages);
            check(sha256(Files.readAllBytes(brd)).equals(digest), "empty-keylog .brd untouched for " + removed);
            check(playdata.readScoreData(model, 0) == null && playdata.readPlayerData().getPlaycount() == 0,
                    "zero scores written for empty-keylog " + removed);
        }

        // Empty-keylog standard replay & corrupt .brd bytes (#leads #233): rejected before DECIDE with invalid warning.
        clearTestBrds(players);
        var emptyStd = new ReplayData();
        emptyStd.primaryScoringRuleId = "beatoraja";
        emptyStd.sha256 = model.getSHA256();
        emptyStd.keylog = new KeyInputLog[0];
        writeLegacyBrdFixture(singleLegacyBrd, emptyStd);
        playdata.getReplayStore().refreshIndex();
        Path emptyStdBrd = singleBrd(players);
        String emptyStdDigest = sha256(Files.readAllBytes(emptyStdBrd));
        check(playdata.inspectReplayData(model, 0, 0).status() == PlayDataAccessor.ReplayLoadStatus.INVALID,
                "empty-keylog standard replay is INVALID");
        messages.clear();
        select.selectSong(BMSPlayerMode.REPLAY_1);
        readChart.invoke(select, song, current);
        check(messages.messages.size() == 1
                        && messages.messages.get(0).equals(PrimaryScoringSelection.invalidReplayMessage()),
                "empty-keylog standard replay warning: " + messages.messages);
        check(sha256(Files.readAllBytes(emptyStdBrd)).equals(emptyStdDigest), "empty-keylog standard .brd untouched");

        Files.writeString(emptyStdBrd, "not-valid-gzip-bytes", StandardCharsets.UTF_8);
        playdata.getReplayStore().refreshIndex();
        String corruptDigest = sha256(Files.readAllBytes(emptyStdBrd));
        check(playdata.inspectReplayData(model, 0, 0).status() == PlayDataAccessor.ReplayLoadStatus.INVALID,
                "corrupt .brd is INVALID");
        messages.clear();
        select.selectSong(BMSPlayerMode.REPLAY_1);
        readChart.invoke(select, song, current);
        check(messages.messages.size() == 1
                        && messages.messages.get(0).equals(PrimaryScoringSelection.invalidReplayMessage()),
                "corrupt .brd warning: " + messages.messages);
        check(sha256(Files.readAllBytes(emptyStdBrd)).equals(corruptDigest), "corrupt .brd untouched");
        Files.deleteIfExists(emptyStdBrd);
        playdata.getReplayStore().refreshIndex();

        // Course replay e2e (#leads #233 & #234): 2-song course with empty-keylog pulsus on stage 2 + lengths 0/1/3 vs 2.
        Path chart2 = songs.resolve("gate2.bms");
        Files.writeString(chart2, "#PLAYER 1\n#TITLE Replay Gate 2\n#ARTIST t\n#BPM 130\n#PLAYLEVEL 2\n#TOTAL 200\n"
                + "#WAV01 hit.wav\n#00111:01\n#00113:01\n", StandardCharsets.UTF_8);
        BMSModel model2 = resource.loadBMSModel(chart2, 0);
        check(model2 != null && model2.getSHA256() != null, "second course chart decodes");
        var song2 = new SongData();
        song2.setTitle("Replay Gate 2");
        song2.setSha256(model2.getSHA256());
        song2.setMd5(model2.getMD5());
        song2.setPath(chart2.toString());
        var courseData = new CourseData();
        courseData.setName("Stage1Course");
        courseData.setSong(new SongData[]{song, song2});
        courseData.setConstraint(new CourseDataConstraint[0]);
        var gradeBar = new GradeBar(courseData);
        BMSModel[] courseModels = new BMSModel[]{model, model2};
        Method readCourse = MusicSelector.class.getDeclaredMethod("_readCourse", BMSPlayerMode.class, GradeBar.class);
        readCourse.setAccessible(true);

        // (i) 2-song course where stage 2 has removed rule "pulsus" AND empty keylog -> REJECTED_REPLAY + rule warning.
        Path legacyCourseBrd = legacyReplayDir.resolve(
                model.getSHA256().substring(0, 10) + model2.getSHA256().substring(0, 10) + ".brd");
        clearTestBrds(players);
        var courseEmptyPulsus = new ReplayData();
        courseEmptyPulsus.primaryScoringRuleId = "pulsus";
        courseEmptyPulsus.sha256 = model2.getSHA256();
        courseEmptyPulsus.keylog = new KeyInputLog[0];
        writeLegacyCourseBrdFixture(legacyCourseBrd, new ReplayData[]{withId(replay("beatoraja"), model), courseEmptyPulsus});
        playdata.getReplayStore().refreshIndex();
        Path courseBrd = singleBrd(players);
        String courseDigest = sha256(Files.readAllBytes(courseBrd));
        var courseInspect = playdata.inspectReplayData(courseModels, 0, 0, courseData.getConstraint());
        check(courseInspect.status() == PlayDataAccessor.ReplayLoadStatus.UNSUPPORTED_RULE
                && "pulsus".equals(courseInspect.unsupportedRule()), "course inspect detects empty-keylog pulsus: " + courseInspect);
        messages.clear();
        Object courseResult = readCourse.invoke(select, BMSPlayerMode.REPLAY_1, gradeBar);
        check("REJECTED_REPLAY".equals(String.valueOf(courseResult)),
                "course empty-keylog pulsus must return REJECTED_REPLAY, got " + courseResult);
        check(messages.messages.size() == 1
                        && messages.messages.get(0).equals(PrimaryScoringSelection.unsupportedReplayMessage("pulsus")),
                "course empty-keylog pulsus warning: " + messages.messages);
        check(sha256(Files.readAllBytes(courseBrd)).equals(courseDigest), "course empty-keylog pulsus .brd untouched");

        // (ii) 2-song course with mismatched replay array lengths 0, 1, 3 (all valid beatoraja entries) -> REJECTED_REPLAY.
        for (int len : new int[]{0, 1, 3}) {
            clearTestBrds(players);
            ReplayData[] arr = new ReplayData[len];
            for (int i = 0; i < len; i++) {
                arr[i] = withId(replay("beatoraja"), i == 0 ? model : model2);
            }
            writeLegacyCourseBrdFixture(legacyCourseBrd, arr);
            playdata.getReplayStore().refreshIndex();
            String lenDigest = sha256(Files.readAllBytes(courseBrd));
            var lenInspect = playdata.inspectReplayData(courseModels, 0, 0, courseData.getConstraint());
            check(lenInspect.status() == PlayDataAccessor.ReplayLoadStatus.INVALID,
                    "course length " + len + " must be INVALID, got " + lenInspect);
            messages.clear();
            Object lenResult = readCourse.invoke(select, BMSPlayerMode.REPLAY_1, gradeBar);
            check("REJECTED_REPLAY".equals(String.valueOf(lenResult)),
                    "course length " + len + " must return REJECTED_REPLAY, got " + lenResult);
            check(messages.messages.size() == 1
                            && messages.messages.get(0).equals(PrimaryScoringSelection.invalidReplayMessage()),
                    "course length " + len + " warning: " + messages.messages);
            check(sha256(Files.readAllBytes(courseBrd)).equals(lenDigest), "course length " + len + " .brd untouched");
        }

        // (iii) 2-song course with exact length 2 valid beatoraja replays -> OK & reaches changeState(DECIDE) with 0 warnings.
        writeLegacyCourseBrdFixture(legacyCourseBrd,
                new ReplayData[]{withId(replay("beatoraja"), model), withId(replay("beatoraja"), model2)});
        playdata.getReplayStore().refreshIndex();
        check(playdata.inspectReplayData(courseModels, 0, 0, courseData.getConstraint()).status()
                == PlayDataAccessor.ReplayLoadStatus.OK, "course length 2 must be OK");
        messages.clear();
        try {
            readCourse.invoke(select, BMSPlayerMode.REPLAY_1, gradeBar);
            throw new AssertionError("valid length-2 course replay must reach changeState(DECIDE)");
        } catch (InvocationTargetException e) {
            check(reachedChangeState(e.getCause()), "valid length-2 course replay failed before changeState: " + e.getCause());
        }
        check(messages.messages.isEmpty(), "no warning for valid length-2 course replay");
        Files.deleteIfExists(courseBrd);
        playdata.getReplayStore().refreshIndex();

        // Supported replays proceed to changeState(DECIDE). The real MainController has no state here, so
        // reaching it is observable as a failure inside MainController.changeState.
        for (String supported : new String[]{null, "", "  ", "beatoraja", "lr2"}) {
            clearTestBrds(players);
            var rd = replay(supported);
            rd.sha256 = model.getSHA256();
            writeLegacyBrdFixture(singleLegacyBrd, rd);
            playdata.getReplayStore().refreshIndex();
            boolean isLr2 = "lr2".equals(supported);
            pconfig.setLr2Mode(isLr2);
            pconfig.setGauge(isLr2 ? AbstractGrooveGauge.NORMAL : AbstractGrooveGauge.ASSISTEASY);
            messages.clear();
            select.selectSong(BMSPlayerMode.REPLAY_1);
            try {
                readChart.invoke(select, song, current);
                throw new AssertionError("supported replay '" + supported + "' must reach changeState(DECIDE)");
            } catch (InvocationTargetException e) {
                check(reachedChangeState(e.getCause()), "supported replay '" + supported + "' failed before changeState: " + e.getCause());
            }
            check(messages.messages.isEmpty(), "no warning for supported replay '" + supported + "'");
        }
        pconfig.setLr2Mode(false);
        pconfig.setGauge(AbstractGrooveGauge.ASSISTEASY);

        // ChartReplicationMode: REPLAYCHART / REPLAYOPTION are not selectable from the config string, and the
        // only replay data they read (random options and key mode conversion) does not crash on a removed rule.
        check(MusicSelector.ChartReplicationMode.get("REPLAYCHART") == MusicSelector.ChartReplicationMode.NONE
                && MusicSelector.ChartReplicationMode.get("REPLAYOPTION") == MusicSelector.ChartReplicationMode.NONE,
                "replay chart replication names resolve to NONE");
        for (String removed : REMOVED_IDS) {
            var rd = replay(removed);
            rd.randomoption = 5;
            var target = new ReplayData();
            KeyModeConvert.Setting.fromReplay(rd, KeyModeConvert.Setting.NONE).writeTo(target);
            check(target.randomoption == 0 || target.randomoption == 5, "chart replication copy tolerates " + removed);
        }
        // A PLAY-mode selection with a removed-rule replay on disk and rival/none replication never reads or rejects it.
        writeLegacyBrdFixture(singleLegacyBrd, withId(replay("pulsus"), model));
        playdata.getReplayStore().refreshIndex();
        messages.clear();
        select.selectSong(BMSPlayerMode.PLAY);
        try {
            readChart.invoke(select, song, current);
            throw new AssertionError("PLAY must reach changeState(DECIDE)");
        } catch (InvocationTargetException e) {
            check(reachedChangeState(e.getCause()), "PLAY with a removed-rule replay on disk proceeds normally: " + e.getCause());
        }
        check(messages.messages.isEmpty(), "PLAY does not warn about stored removed-rule replays");
    }

    private static ReplayData withId(ReplayData replay, BMSModel model) {
        replay.sha256 = model.getSHA256();
        return replay;
    }

    private static boolean reachedChangeState(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            for (StackTraceElement frame : t.getStackTrace()) {
                if (frame.getClassName().equals(MainController.class.getName()) && frame.getMethodName().equals("changeState")) return true;
            }
        }
        return false;
    }

    private static void writeLegacyBrdFixture(Path target, ReplayData replay) throws IOException {
        replay.shrink();
        writeGzipJsonFixture(target, replay);
    }

    private static void writeLegacyCourseBrdFixture(Path target, ReplayData[] replays) throws IOException {
        for (ReplayData rd : replays) {
            if (rd != null) rd.shrink();
        }
        writeGzipJsonFixture(target, replays);
    }

    private static void writeGzipJsonFixture(Path target, Object payload) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Json json = new Json();
        json.setOutputType(OutputType.json);
        try (var writer = new OutputStreamWriter(
                new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(target))),
                StandardCharsets.UTF_8)) {
            writer.write(json.prettyPrint(payload));
            writer.flush();
        }
    }

    private static void clearTestBrds(Path players) throws IOException {
        try (var paths = Files.walk(players)) {
            for (Path p : paths.filter(p -> p.toString().endsWith(".brd")).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static Path singleBrd(Path players) throws IOException {
        try (var paths = Files.walk(players)) {
            List<Path> brds = paths.filter(p -> p.toString().endsWith(".brd")).toList();
            check(brds.size() == 1, "exactly one .brd on disk: " + brds);
            return brds.get(0);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 3c. BMSPlayer defensive guard
    // ---------------------------------------------------------------------------------------------
    private static void bmsPlayerDefensiveGuard() throws Exception {
        var messages = recorder();
        var main = KeyboardQueueTestSupport.allocate(MainController.class);
        KeyboardQueueTestSupport.set(main, MainController.class, "messageRenderer", messages);
        Method reject = BMSPlayer.class.getDeclaredMethod("rejectUnsupportedReplay", ReplayData.class);
        reject.setAccessible(true);

        // Single-song replay.
        for (String removed : REMOVED_IDS) {
            var player = KeyboardQueueTestSupport.allocate(BMSPlayer.class);
            KeyboardQueueTestSupport.set(player, MainState.class, "main", main);
            messages.clear();
            var rd = replay(removed);
            int keylogBefore = rd.keylog.length;
            check((boolean) reject.invoke(player, rd), "removed-rule replay rejected: " + removed);
            check(removed.equals(player.unsupportedReplayRule()), "rule recorded: " + removed);
            check(messages.messages.size() == 1 && messages.messages.get(0).contains(removed), "one warning for " + removed);
            check(rd.keylog.length == keylogBefore && removed.equals(rd.primaryScoringRuleId), "replay object unchanged");
        }
        // Supported replays are not rejected.
        for (String supported : new String[]{null, "", "beatoraja", "lr2"}) {
            var player = KeyboardQueueTestSupport.allocate(BMSPlayer.class);
            KeyboardQueueTestSupport.set(player, MainState.class, "main", main);
            messages.clear();
            check(!(boolean) reject.invoke(player, replay(supported)) && player.unsupportedReplayRule() == null && messages.messages.isEmpty(),
                    "supported replay is not rejected: '" + supported + "'");
        }
        // Course replay: every song replay is checked, the first removed rule is kept and one warning is shown.
        var coursePlayer = KeyboardQueueTestSupport.allocate(BMSPlayer.class);
        KeyboardQueueTestSupport.set(coursePlayer, MainState.class, "main", main);
        messages.clear();
        boolean any = false;
        for (String id : new String[]{"lr2", "pulsus", "angolmois", "beatoraja"}) {
            any |= (boolean) reject.invoke(coursePlayer, replay(id));
        }
        check(any && "pulsus".equals(coursePlayer.unsupportedReplayRule()) && messages.messages.size() == 1,
                "course: first removed rule kept, single warning: " + coursePlayer.unsupportedReplayRule() + " " + messages.messages);

        // render() bounces straight back to music select (never plays): observable as changeState on the bare controller.
        var skinned = KeyboardQueueTestSupport.allocate(BMSPlayer.class);
        KeyboardQueueTestSupport.set(skinned, MainState.class, "main", main);
        KeyboardQueueTestSupport.set(skinned, MainState.class, "skin", KeyboardQueueTestSupport.allocate(PlaySkin.class));
        reject.invoke(skinned, replay("raindrop"));
        try {
            skinned.render();
            throw new AssertionError("render() must leave PLAY for a rejected replay");
        } catch (RuntimeException e) {
            check(reachedChangeState(e), "render() returns to MUSICSELECT on the first frame: " + e);
        }

        // Invalid replay (empty keylog / corrupt / mismatched course length) also bounces straight back to MUSICSELECT.
        Method rejectInvalid = BMSPlayer.class.getDeclaredMethod("rejectInvalidReplay");
        rejectInvalid.setAccessible(true);
        var invalidPlayer = KeyboardQueueTestSupport.allocate(BMSPlayer.class);
        KeyboardQueueTestSupport.set(invalidPlayer, MainState.class, "main", main);
        KeyboardQueueTestSupport.set(invalidPlayer, MainState.class, "skin", KeyboardQueueTestSupport.allocate(PlaySkin.class));
        messages.clear();
        rejectInvalid.invoke(invalidPlayer);
        check(PrimaryScoringSelection.invalidReplayMessage().equals(invalidPlayer.rejectedReplayReason()),
                "invalid replay rejection message recorded: " + invalidPlayer.rejectedReplayReason());
        check(messages.messages.size() == 1
                        && messages.messages.get(0).equals(PrimaryScoringSelection.invalidReplayMessage()),
                "one invalid replay warning: " + messages.messages);
        try {
            invalidPlayer.render();
            throw new AssertionError("render() must leave PLAY for an invalid replay");
        } catch (RuntimeException e) {
            check(reachedChangeState(e), "render() returns to MUSICSELECT for invalid replay: " + e);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 4. Legacy score log rows with a removed rule name
    // ---------------------------------------------------------------------------------------------
    private static void legacyScoreLogRowsDoNotCrash(Path players) throws Exception {
        var config = config(players);
        Path profile = Files.createDirectory(players.resolve("p1"));
        try (var first = new PlayDataAccessor(config)) {
            check(first.readPlayerData() != null, "profile created");
        }
        Path history = profile.resolve("scoredatalog.db");
        for (String removed : new String[]{"Pulsus", "Raindrop", "Bemuse", "Angolmois"}) {
            execute(history, "INSERT INTO scoredatalog (sha256, mode, clear, scoring_rule) VALUES ('" + HASH + "', 0, 5, '" + removed + "')");
        }
        try (var reopened = new PlayDataAccessor(config)) {
            check(reopened.readPlayerData() != null, "reopen with removed-rule history rows");
            check(reopened.readScoreData(HASH, false, 0) == null, "no standard best invented from removed-rule history");
        }
        // Old per-rule databases are left in place and never read.
        Path oldStore = profile.resolve("score_pulsus.db");
        Files.writeString(oldStore, "legacy bytes", StandardCharsets.UTF_8);
        try (var reopened = new PlayDataAccessor(config)) {
            reopened.readPlayerData();
            check(Files.readString(oldStore, StandardCharsets.UTF_8).equals("legacy bytes"), "old score_<rule>.db untouched");
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 5. LR2 legacy migration (score-lunaticrave2.db) via PlayDataAccessor
    // ---------------------------------------------------------------------------------------------
    private static void lr2LegacyOnly(Path players) throws Exception {
        var config = config(players);
        Path profile = Files.createDirectory(players.resolve("p1"));
        Path legacy = profile.resolve("score-lunaticrave2.db");
        createLegacy(legacy);
        byte[] legacyBytes = Files.readAllBytes(legacy);

        try (var scores = new PlayDataAccessor(config)) {
            var best = scores.readLunaticRave2Best(HASH, 0);
            check(best != null && best.getExscore() == 180 && best.getPlaycount() == 1 && best.getClearcount() == 1,
                    "legacy-only: best reconstructed from eligible history");
        }
        check(Files.isRegularFile(profile.resolve("score_lr2.db")) && Files.isRegularFile(profile.resolve("scorelog_lr2.db"))
                && Files.isRegularFile(profile.resolve("scoredatalog_lr2.db")), "legacy-only: three LR2 files created");
        check(count(profile.resolve("scoredatalog_lr2.db"), "scoredatalog") == 2, "legacy-only: both history rows migrated");
        check(count(profile.resolve("scorelog_lr2.db"), "scorelog") == 1, "legacy-only: one best-update log");
        check(count(profile.resolve("score_lr2.db"), "score") == 1, "legacy-only: one best row");
        check(markerCount(profile.resolve("score_lr2.db")) == 1, "legacy-only: marker committed");
        check(Arrays.equals(legacyBytes, Files.readAllBytes(legacy)), "legacy-only: score-lunaticrave2.db untouched");
    }

    private static void lr2Coexistence(Path players) throws Exception {
        var config = config(players);
        Path profile = Files.createDirectory(players.resolve("p1"));
        // A pre-existing score_lr2.db (no migration marker) with rows for another chart and a weaker best for HASH.
        try (var scores = new PlayDataAccessor(config)) {
            scores.writeLunaticRave2Attempt(attempt(HASH, ScoreOutcome.FINISHED, 100, 80, 3), true);
            scores.writeLunaticRave2Attempt(attempt(HASH2, ScoreOutcome.FINISHED, 300, 150, 0), true);
        }
        int historyBefore = count(profile.resolve("scoredatalog_lr2.db"), "scoredatalog");
        check(historyBefore == 2 && markerCount(profile.resolve("score_lr2.db")) == 0, "coexistence precondition");

        Path legacy = profile.resolve("score-lunaticrave2.db");
        createLegacy(legacy);
        byte[] legacyBytes = Files.readAllBytes(legacy);
        int logAfter;
        try (var scores = new PlayDataAccessor(config)) {
            var merged = scores.readLunaticRave2Best(HASH, 0);
            check(merged != null && merged.getExscore() == 180 && merged.getPlaycount() == 2,
                    "coexistence: legacy merges into the existing best (exscore " + (merged != null ? merged.getExscore() : -1) + ")");
            var other = scores.readLunaticRave2Best(HASH2, 0);
            check(other != null && other.getExscore() == 300 && other.getPlaycount() == 1, "coexistence: existing other chart intact");
            logAfter = count(profile.resolve("scorelog_lr2.db"), "scorelog");
        }
        check(count(profile.resolve("scoredatalog_lr2.db"), "scoredatalog") == historyBefore + 2,
                "coexistence: existing history kept and legacy history appended");
        check(markerCount(profile.resolve("score_lr2.db")) == 1, "coexistence: marker committed");
        check(Arrays.equals(legacyBytes, Files.readAllBytes(legacy)), "coexistence: legacy file untouched");

        // The marker prevents a second import after restart.
        try (var scores = new PlayDataAccessor(config)) {
            check(scores.readLunaticRave2Best(HASH, 0).getPlaycount() == 2, "coexistence: no re-import after restart");
        }
        check(count(profile.resolve("scoredatalog_lr2.db"), "scoredatalog") == historyBefore + 2
                && count(profile.resolve("scorelog_lr2.db"), "scorelog") == logAfter, "coexistence: row counts stable after restart");
    }

    private static void lr2InterruptedMigration(Path players) throws Exception {
        var config = config(players);
        Path profile = Files.createDirectory(players.resolve("p1"));
        Path legacy = profile.resolve("score-lunaticrave2.db");
        createLegacy(legacy);
        // Row 2 is unreadable, so the migration fails after row 1 was already replayed inside the transaction.
        execute(legacy, "UPDATE play_history SET outcome = 'BOGUS' WHERE id = 2");
        byte[] corrupted = Files.readAllBytes(legacy);

        try (var scores = new PlayDataAccessor(config)) {
            check(scores.readLunaticRave2Best(HASH, 0) == null, "interrupted: failed migration yields no score");
        }
        Path lr2 = profile.resolve("score_lr2.db");
        check(markerCount(lr2) == 0, "interrupted: marker was NOT committed");
        check(count(lr2, "score") == 0 && count(profile.resolve("scorelog_lr2.db"), "scorelog") == 0
                && count(profile.resolve("scoredatalog_lr2.db"), "scoredatalog") == 0, "interrupted: zero partial rows in any LR2 file");
        check(Arrays.equals(corrupted, Files.readAllBytes(legacy)), "interrupted: legacy untouched by the failed attempt");

        execute(legacy, "UPDATE play_history SET outcome = 'INTERRUPTED' WHERE id = 2");
        try (var scores = new PlayDataAccessor(config)) {
            var best = scores.readLunaticRave2Best(HASH, 0);
            check(best != null && best.getExscore() == 180 && best.getPlaycount() == 1, "interrupted: restart after repair migrates fully");
        }
        check(markerCount(lr2) == 1 && count(profile.resolve("scoredatalog_lr2.db"), "scoredatalog") == 2
                && count(profile.resolve("scorelog_lr2.db"), "scorelog") == 1 && count(lr2, "score") == 1,
                "interrupted: complete migration after repair");
    }

    private static void lr2DoubleLaunch(Path players) throws Exception {
        var config = config(players);
        Path profile = Files.createDirectory(players.resolve("p1"));
        createLegacy(profile.resolve("score-lunaticrave2.db"));

        int[] first = launchSnapshot(config, profile);
        int[] second = launchSnapshot(config, profile);
        int[] third = launchSnapshot(config, profile);
        check(Arrays.equals(first, second) && Arrays.equals(second, third),
                "double launch must not double-count: " + Arrays.toString(first) + " / " + Arrays.toString(second) + " / "
                        + Arrays.toString(third));
        check(first[0] == 1 && first[1] == 1 && first[2] == 1 && first[3] == 2, "snapshot values: " + Arrays.toString(first));
    }

    /** {playcount, clearcount, scorelog rows, scoredatalog rows}. */
    private static int[] launchSnapshot(Config config, Path profile) throws Exception {
        int playcount;
        int clearcount;
        try (var scores = new PlayDataAccessor(config)) {
            var best = scores.readLunaticRave2Best(HASH, 0);
            playcount = best.getPlaycount();
            clearcount = best.getClearcount();
        }
        return new int[]{playcount, clearcount, count(profile.resolve("scorelog_lr2.db"), "scorelog"),
                count(profile.resolve("scoredatalog_lr2.db"), "scoredatalog")};
    }

    // ---------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------
    private static Config config(Path players) {
        var config = new Config();
        config.setPlayerpath(players.toString());
        config.setPlayername("p1");
        return config;
    }

    private static ScoreAttempt attempt(String hash, ScoreOutcome outcome, int exscore, int combo, int minbp) {
        return new ScoreAttempt(hash, 0, outcome, 250, 200, combo, minbp, ClearType.Normal, 2, 80f,
                List.of(exscore / 2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0));
    }

    private static void createLegacy(Path legacy) throws Exception {
        execute(legacy, """
                CREATE TABLE play_history (
                    id INTEGER PRIMARY KEY, sha256 TEXT, mode INTEGER, outcome TEXT, played_at INTEGER,
                    best_eligible INTEGER, notes INTEGER, passed INTEGER, exscore INTEGER, combo INTEGER,
                    minbp INTEGER, clear INTEGER, gauge INTEGER, gauge_value REAL,
                    epg INTEGER, lpg INTEGER, egr INTEGER, lgr INTEGER, egd INTEGER, lgd INTEGER,
                    ebd INTEGER, lbd INTEGER, epr INTEGER, lpr INTEGER, ems INTEGER, lms INTEGER
                )
                """);
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + legacy);
             var insert = connection.prepareStatement("""
                     INSERT INTO play_history VALUES
                     (1, ?, 0, 'FINISHED', 10, 1, 250, 200, 180, 110, 5, 5, 2, 80, 90, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                     (2, ?, 0, 'INTERRUPTED', 11, 0, 250, 200, 240, 120, 1, 1, 2, 80, 120, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
                     """)) {
            insert.setString(1, HASH);
            insert.setString(2, HASH);
            insert.executeUpdate();
        }
    }

    private static int count(Path path, String table) throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + path);
             var statement = connection.createStatement();
             var row = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            return row.getInt(1);
        }
    }

    /** Rows in score_store_migration, or 0 when the table does not exist (e.g. rolled back). */
    private static int markerCount(Path path) throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + path);
             var statement = connection.createStatement();
             var exists = statement.executeQuery("SELECT COUNT(*) FROM sqlite_master WHERE name = 'score_store_migration'")) {
            if (exists.getInt(1) == 0) return 0;
        }
        return count(path, "score_store_migration");
    }

    private static void execute(Path path, String sql) throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + path);
             var statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static <T extends AutoCloseable> T track(T closeable) {
        OPEN.add(closeable);
        return closeable;
    }

    private static void closeTracked() throws Exception {
        for (var closeable : OPEN) closeable.close();
        OPEN.clear();
    }

    private static void deleteTree(Path root) throws IOException {
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    /** Records warning texts instead of rendering them. Allocated without its constructor (no native font loading). */
    private static RecordingMessageRenderer recorder() throws Exception {
        var renderer = KeyboardQueueTestSupport.allocate(RecordingMessageRenderer.class);
        KeyboardQueueTestSupport.set(renderer, RecordingMessageRenderer.class, "messages", new ArrayList<String>());
        return renderer;
    }

    private static final class RecordingMessageRenderer extends MessageRenderer {
        List<String> messages;

        private RecordingMessageRenderer() {
            super(null);
        }

        void clear() {
            messages.clear();
        }

        @Override
        public Message addMessage(String text, int time, Color color, int type) {
            messages.add(text);
            return null;
        }
    }

    /** Skips audio and BGA loading; the replay gate runs before any of it matters. */
    private static class NoOpBmsResource extends BMSResource {
        private NoOpBmsResource() {
            super(null, null, null);
        }

        @Override
        public boolean setBMSFile(BMSModel model, SongResource chartResource, Config config, BMSPlayerMode mode) {
            return true;
        }
    }

    private static final class TestSelector extends MusicSelector {
        private TestSelector() {
            super(null, false);
        }
    }
}
