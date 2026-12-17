package bms.player.beatoraja.select;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.utils.GdxNativesLoader;

import bms.player.beatoraja.Config;
import bms.player.beatoraja.CourseData;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.MainState.MainStateType;
import bms.player.beatoraja.MessageRenderer;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.ScoreDataProperty;
import bms.player.beatoraja.ScoreDatabaseAccessor;
import bms.player.beatoraja.SystemSoundManager;
import bms.player.beatoraja.TableData;
import bms.player.beatoraja.TableData.TableFolder;
import bms.player.beatoraja.TableDataAccessor;
import bms.player.beatoraja.TableHashIndex;
import bms.player.beatoraja.TableHashIndex.TableEntry;
import bms.player.beatoraja.TableHashIndex.TableMatch;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor;
import bms.player.beatoraja.input.keyboard.KeyboardShortcut;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.CommandBar;
import bms.player.beatoraja.select.bar.ContainerBar;
import bms.player.beatoraja.select.bar.DirectoryBar;
import bms.player.beatoraja.select.bar.ExecutableBar;
import bms.player.beatoraja.select.bar.ExecutableBar.RandomFolder;
import bms.player.beatoraja.select.bar.FolderBar;
import bms.player.beatoraja.select.bar.GradeBar;
import bms.player.beatoraja.select.bar.HashBar;
import bms.player.beatoraja.select.bar.SameFolderBar;
import bms.player.beatoraja.select.bar.SongBar;
import bms.player.beatoraja.select.bar.TableBar;
import bms.player.beatoraja.select.bar.TableLookupBar;
import bms.player.beatoraja.song.FolderData;
import bms.player.beatoraja.song.SQLiteSongDatabaseAccessor;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.song.SongDatabaseAccessor;
import bms.player.beatoraja.song.SongUtils;
import bms.player.beatoraja.song.archive.SongArchives;

/**
 * Comprehensive headless regression suite for Milestone 2A-2:
 * 1) TableHashIndex.lookup preservation & lookupAll parity + dedup + corrupt-file safety;
 * 2) Cross-table jump (TableLookupBar, TableEntryFolderBar, KeyboardShortcut.SHOW_TABLES);
 * 3) O(N+M) SongBar.toSongBarArray & TableBar join exact tie-break parity + 2000x2000 scale check;
 * 4) Per-folder cursor LRU memory (table-scoped HashBar keys, 256-entry eviction, restore precedence);
 * 5) Incremental return-from-result (BarSorter.isScoreDependent, BarManager.refreshAfterResult,
 *    precondition fallbacks, disposed banner/stagefile Pixmap safety);
 * 6) Mixed root+subdir .bmsz FolderBar.getChildren() visibility + legacy .zip/loose parity.
 */
public final class Phase2ANavigationAndJoinTest {

    private Phase2ANavigationAndJoinTest() {
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("beatoraja-phase2a2-nav-").toAbsolutePath().normalize();
        try {
            verifyTableHashIndexLookupAndLookupAll(Files.createDirectory(root.resolve("table-hash-index")));
            verifyCrossTableJumpAndShortcut(Files.createDirectory(root.resolve("cross-table-jump")));
            verifyOnmJoinParityAndScale(Files.createDirectory(root.resolve("onm-join")));
            verifyCursorMemoryLruAndPrecedence(Files.createDirectory(root.resolve("cursor-lru")));
            verifyIncrementalRefreshAndDisposedPixmaps(Files.createDirectory(root.resolve("refresh-after-result")));
            verifyMixedRootAndSubdirBmszFolderBar(Files.createDirectory(root.resolve("mixed-bmsz")));
        } finally {
            SongArchives.shutdownPackCache();
            TableHashIndex.clearCacheForTest();
            deleteTree(root);
        }
        System.out.println("Phase2ANavigationAndJoinTest passed (TableHashIndex lookup/lookupAll, TableLookupBar + Ctrl+8, "
                + "O(N+M) 2000x2000 join parity, 256-entry cursor LRU & precedence, refreshAfterResult + disposed Pixmap safety, "
                + "mixed root+subdir .bmsz FolderBar)");
    }

    // -------------------------------------------------------------------------
    // 1. TableHashIndex.lookup preservation & lookupAll parity
    // -------------------------------------------------------------------------
    private static void verifyTableHashIndexLookupAndLookupAll(Path dir) throws Exception {
        TableHashIndex.clearCacheForTest();
        TableDataAccessor accessor = new TableDataAccessor(dir.toString());

        String url1 = "http://tables.test/t1";
        String url2 = "http://tables.test/t2";
        String url3 = "http://tables.test/t3";

        String md5Only = "1".repeat(32);
        String shaOnly = "a".repeat(64);
        String dualMd5 = "2".repeat(32);
        String dualSha = "b".repeat(64);

        // Table 1: Lv1 has dual entry (BOTH md5 & sha256 on same entry + repeated in same folder), Lv2 has shaOnly
        TableData td1 = makeTable(url1, "TableOne",
                makeFolder("Lv1", hashSong(dualMd5, dualSha), hashSong(dualMd5, dualSha)),
                makeFolder("Lv2", hashSong("", shaOnly)));
        // Table 2: Lv1 has md5Only, LvA has dualSha (sha-only match)
        TableData td2 = makeTable(url2, "TableTwo",
                makeFolder("Lv1", hashSong(md5Only, "")),
                makeFolder("LvA", hashSong("", dualSha)));
        // Table 3: LvX has dualMd5 (md5-only match)
        TableData td3 = makeTable(url3, "TableThree",
                makeFolder("LvX", hashSong(dualMd5, "")));

        accessor.write(td1);
        accessor.write(td2);
        accessor.write(td3);
        // Corrupt .bmt must not poison valid tables (best-effort parse, non-caching until removed)
        Path corruptBmt = dir.resolve("zz_corrupt.bmt");
        Files.writeString(corruptBmt, "NOT-GZIP-OR-JSON-GARBAGE", StandardCharsets.UTF_8);

        Method lookupMethod = TableHashIndex.class.getDeclaredMethod("lookup", String.class, String[].class, SongData.class);
        lookupMethod.setAccessible(true);

        String[] urls123 = { url1, url2, url3 };
        String[] urls312 = { url3, url1, url2 };
        String[] urlsDup = { url1, url1, url2 };

        SongData qMd5 = hashSong(md5Only, "");
        SongData qSha = hashSong("", shaOnly);
        SongData qDual = hashSong(dualMd5, dualSha);

        // MD5-only hit
        TableMatch mMd5 = (TableMatch) lookupMethod.invoke(null, dir.toString(), urls123, qMd5);
        check(mMd5 != null && "TableTwo".equals(mMd5.tableName()) && "Lv1".equals(mMd5.folderName()),
                "lookup MD5-only hit: " + mMd5);
        List<TableEntry> allMd5 = TableHashIndex.lookupAll(dir.toString(), urls123, qMd5);
        check(allMd5.size() == 1 && url2.equals(allMd5.get(0).tableUrl()) && "Lv1".equals(allMd5.get(0).folderName()),
                "lookupAll MD5-only: " + allMd5);

        // SHA-256-only hit
        TableMatch mSha = (TableMatch) lookupMethod.invoke(null, dir.toString(), urls123, qSha);
        check(mSha != null && "TableOne".equals(mSha.tableName()) && "Lv2".equals(mSha.folderName()),
                "lookup SHA256-only hit: " + mSha);
        List<TableEntry> allSha = TableHashIndex.lookupAll(dir.toString(), urls123, qSha);
        check(allSha.size() == 1 && url1.equals(allSha.get(0).tableUrl()) && "Lv2".equals(allSha.get(0).folderName()),
                "lookupAll SHA256-only: " + allSha);

        // Dual hit across all 3 tables (URL order 1->2->3) + dedup of identical order & repeated (url, name, folder)
        TableMatch mDual123 = (TableMatch) lookupMethod.invoke(null, dir.toString(), urls123, qDual);
        check(mDual123 != null && "TableOne".equals(mDual123.tableName()) && "Lv1".equals(mDual123.folderName()),
                "lookup dual 123 first-hit: " + mDual123);
        List<TableEntry> allDual123 = TableHashIndex.lookupAll(dir.toString(), urls123, qDual);
        check(allDual123.size() == 3, "Expected 3 deduplicated tables for dual chart, got " + allDual123);
        check(url1.equals(allDual123.get(0).tableUrl()) && "Lv1".equals(allDual123.get(0).folderName()), "pos 0 = t1/Lv1");
        check(url2.equals(allDual123.get(1).tableUrl()) && "LvA".equals(allDual123.get(1).folderName()), "pos 1 = t2/LvA");
        check(url3.equals(allDual123.get(2).tableUrl()) && "LvX".equals(allDual123.get(2).folderName()), "pos 2 = t3/LvX");
        check(allDual123.get(0).order() == mDual123.order(), "lookupAll[0] order matches lookup() earliest order");
        check(allDual123.get(0).order() < allDual123.get(1).order() && allDual123.get(1).order() < allDual123.get(2).order(),
                "lookupAll must be strictly ascending by order");

        // Reversed URL order 3->1->2
        TableMatch mDual312 = (TableMatch) lookupMethod.invoke(null, dir.toString(), urls312, qDual);
        check(mDual312 != null && "TableThree".equals(mDual312.tableName()) && "LvX".equals(mDual312.folderName()),
                "lookup dual 312 first-hit: " + mDual312);
        List<TableEntry> allDual312 = TableHashIndex.lookupAll(dir.toString(), urls312, qDual);
        check(allDual312.size() == 3
                && url3.equals(allDual312.get(0).tableUrl())
                && url1.equals(allDual312.get(1).tableUrl())
                && url2.equals(allDual312.get(2).tableUrl()),
                "lookupAll respects URL order 3->1->2: " + allDual312);

        // Duplicate URLs in urls[] must deduplicate (tableUrl, tableName, folderName) keeping earliest order
        List<TableEntry> allDupUrls = TableHashIndex.lookupAll(dir.toString(), urlsDup, qDual);
        check(allDupUrls.size() == 2
                && url1.equals(allDupUrls.get(0).tableUrl())
                && url2.equals(allDupUrls.get(1).tableUrl()),
                "Duplicate URLs in urls[] must deduplicate keeping earliest order: " + allDupUrls);

        // Removing corrupt .bmt restores caching (buildCount increments once, then stays cached)
        Files.delete(corruptBmt);
        TableHashIndex.clearCacheForTest();
        TableHashIndex.lookupAll(dir.toString(), urls123, qDual);
        long buildsAfterFirst = TableHashIndex.buildCountForTest();
        TableHashIndex.lookupAll(dir.toString(), urls123, qMd5);
        check(buildsAfterFirst == 1 && TableHashIndex.buildCountForTest() == 1,
                "Clean tabledir caches index across lookupAll calls");
    }

