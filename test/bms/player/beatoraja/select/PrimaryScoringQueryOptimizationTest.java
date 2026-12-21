package bms.player.beatoraja.select;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import bms.model.BMSModel;
import bms.model.ChartDecoder;
import bms.model.ChartInformation;
import bms.model.Mode;
import bms.player.beatoraja.ClearType;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.ir.IRProcessSupport;
import bms.player.beatoraja.play.AbstractGrooveGauge;
import bms.player.beatoraja.play.SecondaryScoringRule;
import bms.player.beatoraja.song.FolderData;
import bms.player.beatoraja.song.SQLiteSongDatabaseAccessor;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.song.SongDatabaseAccessor;
import bms.player.beatoraja.song.SongDatabaseAccessor.ScoringRuleAssignment;
import bms.player.beatoraja.song.SongDatabaseAccessor.ScoringSource;
import bms.player.beatoraja.song.SongInformationAccessor;

/**
 * Headless regression tests for the universal candidate-set CommandBar scoring optimization:
 * 1) Exact query parity (new resolver fast path vs legacy getAllSongDatas() + Map overload) across
 *    pure BEATORAJA, multi-source BEATORAJA + LR2 (7K + 5K), scorelog-only and secondary rule_log-only
 *    hashes, LEFT OUTER JOIN unplayed songs, songinfo.db INNER JOIN, review.db favorite/hidden/tag,
 *    duplicate sha256 rows, invalid SongData filtering, and #RANDOM ChartScoringPlan + longnoteMode > 0;
 * 2) Candidate pruning count (resolver invoked strictly for scored/logged hashes, never full library)
 *    + SQLite EXPLAIN QUERY PLAN verifying SEARCH via idx_song_sha256 (no full SCAN song);
 * 3) Empty score DBs (0 scored songs -> 0 resolver calls, unplayed queries preserved, scored queries empty);
 * 4) Multi-chunk batch transaction (> PRIMARY_RULES_BATCH_SIZE = 2000 rows) + exception rollback,
 *    autoCommit restoration, and suppressed rollback error handling in populatePrimaryRules;
 * 5) Custom/mock SongDatabaseAccessor fallback via interface default method;
 * 6) Zero-allocation PrimaryScoreDataCache.mode() lookup across all Mode.values() + volatile stop flag
 *    on BarManager.BarContentsLoaderThread.
 */
public final class PrimaryScoringQueryOptimizationTest {

    private PrimaryScoringQueryOptimizationTest() {
    }

    public static void main(String[] args) throws Throwable {
        String prevExplicit = System.getProperty(IRProcessSupport.PLUGIN_CLASSPATH_EXPLICIT);
        String prevClasspath = System.getProperty(IRProcessSupport.PLUGIN_CLASSPATH);
        System.setProperty(IRProcessSupport.PLUGIN_CLASSPATH_EXPLICIT, "true");
        System.setProperty(IRProcessSupport.PLUGIN_CLASSPATH, "");
        try {
            testExactParityPureMultiSourceRandomDuplicatesReviewsAndInfo();
            testCandidatePruningCountAndSqliteIndexPlan();
            testEmptyScoreDatabasesZeroResolverCalls();
            testMultiChunkBatchOver2000AndRollbackAutoCommitRestore();
            testWalConcurrentCommitSingleSnapshotConsistency();
            testResolverExceptionRollbackAndRecovery();
            testCustomSongDatabaseAccessorFallbackCompatibility();
            testModeLookupZeroAllocParityAndVolatileStop();
            System.out.println("PrimaryScoringQueryOptimizationTest passed "
                    + "(parity pure/multi/scorelog-only/RANDOM/reviews/info, pruning+idx_song_sha256, empty DB, >2000 chunk+rollback, WAL snapshot consistency, resolver-exception recovery, custom fallback, 0B mode()+volatile stop)");
        } finally {
            restoreProperty(IRProcessSupport.PLUGIN_CLASSPATH_EXPLICIT, prevExplicit);
            restoreProperty(IRProcessSupport.PLUGIN_CLASSPATH, prevClasspath);
        }
    }

