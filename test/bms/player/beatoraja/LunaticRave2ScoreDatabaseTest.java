package bms.player.beatoraja;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Arrays;
import java.util.List;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.player.beatoraja.PlayDataAccessor.ScoreAttempt;
import bms.player.beatoraja.PlayDataAccessor.ScoreMetadata;
import bms.player.beatoraja.PlayDataAccessor.ScoreOutcome;
import bms.player.beatoraja.play.SecondaryScoringRule;

public final class LunaticRave2ScoreDatabaseTest {
    private static final String HASH = "1".repeat(64);
    private static final String INTERRUPTED_HASH = "2".repeat(64);
    private static final String BEST_EX_HASH = "3".repeat(64);

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("lr2-score-test");
        try {
            run(dir);
            migrationRetry(Files.createDirectory(dir.resolve("migration-retry")));
            bestExAttribution(Files.createDirectory(dir.resolve("best-ex-attribution")));
            System.out.println("LunaticRave2ScoreDatabaseTest passed (separate files, interrupted history, idempotent migration, rollback and LR2 best-EX attribution)");
        } finally {
            closeTracked();
            TestFiles.deleteTree(dir);
        }
    }

    private static final List<AutoCloseable> OPEN = new java.util.ArrayList<>();

    /** Every accessor is closed before the temp dir is deleted, so Windows holds no SQLite file locks. */
    private static <T extends AutoCloseable> T track(T closeable) {
        OPEN.add(closeable);
        return closeable;
    }

    private static void closeTracked() throws Exception {
        for (var closeable : OPEN) closeable.close();
        OPEN.clear();
    }

    private static void migrationRetry(Path profile) throws Exception {
        var old = profile.resolve("score-lunaticrave2.db");
        createLegacy(old);
        var store = track(new RuleScoreStore(profile, "_lr2"));
        var history = profile.resolve("scoredatalog_lr2.db");
        var bestLog = profile.resolve("scorelog_lr2.db");
        execute(history, """
                CREATE TRIGGER reject_second_attempt BEFORE INSERT ON scoredatalog WHEN NEW.epg = 120
                BEGIN SELECT RAISE(ABORT, 'injected migration failure'); END
                """);
        try {
            store.importLegacyLr2(old);
            throw new AssertionError("migration should fail on the second legacy history row");
        } catch (java.sql.SQLException e) {
            check(e.getMessage().contains("injected migration failure"), "migration reached the injected failure");
        }
        check(store.readBest(HASH, 0) == null && count(history, "scoredatalog") == 0 && count(bestLog, "scorelog") == 0,
                "failure rolls back earlier migrated rows and bests");
        execute(history, "DROP TRIGGER reject_second_attempt");
        store.importLegacyLr2(old);
        track(new RuleScoreStore(profile, "_lr2")).importLegacyLr2(old);
        check(store.readBest(HASH, 0).getPlaycount() == 1
                        && count(history, "scoredatalog") == 2 && count(bestLog, "scorelog") == 1,
                "migration can retry and then is idempotent across restarts");
    }

    private static void bestExAttribution(Path dir) throws Exception {
        var config = new Config();
        config.setPlayerpath(dir.toString());
        config.setPlayername("attr");
        Files.createDirectory(dir.resolve("attr"));
        var scores = track(new PlayDataAccessor(config));

        // 1) LR2 score_lr2.db: option/seed follow best EX only, never lower-EX clear/minbp/combo/avgjudge runs.
        scores.writeLunaticRave2Attempt(attemptWithMeta(
                BEST_EX_HASH, 0, ScoreOutcome.FINISHED, 180, 100, 10, ClearType.Easy,
                2, 12345L, 5000L, "MANUAL"), true);
        scores.writeLunaticRave2Attempt(attemptWithMeta(
                BEST_EX_HASH, 0, ScoreOutcome.FINISHED, 160, 150, 4, ClearType.Normal,
                1, 27582L, 2000L, "STANDARD"), true);

        var reopened = track(new PlayDataAccessor(config));
        var lr2Best = reopened.readLunaticRave2Best(BEST_EX_HASH, 0);
        check(lr2Best != null
                        && lr2Best.getExscore() == 180
                        && lr2Best.getMinbp() == 4
                        && lr2Best.getClear() == ClearType.Normal.id
                        && lr2Best.getCombo() == 150
                        && lr2Best.getAvgjudge() == 2000L,
                "LR2 best aggregates EX/minbp/clear/combo/avgjudge independently");
        check(lr2Best.getSeed() == 12345L && lr2Best.getOption() == 2,
                "LR2 keeps best-EX seed/option when a lower-EX run improves clear/minbp/combo/avgjudge: seed="
                        + lr2Best.getSeed() + " option=" + lr2Best.getOption());
        var lr2Prov = reopened.readRuleBestProvenance(SecondaryScoringRule.LR2, BEST_EX_HASH, 0);
        check(lr2Prov != null
                        && "MANUAL".equals(lr2Prov.exscoreSource())
                        && "STANDARD".equals(lr2Prov.clearSource())
                        && "STANDARD".equals(lr2Prov.minbpSource())
                        && "STANDARD".equals(lr2Prov.maxcomboSource()),
                "LR2 provenance still tracks separate best sources: " + lr2Prov);

        // Beating EX updates option/seed while keeping better minbp/clear/combo.
        reopened.writeLunaticRave2Attempt(attemptWithMeta(
                BEST_EX_HASH, 0, ScoreOutcome.FINISHED, 190, 120, 8, ClearType.Easy,
                3, 99999L, 6000L, "RANDOM_TRAINER"), true);
        var reopened2 = track(new PlayDataAccessor(config));
        var lr2Best2 = reopened2.readLunaticRave2Best(BEST_EX_HASH, 0);
        check(lr2Best2.getExscore() == 190
                        && lr2Best2.getMinbp() == 4
                        && lr2Best2.getClear() == ClearType.Normal.id
                        && lr2Best2.getCombo() == 150
                        && lr2Best2.getSeed() == 99999L
                        && lr2Best2.getOption() == 3,
                "LR2 updates seed/option when EX improves while preserving better clear/minbp/combo");
        var lr2Prov2 = reopened2.readRuleBestProvenance(SecondaryScoringRule.LR2, BEST_EX_HASH, 0);
        check(lr2Prov2 != null
                        && "RANDOM_TRAINER".equals(lr2Prov2.exscoreSource())
                        && "STANDARD".equals(lr2Prov2.clearSource())
                        && "STANDARD".equals(lr2Prov2.minbpSource())
                        && "STANDARD".equals(lr2Prov2.maxcomboSource()),
                "LR2 provenance updates exscoreSource on new best EX: " + lr2Prov2);

        // 2) Direct ScoreData.update(newscore, true) retains standard non-LR2 metadata updates.
        var directBase = new ScoreData(Mode.BEAT_7K);
        directBase.setSha256(BEST_EX_HASH);
        directBase.setNotes(250);
        directBase.setEpg(90);
        directBase.setMinbp(10);
        directBase.setClear(ClearType.Easy.id);
        directBase.setCombo(100);
        directBase.setOption(2);
        directBase.setSeed(12345L);
        var directLowerEx = new ScoreData(Mode.BEAT_7K);
        directLowerEx.setSha256(BEST_EX_HASH);
        directLowerEx.setNotes(250);
        directLowerEx.setEpg(80);
        directLowerEx.setMinbp(4);
        directLowerEx.setClear(ClearType.Normal.id);
        directLowerEx.setCombo(150);
        directLowerEx.setOption(1);
        directLowerEx.setSeed(27582L);
        check(directBase.update(directLowerEx, true), "standard ScoreData.update reports improvement");
        check(directBase.getExscore() == 180
                        && directBase.getMinbp() == 4
                        && directBase.getClear() == ClearType.Normal.id
                        && directBase.getOption() == 1
                        && directBase.getSeed() == 27582L,
                "standard ScoreData.update(newscore, true) preserves legacy option/seed update semantics");

        // 3) Non-LR2 rule store (BEATORAJA secondary store) keeps exOnlyMetadata=false.
        scores.writeRuleAttempt(SecondaryScoringRule.BEATORAJA, attemptWithMeta(
                BEST_EX_HASH, 0, ScoreOutcome.FINISHED, 180, 100, 10, ClearType.Easy,
                2, 12345L, 5000L, "MANUAL"), true);
        scores.writeRuleAttempt(SecondaryScoringRule.BEATORAJA, attemptWithMeta(
                BEST_EX_HASH, 0, ScoreOutcome.FINISHED, 160, 150, 4, ClearType.Normal,
                1, 27582L, 2000L, "STANDARD"), true);
        var secondaryBeatorajaBest = reopened2.readRuleBest(SecondaryScoringRule.BEATORAJA, BEST_EX_HASH, 0);
        check(secondaryBeatorajaBest != null
                        && secondaryBeatorajaBest.getExscore() == 180
                        && secondaryBeatorajaBest.getMinbp() == 4
                        && secondaryBeatorajaBest.getClear() == ClearType.Normal.id
                        && secondaryBeatorajaBest.getOption() == 1
                        && secondaryBeatorajaBest.getSeed() == 27582L,
                "non-LR2 RuleScoreStore preserves standard option/seed update semantics");

        // 4) Standard score.db keeps exOnlyMetadata=false.
        var model = new BMSModel();
        model.setMode(Mode.BEAT_7K);
        model.setSHA256(BEST_EX_HASH);
        var stdRun1 = new ScoreData(Mode.BEAT_7K);
        stdRun1.setSha256(BEST_EX_HASH);
        stdRun1.setNotes(250);
        stdRun1.setPassnotes(250);
        stdRun1.setEpg(90);
        stdRun1.setMinbp(10);
        stdRun1.setClear(ClearType.Easy.id);
        stdRun1.setCombo(100);
        stdRun1.setOption(2);
        stdRun1.setSeed(12345L);
        scores.writeScoreData(stdRun1, model, 0, true);
        var stdRun2 = new ScoreData(Mode.BEAT_7K);
        stdRun2.setSha256(BEST_EX_HASH);
        stdRun2.setNotes(250);
        stdRun2.setPassnotes(250);
        stdRun2.setEpg(80);
        stdRun2.setMinbp(4);
        stdRun2.setClear(ClearType.Normal.id);
        stdRun2.setCombo(150);
        stdRun2.setOption(1);
        stdRun2.setSeed(27582L);
        scores.writeScoreData(stdRun2, model, 0, true);
        var stdBest = reopened2.readScoreData(model, 0);
        check(stdBest != null
                        && stdBest.getExscore() == 180
                        && stdBest.getMinbp() == 4
                        && stdBest.getClear() == ClearType.Normal.id
                        && stdBest.getOption() == 1
                        && stdBest.getSeed() == 27582L,
                "standard score.db preserves legacy option/seed update semantics");
    }

    private static void run(Path dir) throws Exception {
        var config = new Config();
        config.setPlayerpath(dir.toString());
        config.setPlayername("test");
        var profile = Files.createDirectory(dir.resolve("test"));
        var scores = track(new PlayDataAccessor(config));
        var lr2File = profile.resolve("score_lr2.db");
        var historyFile = profile.resolve("scoredatalog_lr2.db");
        var bestLogFile = profile.resolve("scorelog_lr2.db");
        var standardFile = profile.resolve("score.db");
        var model = new BMSModel();
        model.setMode(Mode.BEAT_7K);
        model.setSHA256(HASH);
        var old = new ScoreData(Mode.BEAT_7K);
        old.setSha256(HASH);
        old.setNotes(250);
        old.setEpg(100);
        old.setClear(ClearType.Easy.id);
        old.setCombo(150);
        track(new ScoreDatabaseAccessor(standardFile.toString())).setScoreData(old);
        check(scores.readScoreData(model, 0).getExscore() == 200, "legacy best readable");
        check(scores.readLunaticRave2Best(HASH, 0) == null && !Files.exists(lr2File),
                "a read does not create the LR2 file or use the standard best");

        var legacy = profile.resolve("score-lunaticrave2.db");
        createLegacy(legacy);
        byte[] legacyBytes = Files.readAllBytes(legacy);
        var initial = scores.readLunaticRave2Best(HASH, 0);
        check(initial != null && initial.getExscore() == 180 && initial.getPlaycount() == 1,
                "legacy migration reconstructs best from eligible history");
        scores.writeLunaticRave2Attempt(attempt(HASH, 0, ScoreOutcome.FAILED, 220, 100, 6, ClearType.Failed), true);
        scores.writeLunaticRave2Attempt(attempt(INTERRUPTED_HASH, 0, ScoreOutcome.INTERRUPTED, 230, 120, 1, ClearType.Failed), true);
        scores.writeLunaticRave2Attempt(attempt(HASH, 0, ScoreOutcome.INPUT_LOST, 250, 120, 0, ClearType.Failed), true);
        scores.writeLunaticRave2Attempt(attempt(HASH, 0, ScoreOutcome.FINISHED, 260, 130, 0, ClearType.Hard), false);
        scores.writeLunaticRave2Attempt(attempt(HASH, 1, ScoreOutcome.FINISHED, 300, 150, 3, ClearType.Hard), true);
        check(Files.isRegularFile(standardFile) && Files.isRegularFile(lr2File)
                        && Files.isRegularFile(historyFile) && Files.isRegularFile(bestLogFile), "separate LR2 files");

        var reopened = track(new PlayDataAccessor(config));
        int next = 100;
        for (var rule : SecondaryScoringRule.values()) {
            if (rule == SecondaryScoringRule.LR2) continue;
            scores.writeRuleAttempt(rule, attempt(HASH, 0, ScoreOutcome.FINISHED, next, 50, 6, ClearType.Normal), true);
            var separate = reopened.readRuleBest(rule, HASH, 0);
            check(separate != null && separate.getExscore() == next && separate.getRule() == rule.scoreRule()
                    && Files.isRegularFile(profile.resolve("score" + rule.databaseSuffix() + ".db")),
                    "Each timing profile has a separate best and database: " + rule.id());
            next += 10;
        }
        var best = reopened.readLunaticRave2Best(HASH, 0);
        check(best.getClear() == ClearType.Normal.id && best.getExscore() == 220 && best.getCombo() == 110
                        && best.getMinbp() == 5 && best.getPlaycount() == 2 && best.getClearcount() == 1,
                "completed and closed runs update metrics; interrupted, lost input and ineligible do not");
        check(reopened.readLunaticRave2Best(HASH, 1).getExscore() == 300
                        && reopened.readLunaticRave2Best(INTERRUPTED_HASH, 0) == null,
                "best is keyed separately by effective LN mode and chart");
        var standard = reopened.readScoreData(model, 0);
        check(standard.getExscore() == 200 && standard.getCombo() == 150 && standard.getClear() == ClearType.Easy.id,
                "the existing standard best is unchanged after reopening");
        check(Arrays.equals(legacyBytes, Files.readAllBytes(legacy)), "legacy DB remains unchanged");
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + historyFile);
             var statement = connection.createStatement();
             var rows = statement.executeQuery("""
                    SELECT outcome, best_eligible, epg, date FROM scoredatalog ORDER BY rowid
                    """)) {
            String[] outcomes = {"FINISHED", "INTERRUPTED", "FAILED", "INTERRUPTED", "INPUT_LOST", "FINISHED", "FINISHED"};
            int[] eligible = {1, 0, 1, 0, 0, 0, 1};
            int[] exscores = {180, 240, 220, 230, 250, 260, 300};
            for (int i = 0; i < outcomes.length; i++) {
                check(rows.next() && rows.getString(1).equals(outcomes[i]) && rows.getInt(2) == eligible[i]
                                && rows.getInt(3) == exscores[i] / 2 && (i > 1 || rows.getLong(4) == 10 + i),
                        "history retains each run with outcome and judgments, row " + i);
            }
            check(!rows.next(), "one history entry per run");
        }
        check(count(bestLogFile, "scorelog") == 3, "history-only entries never add a best-update log");
        execute(historyFile, """
                CREATE TRIGGER reject_attempt BEFORE INSERT ON scoredatalog
                BEGIN SELECT RAISE(ABORT, 'injected history failure'); END
                """);
        reopened.writeLunaticRave2Attempt(attempt(HASH, 0, ScoreOutcome.FINISHED, 400, 200, 0, ClearType.Hard), true);
        check(reopened.readLunaticRave2Best(HASH, 0).getExscore() == 220
                        && count(bestLogFile, "scorelog") == 3 && count(historyFile, "scoredatalog") == 7,
                "failed history insert rolls back the best and best-update log in other files");
        execute(historyFile, "DROP TRIGGER reject_attempt");
        reopened.writeLunaticRave2Attempt(attempt(HASH, 0, ScoreOutcome.FINISHED, 400, 200, 0, ClearType.Hard), true);
        check(reopened.readLunaticRave2Best(HASH, 0).getExscore() == 400
                        && count(bestLogFile, "scorelog") == 4 && count(historyFile, "scoredatalog") == 8,
                "retry commits all three files once");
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

    private static void execute(Path path, String sql) throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + path);
             var statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    private static ScoreAttempt attempt(String hash, int mode, ScoreOutcome outcome, int exscore, int combo, int minbp, ClearType clear) {
        return new ScoreAttempt(hash, mode, outcome, 250, 200, combo, minbp, clear, 2, 80f,
                List.of(exscore / 2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0));
    }

    private static ScoreAttempt attemptWithMeta(String hash, int mode, ScoreOutcome outcome, int exscore, int combo,
            int minbp, ClearType clear, int option, long seed, long avgjudge, String arrangementSource) {
        var meta = new ScoreMetadata(avgjudge, 0L, 0L, option, seed, 0, null, null, null, null, null,
                Mode.BEAT_7K, null, arrangementSource, null);
        return new ScoreAttempt(hash, mode, outcome, 250, 200, combo, minbp, clear, 2, 80f,
                List.of(exscore / 2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0), -1, -1, meta);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