    // -------------------------------------------------------------------------
    // 2. Cross-table jump (TableLookupBar + TableEntryFolderBar + Ctrl+8)
    // -------------------------------------------------------------------------
    private static void verifyCrossTableJumpAndShortcut(Path dir) throws Exception {
        // Verify KeyboardShortcut.SHOW_TABLES == Ctrl+8 with 0 default conflicts in any overlapping screen
        int expectedChord = KeyboardShortcut.chord(Keys.NUM_8, KeyBoardInputProcesseor.MASK_CTRL);
        check(KeyboardShortcut.SHOW_TABLES.defaultBinding() == expectedChord,
                "SHOW_TABLES default binding must be Ctrl+8");
        check(KeyboardShortcut.SHOW_TABLES.activeIn(MainStateType.MUSICSELECT),
                "SHOW_TABLES must be active in MUSICSELECT");
        for (KeyboardShortcut other : KeyboardShortcut.values()) {
            if (other != KeyboardShortcut.SHOW_TABLES && other.overlaps(KeyboardShortcut.SHOW_TABLES)) {
                check(other.defaultBinding() != KeyboardShortcut.SHOW_TABLES.defaultBinding(),
                        "SHOW_TABLES conflicts with " + other);
            }
        }

        // Set up headless harness + 2 tables in temp tabledir
        Path tableDir = Files.createDirectory(dir.resolve("tables"));
        String url1 = "http://jump.test/t1";
        String url2 = "http://jump.test/t2";

        SongData s0 = fullSong("a0", "Alpha", 1, dir);
        SongData s1 = fullSong("a1", "Beta", 2, dir);
        SongData target = fullSong("a2", "Gamma Target", 3, dir);
        SongData s3 = fullSong("a3", "Delta", 4, dir);

        TableData td1 = makeTable(url1, "InsaneTable",
                makeFolder("\u26051", hashSong(s0.getMd5(), s0.getSha256()),
                        hashSong(s1.getMd5(), s1.getSha256()),
                        hashSong(target.getMd5(), target.getSha256())));
        TableData td2 = makeTable(url2, "SatelliteTable",
                makeFolder("sl5", hashSong(s3.getMd5(), s3.getSha256()),
                        hashSong(s0.getMd5(), s0.getSha256()),
                        hashSong(target.getMd5(), target.getSha256())));

        TableDataAccessor accessor = new TableDataAccessor(tableDir.toString());
        accessor.write(td1);
        accessor.write(td2);

        try (Harness h = new Harness(dir, List.of(s0, s1, target, s3))) {
            h.config.setTablepath(tableDir.toString());
            h.config.setTableURL(new String[] { url2, url1 }); // url2 has higher priority!

            TableBar tb1 = new TableBar(h.select, td1, null);
            TableBar tb2 = new TableBar(h.select, td2, null);
            h.manager.setTablesForTest(new TableBar[] { tb2, tb1 });

            // Open a root-level folder so TableLookupBar has a parent to close back to
            DirectoryBar startFolder = h.staticFolder("Start", s0, target);
            check(h.manager.updateBar(startFolder), "Enter start folder");
            h.joinLoader();

            List<TableEntry> entries = TableHashIndex.lookupAll(tableDir.toString(), h.config.getTableURL(), target);
            check(entries.size() == 2 && url2.equals(entries.get(0).tableUrl()) && url1.equals(entries.get(1).tableUrl()),
                    "Expected url2 before url1 in lookupAll: " + entries);

            TableLookupBar lookupBar = new TableLookupBar(h.select, target, entries);
            check(!lookupBar.isSortable(), "TableLookupBar must be non-sortable");
            check(h.manager.updateBar(lookupBar), "Open TableLookupBar");
            h.joinLoader();

            // Priority order preserved (SatelliteTable / sl5 first, InsaneTable / ★1 second)
            check(h.manager.currentsongs.length == 2, "2 TableEntryFolderBar children");
            TableLookupBar.TableEntryFolderBar child0 = (TableLookupBar.TableEntryFolderBar) h.manager.currentsongs[0];
            TableLookupBar.TableEntryFolderBar child1 = (TableLookupBar.TableEntryFolderBar) h.manager.currentsongs[1];
            check("SatelliteTable / sl5".equals(child0.getTitle()), "child0 title: " + child0.getTitle());
            check("InsaneTable / \u26051".equals(child1.getTitle()), "child1 title: " + child1.getTitle());

            // Case A: Live HashBar via BarManager.findTableLevel(...) -> lands cursor directly on target song (not index 0!)
            check(h.manager.findTableLevel(url2, "SatelliteTable", "sl5") != null, "Live HashBar resolved");
            check(h.manager.updateBar(child0), "Open live TableEntryFolderBar");
            h.joinLoader();
            check(h.manager.currentsongs.length == 3, "sl5 has 3 songs");
            check(h.manager.getSelected() instanceof SongBar sb
                    && target.getSha256().equals(sb.getSongData().getSha256()),
                    "Opening TableEntryFolderBar must focus target song directly, got " + h.manager.getSelected().getTitle());
            check(h.manager.selectedindex > 0, "Target song is not at index 0 (proving real target focus)");

            // Closing walks back to TableLookupBar landing on child0, then back to startFolder
            h.manager.close();
            h.joinLoader();
            check(h.manager.getDirectory().last() == lookupBar, "First close returns to TableLookupBar");
            check(h.manager.getSelected() instanceof TableLookupBar.TableEntryFolderBar te
                    && "SatelliteTable / sl5".equals(te.getTitle()), "Close restores sourcebar child0");

            // Case B: Fallback via TableDataAccessor.readCache when live tables[] is empty
            h.manager.setTablesForTest(new TableBar[0]);
            check(h.manager.findTableLevel(url1, "InsaneTable", "\u26051") == null, "Live tables cleared");
            TableLookupBar.TableEntryFolderBar freshChild1 = new TableLookupBar.TableEntryFolderBar(h.select, entries.get(1), target);
            check(h.manager.updateBar(freshChild1), "Open fallback TableEntryFolderBar via TableDataAccessor");
            h.joinLoader();
            check(h.manager.currentsongs.length == 3, "Fallback InsaneTable / ★1 resolved 3 songs");
            check(h.manager.getSelected() instanceof SongBar sb2
                    && target.getSha256().equals(sb2.getSongData().getSha256()),
                    "Fallback TableEntryFolderBar must also focus target song directly");

            h.manager.close();
            h.joinLoader();
            h.manager.close();
            h.joinLoader();
            check(h.manager.getDirectory().last() == startFolder, "Second close returns cleanly to startFolder");

            // Case C (T366 #4): Two live tables sharing the exact same display name ("Twin") & level ("L1")
            // but different URLs (http://twin.test/a vs http://twin.test/b).
            String twinUrlA = "http://twin.test/a";
            String twinUrlB = "http://twin.test/b";
            SongData twinOnlyA = fullSong("ta", "TwinOnlyA", 5, dir);
            SongData twinOnlyB = fullSong("tb", "TwinOnlyB", 6, dir);
            TableData twinDataA = makeTable(twinUrlA, "Twin",
                    makeFolder("L1", hashSong(twinOnlyA.getMd5(), twinOnlyA.getSha256()),
                            hashSong(target.getMd5(), target.getSha256())));
            TableData twinDataB = makeTable(twinUrlB, "Twin",
                    makeFolder("L1", hashSong(twinOnlyB.getMd5(), twinOnlyB.getSha256()),
                            hashSong(target.getMd5(), target.getSha256())));
            h.setCustomDbSongs(new SongData[] { s0, s1, target, s3, twinOnlyA, twinOnlyB });
            TableBar twinBarA = new TableBar(h.select, twinDataA, null);
            TableBar twinBarB = new TableBar(h.select, twinDataB, null);
            h.manager.setTablesForTest(new TableBar[] { twinBarA, twinBarB });

            TableEntry entryA = new TableEntry(0, twinUrlA, "Twin", "L1");
            TableEntry entryB = new TableEntry(1, twinUrlB, "Twin", "L1");
            TableLookupBar twinLookup = new TableLookupBar(h.select, target, List.of(entryA, entryB));
            check(h.manager.updateBar(twinLookup), "Open Twin TableLookupBar");
            h.joinLoader();
            check(h.manager.currentsongs.length == 2, "Twin TableLookupBar has 2 entries");
            // Move cursor onto B (index 1, same title "Twin / L1" as A!) and open it
            h.manager.move(true);
            TableLookupBar.TableEntryFolderBar selectedB = (TableLookupBar.TableEntryFolderBar) h.manager.getSelected();
            check(twinUrlB.equals(selectedB.getTableUrl()), "Cursor on Twin B before open");
            check(h.manager.updateBar(selectedB), "Open Twin B TableEntryFolderBar");
            h.joinLoader();
            boolean hasTwinOnlyB = Arrays.stream(h.manager.currentsongs)
                    .anyMatch(b -> b instanceof SongBar sb && twinOnlyB.getSha256().equals(sb.getSongData().getSha256()));
            boolean hasTwinOnlyA = Arrays.stream(h.manager.currentsongs)
                    .anyMatch(b -> b instanceof SongBar sb && twinOnlyA.getSha256().equals(sb.getSongData().getSha256()));
            check(hasTwinOnlyB && !hasTwinOnlyA, "Opening Twin B must open B's L1, not A's L1");
            check(h.manager.getSelected() instanceof SongBar sb && target.getSha256().equals(sb.getSongData().getSha256()),
                    "Twin B jump focuses target song");
            // Closing Twin B must restore cursor onto B (url=twinUrlB), NOT A (url=twinUrlA)!
            h.manager.close();
            h.joinLoader();
            check(h.manager.getSelected() instanceof TableLookupBar.TableEntryFolderBar returned
                    && twinUrlB.equals(returned.getTableUrl()),
                    "Closing Twin B must restore cursor to twinUrlB, got "
                            + (h.manager.getSelected() instanceof TableLookupBar.TableEntryFolderBar t ? t.getTableUrl() : h.manager.getSelected()));

            // When only Twin A is loaded and Twin B is missing, findTableLevel(twinUrlB, "Twin", "L1") MUST return null!
            h.manager.setTablesForTest(new TableBar[] { twinBarA });
            check(h.manager.findTableLevel(twinUrlA, "Twin", "L1") != null, "Live Twin A resolves by URL");
            check(h.manager.findTableLevel(twinUrlB, "Twin", "L1") == null,
                    "Missing Twin B with explicit URL must NEVER fall back to same-name Twin A");
        }
    }