    private static void testExactParityPureMultiSourceRandomDuplicatesReviewsAndInfo() throws Exception {
        Path root = Files.createTempDirectory("primary-opt-parity-");
        try {
            Config config = new Config();
            config.setPlayerpath(root.toString());
            config.setPlayername("test");
            Files.createDirectories(root.resolve("test"));

            PlayDataAccessor data = new PlayDataAccessor(config);
            Path songDbPath = root.resolve("songdata.db");
            Path reviewDbPath = root.resolve("review.db");
            Path infoDbPath = root.resolve("songinfo.db");

            // Create real BMS charts
            BMSModel mPlayed7A = chart7k(root, "played_7k_a", "19");
            BMSModel mPlayed7B = chart7k(root, "played_7k_b", "11");
            BMSModel mPlayed5C = chart5k(root, "played_5k_c");
            BMSModel mUnplayedFavD = chart7k(root, "unplayed_fav_d", "12");
            BMSModel mUnplayedHiddenE = chart7k(root, "unplayed_hidden_e", "13");
            BMSModel mScorelogOnlyF = chart7k(root, "scorelog_only_f", "14");
            BMSModel mRuleLogOnlyG = chart7k(root, "rulelog_only_g", "15");
            BMSModel mDupH = chart7k(root, "dup_hash_h", "16");

            // #RANDOM chart with branch 1 (undefined LN 59) vs branch 2 (taps 19)
            Path randomFile = root.resolve("random_branch.bme");
            Files.writeString(randomFile,
                    "#TITLE Random Branch\n#PLAYER 1\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 a.wav\n"
                            + "#RANDOM 2\n#IF 1\n#00159:0101\n#ENDIF\n#IF 2\n#00119:01\n#ENDIF\n#ENDRANDOM\n#00219:01\n");
            BMSModel randomHold = ChartDecoder.getDecoder(randomFile)
                    .decode(new ChartInformation(randomFile, 1, new int[]{1}));
            BMSModel randomTaps = ChartDecoder.getDecoder(randomFile)
                    .decode(new ChartInformation(randomFile, 1, new int[]{2}));
            BMSModel randomIndexed = ChartDecoder.getDecoder(randomFile)
                    .decode(new ChartInformation(randomFile, 0, new int[]{1}));

            // Populate songinfo.db for played + unplayed songs
            try (SongInformationAccessor infoDb = new SongInformationAccessor(infoDbPath.toString())) {
                infoDb.startUpdate();
                infoDb.update(mPlayed7A);
                infoDb.update(mPlayed7B);
                infoDb.update(mPlayed5C);
                infoDb.update(mUnplayedFavD);
                infoDb.endUpdate();
            }

            try (SQLiteSongDatabaseAccessor songs = new SQLiteSongDatabaseAccessor(
                    songDbPath.toString(), new String[0], reviewDbPath.toString())) {
                SongData sA = new SongData(mPlayed7A, false);
                sA.setContent(SongData.CONTENT_BGA | SongData.CONTENT_TEXT);
                SongData sB = new SongData(mPlayed7B, false);
                sB.setContent(SongData.CONTENT_BGA);
                SongData sC = new SongData(mPlayed5C, false);
                SongData sD = new SongData(mUnplayedFavD, false);
                sD.setContent(SongData.CONTENT_TEXT | SongData.CONTENT_PREVIEW);
                SongData sE = new SongData(mUnplayedHiddenE, false);
                SongData sF = new SongData(mScorelogOnlyF, false);
                SongData sG = new SongData(mRuleLogOnlyG, false);
                SongData sH1 = new SongData(mDupH, false);
                SongData sR = new SongData(randomIndexed, false);

                songs.setSongDatas(new SongData[]{sA, sB, sC, sD, sE, sF, sG, sH1, sR});

                // Insert duplicate sha256 row (distinct path) for mDupH AND an invalid row (empty title) with a scored hash
                String invalidHash = "f".repeat(64);
                try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + songDbPath);
                        Statement st = c.createStatement()) {
                    st.execute("INSERT INTO song (md5, sha256, title, subtitle, genre, artist, subartist, path, folder, mode, notes) "
                            + "VALUES ('" + sH1.getMd5() + "', '" + sH1.getSha256()
                            + "', 'dup_hash_h_copy', '', '', '', '', '" + root.resolve("dup_copy.bme").toString().replace("'", "''")
                            + "', 'folder1', 7, 2)");
                    st.execute("INSERT INTO song (md5, sha256, title, subtitle, genre, artist, subartist, path, folder, mode, notes) "
                            + "VALUES ('" + "e".repeat(32) + "', '" + invalidHash
                            + "', '', '', '', '', '', '" + root.resolve("invalid.bme").toString().replace("'", "''")
                            + "', 'folder1', 7, 2)");
                }

                // Populate review.db via SongReview (favorite, hidden, tag)
                setReview(sA, SongData.FAVORITE_SONG, 0, "fav-a");
                setReview(sB, SongData.FAVORITE_CHART, 0, "fav-b");
                setReview(sD, SongData.FAVORITE_SONG | SongData.FAVORITE_CHART, 0, "unplayed-fav");
                setReview(sE, 0, 1, "hidden-unplayed");
                songs.setSongReviews(new SongData[]{sA, sB, sD, sE});

                // Write canonical beatoraja scores
                writeCanonical(data, mPlayed7A, 2, 0, ClearType.Normal, 0);
                writeCanonical(data, mPlayed7B, 1, 1, ClearType.Hard, 0);
                writeCanonical(data, mPlayed5C, 2, 0, ClearType.Easy, 0);
                writeCanonical(data, mDupH, 1, 0, ClearType.Normal, 0);
                // Also score the invalid-title hash so candidate query touches it and must filter it out via Validatable
                ScoreData invalidScore = new ScoreData(Mode.BEAT_7K);
                invalidScore.setSha256(invalidHash);
                invalidScore.setNotes(2);
                invalidScore.setEpg(2);
                invalidScore.setClear(ClearType.Hard.id);
                invalidScore.setPlaycount(1);
                try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + data.scoreQueryPaths(SecondaryScoringRule.BEATORAJA).score());
                        PreparedStatement ps = c.prepareStatement(
                                "INSERT OR REPLACE INTO score (sha256, mode, clear, epg, lpg, egr, lgr, notes, playcount, date) VALUES (?, 0, 6, 2, 0, 0, 0, 2, 1, 100)")) {
                    ps.setString(1, invalidHash);
                    ps.executeUpdate();
                }

                // Write secondary LR2 native scores (7K and 5K)
                data.writeRuleAttempt(SecondaryScoringRule.LR2, attempt(mPlayed7A, ClearType.Hard, 2, 0, 950, 1000), true);
                data.writeRuleAttempt(SecondaryScoringRule.LR2, attempt(mPlayed5C, ClearType.Normal, 1, 1, 880, 1000), true);

                // Write #RANDOM branch scores (beatoraja lnmode=1 on hold branch, LR2 mode=0 on tap branch)
                writeCanonical(data, randomTaps, 1, 0, ClearType.Easy, 0);
                ScoreData holdScore = new ScoreData(Mode.BEAT_7K);
                holdScore.setSha256(randomHold.getSHA256());
                holdScore.setNotes(3);
                holdScore.setEpg(3);
                holdScore.setClear(ClearType.Hard.id);
                holdScore.setGauge(AbstractGrooveGauge.HARD);
                data.writeScoreData(holdScore, randomHold, 1, true);
                data.writeRuleAttempt(SecondaryScoringRule.LR2, attempt(randomTaps, ClearType.Normal, 0, 2, -1, -1), true);

                // Insert scorelog-only hash F (present ONLY in beatoraja scorelog.db, ABSENT from score.db)
                insertScoreLogOnly(data.scoreQueryPaths(SecondaryScoringRule.BEATORAJA).scorelog(),
                        mScorelogOnlyF.getSHA256(), 0, ClearType.Normal.id, 4, 2);
                // Insert secondary rule_log-only hash G (present ONLY in LR2 scorelog_lr2.db, ABSENT from score_lr2.db & score.db)
                insertScoreLogOnly(data.scoreQueryPaths(SecondaryScoringRule.LR2).scorelog(),
                        mRuleLogOnlyG.getSHA256(), 0, ClearType.Hard.id, 4, 1);

                // --- 1A: Pure BEATORAJA parity ---
                PlayerConfig player = new PlayerConfig();
                player.setGauge(AbstractGrooveGauge.NORMAL);
                player.setPrimaryScoringRule(Mode.BEAT_7K, SecondaryScoringRule.BEATORAJA);
                player.setPrimaryScoringRule(Mode.BEAT_5K, SecondaryScoringRule.BEATORAJA);
                PrimaryScoreDataCache pureCache = new PrimaryScoreDataCache(data, player);

                SongData[] favRes = assertParity(songs, pureCache, data, player,
                        "favorite > 0 ORDER BY song.sha256", null, "pure favorite > 0");
                check(hashes(favRes).contains(mUnplayedFavD.getSHA256()),
                        "unplayed favorite song D must be preserved, not pruned");
                SongData foundD = findByHash(favRes, mUnplayedFavD.getSHA256());
                check(foundD.getFavorite() == (SongData.FAVORITE_SONG | SongData.FAVORITE_CHART)
                                && foundD.getSongReview().getFavorite() == (SongData.FAVORITE_SONG | SongData.FAVORITE_CHART)
                                && "unplayed-fav".equals(foundD.getSongReview().getTag()),
                        "reviewdb favorite & tag must be preserved on unplayed song D, got fav=" + foundD.getFavorite());

                assertParity(songs, pureCache, data, player,
                        "content > 0 ORDER BY song.sha256", null, "pure content > 0");
                SongData[] top3 = assertParity(songs, pureCache, data, player,
                        "score.playcount > 0 ORDER BY score.epg DESC, song.sha256 LIMIT 3", null, "pure playcount > 0 LIMIT 3");
                check(top3.length == 3, "expected 3 scored songs in LIMIT 3, got " + top3.length);
                check(!hashes(top3).contains(invalidHash), "invalid-title scored song must be filtered by Validatable");

                SongData[] unplayed = assertParity(songs, pureCache, data, player,
                        "score.sha256 IS NULL ORDER BY song.sha256", null, "pure LEFT OUTER JOIN unplayed");
                check(hashes(unplayed).contains(mUnplayedFavD.getSHA256())
                                && hashes(unplayed).contains(mUnplayedHiddenE.getSHA256()),
                        "LEFT OUTER JOIN unplayed songs must be preserved");
                SongData foundE = findByHash(unplayed, mUnplayedHiddenE.getSHA256());
                check((foundE.getFavorite() & SongData.INVISIBLE_SONG) != 0
                                && foundE.getSongReview().getHidden() == 1
                                && "hidden-unplayed".equals(foundE.getSongReview().getTag()),
                        "reviewdb hidden/invisible flag & tag must be preserved on unplayed song E, got fav=" + foundE.getFavorite());

                // songinfo.db INNER JOIN parity (both all-info and unplayed-info)
                SongData[] infoAll = assertParity(songs, pureCache, data, player,
                        "information.n > 0 ORDER BY song.sha256", infoDbPath.toString(), "pure songinfo INNER JOIN");
                check(hashes(infoAll).equals(Set.of(mPlayed7A.getSHA256(), mPlayed7B.getSHA256(),
                                mPlayed5C.getSHA256(), mUnplayedFavD.getSHA256())),
                        "songinfo INNER JOIN expected exact 4 songs, got " + hashes(infoAll));
                assertParity(songs, pureCache, data, player,
                        "information.n > 0 AND score.sha256 IS NULL ORDER BY song.sha256", infoDbPath.toString(),
                        "pure songinfo INNER JOIN unplayed");

                // Verify scorelog-only hash F is present in TEMP VIEW scorelog & resolver candidates
                SongData[] logOnlyF = assertParity(songs, pureCache, data, player,
                        "EXISTS (SELECT 1 FROM scorelog sl WHERE sl.sha256 = song.sha256) ORDER BY song.sha256",
                        null, "pure scorelog-only candidate");
                check(hashes(logOnlyF).contains(mScorelogOnlyF.getSHA256()),
                        "scorelog-only hash F must be included by candidate union in pure BEATORAJA mode");

                // --- 1B: Multi-source BEATORAJA + LR2 (7K) + LR2 (5K) parity ---
                player.setPrimaryScoringRule(Mode.BEAT_7K, SecondaryScoringRule.LR2);
                player.setPrimaryScoringRule(Mode.BEAT_5K, SecondaryScoringRule.LR2);
                PrimaryScoreDataCache multiCache = new PrimaryScoreDataCache(data, player);

                assertParity(songs, multiCache, data, player,
                        "score.clear = 6 ORDER BY song.sha256", null, "multi clear=6 (LR2)");
                SongData[] ruleRank = assertParity(songs, multiCache, data, player,
                        "score.rule_score * 100.0 / NULLIF(score.rule_max_score, 0) >= 85.0 ORDER BY score.rule_score DESC",
                        null, "multi native rule_score/rule_max_score");
                check(ruleRank.length == 2
                                && ruleRank[0].getSha256().equals(mPlayed7A.getSHA256())
                                && ruleRank[1].getSha256().equals(mPlayed5C.getSHA256()),
                        "multi-source native rule_score ordering mismatch: " + hashes(ruleRank));
                assertParity(songs, multiCache, data, player,
                        "score.sha256 IS NULL ORDER BY song.sha256", null, "multi unplayed");
                assertParity(songs, multiCache, data, player,
                        "information.n > 0 ORDER BY song.sha256", infoDbPath.toString(), "multi songinfo INNER JOIN");

                // Verify secondary rule_log-only hash G IS present in TEMP VIEW scorelog!
                SongData[] ruleLogG = assertParity(songs, multiCache, data, player,
                        "EXISTS (SELECT 1 FROM scorelog sl WHERE sl.sha256 = song.sha256) ORDER BY song.sha256",
                        null, "multi rule_log-only candidate");
                check(hashes(ruleLogG).contains(mRuleLogOnlyG.getSHA256()),
                        "secondary rule_log-only hash G must be included by candidate union across ALL attached scorelog tables");

                // Duplicate sha256 representative row parity
                assertParity(songs, multiCache, data, player,
                        "song.sha256 = '" + mDupH.getSHA256() + "'", null, "duplicate sha256 representative row");

                // --- 1C: #RANDOM ChartScoringPlan + longnoteMode=0 vs longnoteMode > 0 parity ---
                player.setLnmode(1);
                player.refreshChartScoringPlan(sR.getSha256());
                player.getChartScoringPlan(sR.getSha256()).adopt(randomTaps);
                PrimaryScoreDataCache randomCache0 = new PrimaryScoreDataCache(data, player);
                SongData[] randomLn0 = assertParity(songs, randomCache0, data, player,
                        "song.sha256 = '" + sR.getSha256() + "' AND score.clear = " + ClearType.Normal.id,
                        null, "RANDOM branch with longnoteMode=0");
                check(randomLn0.length == 1, "expected RANDOM tap branch LR2 Normal clear match");

                // Switch to hold branch + longnoteMode=1 (LN removal) -> resolves to mode-0 LR2 record identically!
                player.refreshChartScoringPlan(sR.getSha256());
                player.getChartScoringPlan(sR.getSha256()).adopt(randomHold);
                player.setLongnoteMode(1);
                player.setLongnoteRate(1);
                PrimaryScoreDataCache randomCacheLnMod = new PrimaryScoreDataCache(data, player);
                SongData[] randomLnMod = assertParity(songs, randomCacheLnMod, data, player,
                        "song.sha256 = '" + sR.getSha256() + "' AND score.clear = " + ClearType.Normal.id,
                        null, "RANDOM branch with longnoteMode > 0");
                check(randomLnMod.length == 1, "expected RANDOM longnoteMode > 0 parity match");
            }
        } finally {
            deleteTreeBestEffort(root);
        }
    }

    private static void testCandidatePruningCountAndSqliteIndexPlan() throws Exception {
        Path root = Files.createTempDirectory("primary-opt-prune-");
        try {
            Config config = new Config();
            config.setPlayerpath(root.toString());
            config.setPlayername("test");
            Files.createDirectories(root.resolve("test"));

            PlayDataAccessor data = new PlayDataAccessor(config);
            Path songDbPath = root.resolve("songdata.db");

            try (SQLiteSongDatabaseAccessor songs = new SQLiteSongDatabaseAccessor(songDbPath.toString(), new String[0])) {
                // Insert 300 distinct valid songs (50 marked favorite=1)
                List<String> allHashes = insertSyntheticSongs(songDbPath, 300, 50);

                // Score strictly 5 distinct hashes:
                // 3 in beatoraja score.db, 1 ONLY in beatoraja scorelog.db, 1 ONLY in secondary LR2 score_lr2.db
                String hScore0 = allHashes.get(10);
                String hScore1 = allHashes.get(20);
                String hScore2 = allHashes.get(30);
                String hLogOnly = allHashes.get(40);
                String hLr2Only = allHashes.get(50);

                var basePaths = data.scoreQueryPaths(SecondaryScoringRule.BEATORAJA);
                var lr2Paths = data.scoreQueryPaths(SecondaryScoringRule.LR2);
                // Ensure LR2 DBs exist with tables by writing one rule attempt for hLr2Only
                PlayDataAccessor.ScoreAttempt lr2Attempt = new PlayDataAccessor.ScoreAttempt(
                        hLr2Only, 0, PlayDataAccessor.ScoreOutcome.FINISHED, 2, 2, 1, 0,
                        ClearType.Normal, AbstractGrooveGauge.NORMAL, 90,
                        List.of(2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0), 900, 1000);
                data.writeRuleAttempt(SecondaryScoringRule.LR2, lr2Attempt, true);

                insertScoreRows(basePaths.score(), List.of(hScore0, hScore1, hScore2));
                insertScoreLogOnly(basePaths.scorelog(), hLogOnly, 0, ClearType.Normal.id, 10, 5);

                List<ScoringSource> sources = List.of(
                        new ScoringSource(SecondaryScoringRule.BEATORAJA.id(), basePaths.score(), basePaths.scorelog()),
                        new ScoringSource(SecondaryScoringRule.LR2.id(), lr2Paths.score(), lr2Paths.scorelog()));

                AtomicInteger resolverCalls = new AtomicInteger();
                Set<String> resolvedHashes = new HashSet<>();
                Function<SongData, ScoringRuleAssignment> countingResolver = song -> {
                    resolverCalls.incrementAndGet();
                    resolvedHashes.add(song.getSha256());
                    String rule = hLr2Only.equals(song.getSha256())
                            ? SecondaryScoringRule.LR2.id()
                            : SecondaryScoringRule.BEATORAJA.id();
                    return new ScoringRuleAssignment(rule, 0);
                };

                SongData[] favResult = songs.getSongDatasForScoring(
                        "favorite > 0 ORDER BY song.sha256", sources, countingResolver, null, 0);
                check(resolverCalls.get() == 5,
                        "resolver must be invoked EXACTLY 5 times (not 300), got " + resolverCalls.get());
                check(resolvedHashes.equals(Set.of(hScore0, hScore1, hScore2, hLogOnly, hLr2Only)),
                        "resolved hash set mismatch: " + resolvedHashes);
                check(favResult.length == 50,
                        "LEFT OUTER JOIN favorite > 0 must still return all 50 favorite songs (including unplayed), got "
                                + favResult.length);

                // Verify EXPLAIN QUERY PLAN uses SEARCH with idx_song_sha256 (zero full-table SCAN song)
                try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + songDbPath);
                        Statement st = c.createStatement()) {
                    st.execute("ATTACH DATABASE '" + basePaths.score().replace("'", "''") + "' AS scoredb");
                    st.execute("ATTACH DATABASE '" + basePaths.scorelog().replace("'", "''") + "' AS scorelogdb");
                    st.execute("ATTACH DATABASE '" + lr2Paths.score().replace("'", "''") + "' AS rule_score1");
                    st.execute("ATTACH DATABASE '" + lr2Paths.scorelog().replace("'", "''") + "' AS rule_log1");
                    String candidateSql = "SELECT * FROM main.song WHERE sha256 IN ("
                            + "SELECT sha256 FROM scoredb.score WHERE sha256 IS NOT NULL "
                            + "UNION SELECT sha256 FROM scorelogdb.scorelog WHERE sha256 IS NOT NULL "
                            + "UNION SELECT sha256 FROM rule_score1.score WHERE sha256 IS NOT NULL "
                            + "UNION SELECT sha256 FROM rule_log1.scorelog WHERE sha256 IS NOT NULL"
                            + ") GROUP BY sha256";
                    List<String> planLines = new ArrayList<>();
                    try (ResultSet rs = st.executeQuery("EXPLAIN QUERY PLAN " + candidateSql)) {
                        while (rs.next()) {
                            planLines.add(rs.getString("detail"));
                        }
                    }
                    String joinedPlan = String.join("\n", planLines);
                    check(planLines.stream().anyMatch(d -> d.contains("SEARCH") && d.contains("idx_song_sha256")),
                            "EXPLAIN QUERY PLAN must SEARCH main.song using idx_song_sha256:\n" + joinedPlan);
                    check(planLines.stream().noneMatch(d -> d.contains("SCAN song") || d.contains("SCAN main.song")),
                            "EXPLAIN QUERY PLAN must NOT full-table SCAN song:\n" + joinedPlan);
                }
            }
        } finally {
            deleteTreeBestEffort(root);
        }
    }

    private static void testEmptyScoreDatabasesZeroResolverCalls() throws Exception {
        Path root = Files.createTempDirectory("primary-opt-empty-");
        try {
            Config config = new Config();
            config.setPlayerpath(root.toString());
            config.setPlayername("test");
            Files.createDirectories(root.resolve("test"));

            PlayDataAccessor data = new PlayDataAccessor(config);
            Path songDbPath = root.resolve("songdata.db");

            try (SQLiteSongDatabaseAccessor songs = new SQLiteSongDatabaseAccessor(songDbPath.toString(), new String[0])) {
                insertSyntheticSongs(songDbPath, 20, 10);
                var basePaths = data.scoreQueryPaths(SecondaryScoringRule.BEATORAJA);
                List<ScoringSource> sources = List.of(
                        new ScoringSource(SecondaryScoringRule.BEATORAJA.id(), basePaths.score(), basePaths.scorelog()));

                AtomicInteger resolverCalls = new AtomicInteger();
                Function<SongData, ScoringRuleAssignment> countingResolver = song -> {
                    resolverCalls.incrementAndGet();
                    return new ScoringRuleAssignment(SecondaryScoringRule.BEATORAJA.id(), 0);
                };

                SongData[] unplayedFavs = songs.getSongDatasForScoring(
                        "favorite > 0 ORDER BY song.sha256", sources, countingResolver, null, 0);
                check(resolverCalls.get() == 0,
                        "empty score DBs must invoke resolver 0 times, got " + resolverCalls.get());
                check(unplayedFavs.length == 10,
                        "empty score DBs must still return all 10 unplayed favorite songs, got " + unplayedFavs.length);

                SongData[] played = songs.getSongDatasForScoring(
                        "score.playcount > 0", sources, countingResolver, null, 0);
                check(resolverCalls.get() == 0 && played.length == 0,
                        "empty score DBs must return 0 played songs with 0 resolver calls");
            }
        } finally {
            deleteTreeBestEffort(root);
        }
    }

    private static void testMultiChunkBatchOver2000AndRollbackAutoCommitRestore() throws Exception {
        // Verify PRIMARY_RULES_BATCH_SIZE == 2000 via reflection
        Field batchField = SQLiteSongDatabaseAccessor.class.getDeclaredField("PRIMARY_RULES_BATCH_SIZE");
        batchField.setAccessible(true);
        int batchSize = batchField.getInt(null);
        check(batchSize == 2000, "expected PRIMARY_RULES_BATCH_SIZE == 2000, got " + batchSize);

        Path root = Files.createTempDirectory("primary-opt-chunk-");
        try {
            Config config = new Config();
            config.setPlayerpath(root.toString());
            config.setPlayername("test");
            Files.createDirectories(root.resolve("test"));

            PlayDataAccessor data = new PlayDataAccessor(config);
            Path songDbPath = root.resolve("songdata.db");

            // Part A: 2,350 scored songs (> 2000 batch size -> 2 chunks: 2000 + 350)
            final int totalScored = 2350;
            try (SQLiteSongDatabaseAccessor songs = new SQLiteSongDatabaseAccessor(songDbPath.toString(), new String[0])) {
                List<String> hashes = insertSyntheticSongs(songDbPath, totalScored, 0);
                var basePaths = data.scoreQueryPaths(SecondaryScoringRule.BEATORAJA);
                insertScoreRowsWithAscendingEpg(basePaths.score(), hashes);

                List<ScoringSource> sources = List.of(
                        new ScoringSource(SecondaryScoringRule.BEATORAJA.id(), basePaths.score(), basePaths.scorelog()));
                AtomicInteger resolverCalls = new AtomicInteger();
                SongData[] results = songs.getSongDatasForScoring(
                        "score.playcount > 0 ORDER BY score.epg DESC",
                        sources,
                        song -> {
                            resolverCalls.incrementAndGet();
                            return new ScoringRuleAssignment(SecondaryScoringRule.BEATORAJA.id(), 0);
                        },
                        null,
                        0);
                check(resolverCalls.get() == totalScored,
                        "expected resolver called 2350 times, got " + resolverCalls.get());
                check(results.length == totalScored,
                        "expected all 2350 multi-chunk scored rows returned, got " + results.length);
                check(hashes.get(totalScored - 1).equals(results[0].getSha256())
                                && hashes.get(0).equals(results[totalScored - 1].getSha256()),
                        "multi-chunk ORDER BY score.epg DESC ordering mismatch");
            }

            // Part B: Exception inside populatePrimaryRules on chunk 2 rolls back chunk 1 and restores autoCommit=true
            Method populateMethod = SQLiteSongDatabaseAccessor.class.getDeclaredMethod(
                    "populatePrimaryRules", Connection.class, Statement.class, Map.class, Map.class);
            populateMethod.setAccessible(true);

            Map<String, String> rules2100 = new LinkedHashMap<>();
            Map<String, Integer> modes2100 = new HashMap<>();
            for (int i = 0; i < 2100; i++) {
                String h = String.format("%064x", i + 1);
                rules2100.put(h, "beatoraja");
                modes2100.put(h, 0);
            }

            try (Connection realConn = DriverManager.getConnection("jdbc:sqlite::memory:");
                    Statement realStmt = realConn.createStatement()) {
                check(realConn.getAutoCommit(), "fresh SQLite connection starts with autoCommit=true");

                AtomicInteger batchExecCount = new AtomicInteger();
                AtomicBoolean rollbackCalled = new AtomicBoolean();
                SQLException injectedPrimary = new SQLException("injected chunk-2 executeBatch failure");

                Connection proxyConn = wrapConnectionForFailure(realConn, batchExecCount, 2,
                        injectedPrimary, rollbackCalled, null);
                SQLException caught = invokePopulateExpectingSqlException(
                        populateMethod, proxyConn, realStmt, rules2100, modes2100);
                check(caught == injectedPrimary, "primary SQLException must propagate untouched: " + caught);
                check(batchExecCount.get() == 2, "expected failure on 2nd executeBatch chunk, got " + batchExecCount.get());
                check(rollbackCalled.get(), "rollback() must be called when executeBatch fails");
                check(realConn.getAutoCommit(), "autoCommit=true must be restored after rollback");
                try (ResultSet rs = realStmt.executeQuery("SELECT COUNT(*) FROM primary_rules")) {
                    check(rs.next() && rs.getInt(1) == 0,
                            "rolled-back transaction must leave 0 rows in primary_rules, found " + rs.getInt(1));
                }
            }

            // Part C: Secondary rollback failure must be attached as suppressed without masking primary exception
            try (Connection realConn = DriverManager.getConnection("jdbc:sqlite::memory:");
                    Statement realStmt = realConn.createStatement()) {
                AtomicInteger batchExecCount = new AtomicInteger();
                AtomicBoolean rollbackCalled = new AtomicBoolean();
                SQLException injectedPrimary = new SQLException("primary batch error");
                SQLException injectedRollback = new SQLException("secondary rollback error");

                Connection proxyConn = wrapConnectionForFailure(realConn, batchExecCount, 1,
                        injectedPrimary, rollbackCalled, injectedRollback);
                SQLException caught = invokePopulateExpectingSqlException(
                        populateMethod, proxyConn, realStmt, rules2100, modes2100);
                check(caught == injectedPrimary, "primary exception must not be masked by rollback failure");
                check(rollbackCalled.get(), "rollback() must be attempted");
                check(Arrays.asList(caught.getSuppressed()).contains(injectedRollback),
                        "rollback failure must be attached via addSuppressed");
                check(realConn.getAutoCommit(), "autoCommit=true must still be restored even when rollback throws");
            }
        } finally {
            deleteTreeBestEffort(root);
        }
    }

    private static void testWalConcurrentCommitSingleSnapshotConsistency() throws Exception {
        // First prove a fresh non-WAL score.db retains its original non-WAL journal mode after getSongDatasForScoring
        Path nonWalRoot = Files.createTempDirectory("primary-opt-nonwal-");
        try {
            Config cfg = new Config();
            cfg.setPlayerpath(nonWalRoot.toString());
            cfg.setPlayername("test");
            Files.createDirectories(nonWalRoot.resolve("test"));
            PlayDataAccessor data = new PlayDataAccessor(cfg);
            Path songDbPath = nonWalRoot.resolve("songdata.db");
            var basePaths = data.scoreQueryPaths(SecondaryScoringRule.BEATORAJA);
            String modeBefore = readJournalMode(basePaths.score());
            check(!"wal".equalsIgnoreCase(modeBefore),
                    "fresh test score.db must start non-WAL, got " + modeBefore);
            try (SQLiteSongDatabaseAccessor songs = new SQLiteSongDatabaseAccessor(songDbPath.toString(), new String[0])) {
                List<String> hashes = insertSyntheticSongs(songDbPath, 2, 0);
                insertScoreRows(basePaths.score(), List.of(hashes.get(0)));
                List<ScoringSource> sources = List.of(
                        new ScoringSource(SecondaryScoringRule.BEATORAJA.id(), basePaths.score(), basePaths.scorelog()));
                SongData[] res = songs.getSongDatasForScoring("score.playcount > 0", sources,
                        s -> new ScoringRuleAssignment(SecondaryScoringRule.BEATORAJA.id(), 0), null, 0);
                check(res.length == 1, "non-WAL baseline query must return 1 scored row");
            }
            String modeAfter = readJournalMode(basePaths.score());
            check(modeBefore.equalsIgnoreCase(modeAfter) && !"wal".equalsIgnoreCase(modeAfter),
                    "production getSongDatasForScoring must not switch non-WAL score.db to WAL: before="
                            + modeBefore + " after=" + modeAfter);
        } finally {
            deleteTreeBestEffort(nonWalRoot);
        }

        // Scenario 1 (T287): Seed A(playcount=1), B(unplayed). Mid-resolver concurrent WAL tx commits A=2, B=2.
        // Query for score.playcount = 2 MUST see consistent pre-commit snapshot (0 rows, NEVER torn [A]!),
        // and the immediate follow-up query for score.playcount = 2 MUST see [A, B].
        runWalConcurrentScenario(false);

        // Scenario 2 (T287): Same seed + concurrent WAL tx committing A=2, B=2 mid-resolver.
        // Query for score.playcount = 1 MUST see [A] from the pinned pre-commit snapshot,
        // and the immediate follow-up query for score.playcount = 2 MUST see [A, B].
        runWalConcurrentScenario(true);
    }

    private static void runWalConcurrentScenario(boolean queryPlaycountOne) throws Exception {
        Path root = Files.createTempDirectory(queryPlaycountOne ? "primary-opt-wal-s2-" : "primary-opt-wal-s1-");
        try {
            Config cfg = new Config();
            cfg.setPlayerpath(root.toString());
            cfg.setPlayername("test");
            Files.createDirectories(root.resolve("test"));

            PlayDataAccessor data = new PlayDataAccessor(cfg);
            Path songDbPath = root.resolve("songdata.db");
            var basePaths = data.scoreQueryPaths(SecondaryScoringRule.BEATORAJA);

            // Enable WAL strictly on the test's temporary score.db & scorelog.db so concurrent writer commits mid-resolver
            check("wal".equalsIgnoreCase(setJournalModeWal(basePaths.score())), "failed to set WAL on test score.db");
            check("wal".equalsIgnoreCase(setJournalModeWal(basePaths.scorelog())), "failed to set WAL on test scorelog.db");

            try (SQLiteSongDatabaseAccessor songs = new SQLiteSongDatabaseAccessor(songDbPath.toString(), new String[0])) {
                List<String> hashes = insertSyntheticSongs(songDbPath, 2, 0);
                String hashA = hashes.get(0);
                String hashB = hashes.get(1);
                // Seed A with playcount = 1; B remains unplayed (no row in score.db)
                insertScoreRows(basePaths.score(), List.of(hashA));

                List<ScoringSource> sources = List.of(
                        new ScoringSource(SecondaryScoringRule.BEATORAJA.id(), basePaths.score(), basePaths.scorelog()));

                AtomicInteger resolverCalls = new AtomicInteger();
                AtomicBoolean writerCommitted = new AtomicBoolean();
                AtomicReference<Throwable> writerFailure = new AtomicReference<>();

                Function<SongData, ScoringRuleAssignment> concurrentTriggerResolver = song -> {
                    resolverCalls.incrementAndGet();
                    if (hashA.equals(song.getSha256()) && !writerCommitted.get()) {
                        Thread writer = new Thread(() -> {
                            try (Connection wc = DriverManager.getConnection("jdbc:sqlite:" + basePaths.score())) {
                                try (Statement pragma = wc.createStatement()) {
                                    pragma.execute("PRAGMA busy_timeout=5000");
                                }
                                wc.setAutoCommit(false);
                                try (PreparedStatement upd = wc.prepareStatement(
                                        "UPDATE score SET playcount = 2 WHERE sha256 = ?");
                                        PreparedStatement ins = wc.prepareStatement(
                                                "INSERT INTO score (sha256, mode, clear, epg, lpg, egr, lgr, notes, playcount, date) "
                                                        + "VALUES (?, 0, 5, 50, 0, 0, 0, 100, 2, 2000)")) {
                                    upd.setString(1, hashA);
                                    int updated = upd.executeUpdate();
                                    if (updated != 1) {
                                        throw new IllegalStateException("Expected 1 updated row for A, got " + updated);
                                    }
                                    ins.setString(1, hashB);
                                    ins.executeUpdate();
                                    wc.commit();
                                    writerCommitted.set(true);
                                } catch (Throwable t) {
                                    try { wc.rollback(); } catch (Throwable ignored) { }
                                    throw t;
                                }
                            } catch (Throwable t) {
                                writerFailure.set(t);
                            }
                        }, "wal-concurrent-score-writer");
                        writer.start();
                        try {
                            writer.join(5_000L);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            writerFailure.set(e);
                        }
                        if (writer.isAlive()) {
                            writer.interrupt();
                            throw new AssertionError("Concurrent WAL score writer timed out (blocked instead of committing)");
                        }
                        if (writerFailure.get() != null) {
                            throw new AssertionError("Concurrent WAL score writer failed", writerFailure.get());
                        }
                    }
                    return new ScoringRuleAssignment(SecondaryScoringRule.BEATORAJA.id(), 0);
                };

                String initialSql = queryPlaycountOne
                        ? "score.playcount = 1 ORDER BY song.sha256"
                        : "score.playcount = 2 ORDER BY song.sha256";
                SongData[] snapshotResult = songs.getSongDatasForScoring(
                        initialSql, sources, concurrentTriggerResolver, null, 0);

                check(writerCommitted.get(), "concurrent WAL writer must commit BEFORE resolver returns");
                check(resolverCalls.get() == 1,
                        "candidate query before concurrent commit must see only A (1 candidate), got " + resolverCalls.get());
                if (queryPlaycountOne) {
                    check(snapshotResult.length == 1 && hashA.equals(snapshotResult[0].getSha256()),
                            "Scenario 2 (playcount=1) must observe pinned pre-commit snapshot [A], got "
                                    + hashes(snapshotResult));
                } else {
                    check(snapshotResult.length == 0,
                            "Scenario 1 (playcount=2) must observe consistent pre-commit snapshot [] (never torn [A]), got "
                                    + hashes(snapshotResult));
                }

                // Follow-up fresh query MUST now observe both committed rows [A, B] at playcount = 2
                SongData[] postCommitResult = songs.getSongDatasForScoring(
                        "score.playcount = 2 ORDER BY song.sha256",
                        sources,
                        s -> new ScoringRuleAssignment(SecondaryScoringRule.BEATORAJA.id(), 0),
                        null,
                        0);
                check(postCommitResult.length == 2
                                && hashA.equals(postCommitResult[0].getSha256())
                                && hashB.equals(postCommitResult[1].getSha256()),
                        "follow-up query must observe both committed rows [A, B], got " + hashes(postCommitResult));
            }
        } finally {
            deleteTreeBestEffort(root);
        }
    }

    private static void testResolverExceptionRollbackAndRecovery() throws Exception {
        Path root = Files.createTempDirectory("primary-opt-resolver-throw-");
        try {
            Config cfg = new Config();
            cfg.setPlayerpath(root.toString());
            cfg.setPlayername("test");
            Files.createDirectories(root.resolve("test"));

            PlayDataAccessor data = new PlayDataAccessor(cfg);
            Path songDbPath = root.resolve("songdata.db");
            var basePaths = data.scoreQueryPaths(SecondaryScoringRule.BEATORAJA);

            try (SQLiteSongDatabaseAccessor songs = new SQLiteSongDatabaseAccessor(songDbPath.toString(), new String[0])) {
                List<String> hashes = insertSyntheticSongs(songDbPath, 2, 0);
                String hashA = hashes.get(0);
                String hashB = hashes.get(1);
                insertScoreRows(basePaths.score(), List.of(hashA, hashB));

                List<ScoringSource> sources = List.of(
                        new ScoringSource(SecondaryScoringRule.BEATORAJA.id(), basePaths.score(), basePaths.scorelog()));

                // Throwing from resolver inside outer DEFERRED tx must return SongData.EMPTY without throwing or leaking a lock
                AtomicInteger throwingCalls = new AtomicInteger();
                SongData[] failedResult = songs.getSongDatasForScoring(
                        "score.playcount > 0",
                        sources,
                        song -> {
                            throwingCalls.incrementAndGet();
                            throw new RuntimeException("injected resolver failure inside DEFERRED snapshot");
                        },
                        null,
                        0);
                check(throwingCalls.get() == 1, "resolver should fail on first candidate, got calls=" + throwingCalls.get());
                check(failedResult.length == 0, "resolver exception must return SongData.EMPTY cleanly");

                // Prove no uncommitted transaction / read lock was leaked on score.db or songdata.db
                try (Connection wc = DriverManager.getConnection("jdbc:sqlite:" + basePaths.score());
                        Statement st = wc.createStatement()) {
                    st.execute("PRAGMA busy_timeout=2000");
                    int updated = st.executeUpdate("UPDATE score SET playcount = 3 WHERE sha256 = '" + hashA + "'");
                    check(updated == 1, "independent writer on score.db must not be blocked after resolver rollback");
                }

                // Immediate follow-up query on the SAME SQLiteSongDatabaseAccessor must succeed cleanly
                SongData[] recovered = songs.getSongDatasForScoring(
                        "score.playcount > 0 ORDER BY song.sha256",
                        sources,
                        song -> new ScoringRuleAssignment(SecondaryScoringRule.BEATORAJA.id(), 0),
                        null,
                        0);
                check(recovered.length == 2
                                && hashA.equals(recovered[0].getSha256())
                                && hashB.equals(recovered[1].getSha256()),
                        "follow-up query after resolver failure must recover cleanly, got " + hashes(recovered));
            }
        } finally {
            deleteTreeBestEffort(root);
        }
    }

    private static String readJournalMode(String dbPath) throws SQLException {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA journal_mode")) {
            return rs.next() ? rs.getString(1) : "";
        }
    }

    private static String setJournalModeWal(String dbPath) throws SQLException {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA journal_mode=WAL")) {
            return rs.next() ? rs.getString(1) : "";
        }
    }

    private static void testCustomSongDatabaseAccessorFallbackCompatibility() throws Exception {
        Path root = Files.createTempDirectory("primary-opt-custom-");
        try {
            Config config = new Config();
            config.setPlayerpath(root.toString());
            config.setPlayername("test");
            Files.createDirectories(root.resolve("test"));

            PlayDataAccessor data = new PlayDataAccessor(config);
            PlayerConfig player = new PlayerConfig();
            player.setGauge(AbstractGrooveGauge.NORMAL);
            player.setLr2Mode(true);
            PrimaryScoreDataCache cache = new PrimaryScoreDataCache(data, player);

            SongData s7 = new SongData();
            s7.setSha256("1".repeat(64));
            s7.setTitle("Custom 7K");
            s7.setMode(Mode.BEAT_7K.id);
            SongData s5 = new SongData();
            s5.setSha256("2".repeat(64));
            s5.setTitle("Custom 24K Fallback");
            s5.setMode(Mode.KEYBOARD_24K.id);
            SongData[] allSongs = new SongData[]{s7, s5};

            AtomicInteger getAllCalls = new AtomicInteger();
            AtomicInteger mapOverloadCalls = new AtomicInteger();
            Map<String, String> capturedRules = new HashMap<>();
            Map<String, Integer> capturedModes = new HashMap<>();

            // Minimal custom SongDatabaseAccessor that intentionally does NOT override the new resolver method
            SongDatabaseAccessor customDb = new SongDatabaseAccessor() {
                @Override public SongData[] getAllSongDatas() {
                    getAllCalls.incrementAndGet();
                    return allSongs;
                }
                @Override public SongData[] getSongDatasForScoring(String sql, List<ScoringSource> sources,
                        Map<String, String> rules, Map<String, Integer> modes, String info, int lnmode) {
                    mapOverloadCalls.incrementAndGet();
                    capturedRules.putAll(rules);
                    capturedModes.putAll(modes);
                    return new SongData[]{s7};
                }
                @Override public SongData[] getSongDatas(String key, String value) { return SongData.EMPTY; }
                @Override public SongData[] getSongDatas(String[] hashes) { return SongData.EMPTY; }
                @Override public SongData[] getSongDatas(String sql, String score, String scorelog, String info) { return SongData.EMPTY; }
                @Override public void setSongDatas(SongData[] songs) { }
                @Override public SongData[] getSongDatasByText(String text) { return SongData.EMPTY; }
                @Override public FolderData[] getFolderDatas(String key, String value) { return new FolderData[0]; }
                @Override public void updateSongDatas(String updatepath, String[] bmsroot, boolean updateAll, SongInformationAccessor info) { }
            };

            SongData[] res = cache.querySongs(customDb, "score.clear > 0", null);
            check(getAllCalls.get() == 1 && mapOverloadCalls.get() == 1,
                    "custom SongDatabaseAccessor must fall back via default resolver method to getAllSongDatas -> Map overload");
            check(res.length == 1 && res[0] == s7, "expected fallback result [s7]");
            check(SecondaryScoringRule.LR2.id().equals(capturedRules.get(s7.getSha256()))
                            && SecondaryScoringRule.BEATORAJA.id().equals(capturedRules.get(s5.getSha256())),
                    "fallback default method must populate resolved rules accurately: " + capturedRules);
            check(Integer.valueOf(0).equals(capturedModes.get(s7.getSha256()))
                            && Integer.valueOf(0).equals(capturedModes.get(s5.getSha256())),
                    "fallback default method must populate resolved modes accurately: " + capturedModes);

            // Empty sources via default method returns SongData.EMPTY without calling getAllSongDatas()
            SongData[] emptyRes = customDb.getSongDatasForScoring(
                    "score.clear > 0", List.of(), s -> new ScoringRuleAssignment("beatoraja", 0), null, 0);
            check(emptyRes.length == 0 && getAllCalls.get() == 1,
                    "default resolver method with empty sources must short-circuit without calling getAllSongDatas()");
        } finally {
            deleteTreeBestEffort(root);
        }
    }

    private static void testModeLookupZeroAllocParityAndVolatileStop() throws Throwable {
        // 1) PrimaryScoreDataCache.mode(SongData) resolves every Mode.values() ID and unknown IDs -> null
        Method modeMethod = PrimaryScoreDataCache.class.getDeclaredMethod("mode", SongData.class);
        modeMethod.setAccessible(true);

        SongData probe = new SongData();
        for (Mode m : Mode.values()) {
            Mode expected = m.id == Mode.POPN_9K.id ? Mode.POPN_9K
                    : Arrays.stream(Mode.values()).filter(x -> x.id == m.id).findFirst().orElse(null);
            probe.setMode(m.id);
            Mode actual = (Mode) modeMethod.invoke(null, probe);
            check(actual == expected, "mode(" + m.id + ") expected " + expected + ", got " + actual);
        }
        BMSModel model5k = new BMSModel();
        model5k.setMode(Mode.POPN_5K);
        model5k.setAllTimeLine(new bms.model.TimeLine[0]);
        SongData decoded5k = new SongData(model5k, false, false);
        check(modeMethod.invoke(null, decoded5k) == Mode.POPN_5K,
                "decoded POPN_5K model must retain POPN_5K instead of indexed mode(9) POPN_9K");
        for (int unknownId : new int[]{-999, 0, 9999}) {
            boolean isKnown = Arrays.stream(Mode.values()).anyMatch(m -> m.id == unknownId);
            if (!isKnown) {
                probe.setMode(unknownId);
                check(modeMethod.invoke(null, probe) == null, "unknown mode id " + unknownId + " must return null");
            }
        }

        // Verify 0 B steady-state allocation via direct method handle (avoiding reflective Object[] boxing)
        var lookup = java.lang.invoke.MethodHandles.privateLookupIn(
                PrimaryScoreDataCache.class, java.lang.invoke.MethodHandles.lookup());
        var mh = lookup.findStatic(PrimaryScoreDataCache.class, "mode",
                java.lang.invoke.MethodType.methodType(Mode.class, SongData.class));
        Mode[] allModes = Mode.values();
        Mode[] expectedByIndex = new Mode[allModes.length];
        SongData[] songsByMode = new SongData[allModes.length];
        for (int i = 0; i < allModes.length; i++) {
            final int id = allModes[i].id;
            expectedByIndex[i] = id == Mode.POPN_9K.id ? Mode.POPN_9K
                    : Arrays.stream(allModes).filter(x -> x.id == id).findFirst().orElse(null);
            songsByMode[i] = new SongData();
            songsByMode[i].setMode(id);
        }
        // Warm up
        for (int iter = 0; iter < 500; iter++) {
            for (SongData s : songsByMode) {
                Mode m = (Mode) mh.invokeExact(s);
                if (m == null) throw new AssertionError("null mode");
            }
        }
        var bean = ManagementFactory.getThreadMXBean();
        if (bean instanceof com.sun.management.ThreadMXBean tmx && tmx.isThreadAllocatedMemorySupported()) {
            tmx.setThreadAllocatedMemoryEnabled(true);
            long tid = Thread.currentThread().getId();
            tmx.getThreadAllocatedBytes(tid);
            boolean allOk = true;
            long before = tmx.getThreadAllocatedBytes(tid);
            for (int i = 0; i < songsByMode.length; i++) {
                Mode m = (Mode) mh.invokeExact(songsByMode[i]);
                if (m != expectedByIndex[i]) allOk = false;
            }
            long after = tmx.getThreadAllocatedBytes(tid);
            check(allOk, "mode() mismatch during alloc check");
            check(after - before == 0L, "PrimaryScoreDataCache.mode() must allocate 0 B, allocated " + (after - before));
        }

        // 2) BarManager$BarContentsLoaderThread.stop must be volatile
        Class<?> loaderClass = Class.forName("bms.player.beatoraja.select.BarManager$BarContentsLoaderThread");
        Field stopField = loaderClass.getDeclaredField("stop");
        check(Modifier.isVolatile(stopField.getModifiers()),
                "BarManager$BarContentsLoaderThread.stop must be volatile, modifiers=" + Modifier.toString(stopField.getModifiers()));
    }

    private static SongData[] assertParity(SQLiteSongDatabaseAccessor songs, PrimaryScoreDataCache cache,
            PlayDataAccessor data, PlayerConfig player, String sql, String infoPath, String label) {
        // New optimized resolver path
        SongData[] actual = cache.querySongs(songs, sql, infoPath);

        // Legacy getAllSongDatas() + Map overload path
        List<ScoringSource> sources = buildSources(data, player);
        int lnmode = player.getLnmode();
        Map<String, String> applied = new HashMap<>();
        Map<String, Integer> modes = new HashMap<>();
        for (SongData s : songs.getAllSongDatas()) {
            applied.put(s.getSha256(), cache.effectiveRule(s, lnmode).id());
            modes.put(s.getSha256(), cache.scoringMode(s, lnmode));
        }
        SongData[] expected = songs.getSongDatasForScoring(sql, sources, applied, modes, infoPath, lnmode);

        check(actual.length == expected.length,
                "[" + label + "] length mismatch: optimized=" + actual.length + " legacy=" + expected.length
                        + " (opt=" + hashes(actual) + ", leg=" + hashes(expected) + ")");
        for (int i = 0; i < expected.length; i++) {
            SongData a = actual[i];
            SongData e = expected[i];
            check(Objects.equals(a.getSha256(), e.getSha256())
                            && Objects.equals(a.getTitle(), e.getTitle())
                            && Objects.equals(a.getPath(), e.getPath())
                            && a.getFavorite() == e.getFavorite()
                            && Objects.equals(a.getTag(), e.getTag())
                            && a.getSongReview().getFavorite() == e.getSongReview().getFavorite()
                            && a.getSongReview().getHidden() == e.getSongReview().getHidden()
                            && Objects.equals(a.getSongReview().getTag(), e.getSongReview().getTag())
                            && a.getContent() == e.getContent()
                            && a.getLevel() == e.getLevel(),
                    "[" + label + "] row " + i + " mismatch: optimized=(" + a.getSha256() + "," + a.getTitle()
                            + ",fav=" + a.getFavorite() + ",revHid=" + a.getSongReview().getHidden() + ",tag=" + a.getTag()
                            + ") vs legacy=(" + e.getSha256() + "," + e.getTitle()
                            + ",fav=" + e.getFavorite() + ",revHid=" + e.getSongReview().getHidden() + ",tag=" + e.getTag() + ")");
        }
        return actual;
    }

    private static List<ScoringSource> buildSources(PlayDataAccessor data, PlayerConfig config) {
        var rules = EnumSet.of(SecondaryScoringRule.BEATORAJA);
        for (Mode mode : Mode.values()) rules.add(config.getPrimaryScoringRule(mode));
        List<SecondaryScoringRule> ordered = new ArrayList<>();
        ordered.add(SecondaryScoringRule.BEATORAJA);
        for (SecondaryScoringRule rule : rules) {
            if (rule != SecondaryScoringRule.BEATORAJA) ordered.add(rule);
        }
        List<ScoringSource> sources = new ArrayList<>();
        for (SecondaryScoringRule rule : ordered) {
            var paths = data.scoreQueryPaths(rule);
            if (paths != null) sources.add(new ScoringSource(rule.id(), paths.score(), paths.scorelog()));
        }
        return sources;
    }

    private static Connection wrapConnectionForFailure(Connection realConn, AtomicInteger batchExecCount,
            int failOnBatchNumber, SQLException batchError, AtomicBoolean rollbackCalled, SQLException rollbackError) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("prepareStatement".equals(name)) {
                        PreparedStatement realPs = (PreparedStatement) method.invoke(realConn, args);
                        return Proxy.newProxyInstance(
                                PreparedStatement.class.getClassLoader(),
                                new Class<?>[]{PreparedStatement.class},
                                (psProxy, psMethod, psArgs) -> {
                                    if ("executeBatch".equals(psMethod.getName())) {
                                        if (batchExecCount.incrementAndGet() == failOnBatchNumber) {
                                            throw batchError;
                                        }
                                    }
                                    try {
                                        return psMethod.invoke(realPs, psArgs);
                                    } catch (InvocationTargetException e) {
                                        throw e.getCause();
                                    }
                                });
                    }
                    if ("rollback".equals(name)) {
                        rollbackCalled.set(true);
                        realConn.rollback();
                        if (rollbackError != null) {
                            throw rollbackError;
                        }
                        return null;
                    }
                    try {
                        return method.invoke(realConn, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static SQLException invokePopulateExpectingSqlException(Method method,
            Connection conn, Statement stmt, Map<String, String> rules, Map<String, Integer> modes) throws Exception {
        try {
            method.invoke(null, conn, stmt, rules, modes);
            throw new AssertionError("Expected SQLException from populatePrimaryRules");
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof SQLException sqle) {
                return sqle;
            }
            throw new AssertionError("Expected SQLException, got " + e.getCause(), e.getCause());
        }
    }

    private static List<String> insertSyntheticSongs(Path songDbPath, int count, int favoriteCount) throws SQLException {
        List<String> hashes = new ArrayList<>(count);
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + songDbPath)) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO song (md5, sha256, title, subtitle, genre, artist, subartist, path, folder, mode, level, notes, favorite, content) "
                            + "VALUES (?, ?, ?, '', '', '', '', ?, 'folder1', 7, 10, 100, ?, 1)")) {
                for (int i = 0; i < count; i++) {
                    String sha = String.format("%064x", i + 1);
                    String md5 = String.format("%032x", i + 1);
                    hashes.add(sha);
                    ps.setString(1, md5);
                    ps.setString(2, sha);
                    ps.setString(3, "Synthetic Song " + i);
                    ps.setString(4, "/synthetic/song_" + i + ".bme");
                    ps.setInt(5, i < favoriteCount ? 1 : 0);
                    ps.addBatch();
                }
                ps.executeBatch();
                c.commit();
            }
        }
        return hashes;
    }

    private static void insertScoreRows(String scoreDbPath, List<String> hashes) throws SQLException {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + scoreDbPath)) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT OR REPLACE INTO score (sha256, mode, clear, epg, lpg, egr, lgr, notes, playcount, date) "
                            + "VALUES (?, 0, 5, 50, 0, 0, 0, 100, 1, 1000)")) {
                for (String h : hashes) {
                    ps.setString(1, h);
                    ps.addBatch();
                }
                ps.executeBatch();
                c.commit();
            }
        }
    }

    private static void insertScoreRowsWithAscendingEpg(String scoreDbPath, List<String> hashes) throws SQLException {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + scoreDbPath)) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT OR REPLACE INTO score (sha256, mode, clear, epg, lpg, egr, lgr, notes, playcount, date) "
                            + "VALUES (?, 0, 5, ?, 0, 0, 0, 5000, 1, 1000)")) {
                for (int i = 0; i < hashes.size(); i++) {
                    ps.setString(1, hashes.get(i));
                    ps.setInt(2, i);
                    ps.addBatch();
                }
                ps.executeBatch();
                c.commit();
            }
        }
    }

    private static void insertScoreLogOnly(String scorelogDbPath, String sha256, int mode, int clear,
            int score, int oldScore) throws SQLException {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + scorelogDbPath);
                PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO scorelog (sha256, mode, clear, oldclear, score, oldscore, combo, oldcombo, minbp, oldminbp, date) "
                                + "VALUES (?, ?, ?, 0, ?, ?, 2, 0, 0, 1, 1000)")) {
            ps.setString(1, sha256);
            ps.setInt(2, mode);
            ps.setInt(3, clear);
            ps.setInt(4, score);
            ps.setInt(5, oldScore);
            ps.executeUpdate();
        }
    }

    private static BMSModel chart7k(Path dir, String title, String lane) throws IOException {
        Path file = dir.resolve(title + ".bme");
        Files.writeString(file, "#TITLE " + title + "\n#PLAYER 1\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 a.wav\n"
                + "#00119:01\n#002" + lane + ":01\n");
        return ChartDecoder.getDecoder(file).decode(new ChartInformation(file, 0, null));
    }

    private static BMSModel chart5k(Path dir, String title) throws IOException {
        Path file = dir.resolve(title + ".bms");
        Files.writeString(file, "#TITLE " + title + "\n#PLAYER 1\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 a.wav\n"
                + "#00111:01\n#00212:01\n");
        return ChartDecoder.getDecoder(file).decode(new ChartInformation(file, 0, null));
    }

    private static void writeCanonical(PlayDataAccessor data, BMSModel model, int pg, int gr, ClearType clear, int lnmode) {
        ScoreData score = new ScoreData(model.getMode());
        score.setSha256(model.getSHA256());
        score.setNotes(2);
        score.setEpg(pg);
        score.setEgr(gr);
        score.setClear(clear.id);
        score.setMinbp(0);
        score.setGauge(AbstractGrooveGauge.NORMAL);
        data.writeScoreData(score, model, lnmode, true);
    }

    private static PlayDataAccessor.ScoreAttempt attempt(BMSModel model, ClearType clear,
            int pg, int gr, int nativeScore, int max) {
        return new PlayDataAccessor.ScoreAttempt(
                model.getSHA256(), 0, PlayDataAccessor.ScoreOutcome.FINISHED, 2, 2, 1, 0,
                clear, AbstractGrooveGauge.NORMAL, 90,
                List.of(pg, 0, gr, 0, 2 - pg - gr, 0, 0, 0, 0, 0, 0, 0), nativeScore, max);
    }

    private static void setReview(SongData song, int favorite, int hidden, String tag) {
        song.getSongReview().setSha256(song.getSha256());
        song.getSongReview().setFavorite(favorite);
        song.getSongReview().setHidden(hidden);
        song.getSongReview().setTag(tag);
        song.setFavorite((favorite & 3) | ((hidden & 3) << 2));
        song.setTag(tag);
    }

    private static SongData findByHash(SongData[] arr, String sha256) {
        for (SongData s : arr) {
            if (sha256.equals(s.getSha256())) return s;
        }
        throw new AssertionError("Missing expected hash: " + sha256);
    }

    private static Set<String> hashes(SongData[] songs) {
        Set<String> set = new HashSet<>();
        for (SongData s : songs) set.add(s.getSha256());
        return set;
    }

    private static void restoreProperty(String key, String previous) {
        if (previous == null) System.clearProperty(key);
        else System.setProperty(key, previous);
    }

    private static void deleteTreeBestEffort(Path root) {
        try (var paths = Files.walk(root)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // PlayDataAccessor keeps scorelog.db open until JVM exit on Windows
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