    // -------------------------------------------------------------------------
    // 3. O(N+M) SongBar.toSongBarArray & TableBar join parity + 2000x2000 scale
    // -------------------------------------------------------------------------
    private static void verifyOnmJoinParityAndScale(Path dir) throws Exception {
        final int N = 2000;
        final int M = 2000;
        Random rng = new Random(0x2A2_2026L);

        SongData[] songs = new SongData[N];
        for (int i = 0; i < N; i++) {
            SongData s = new SongData();
            s.setTitle("Song " + i);
            s.setPath(dir.resolve("s" + i + ".bms").toString());
            s.setMd5(String.format("m%031d", i));
            s.setSha256(String.format("s%063d", i));
            songs[i] = s;
        }
        // Inject tricky duplicate MD5s and duplicate SHA-256s at later indices (earlier index must win!)
        songs[500].setMd5(songs[10].getMd5());
        songs[600].setSha256(songs[20].getSha256());
        // Cross-order pair 1: earlier song[30] matches SHA, later song[1500] matches MD5 -> song[30] MUST win!
        // Cross-order pair 2: earlier song[40] matches MD5, later song[1600] matches SHA -> song[40] MUST win!

        SongData[] elementsA = new SongData[M];
        SongData[] elementsB = new SongData[M];
        for (int j = 0; j < M; j++) {
            String md5;
            String sha;
            if (j == 0) {
                // Earlier SHA (30) vs later MD5 (1500) -> 30 wins
                md5 = songs[1500].getMd5();
                sha = songs[30].getSha256();
            } else if (j == 1) {
                // Earlier MD5 (40) vs later SHA (1600) -> 40 wins
                md5 = songs[40].getMd5();
                sha = songs[1600].getSha256();
            } else if (j == 2) {
                // Duplicate MD5 -> earliest (10) wins over 500
                md5 = songs[500].getMd5();
                sha = "";
            } else if (j == 3) {
                // Duplicate SHA -> earliest (20) wins over 600
                md5 = "";
                sha = songs[600].getSha256();
            } else if (j % 5 == 0) {
                // Missing song
                md5 = String.format("x%031d", j);
                sha = String.format("y%063d", j);
            } else if (j % 3 == 0) {
                // MD5-only match
                int idx = rng.nextInt(N);
                md5 = songs[idx].getMd5();
                sha = "";
            } else if (j % 3 == 1) {
                // SHA-only match
                int idx = rng.nextInt(N);
                md5 = "";
                sha = songs[idx].getSha256();
            } else {
                // Cross-random both MD5 and SHA pointing at two different songs -> Math.min(idx1, idx2) must win!
                int idx1 = rng.nextInt(N);
                int idx2 = rng.nextInt(N);
                md5 = songs[idx1].getMd5();
                sha = songs[idx2].getSha256();
            }
            elementsA[j] = hashSong(md5, sha);
            elementsA[j].setTitle("Elem " + j);
            elementsB[j] = hashSong(md5, sha);
            elementsB[j].setTitle("Elem " + j);
        }

        Method toSongBarArray = SongBar.class.getDeclaredMethod("toSongBarArray", SongData[].class, SongData[].class);
        toSongBarArray.setAccessible(true);

        // Warmup once on small slice
        toSongBarArray.invoke(null, Arrays.copyOf(songs, 32), new SongData[] { hashSong(songs[0].getMd5(), "") });

        // Clone songs for oracle vs fast path so merge() side effects are independent
        SongData[] songsFast = cloneSongs(songs);
        SongData[] songsOracle = cloneSongs(songs);

        long t0 = System.nanoTime();
        SongBar[] fastBars = (SongBar[]) toSongBarArray.invoke(null, songsFast, elementsA);
        long fastNanos = System.nanoTime() - t0;

        SongData[] oracleMatched = oracleLinearJoin(songsOracle, elementsB);
        check(fastBars.length == M, "Result length must equal M");
        for (int j = 0; j < M; j++) {
            SongData expected = oracleMatched[j];
            SongData actual = fastBars[j].getSongData();
            if (expected == null) {
                check(!fastBars[j].existsSong() && actual.getPath() == null,
                        "Missing element " + j + " must have null path");
            } else {
                check(fastBars[j].existsSong() && Objects.equals(expected.getPath(), actual.getPath()),
                        "Join parity mismatch at element " + j + ": expected=" + expected.getPath()
                                + " actual=" + actual.getPath());
            }
        }
        // Explicitly double check cross-order tie-break cases 0..3
        check(songs[30].getPath().equals(fastBars[0].getSongData().getPath()), "Earlier SHA (30) must beat later MD5 (1500)");
        check(songs[40].getPath().equals(fastBars[1].getSongData().getPath()), "Earlier MD5 (40) must beat later SHA (1600)");
        check(songs[10].getPath().equals(fastBars[2].getSongData().getPath()), "First duplicate MD5 (10) must win");
        check(songs[20].getPath().equals(fastBars[3].getSongData().getPath()), "First duplicate SHA (20) must win");

        double fastMs = fastNanos / 1_000_000.0;
        check(fastMs < 50.0, String.format("O(N+M) 2000x2000 join took %.2f ms (must be < 50 ms)", fastMs));

        // Also verify TableBar course chart join parity against the O(N*M) oracle
        try (Harness h = new Harness(dir, List.of())) {
            SongData[] courseDbSongs = cloneSongs(Arrays.copyOf(songs, 100));
            courseDbSongs[80].setMd5(courseDbSongs[5].getMd5());
            courseDbSongs[90].setSha256(courseDbSongs[7].getSha256());
            h.setCustomDbSongs(courseDbSongs);

            SongData[] courseElems = {
                    hashSong(courseDbSongs[95].getMd5(), courseDbSongs[12].getSha256()), // earlier SHA (12) wins
                    hashSong(courseDbSongs[15].getMd5(), courseDbSongs[96].getSha256()), // earlier MD5 (15) wins
                    hashSong(courseDbSongs[80].getMd5(), ""),                            // duplicate MD5 -> 5 wins
                    hashSong("", courseDbSongs[90].getSha256()),                         // duplicate SHA -> 7 wins
                    hashSong("f".repeat(32), "")                                         // missing chart
            };
            CourseData course = new CourseData();
            course.setName("TieBreakCourse");
            course.setSong(cloneSongs(courseElems));
            TableData td = new TableData();
            td.setName("CourseJoinTable");
            td.setFolder(new TableFolder[0]);
            td.setCourse(new CourseData[] { course });

            TableBar tb = new TableBar(h.select, td, null);
            GradeBar gb = tb.getGrades()[0];
            SongData[] resolved = gb.getSongDatas();
            SongData[] courseOracle = oracleLinearJoin(cloneSongs(courseDbSongs), cloneSongs(courseElems));
            check(resolved.length == courseElems.length, "Course chart count");
            for (int k = 0; k < resolved.length; k++) {
                if (courseOracle[k] == null) {
                    check(resolved[k].getPath() == null, "Missing course song " + k + " keeps null path");
                } else {
                    check(Objects.equals(courseOracle[k].getPath(), resolved[k].getPath()),
                            "TableBar course join mismatch at " + k + ": expected=" + courseOracle[k].getPath()
                                    + " actual=" + resolved[k].getPath());
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 4. Per-folder cursor LRU memory & restore precedence
    // -------------------------------------------------------------------------
    private static void verifyCursorMemoryLruAndPrecedence(Path dir) throws Exception {
        SongData a0 = fullSong("ca0", "A0", 1, dir);
        SongData a1 = fullSong("ca1", "A1", 2, dir);
        SongData a2 = fullSong("ca2", "A2", 3, dir);
        SongData b0 = fullSong("cb0", "B0", 1, dir);
        SongData b1 = fullSong("cb1", "B1", 2, dir);
        SongData b2 = fullSong("cb2", "B2", 3, dir);
        SongData md5OnlySong = new SongData();
        md5OnlySong.setTitle("Md5Only");
        md5OnlySong.setMd5("d".repeat(32));
        md5OnlySong.setSha256("");
        md5OnlySong.setMode(7);
        md5OnlySong.setPath(dir.resolve("md5only.bms").toString());

        try (Harness h = new Harness(dir, List.of(a0, a1, a2, b0, b1, b2, md5OnlySong))) {
            // 4A) Two different TableBars both containing a HashBar titled "★1" -> distinct directoryKeys, independent cursors
            TableData tdA = makeTable("http://lru.test/tableA", "TableA",
                    makeFolder("\u26051", hashSong(a0.getMd5(), a0.getSha256()),
                            hashSong(a1.getMd5(), a1.getSha256()), hashSong(a2.getMd5(), a2.getSha256())));
            TableData tdB = makeTable("http://lru.test/tableB", "TableB",
                    makeFolder("\u26051", hashSong(b0.getMd5(), b0.getSha256()),
                            hashSong(b1.getMd5(), b1.getSha256()), hashSong(b2.getMd5(), b2.getSha256())));
            TableBar tbA = new TableBar(h.select, tdA, null);
            TableBar tbB = new TableBar(h.select, tdB, null);
            h.manager.setTablesForTest(new TableBar[] { tbA, tbB });

            // Enter TableA -> ★1 -> select a2
            check(h.manager.updateBar(tbA), "Open TableA");
            h.joinLoader();
            check(h.manager.updateBar(tbA.getLevels()[0]), "Open TableA ★1");
            h.joinLoader();
            String keyA = h.manager.getCurrentDirectoryKeyForTest();
            check("hash:http://lru.test/tableA/\u26051".equals(keyA), "Unexpected TableA HashBar key: " + keyA);
            h.manager.move(true);
            h.manager.move(true);
            check(((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(a2.getSha256()), "Cursor on a2");

            // Close back to root, enter TableB -> ★1 -> verify key distinct and starts at b0 -> move to b1
            h.manager.close();
            h.joinLoader();
            h.manager.close();
            h.joinLoader();
            check(h.manager.updateBar(tbB), "Open TableB");
            h.joinLoader();
            check(h.manager.updateBar(tbB.getLevels()[0]), "Open TableB ★1");
            h.joinLoader();
            String keyB = h.manager.getCurrentDirectoryKeyForTest();
            check("hash:http://lru.test/tableB/\u26051".equals(keyB) && !keyA.equals(keyB),
                    "TableB HashBar key must be distinct from TableA: " + keyB);
            check(((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(b0.getSha256()),
                    "TableB ★1 starts at b0");
            h.manager.move(true);
            check(((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(b1.getSha256()), "Cursor on b1");

            // Re-enter TableA -> ★1 -> restores a2; re-enter TableB -> ★1 -> restores b1
            h.manager.close();
            h.joinLoader();
            h.manager.close();
            h.joinLoader();
            check(h.manager.updateBar(tbA), "Re-enter TableA");
            h.joinLoader();
            check(h.manager.updateBar(tbA.getLevels()[0]), "Re-enter TableA ★1");
            h.joinLoader();
            check(((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(a2.getSha256()),
                    "TableA ★1 cursor memory must restore a2");

            h.manager.close();
            h.joinLoader();
            h.manager.close();
            h.joinLoader();
            check(h.manager.updateBar(tbB), "Re-enter TableB");
            h.joinLoader();
            check(h.manager.updateBar(tbB.getLevels()[0]), "Re-enter TableB ★1");
            h.joinLoader();
            check(((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(b1.getSha256()),
                    "TableB ★1 cursor memory must restore b1");

            // 4B) Restore precedence checks:
            //   (i) TableEntryFolderBar.getTargetSong() overrides remembered cursorMemory (a2) for TableA/★1
            TableEntry jumpToA0 = new TableEntry(0, "http://lru.test/tableA", "TableA", "\u26051");
            TableLookupBar.TableEntryFolderBar tefb = new TableLookupBar.TableEntryFolderBar(h.select, jumpToA0, a0);
            check(h.manager.updateBar(tefb), "Open TableEntryFolderBar targeting a0");
            h.joinLoader();
            check(((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(a0.getSha256()),
                    "TableEntryFolderBar targetSong (a0) must override earlier cursorMemory (a2)");

            //   (ii) sourcebar precedence on close() & prevbar on same-directory refresh
            DirectoryBar childDir = h.staticFolder("ChildFolder", a0, a1);
            DirectoryBar parentDir = new DirectoryBar(h.select) {
                { setSortable(false); }
                @Override public String getTitle() { return "ParentContainer"; }
                @Override public Bar[] getChildren() { return new Bar[] { new SongBar(b0), childDir, new SongBar(b1) }; }
            };
            check(h.manager.updateBar(null), "Reset to root");
            h.joinLoader();
            check(h.manager.updateBar(parentDir), "Open ParentContainer");
            h.joinLoader();
            h.manager.move(true); // now on childDir (index 1)
            check(h.manager.getSelected() == childDir, "Selected childDir");
            check(h.manager.updateBar(childDir), "Enter childDir");
            h.joinLoader();
            h.manager.move(true); // move to a1 inside childDir
            check(h.manager.updateBar(childDir), "Same-dir refresh keeps prevbar a1");
            h.joinLoader();
            check(((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(a1.getSha256()),
                    "Same-dir refresh must preserve prevbar a1");
            h.manager.close(); // exits childDir -> sourcebar restores childDir in ParentContainer!
            h.joinLoader();
            check(h.manager.getSelected() == childDir, "Closing childDir must restore sourcebar childDir");

            //   (iii) cursorMemory restores md5-only SongBar, non-song (barClass, title), and falls back to 0 if removed
            DirectoryBar md5Dir = h.staticFolder("Md5Dir", a0, md5OnlySong);
            check(h.manager.updateBar(md5Dir), "Open Md5Dir");
            h.joinLoader();
            h.manager.move(true); // on md5OnlySong
            h.manager.close();
            h.joinLoader();
            check(h.manager.updateBar(md5Dir), "Re-enter Md5Dir");
            h.joinLoader();
            check(((SongBar) h.manager.getSelected()).getSongData().getMd5().equals(md5OnlySong.getMd5()),
                    "cursorMemory must restore md5-only song");

            AtomicInteger toggleMissing = new AtomicInteger(0);
            DirectoryBar shrinkingDir = new DirectoryBar(h.select) {
                { setSortable(false); }
                @Override public String getTitle() { return "ShrinkingDir"; }
                @Override public Bar[] getChildren() {
                    if (toggleMissing.get() == 0) {
                        return new Bar[] { new SongBar(a0), new ContainerBar("SubX", new Bar[0]) };
                    }
                    return new Bar[] { new SongBar(a0) };
                }
            };
            check(h.manager.updateBar(shrinkingDir), "Open ShrinkingDir");
            h.joinLoader();
            h.manager.move(true); // on ContainerBar("SubX")
            h.manager.close();
            h.joinLoader();
            check(h.manager.updateBar(shrinkingDir), "Re-enter ShrinkingDir -> restores (barClass, title)");
            h.joinLoader();
            check(h.manager.getSelected() instanceof ContainerBar && "SubX".equals(h.manager.getSelected().getTitle()),
                    "cursorMemory must restore non-song bar by (barClass, title)");
            h.manager.close();
            h.joinLoader();
            toggleMissing.set(1); // SubX disappears -> must fall back cleanly to index 0
            check(h.manager.updateBar(shrinkingDir), "Re-enter ShrinkingDir with missing bar");
            h.joinLoader();
            check(h.manager.selectedindex == 0, "Missing remembered bar must fall back to index 0");

            // 4C) 256-entry LRU eviction cap when visiting 270 distinct folders
            h.manager.clearCursorMemoryForTest();
            for (int i = 0; i < 270; i++) {
                String crc = "crc-" + i;
                FolderData fd = new FolderData();
                fd.setTitle("F" + i);
                fd.setPath(dir.resolve("f" + i).toString());
                FolderBar fb = new FolderBar(h.select, fd, crc) {
                    @Override public Bar[] getChildren() {
                        return new Bar[] { new SongBar(a0), new SongBar(a1) };
                    }
                };
                check(h.manager.updateBar(fb), "Visit folder " + i);
                h.joinLoader();
                h.manager.setSelected(new SongBar(a1)); // remember a1 under folder:crc-i
                // Return to root without adding extra folder keys (only "root" + 270 folder keys)
                h.manager.getDirectory().clear();
            }
            check(h.manager.getCursorMemorySizeForTest() == BarManager.MAX_CURSOR_MEMORY_ENTRIES,
                    "Cursor memory must cap at " + BarManager.MAX_CURSOR_MEMORY_ENTRIES
                            + ", got " + h.manager.getCursorMemorySizeForTest());
            // Oldest folders (crc-0 .. crc-10) must be evicted; newest folders (crc-269) retained
            check(h.manager.getCursorStateForTest("folder:crc-0") == null, "Oldest folder:crc-0 must be evicted");
            check(h.manager.getCursorStateForTest("folder:crc-10") == null, "Old folder:crc-10 must be evicted");
            BarManager.CursorState newest = h.manager.getCursorStateForTest("folder:crc-269");
            check(newest != null && a1.getSha256().equals(newest.sha256()),
                    "Newest folder:crc-269 must be retained with a1");

            // 4D) Cross-visit cursor isolation for sibling CommandBars ("LAMP UPDATE/TODAY" vs "SCORE UPDATE/TODAY")
            //     and same-title SameFolderBars with different CRCs ("12345678" vs "87654321") (T366 #1)
            h.manager.clearCursorMemoryForTest();
            CommandBar lampToday = new CommandBar(h.select, "TODAY", "lamp_update_sql") {
                @Override public Bar[] getChildren() {
                    return new Bar[] { new SongBar(a0), new SongBar(a1), new SongBar(a2) };
                }
            };
            CommandBar scoreToday = new CommandBar(h.select, "TODAY", "score_update_sql") {
                @Override public Bar[] getChildren() {
                    return new Bar[] { new SongBar(a0), new SongBar(a1), new SongBar(a2) };
                }
            };
            ContainerBar lampUpdate = new ContainerBar("LAMP UPDATE", new Bar[] { lampToday });
            ContainerBar scoreUpdate = new ContainerBar("SCORE UPDATE", new Bar[] { scoreToday });

            check(h.manager.updateBar(null), "Root before CommandBar cross-visit");
            h.joinLoader();
            check(h.manager.updateBar(lampUpdate), "Open LAMP UPDATE");
            h.joinLoader();
            check(h.manager.updateBar(lampToday), "Open LAMP UPDATE/TODAY");
            h.joinLoader();
            String lampTodayKey = h.manager.getCurrentDirectoryKeyForTest();
            h.manager.move(true);
            h.manager.move(true); // select a2
            check(((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(a2.getSha256()),
                    "Selected a2 in LAMP UPDATE/TODAY");

            h.manager.close();
            h.joinLoader();
            h.manager.close();
            h.joinLoader();
            check(h.manager.updateBar(scoreUpdate), "Open SCORE UPDATE");
            h.joinLoader();
            check(h.manager.updateBar(scoreToday), "Open SCORE UPDATE/TODAY");
            h.joinLoader();
            String scoreTodayKey = h.manager.getCurrentDirectoryKeyForTest();
            check(!lampTodayKey.equals(scoreTodayKey),
                    "LAMP UPDATE/TODAY and SCORE UPDATE/TODAY must have distinct directoryKeys: " + lampTodayKey);
            check(((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(a0.getSha256()),
                    "SCORE UPDATE/TODAY must start at a0, not inherit LAMP UPDATE/TODAY cursor a2");
            h.manager.move(true); // select a1
            h.manager.close();
            h.joinLoader();
            h.manager.close();
            h.joinLoader();

            // Re-visit both and confirm independent cursors preserved
            check(h.manager.updateBar(lampUpdate), "Re-open LAMP UPDATE");
            h.joinLoader();
            check(h.manager.updateBar(lampToday), "Re-open LAMP UPDATE/TODAY");
            h.joinLoader();
            check(((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(a2.getSha256()),
                    "LAMP UPDATE/TODAY cursor must still restore a2");
            h.manager.close();
            h.joinLoader();
            h.manager.close();
            h.joinLoader();
            check(h.manager.updateBar(scoreUpdate), "Re-open SCORE UPDATE");
            h.joinLoader();
            check(h.manager.updateBar(scoreToday), "Re-open SCORE UPDATE/TODAY");
            h.joinLoader();
            check(((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(a1.getSha256()),
                    "SCORE UPDATE/TODAY cursor must still restore a1");

            // SameFolderBar same title ("same song"), different CRCs ("12345678" vs "87654321")
            SameFolderBar same1 = new SameFolderBar(h.select, "same song", "12345678");
            SameFolderBar same2 = new SameFolderBar(h.select, "same song", "87654321");
            h.setCustomDbSongs(new SongData[] { a0, a1, a2 });
            check(h.manager.updateBar(null), "Return to root before SameFolderBar cross-visit");
            h.joinLoader();
            check(h.manager.updateBar(same1), "Open SameFolderBar 12345678");
            h.joinLoader();
            String sameKey1 = h.manager.getCurrentDirectoryKeyForTest();
            check("same:12345678".equals(sameKey1), "SameFolderBar key must use CRC, got " + sameKey1);
            check(((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(a0.getSha256()),
                    "SameFolderBar 12345678 starts at a0");
            h.manager.move(true);
            h.manager.move(true); // a2
            check(((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(a2.getSha256()),
                    "SameFolderBar 12345678 selected a2 before close");
            h.manager.close();
            h.joinLoader();

            check(h.manager.updateBar(same2), "Open SameFolderBar 87654321");
            h.joinLoader();
            String sameKey2 = h.manager.getCurrentDirectoryKeyForTest();
            check("same:87654321".equals(sameKey2) && !sameKey1.equals(sameKey2),
                    "Second SameFolderBar must have distinct CRC key, got " + sameKey2);
            check(((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(a0.getSha256()),
                    "SameFolderBar 87654321 must start at a0, not collide with 12345678");
            h.manager.move(true); // a1
            h.manager.close();
            h.joinLoader();

            check(h.manager.updateBar(same1), "Re-open SameFolderBar 12345678");
            h.joinLoader();
            check(((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(a2.getSha256()),
                    "SameFolderBar 12345678 restores a2");
            h.manager.close();
            h.joinLoader();
            check(h.manager.updateBar(same2), "Re-open SameFolderBar 87654321");
            h.joinLoader();
            check(((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(a1.getSha256()),
                    "SameFolderBar 87654321 restores a1");
        }
    }

    // -------------------------------------------------------------------------
    // 5. Incremental return-from-result & disposed Pixmap safety (#leads #211)
    // -------------------------------------------------------------------------
    private static void verifyIncrementalRefreshAndDisposedPixmaps(Path dir) throws Exception {
        // 5A) BarSorter.isScoreDependent() contract
        for (BarSorter nonScore : List.of(BarSorter.TITLE, BarSorter.ARTIST, BarSorter.BPM, BarSorter.LENGTH, BarSorter.LEVEL)) {
            check(!nonScore.isScoreDependent(), nonScore + " must NOT be score-dependent");
        }
        for (BarSorter scoreDep : List.of(BarSorter.CLEAR, BarSorter.SCORE, BarSorter.MISSCOUNT,
                BarSorter.DURATION, BarSorter.LASTUPDATE, BarSorter.RIVALCOMPARE_CLEAR, BarSorter.RIVALCOMPARE_SCORE)) {
            check(scoreDep.isScoreDependent(), scoreDep + " MUST be score-dependent");
        }

        GdxNativesLoader.load();
        SongData s0 = fullSong("r0", "Alpha", 5, dir);
        SongData s1 = fullSong("r1", "Beta", 10, dir);
        SongData s2 = fullSong("r2", "Gamma", 12, dir);

        try (Harness h = new Harness(dir, List.of(s0, s1, s2))) {
            h.putScore(s0, 2, 1000);
            h.putScore(s1, 5, 1500);
            h.putScore(s2, 8, 2000);

            AtomicInteger getChildrenCalls = new AtomicInteger();
            DirectoryBar countingDir = new DirectoryBar(h.select) {
                @Override public String getTitle() { return "CountingFolder"; }
                @Override public Bar[] getChildren() {
                    getChildrenCalls.incrementAndGet();
                    return new Bar[] { new SongBar(s0), new SongBar(s1), new SongBar(s2) };
                }
            };

            // 5B) Non-score-dependent sort (TITLE): refreshAfterResult returns true, does NOT call getChildren(),
            //     updates played song score in-place, keeps exact index & order.
            h.player.setSortid(BarSorter.TITLE.name());
            h.player.setRandomSelect(false);
            check(h.manager.updateBar(countingDir), "Open countingDir under TITLE");
            h.joinLoader();
            check(getChildrenCalls.get() == 1, "Initial updateBar called getChildren once");
            h.manager.move(true); // select s1 (Beta) at index 1
            check(((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(s1.getSha256()), "Selected s1");

            h.putScore(s1, 9, 2500); // s1 improves to Full Combo!
            check(h.manager.refreshAfterResult(s1, null), "refreshAfterResult under TITLE must return true");
            h.joinLoader();
            check(getChildrenCalls.get() == 1, "refreshAfterResult under TITLE must NOT call bar.getChildren()");
            check(h.manager.selectedindex == 1, "TITLE sort keeps cursor index 1");
            check(h.manager.getSelected().getScore() != null && h.manager.getSelected().getScore().getClear() == 9,
                    "Played SongBar score updated in-place to clear=9");

            // 5C) Score-dependent sort (CLEAR) with leading ExecutableBar random-select:
            //     returns true, does NOT call getChildren(), re-sorts sortable slice keeping ExecutableBar at index 0,
            //     and tracks selectedindex onto the played song's new sorted position!
            h.putScore(s0, 2, 1000);
            h.putScore(s1, 5, 1500);
            h.putScore(s2, 8, 2000);
            RandomFolder unfilteredRandom = new RandomFolder();
            unfilteredRandom.setName("RANDOM SELECT");
            h.setRandomFolders(List.of(unfilteredRandom));
            h.player.setRandomSelect(true);
            h.player.setSortid(BarSorter.CLEAR.name());

            getChildrenCalls.set(0);
            check(h.manager.updateBar(countingDir), "Open countingDir under CLEAR + randomSelect");
            h.joinLoader();
            check(getChildrenCalls.get() == 1, "Initial CLEAR updateBar called getChildren once");
            check(h.manager.currentsongs.length == 4 && h.manager.currentsongs[0] instanceof ExecutableBar,
                    "Index 0 must be leading ExecutableBar");
            // Order: [Exec, s0(2), s1(5), s2(8)]; select s0 at index 1
            h.manager.selectedindex = 1;
            check(((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(s0.getSha256()), "Selected s0");

            h.putScore(s0, 9, 2800); // s0 jumps from clear=2 to clear=9 (now highest!)
            check(h.manager.refreshAfterResult(s0, null), "refreshAfterResult under CLEAR must return true");
            h.joinLoader();
            check(getChildrenCalls.get() == 1, "refreshAfterResult under CLEAR must NOT call bar.getChildren()");
            check(h.manager.currentsongs[0] instanceof ExecutableBar, "Leading ExecutableBar must remain at index 0");
            check(((SongBar) h.manager.currentsongs[1]).getSongData().getSha256().equals(s1.getSha256()), "Index 1 = s1(5)");
            check(((SongBar) h.manager.currentsongs[2]).getSongData().getSha256().equals(s2.getSha256()), "Index 2 = s2(8)");
            check(((SongBar) h.manager.currentsongs[3]).getSongData().getSha256().equals(s0.getSha256()), "Index 3 = s0(9)");
            check(h.manager.selectedindex == 3
                    && ((SongBar) h.manager.getSelected()).getSongData().getSha256().equals(s0.getSha256()),
                    "Cursor must follow played song s0 to new sorted index 3, got " + h.manager.selectedindex);

            // 5D) Disposed banner/stagefile Pixmap safety (#leads #211)
            Pixmap disposedBanner = new Pixmap(2, 2, Pixmap.Format.RGBA8888);
            Pixmap disposedStage = new Pixmap(2, 2, Pixmap.Format.RGBA8888);
            Pixmap liveBanner = new Pixmap(2, 2, Pixmap.Format.RGBA8888);
            Pixmap liveStage = new Pixmap(2, 2, Pixmap.Format.RGBA8888);
            try {
                SongBar selectedBar = (SongBar) h.manager.currentsongs[3]; // s0
                SongBar otherBar = (SongBar) h.manager.currentsongs[1];    // s1
                selectedBar.setBanner(disposedBanner);
                selectedBar.setStagefile(disposedStage);
                otherBar.setBanner(liveBanner);
                otherBar.setStagefile(liveStage);

                // Simulate MusicSelector.shutdown() -> banners.disposeOld() / stagefiles.disposeOld()
                disposedBanner.dispose();
                disposedStage.dispose();
                check(disposedBanner.isDisposed() && disposedStage.isDisposed(), "Simulated shutdown disposed Pixmaps");

                h.select.resetMovedObservation();
                check(h.manager.refreshAfterResult(s0, null), "refreshAfterResult succeeds with disposed Pixmaps");
                h.joinLoader();

                check(h.select.movedCalls == 1, "selectedBarMoved() invoked once");
                check(h.select.bannerSeenAtMoved == null && h.select.stagefileSeenAtMoved == null,
                        "Disposed banner/stagefile Pixmaps must be nulled BEFORE selectedBarMoved() is called");
                check(selectedBar.getBanner() == null && selectedBar.getStagefile() == null,
                        "Disposed Pixmap references cleared on SongBar");
                check(otherBar.getBanner() == liveBanner && !otherBar.getBanner().isDisposed(),
                        "Non-disposed banner Pixmap must be preserved");
                check(otherBar.getStagefile() == liveStage && !otherBar.getStagefile().isDisposed(),
                        "Non-disposed stagefile Pixmap must be preserved");
            } finally {
                liveBanner.dispose();
                liveStage.dispose();
            }

            // 5E) Strict fallback preconditions return false:
            //   (i) markStructureDirty()
            h.manager.markStructureDirty();
            check(!h.manager.refreshAfterResult(s0, null), "structureDirty=true must return false");

            //   (ii) score-filtered RandomFolder
            RandomFolder filteredRandom = new RandomFolder();
            filteredRandom.setName("UNPLAYED RANDOM");
            filteredRandom.setFilter(new HashMap<>(Map.of("clear", 0)));
            h.setRandomFolders(List.of(filteredRandom));
            h.player.setRandomSelect(true);
            check(h.manager.updateBar(countingDir), "Open dir with score-filtered RandomFolder");
            h.joinLoader();
            check(!h.manager.refreshAfterResult(s0, null), "Score-filtered RandomFolder must return false");

            //   (iii) CommandBar open
            h.setRandomFolders(List.of());
            h.player.setRandomSelect(false);
            CommandBar cmdBar = new CommandBar(h.select, "TEST_CMD", "1=1") {
                @Override public Bar[] getChildren() {
                    return new Bar[] { new SongBar(s0), new SongBar(s1) };
                }
            };
            check(h.manager.updateBar(cmdBar), "Open CommandBar");
            h.joinLoader();
            check(!h.manager.refreshAfterResult(s0, null), "CommandBar must return false");

            //   (iv) SongDatabaseAccessor metadata revision bump (e.g. MusicResult hiding/favoriting/review-level)
            check(h.manager.updateBar(countingDir), "Re-open normal dir before metadata revision test");
            h.joinLoader();
            check(h.manager.refreshAfterResult(s0, null), "Fast return succeeds while metadata revision is unchanged");
            h.joinLoader();
            check(h.manager.refreshAfterResult(s1, null),
                    "Consecutive fast return also succeeds after prior pixmapsOnly refresh");
            h.joinLoader();
            h.stubMetadataRevision++;
            check(!h.manager.refreshAfterResult(s0, null),
                    "Metadata revision change on SongDatabaseAccessor must invalidate fast return");

            //   (v) In-flight / interrupted initial BarContentsLoaderThread MUST return false (T366 #2, #leads #215)
            //       without blocking the UI thread, so trailing songs never lose scores/replays/songinfo.
            h.putScore(s0, 5, 1500);
            h.putScore(s1, 5, 1500);
            h.putScore(s2, 5, 1500);
            h.player.setSortid(BarSorter.TITLE.name());
            CountDownLatch enteredFirst = new CountDownLatch(1);
            CountDownLatch releaseFirst = new CountDownLatch(1);
            h.scoreReadHook = song -> {
                if (s0.getSha256().equals(song.getSha256())) {
                    enteredFirst.countDown();
                    try {
                        releaseFirst.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
            };
            try {
                check(h.manager.updateBar(countingDir), "Open dir with blocked initial loader");
                check(enteredFirst.await(5, TimeUnit.SECONDS), "Initial loader entered first song read");
                // Call refreshAfterResult BEFORE initial loader completes -> MUST return false immediately!
                check(!h.manager.refreshAfterResult(s1, null),
                        "refreshAfterResult MUST return false while initial loader non-pixmap phase is incomplete");
            } finally {
                h.scoreReadHook = null;
                releaseFirst.countDown();
                h.joinLoader();
            }
            // Full fallback updateBar populates all 3 songs [5, 5, 5], after which fast return succeeds!
            check(h.manager.updateBar(countingDir), "Full fallback updateBar after incomplete initial load");
            h.joinLoader();
            for (Bar b : h.manager.currentsongs) {
                check(b.getScore() != null && b.getScore().getClear() == 5,
                        "Full fallback must populate score=5 for every song, got " + b.getScore() + " on " + b.getTitle());
            }
            check(h.manager.refreshAfterResult(s1, null),
                    "Fast return succeeds cleanly once initial non-pixmap phase completed");
            h.joinLoader();

            //   (vi) Uncaught exception inside initial loader non-pixmap phase also forces false fallback
            h.select.getScoreDataCache().clear();
            h.scoreReadHook = song -> {
                if (s1.getSha256().equals(song.getSha256())) {
                    throw new RuntimeException("simulated transient score read failure");
                }
            };
            try {
                check(h.manager.updateBar(countingDir), "Open dir with throwing initial loader");
                h.joinLoader();
                check(!h.manager.refreshAfterResult(s0, null),
                        "Exception during initial non-pixmap phase must leave nonPixmapPhaseCompleted=false");
            } finally {
                h.scoreReadHook = null;
            }
        }

        //   (v) Real SQLiteSongDatabaseAccessor + songreview.db mutations (setSongReviews & setSongReviewLevel)
        Path realDbDir = Files.createDirectory(dir.resolve("real_review_rev"));
        Path songsRoot = Files.createDirectory(realDbDir.resolve("songs"));
        Path songDir = Files.createDirectory(songsRoot.resolve("chart1"));
        Files.write(songDir.resolve("c1.bms"), chartBytes("Review Rev Chart", 7));
        String[] roots = { songsRoot.toString() };
        try (SQLiteSongDatabaseAccessor realDb = new SQLiteSongDatabaseAccessor(
                realDbDir.resolve("songdata.db").toString(), roots,
                realDbDir.resolve("songreview.db").toString(),
                SQLiteSongDatabaseAccessor.SongUpdaterType.BATCHED, false);
             Harness rh = new Harness(realDbDir, realDb)) {
            long rev0 = realDb.getSongMetadataRevision();
            realDb.updateSongDatas(null, roots, true, null);
            check(realDb.getSongMetadataRevision() > rev0, "updateSongDatas must increment songMetadataRevision");

            SongData[] loaded = realDb.getSongDatasByText("Review Rev Chart");
            check(loaded.length == 1, "Expected 1 chart in realDb");
            SongData realSong = loaded[0];

            DirectoryBar realFolder = rh.staticFolder("Real Review Folder", realSong);
            check(rh.manager.updateBar(realFolder), "Open realFolder");
            rh.joinLoader();
            check(rh.manager.refreshAfterResult(realSong, null),
                    "Fast return succeeds before songreview.db mutation");
            rh.joinLoader();

            // Simulate MusicResult EventFactory.invisible_chart -> setSongReviews
            long revBeforeReview = realDb.getSongMetadataRevision();
            realSong.setFavorite(realSong.getFavorite() | SongData.INVISIBLE_CHART);
            realDb.setSongReviews(new SongData[] { realSong });
            check(realDb.getSongMetadataRevision() > revBeforeReview,
                    "setSongReviews must increment songMetadataRevision");
            check(!rh.manager.refreshAfterResult(realSong, null),
                    "setSongReviews (e.g. hiding chart on MusicResult) must invalidate fast return");

            // Re-sync via full updateBar, then simulate ReviewLevelWriter -> setSongReviewLevel
            check(rh.manager.updateBar(realFolder), "Re-sync after review mutation");
            rh.joinLoader();
            long revBeforeLevel = realDb.getSongMetadataRevision();
            check(realDb.setSongReviewLevel(realSong, 11.5), "setSongReviewLevel returns true");
            check(realDb.getSongMetadataRevision() > revBeforeLevel,
                    "setSongReviewLevel must increment songMetadataRevision");
            check(!rh.manager.refreshAfterResult(realSong, null),
                    "setSongReviewLevel on MusicResult must invalidate fast return");
        }
    }

    // -------------------------------------------------------------------------
    // 6. Mixed root+subdir .bmsz FolderBar.getChildren() (#leads #207 & #211)
    // -------------------------------------------------------------------------
    private static void verifyMixedRootAndSubdirBmszFolderBar(Path dir) throws Exception {
        Path songsRoot = Files.createDirectory(dir.resolve("songs"));

        // 6A) Standalone mixed .bmsz: root chart + nested subdir chart
        Path mixedBmsz = songsRoot.resolve("mixed.bmsz");
        Map<String, byte[]> mixedEntries = new LinkedHashMap<>();
        mixedEntries.put("root.bms", chartBytes("Mixed Root Chart", 5));
        mixedEntries.put("sub/nested.bms", chartBytes("Mixed Nested Chart", 9));
        writeZip(mixedBmsz, mixedEntries, ZipEntry.STORED);

        // 6B) Loose category directory containing BOTH a loose song subfolder AND a mixed .bmsz pack
        Path looseWithMixed = Files.createDirectory(songsRoot.resolve("loose_with_mixed"));
        Path looseSongDir = Files.createDirectory(looseWithMixed.resolve("loose_song"));
        Files.write(looseSongDir.resolve("loose.bms"), chartBytes("Loose Neighbor", 4));
        Path nestedMixedBmsz = looseWithMixed.resolve("nested_mixed.bmsz");
        Map<String, byte[]> nestedMixedEntries = new LinkedHashMap<>();
        nestedMixedEntries.put("packroot.bms", chartBytes("Pack Root Song", 6));
        nestedMixedEntries.put("inner/deep.bms", chartBytes("Pack Inner Song", 11));
        writeZip(nestedMixedBmsz, nestedMixedEntries, ZipEntry.STORED);

        // 6E) Loose directory containing a loose song subfolder + a subdirs-only .bmsz (NO root chart!)
        //     + a flat root-only .bmsz (NO subdirs) (T366 #3, #leads #216)
        Path looseWithOnlyNested = Files.createDirectory(songsRoot.resolve("loose_with_only_nested"));
        Path looseSiblingDir = Files.createDirectory(looseWithOnlyNested.resolve("loose_sibling"));
        Files.write(looseSiblingDir.resolve("a.bms"), chartBytes("Sibling Loose Chart", 5));
        Path onlyNestedBmsz = looseWithOnlyNested.resolve("only_nested.bmsz");
        writeZip(onlyNestedBmsz, Map.of("inner/b.bms", chartBytes("Only Nested Pack Chart", 10)), ZipEntry.STORED);
        Path flatOnlyBmsz = looseWithOnlyNested.resolve("flat_only.bmsz");
        writeZip(flatOnlyBmsz, Map.of("flat.bms", chartBytes("Flat Root Pack Chart", 3)), ZipEntry.STORED);

        // 6C) Legacy single-song .zip (1-level root collapsed)
        Path legacyZipDir = Files.createDirectory(songsRoot.resolve("legacy_zip_dir"));
        Path legacyZip = legacyZipDir.resolve("legacy.zip");
        writeZip(legacyZip, Map.of("set/zipchart.bms", chartBytes("Legacy Zip Chart", 7)), ZipEntry.DEFLATED);

        // 6D) Normal loose song folder (leaf song subdirs -> SongBars) + normal category folder (sub-categories -> FolderBars)
        Path normalLoose = Files.createDirectory(songsRoot.resolve("normal_loose"));
        Files.createDirectories(normalLoose.resolve("dirA"));
        Files.createDirectories(normalLoose.resolve("dirB"));
        Files.write(normalLoose.resolve("dirA/song1.bms"), chartBytes("Loose Song 1", 3));
        Files.write(normalLoose.resolve("dirB/song2.bms"), chartBytes("Loose Song 2", 8));

        Path normalCat = Files.createDirectory(songsRoot.resolve("normal_category"));
        Files.createDirectories(normalCat.resolve("catA/songA"));
        Files.createDirectories(normalCat.resolve("catB/songB"));
        Files.write(normalCat.resolve("catA/songA/s1.bms"), chartBytes("Cat Song 1", 4));
        Files.write(normalCat.resolve("catB/songB/s2.bms"), chartBytes("Cat Song 2", 6));

        Path dbPath = dir.resolve("songdata.db");
        String[] roots = { songsRoot.toString() };
        String rootpath = Path.of(".").toAbsolutePath().toString();

        try (SQLiteSongDatabaseAccessor db = new SQLiteSongDatabaseAccessor(
                dbPath.toString(), roots, null, SQLiteSongDatabaseAccessor.SongUpdaterType.BATCHED, true);
             Harness h = new Harness(dir, db)) {
            db.updateSongDatas(null, roots, true, null);

            // Check 6A: FolderBar on mixed.bmsz root returns BOTH root.bms SongBar AND sub/ FolderBar!
            String mixedRootVirtual = SongArchives.virtualRoot(mixedBmsz).toString();
            String mixedRootCrc = SongUtils.crc32(mixedRootVirtual, roots, rootpath);
            FolderData mixedFd = new FolderData();
            mixedFd.setTitle("mixed.bmsz");
            mixedFd.setPath(mixedRootVirtual);
            FolderBar mixedBar = new FolderBar(h.select, mixedFd, mixedRootCrc);
            Bar[] mixedChildren = mixedBar.getChildren();

            List<SongBar> mixedSongs = Arrays.stream(mixedChildren)
                    .filter(SongBar.class::isInstance).map(SongBar.class::cast).toList();
            List<FolderBar> mixedSubFolders = Arrays.stream(mixedChildren)
                    .filter(FolderBar.class::isInstance).map(FolderBar.class::cast).toList();
            check(mixedSongs.size() == 1 && "Mixed Root Chart".equals(mixedSongs.get(0).getSongData().getTitle()),
                    "mixed.bmsz root must expose root.bms SongBar, got " + mixedSongs);
            check(mixedSubFolders.size() == 1 && "sub".equals(mixedSubFolders.get(0).getTitle()),
                    "mixed.bmsz root must expose sub/ FolderBar, got " + mixedSubFolders);

            // Descending into sub/ FolderBar yields nested.bms SongBar
            Bar[] subChildren = mixedSubFolders.get(0).getChildren();
            check(subChildren.length == 1 && subChildren[0] instanceof SongBar subSong
                    && "Mixed Nested Chart".equals(subSong.getSongData().getTitle()),
                    "mixed.bmsz sub/ FolderBar must expose nested.bms SongBar, got " + Arrays.toString(subChildren));

            // Check 6B: loose_with_mixed/ exposes nested_mixed.bmsz FolderBar alongside SongBars
            String lwmCrc = SongUtils.crc32(looseWithMixed.toString(), roots, rootpath);
            FolderData lwmFd = new FolderData();
            lwmFd.setTitle("loose_with_mixed");
            lwmFd.setPath(looseWithMixed.toString());
            Bar[] lwmChildren = new FolderBar(h.select, lwmFd, lwmCrc).getChildren();
            boolean hasNestedPackFolder = Arrays.stream(lwmChildren)
                    .anyMatch(b -> b instanceof FolderBar fb && "nested_mixed.bmsz".equals(fb.getTitle()));
            boolean hasPackRootOrLooseSong = Arrays.stream(lwmChildren)
                    .anyMatch(b -> b instanceof SongBar);
            check(hasNestedPackFolder && hasPackRootOrLooseSong,
                    "loose_with_mixed must expose nested_mixed.bmsz FolderBar alongside SongBars");

            // Check 6C: Legacy .zip FolderBar behavior 100% unchanged
            String legacyVirtual = SongArchives.virtualRoot(legacyZip, "set").toString();
            String legacyCrc = SongUtils.crc32(legacyVirtual, roots, rootpath);
            FolderData legacyFd = new FolderData();
            legacyFd.setTitle("legacy.zip");
            legacyFd.setPath(legacyVirtual);
            // Note: legacy single-song .zip stores its charts under folder=legacyCrc and parent=legacyZipDirCrc;
            // checking legacyZipDir FolderBar returns SongBar for zipchart.bms (legacy single-song archive convention)
            String legacyDirCrc = SongUtils.crc32(legacyZipDir.toString(), roots, rootpath);
            FolderData legacyDirFd = new FolderData();
            legacyDirFd.setTitle("legacy_zip_dir");
            legacyDirFd.setPath(legacyZipDir.toString());
            Bar[] legacyDirChildren = new FolderBar(h.select, legacyDirFd, legacyDirCrc).getChildren();
            check(legacyDirChildren.length == 1 && legacyDirChildren[0] instanceof SongBar lsb
                    && "Legacy Zip Chart".equals(lsb.getSongData().getTitle()),
                    "Legacy .zip parent folder must keep exact SongBar behavior, got " + Arrays.toString(legacyDirChildren));
            check(legacyCrc != null && !legacyCrc.isEmpty(), "Legacy CRC computed");

            // Check 6D: Normal loose folder returns SongBars directly (0 FolderBars); normal category folder returns FolderBars {catA, catB}
            String normalCrc = SongUtils.crc32(normalLoose.toString(), roots, rootpath);
            FolderData normalFd = new FolderData();
            normalFd.setTitle("normal_loose");
            normalFd.setPath(normalLoose.toString());
            Bar[] normalChildren = new FolderBar(h.select, normalFd, normalCrc).getChildren();
            Set<String> normalSongTitles = Arrays.stream(normalChildren)
                    .filter(SongBar.class::isInstance)
                    .map(b -> ((SongBar) b).getSongData().getTitle())
                    .collect(Collectors.toSet());
            check(normalChildren.length == 2 && normalSongTitles.equals(Set.of("Loose Song 1", "Loose Song 2")),
                    "Normal loose folder must keep exact SongBar children {Loose Song 1, Loose Song 2}, got " + normalSongTitles);

            String catCrc = SongUtils.crc32(normalCat.toString(), roots, rootpath);
            FolderData catFd = new FolderData();
            catFd.setTitle("normal_category");
            catFd.setPath(normalCat.toString());
            Bar[] catChildren = new FolderBar(h.select, catFd, catCrc).getChildren();
            Set<String> catNames = Arrays.stream(catChildren)
                    .filter(FolderBar.class::isInstance)
                    .map(Bar::getTitle)
                    .collect(Collectors.toSet());
            check(catChildren.length == 2 && catNames.equals(Set.of("catA", "catB")),
                    "Normal category folder must keep exact FolderBar children {catA, catB}, got " + catNames);

            // Check 6E (T366 #3): loose_with_only_nested/ MUST expose only_nested.bmsz FolderBar alongside
            // Sibling Loose Chart & Flat Root Pack Chart SongBars, while NOT duplicating flat_only.bmsz as FolderBar!
            String lwonCrc = SongUtils.crc32(looseWithOnlyNested.toString(), roots, rootpath);
            FolderData lwonFd = new FolderData();
            lwonFd.setTitle("loose_with_only_nested");
            lwonFd.setPath(looseWithOnlyNested.toString());
            Bar[] lwonChildren = new FolderBar(h.select, lwonFd, lwonCrc).getChildren();
            List<FolderBar> lwonFolders = Arrays.stream(lwonChildren)
                    .filter(FolderBar.class::isInstance).map(FolderBar.class::cast).toList();
            Set<String> lwonSongTitles = Arrays.stream(lwonChildren)
                    .filter(SongBar.class::isInstance)
                    .map(b -> ((SongBar) b).getSongData().getTitle())
                    .collect(Collectors.toSet());
            check(lwonFolders.size() == 1 && "only_nested.bmsz".equals(lwonFolders.get(0).getTitle()),
                    "loose_with_only_nested must expose ONLY only_nested.bmsz as FolderBar, got " + lwonFolders);
            check(lwonSongTitles.equals(Set.of("Sibling Loose Chart", "Flat Root Pack Chart")),
                    "loose_with_only_nested must keep loose + flat-pack SongBars, got " + lwonSongTitles);
            // Descending into only_nested.bmsz reaches Only Nested Pack Chart!
            Bar[] onlyNestedChildren = lwonFolders.get(0).getChildren();
            check(onlyNestedChildren.length == 1 && onlyNestedChildren[0] instanceof SongBar onsb
                    && "Only Nested Pack Chart".equals(onsb.getSongData().getTitle()),
                    "Opening only_nested.bmsz must reach inner/b.bms, got " + Arrays.toString(onlyNestedChildren));
        }
    }

    // -------------------------------------------------------------------------
    // Headless Test Harness & Helpers
    // -------------------------------------------------------------------------
    private static final class Harness implements AutoCloseable {
        final Config config = new Config();
        final PlayerConfig player = new PlayerConfig();
        final PlayerResource resource = KeyboardQueueTestSupport.allocate(PlayerResource.class);
        final TestSelect select = KeyboardQueueTestSupport.allocate(TestSelect.class);
        final MainController main = KeyboardQueueTestSupport.allocate(MainController.class);
        final BarManager manager;
        final BarRenderer renderer = KeyboardQueueTestSupport.allocate(BarRenderer.class);
        final Map<String, ScoreData> scores = new HashMap<>();
        final SQLiteSongDatabaseAccessor ownedDb;
        SongData[] customDbSongs;
        long stubMetadataRevision;
        volatile Consumer<SongData> scoreReadHook;

        Harness(Path tempDir, List<SongData> initialSongs) throws Exception {
            this(tempDir, null, initialSongs);
        }

        Harness(Path tempDir, SQLiteSongDatabaseAccessor externalDb) throws Exception {
            this(tempDir, externalDb, List.of());
        }

        private Harness(Path tempDir, SQLiteSongDatabaseAccessor externalDb, List<SongData> initialSongs) throws Exception {
            this.ownedDb = null;
            this.customDbSongs = initialSongs.toArray(SongData[]::new);
            SongDatabaseAccessor songDb = externalDb != null ? externalDb : createStubSongDb();

            config.setShowNoSongExistingBar(true);
            config.setFolderlamp(false);
            config.setPlayerpath(tempDir.resolve("player").toString());
            config.setPlayername("p1");
            player.setRandomSelect(false);
            player.setModeFilter(ModeFilter.ALL);
            player.setDifficultyFilter(DifficultyFilter.ALL);
            player.setSortid(BarSorter.TITLE.name());

            PlayDataAccessor pda = KeyboardQueueTestSupport.allocate(PlayDataAccessor.class);
            set(pda, PlayDataAccessor.class, "player", "p1");
            set(pda, PlayDataAccessor.class, "playerpath", tempDir.resolve("player").toString());

            set(main, MainController.class, "player", player);
            set(main, MainController.class, "songdb", songDb);
            set(main, MainController.class, "playdata", pda);
            set(main, MainController.class, "messageRenderer", KeyboardQueueTestSupport.allocate(MessageRenderer.class));

            set(resource, PlayerResource.class, "config", config);
            set(resource, PlayerResource.class, "pconfig", player);

            set(select, MainState.class, "main", main);
            set(select, MainState.class, "resource", resource);
            set(select, MainState.class, "score", new ScoreDataProperty());
            set(select, MusicSelector.class, "songdb", songDb);
            set(select, MusicSelector.class, "scorecache", new ScoreDataCache() {
                @Override protected ScoreData readScoreDatasFromSource(SongData song, int mode) {
                    Consumer<SongData> hook = scoreReadHook;
                    if (hook != null) {
                        hook.accept(song);
                    }
                    return scores.get(song.getSha256());
                }
                @Override protected void readScoreDatasFromSource(ScoreDatabaseAccessor.ScoreDataCollector c, SongData[] songs, int mode) {
                    for (SongData s : songs) {
                        Consumer<SongData> hook = scoreReadHook;
                        if (hook != null) {
                            hook.accept(s);
                        }
                        c.collect(s, scores.get(s.getSha256()));
                    }
                }
            });
            select.stubRenderer = renderer;

            this.manager = new BarManager(select);
            set(select, MusicSelector.class, "manager", manager);
            TableData emptyCourses = new TableData();
            emptyCourses.setName("COURSE");
            emptyCourses.setFolder(new TableFolder[0]);
            emptyCourses.setCourse(new CourseData[0]);
            set(manager, BarManager.class, "courses", new TableBar(select, emptyCourses, null));
            set(manager, BarManager.class, "commands", new Bar[0]);
            set(manager, BarManager.class, "randomFolderList", new ArrayList<RandomFolder>());
        }

        void setCustomDbSongs(SongData[] songs) {
            this.customDbSongs = songs;
        }

        void setRandomFolders(List<RandomFolder> list) throws Exception {
            set(manager, BarManager.class, "randomFolderList", new ArrayList<>(list));
        }

        void putScore(SongData song, int clear, int exscore) {
            ScoreData sd = new ScoreData();
            sd.setSha256(song.getSha256());
            sd.setClear(clear);
            sd.setNotes(1000);
            sd.setEpg(exscore / 2);
            sd.setEgr(exscore % 2);
            scores.put(song.getSha256(), sd);
            select.getScoreDataCache().clear();
        }

        DirectoryBar staticFolder(String title, SongData... songs) {
            DirectoryBar bar = new DirectoryBar(select) {
                @Override public String getTitle() { return title; }
                @Override public Bar[] getChildren() {
                    return Arrays.stream(songs).map(SongBar::new).toArray(Bar[]::new);
                }
            };
            bar.setSortable(false);
            return bar;
        }

        void joinLoader() throws InterruptedException {
            BarManager.BarContentsLoaderThread loader = manager.loader;
            if (loader != null) {
                loader.join(5000);
                check(!loader.isAlive(), "BarContentsLoaderThread did not finish promptly");
            }
        }

        private SongDatabaseAccessor createStubSongDb() {
            return (SongDatabaseAccessor) java.lang.reflect.Proxy.newProxyInstance(
                    SongDatabaseAccessor.class.getClassLoader(),
                    new Class<?>[] { SongDatabaseAccessor.class },
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getSongDatas" -> {
                            if (args != null && args.length == 1 && args[0] instanceof String[]) {
                                yield customDbSongs != null ? customDbSongs : new SongData[0];
                            }
                            if (args != null && args.length == 2 && "folder".equals(args[0])) {
                                yield customDbSongs != null ? customDbSongs : new SongData[0];
                            }
                            yield new SongData[0];
                        }
                        case "getFolderDatas" -> new FolderData[0];
                        case "getSongMetadataRevision" -> stubMetadataRevision;
                        default -> null;
                    });
        }

        @Override
        public void close() throws Exception {
            joinLoader();
            manager.dispose();
            if (ownedDb != null) ownedDb.close();
        }
    }

    private static final class TestSelect extends MusicSelector {
        BarRenderer stubRenderer;
        int movedCalls;
        Pixmap bannerSeenAtMoved;
        Pixmap stagefileSeenAtMoved;

        private TestSelect() { super(null, false); }

        void resetMovedObservation() {
            movedCalls = 0;
            bannerSeenAtMoved = null;
            stagefileSeenAtMoved = null;
        }

        @Override public BarRenderer getBarRender() { return stubRenderer; }
        @Override public void play(SystemSoundManager.SoundType sound) { }
        @Override public bms.player.beatoraja.PixmapResourcePool getBannerResource() { return null; }
        @Override public bms.player.beatoraja.PixmapResourcePool getStagefileResource() { return null; }

        @Override
        public void selectedBarMoved() {
            movedCalls++;
            Bar selected = getBarManager().getSelected();
            if (selected instanceof SongBar sb) {
                bannerSeenAtMoved = sb.getBanner();
                stagefileSeenAtMoved = sb.getStagefile();
            }
        }
    }

    private static SongData[] oracleLinearJoin(SongData[] songs, SongData[] elements) {
        SongData[] matched = new SongData[elements.length];
        for (int i = 0; i < elements.length; i++) {
            SongData el = elements[i];
            for (SongData s : songs) {
                if (s == null) continue;
                boolean md5Match = el.getMd5() != null && !el.getMd5().isEmpty() && el.getMd5().equals(s.getMd5());
                boolean shaMatch = el.getSha256() != null && !el.getSha256().isEmpty() && el.getSha256().equals(s.getSha256());
                if (md5Match || shaMatch) {
                    matched[i] = s;
                    break;
                }
            }
        }
        return matched;
    }

    private static SongData[] cloneSongs(SongData[] src) {
        SongData[] copy = new SongData[src.length];
        for (int i = 0; i < src.length; i++) {
            SongData s = new SongData();
            s.setTitle(src[i].getTitle());
            s.setMd5(src[i].getMd5());
            s.setSha256(src[i].getSha256());
            s.setPath(src[i].getPath());
            s.setMode(src[i].getMode());
            s.setLevel(src[i].getLevel());
            copy[i] = s;
        }
        return copy;
    }

    private static SongData fullSong(String id, String title, int level, Path dir) {
        SongData s = new SongData();
        s.setTitle(title);
        s.setArtist("Artist " + id);
        s.setMd5(padHex(id, 32));
        s.setSha256(padHex(id, 64));
        s.setMode(7);
        s.setLevel(level);
        s.setDifficulty(3);
        s.setPath(dir.resolve(id + ".bms").toString());
        return s;
    }

    private static SongData hashSong(String md5, String sha256) {
        SongData s = new SongData();
        s.setTitle("HashSong");
        s.setMd5(md5);
        s.setSha256(sha256);
        return s;
    }

    private static String padHex(String seed, int len) {
        StringBuilder sb = new StringBuilder(len);
        while (sb.length() < len) {
            for (int i = 0; i < seed.length() && sb.length() < len; i++) {
                char c = seed.charAt(i);
                sb.append((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') ? c : (char) ('a' + (c % 6)));
            }
        }
        return sb.toString();
    }

    private static TableData makeTable(String url, String name, TableFolder... folders) {
        TableData td = new TableData();
        td.setUrl(url);
        td.setName(name);
        td.setFolder(folders);
        td.setCourse(new CourseData[0]);
        return td;
    }

    private static TableFolder makeFolder(String name, SongData... songs) {
        TableFolder tf = new TableFolder();
        tf.setName(name);
        tf.setSong(songs);
        return tf;
    }

    private static byte[] chartBytes(String title, int level) {
        return ("#PLAYER 1\n#TITLE " + title + "\n#ARTIST Test\n#BPM 150\n#PLAYLEVEL " + level
                + "\n#TOTAL 200\n#WAV01 hit.wav\n#00111:01\n").getBytes(StandardCharsets.UTF_8);
    }

    private static void writeZip(Path archive, Map<String, byte[]> entries, int method) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(archive), StandardCharsets.UTF_8)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                ZipEntry ze = new ZipEntry(e.getKey());
                byte[] data = e.getValue();
                ze.setMethod(method);
                if (method == ZipEntry.STORED) {
                    CRC32 crc = new CRC32();
                    crc.update(data);
                    ze.setSize(data.length);
                    ze.setCompressedSize(data.length);
                    ze.setCrc(crc.getValue());
                }
                zos.putNextEntry(ze);
                zos.write(data);
                zos.closeEntry();
            }
        }
    }

    private static void set(Object target, Class<?> owner, String field, Object value) throws Exception {
        KeyboardQueueTestSupport.set(target, owner, field, value);
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (var stream = Files.walk(root)) {
            for (Path p : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
