package bms.player.beatoraja.play;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.zip.GZIPOutputStream;

import com.badlogic.gdx.utils.Json;
import com.badlogic.gdx.utils.JsonWriter.OutputType;

import bms.model.BMSModel;
import bms.model.LongNote;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.TimeLine;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.CourseData.CourseDataConstraint;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayDataAccessor.ReplayLoadStatus;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.ReplayStore;
import bms.player.beatoraja.input.KeyInputLog;
import bms.player.beatoraja.preview.PreviewGuard;
import bms.player.beatoraja.preview.PreviewSandbox;

/**
 * Exhaustive Stage 3B regression suite covering ReplayStore (replay.db + replay_lr2.db), tear-free immutable
 * slot index, zero-touch legacy .brd fallback, and all D2 #leads #288 invariants:
 * 1) 4+4 rule-isolated DB split, zero DB/file creation on read, journal_mode=DELETE, PreviewGuard enforcement;
 * 2) DB read error / EXCLUSIVE lock / corrupt DB / directory-named DB vs genuine ABSENT + filename whitelist;
 * 3) Dual-dir legacy lr2 deterministic precedence + full course PK identity (zero 10-char collision);
 * 4) Import vs single write/delete concurrency, failed-write restart consistency & Windows FILE_TREE WatchService recovery;
 * 5) Cold-open zero-decompression on 2,000-file legacy dir + separate cold/hot metrics + rule/SHA/slot guards + export anti-clobber;
 * 6) Idempotent non-destructive import + byte-for-byte zero-touch legacy .brd verification.
 */
public final class Stage3BReplayStoreAndSlotIndexTest {

	private static final String[] LN_PREFIX = { "", "C", "H" };

	private Stage3BReplayStoreAndSlotIndexTest() { }

	public static void main(String[] args) throws Exception {
		Path root = Files.createTempDirectory("stage3b-replay-store-").toAbsolutePath().normalize();
		try {
			verify1_RuleSplitZeroReadCreationAndPreviewGuard(Files.createDirectory(root.resolve("s1")));
			verify2_DbErrorVsAbsentAndFilenameWhitelist(Files.createDirectory(root.resolve("s2")));
			verify3_DualDirLr2PrecedenceAndFullCoursePk(Files.createDirectory(root.resolve("s3")));
			verify4_ConcurrencyFailedWriteAndWatchService(Files.createDirectory(root.resolve("s4")));
			verify5_ColdHotScaleMetricsRuleShaGuardsAndExport(Files.createDirectory(root.resolve("s5")));
			verify6_IdempotentImportAndZeroTouchLegacy(Files.createDirectory(root.resolve("s6")));
			verify7_T431_AllSevenRepros(Files.createDirectory(root.resolve("s7_t431")));
		} finally {
			deleteTree(root);
		}
		System.out.println("Stage3BReplayStoreAndSlotIndexTest passed (4+4 DB split & PreviewGuard, DB error/lock/corrupt vs absent & whitelist, "
				+ "dual-dir lr2 precedence & full course PK, import/write concurrency & Windows FILE_TREE WatchService recovery, "
				+ "2000-file cold/hot zero-decompression & SHA/rule guards & export anti-clobber, idempotent zero-touch import, "
				+ "D2 T431 1-7 exact repros)");
	}

	// =============================================================================================
	// 1. 4+4 Rule-Isolated DB Split, Zero DB Creation on Read & PreviewGuard Enforcement
	// =============================================================================================
	private static void verify1_RuleSplitZeroReadCreationAndPreviewGuard(Path dir) throws Exception {
		Path players = Files.createDirectory(dir.resolve("players"));
		Path emptyProfile = Files.createDirectories(players.resolve("empty"));
		BMSModel mPlain = model(hex64(101), false);
		BMSModel mLn = model(hex64(102), true);
		BMSModel[] courseModels = {mPlain, mLn};
		CourseDataConstraint[] noConstraints = new CourseDataConstraint[0];
		Path exportOut = dir.resolve("should_not_exist.brd");

		// 1a. Pure reads on empty profile create ZERO replay DBs, dirs, or WAL/SHM files.
		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "empty"))) {
			ReplayStore store = pda.getReplayStore();
			for (SecondaryScoringRule rule : SecondaryScoringRule.values()) {
				check(!pda.existsReplayData(mPlain, 0, 0, rule), "S1 empty exists single=false");
				check(pda.inspectReplayData(mPlain, 0, 0, rule).status() == ReplayLoadStatus.MISSING, "S1 empty inspect single=MISSING");
				check(pda.readReplayData(mPlain, 0, 0, rule) == null, "S1 empty read single=null");
				check(!pda.exportReplayData(mPlain, 0, 0, rule, exportOut), "S1 empty export single=false");
				check(store.liveSlotCount(rule) == 0 && store.tombstoneCount(rule) == 0 && store.preservedRowCount(rule) == 0,
						"S1 empty counts=0");
			}
			check(!pda.existsReplayData(courseModels, 0, 0, noConstraints), "S1 empty exists course=false");
			check(pda.inspectReplayData(courseModels, 0, 0, noConstraints).status() == ReplayLoadStatus.MISSING, "S1 empty inspect course=MISSING");
			check(pda.readReplayData(courseModels, 0, 0, noConstraints) == null, "S1 empty read course=null");
			check(!pda.exportReplayData(courseModels, 0, 0, noConstraints, exportOut), "S1 empty export course=false");

			check(!Files.exists(emptyProfile.resolve("replay.db"))
					&& !Files.exists(emptyProfile.resolve("replay_lr2.db"))
					&& !Files.exists(emptyProfile.resolve("replay"))
					&& !Files.exists(emptyProfile.resolve("replay_lr2"))
					&& !Files.exists(emptyProfile.resolve("replay.db-wal"))
					&& !Files.exists(emptyProfile.resolve("replay.db-shm"))
					&& !Files.exists(exportOut),
					"S1 pure reads on empty profile MUST create ZERO replay files/dirs");
		}

		// 1b. BEATORAJA-only writes -> ONLY replay.db (journal_mode=delete, 0 .brd, 0 -wal/-shm, no replay_lr2.db)
		Path stdProfile = Files.createDirectories(players.resolve("std_only"));
		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "std_only"))) {
			check(pda.wrireReplayData(makeReplay("beatoraja", mPlain, 11), mPlain, 0, 0, SecondaryScoringRule.BEATORAJA), "S1 write std single");
			check(pda.wrireReplayData(new ReplayData[]{makeReplay("beatoraja", mPlain, 12), makeReplay("beatoraja", mLn, 13)},
					courseModels, 0, 0, noConstraints), "S1 write std course");
			check(Files.isRegularFile(stdProfile.resolve("replay.db")), "S1 replay.db created");
			check(!Files.exists(stdProfile.resolve("replay_lr2.db"))
					&& !Files.exists(stdProfile.resolve("replay"))
					&& !Files.exists(stdProfile.resolve("replay_lr2"))
					&& !Files.exists(stdProfile.resolve("replay.db-wal"))
					&& !Files.exists(stdProfile.resolve("replay.db-shm")),
					"S1 BEATORAJA write creates ONLY replay.db (0 .brd, 0 replay_lr2.db, 0 -wal/-shm)");
			check("delete".equalsIgnoreCase(querySingleString(stdProfile.resolve("replay.db"), "PRAGMA journal_mode")),
					"S1 replay.db journal_mode MUST be delete");
		}

		// 1c. LR2-only writes -> ONLY replay_lr2.db (journal_mode=delete, 0 .brd, 0 -wal/-shm, no replay.db)
		Path lr2Profile = Files.createDirectories(players.resolve("lr2_only"));
		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "lr2_only"))) {
			check(pda.wrireReplayData(makeReplay("lr2", mPlain, 21), mPlain, 0, 0, SecondaryScoringRule.LR2), "S1 write lr2 single");
			check(Files.isRegularFile(lr2Profile.resolve("replay_lr2.db")), "S1 replay_lr2.db created");
			check(!Files.exists(lr2Profile.resolve("replay.db"))
					&& !Files.exists(lr2Profile.resolve("replay"))
					&& !Files.exists(lr2Profile.resolve("replay_lr2"))
					&& !Files.exists(lr2Profile.resolve("replay_lr2.db-wal"))
					&& !Files.exists(lr2Profile.resolve("replay_lr2.db-shm")),
					"S1 LR2 write creates ONLY replay_lr2.db (0 .brd, 0 replay.db, 0 -wal/-shm)");
			check("delete".equalsIgnoreCase(querySingleString(lr2Profile.resolve("replay_lr2.db"), "PRAGMA journal_mode")),
					"S1 replay_lr2.db journal_mode MUST be delete");
		}

		// 1d. Full 4+4 slot & LN-mode (ln=false, ln=true x lnmode=0/1/2) isolation across restart
		Path fullProfile = Files.createDirectories(players.resolve("full4x4"));
		try (PlayDataAccessor writer = new PlayDataAccessor(playerConfig(players, "full4x4"))) {
			for (int slot = 0; slot < 4; slot++) {
				check(writer.wrireReplayData(makeReplay("beatoraja", mPlain, 1000 + slot), mPlain, 0, slot, SecondaryScoringRule.BEATORAJA), "write std plain " + slot);
				check(writer.wrireReplayData(makeReplay("lr2", mPlain, 2000 + slot), mPlain, 0, slot, SecondaryScoringRule.LR2), "write lr2 plain " + slot);
				for (int lnmode = 0; lnmode <= 2; lnmode++) {
					check(writer.wrireReplayData(makeReplay("beatoraja", mLn, 3000 + lnmode * 10 + slot), mLn, lnmode, slot, SecondaryScoringRule.BEATORAJA), "write std ln");
					check(writer.wrireReplayData(makeReplay("lr2", mLn, 4000 + lnmode * 10 + slot), mLn, lnmode, slot, SecondaryScoringRule.LR2), "write lr2 ln");
				}
			}
		}
		try (PlayDataAccessor reader = new PlayDataAccessor(playerConfig(players, "full4x4"))) {
			for (int slot = 0; slot < 4; slot++) {
				check(reader.readReplayData(mPlain, 0, slot, SecondaryScoringRule.BEATORAJA).randomoptionseed == 1000 + slot, "restart std plain " + slot);
				check(reader.readReplayData(mPlain, 0, slot, SecondaryScoringRule.LR2).randomoptionseed == 2000 + slot, "restart lr2 plain " + slot);
				for (int lnmode = 0; lnmode <= 2; lnmode++) {
					check(reader.readReplayData(mLn, lnmode, slot, SecondaryScoringRule.BEATORAJA).randomoptionseed == 3000 + lnmode * 10 + slot, "restart std ln");
					check(reader.readReplayData(mLn, lnmode, slot, SecondaryScoringRule.LR2).randomoptionseed == 4000 + lnmode * 10 + slot, "restart lr2 ln");
				}
			}
			check(reader.getReplayStore().liveSlotCount(SecondaryScoringRule.BEATORAJA) == 16
					&& reader.getReplayStore().liveSlotCount(SecondaryScoringRule.LR2) == 16,
					"S1 restart liveSlotCount == 16 per rule");

			// 1e. PreviewGuard blocks wrireReplayData (single & course), deleteReplayData (single & course), and importLegacyReplays!
			Path legacyBrd = fullProfile.resolve("replay").resolve(hex64(199) + ".brd");
			BMSModel mLegacy = model(hex64(199), false);
			writeLegacyBrd(legacyBrd, makeReplay("beatoraja", mLegacy, 999));
			String legacyHashBefore = sha256Hex(Files.readAllBytes(legacyBrd));
			String stdDbBefore = sha256Hex(Files.readAllBytes(fullProfile.resolve("replay.db")));
			String lr2DbBefore = sha256Hex(Files.readAllBytes(fullProfile.resolve("replay_lr2.db")));

			PreviewGuard.run(new PreviewSandbox(), () -> {
				check(!reader.wrireReplayData(makeReplay("beatoraja", mLegacy, 1), mLegacy, 0, 0, SecondaryScoringRule.BEATORAJA), "PreviewGuard blocks writeSingle std");
				check(!reader.wrireReplayData(makeReplay("lr2", mLegacy, 2), mLegacy, 0, 0, SecondaryScoringRule.LR2), "PreviewGuard blocks writeSingle lr2");
				check(!reader.wrireReplayData(new ReplayData[]{makeReplay("beatoraja", mPlain, 3), makeReplay("beatoraja", mLn, 4)},
						courseModels, 0, 0, noConstraints), "PreviewGuard blocks writeCourse");
				reader.deleteReplayData(mPlain, 0, 0, SecondaryScoringRule.BEATORAJA);
				reader.deleteReplayData(mPlain, 0, 0, SecondaryScoringRule.LR2);
				reader.deleteReplayData(courseModels, 0, 0, noConstraints);
				ReplayStore.ImportReport impStd = reader.importLegacyReplays(SecondaryScoringRule.BEATORAJA);
				ReplayStore.ImportReport impLr2 = reader.importLegacyReplays(SecondaryScoringRule.LR2);
				check(impStd.imported() == 0 && impLr2.imported() == 0, "PreviewGuard blocks importLegacyReplays");
			});
			check(reader.existsReplayData(mPlain, 0, 0, SecondaryScoringRule.BEATORAJA)
					&& reader.existsReplayData(mPlain, 0, 0, SecondaryScoringRule.LR2),
					"PreviewGuard left live slots intact");
			check(sha256Hex(Files.readAllBytes(legacyBrd)).equals(legacyHashBefore)
					&& sha256Hex(Files.readAllBytes(fullProfile.resolve("replay.db"))).equals(stdDbBefore)
					&& sha256Hex(Files.readAllBytes(fullProfile.resolve("replay_lr2.db"))).equals(lr2DbBefore),
					"PreviewGuard left DBs and legacy .brd 100% byte-identical");
		}
	}

	// =============================================================================================
	// 2. D2 #leads #288 #1: DB Read Error / Lock Busy / Non-Regular File vs Genuine ABSENT + Whitelist
	// =============================================================================================
	private static void verify2_DbErrorVsAbsentAndFilenameWhitelist(Path dir) throws Exception {
		Path players = Files.createDirectory(dir.resolve("players"));
		Path profile = Files.createDirectories(players.resolve("p1"));
		BMSModel m1 = model(hex64(201), false);
		BMSModel m2 = model(hex64(202), false);

		// 2a. Deleted slot + EXCLUSIVE SQLite lock on replay.db NEVER resurrects legacy .brd, and recovers on release!
		Path legacyBrd = profile.resolve("replay").resolve(m1.getSHA256() + ".brd");
		writeLegacyBrd(legacyBrd, makeReplay("beatoraja", m1, 2001));
		String legacyDigest = sha256Hex(Files.readAllBytes(legacyBrd));

		try (PlayDataAccessor setup = new PlayDataAccessor(playerConfig(players, "p1"))) {
			check(setup.existsReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA), "S2 legacy .brd visible before delete");
			setup.deleteReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA);
			check(!setup.existsReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA), "S2 tombstone hides legacy .brd");
			check(sha256Hex(Files.readAllBytes(legacyBrd)).equals(legacyDigest), "S2 delete left legacy .brd untouched");
		}

		Path replayDb = profile.resolve("replay.db");
		try (PlayDataAccessor lockedReader = new PlayDataAccessor(playerConfig(players, "p1"))) {
			try (Connection lockConn = DriverManager.getConnection("jdbc:sqlite:" + replayDb);
					Statement lockStmt = lockConn.createStatement()) {
				lockStmt.execute("BEGIN EXCLUSIVE");
				try {
					lockStmt.executeUpdate("UPDATE replay_entry SET updated_at = updated_at");

					// While EXCLUSIVE lock is held, DB read fails with SQLITE_BUSY -> MUST NOT fall back to legacy .brd!
					check(!lockedReader.existsReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA),
							"S2 locked DB existsReplayData MUST return false (never resurrect legacy .brd)");
					check(lockedReader.inspectReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA).status() == ReplayLoadStatus.INVALID,
							"S2 locked DB inspectReplayData MUST return INVALID (not OK!)");
					check(lockedReader.readReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA) == null,
							"S2 locked DB readReplayData MUST return null");
					check(!lockedReader.wrireReplayData(makeReplay("beatoraja", m2, 2002), m2, 0, 0, SecondaryScoringRule.BEATORAJA),
							"S2 locked DB write returns false");
					lockedReader.deleteReplayData(m2, 0, 0, SecondaryScoringRule.BEATORAJA);
					ReplayStore.ImportReport lockedImport = lockedReader.importLegacyReplays(SecondaryScoringRule.BEATORAJA);
					check(lockedImport.imported() == 0, "S2 locked DB import imports 0");
				} finally {
					lockStmt.execute("ROLLBACK");
				}
			}
			// Lock released -> SAME PlayDataAccessor (no restart!) recovers cleanly and STILL honors tombstone!
			check(!lockedReader.existsReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA),
					"S2 after lock release tombstone STILL honored");
			check(lockedReader.inspectReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA).status() == ReplayLoadStatus.MISSING,
					"S2 after lock release inspect recovers from INVALID -> MISSING (tombstoned, no false negative cached)");
			check(lockedReader.wrireReplayData(makeReplay("beatoraja", m2, 2002), m2, 0, 0, SecondaryScoringRule.BEATORAJA),
					"S2 after lock release write succeeds");
			check(lockedReader.existsReplayData(m2, 0, 0, SecondaryScoringRule.BEATORAJA),
					"S2 newly written slot visible after recovery");
		}

		// 2b. Corrupt replay.db bytes -> NEVER falls back to legacy .brd, NEVER truncates/overwrites corrupt DB!
		Path corruptProfile = Files.createDirectories(players.resolve("corrupt"));
		Path corruptLegacy = corruptProfile.resolve("replay").resolve(m1.getSHA256() + ".brd");
		writeLegacyBrd(corruptLegacy, makeReplay("beatoraja", m1, 2010));
		Path corruptDb = corruptProfile.resolve("replay.db");
		Files.writeString(corruptDb, "NOT-A-VALID-SQLITE-DATABASE-HEADER-0123456789", StandardCharsets.UTF_8);
		String corruptDigest = sha256Hex(Files.readAllBytes(corruptDb));

		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "corrupt"))) {
			check(!pda.existsReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA), "S2 corrupt DB never falls back to legacy .brd");
			check(pda.inspectReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA).status() == ReplayLoadStatus.INVALID,
					"S2 corrupt DB inspect returns INVALID");
			check(pda.readReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA) == null, "S2 corrupt DB read returns null");
			check(!pda.wrireReplayData(makeReplay("beatoraja", m1, 2011), m1, 0, 0, SecondaryScoringRule.BEATORAJA),
					"S2 corrupt DB write returns false");
			pda.deleteReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA);
			check(pda.importLegacyReplays(SecondaryScoringRule.BEATORAJA).imported() == 0, "S2 corrupt DB import imports 0");
			check(sha256Hex(Files.readAllBytes(corruptDb)).equals(corruptDigest),
					"S2 corrupt DB MUST NEVER be truncated or overwritten");
		}

		// 2c. Non-regular file: directory named replay_lr2.db while valid legacy replay_lr2/<hash>.brd exists
		Path dirDbProfile = Files.createDirectories(players.resolve("dir_as_db"));
		Files.createDirectory(dirDbProfile.resolve("replay_lr2.db"));
		writeLegacyBrd(dirDbProfile.resolve("replay_lr2").resolve(m1.getSHA256() + ".brd"), makeReplay("lr2", m1, 2020));
		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "dir_as_db"))) {
			check(!pda.existsReplayData(m1, 0, 0, SecondaryScoringRule.LR2), "S2 directory-named replay_lr2.db returns exists=false");
			check(pda.inspectReplayData(m1, 0, 0, SecondaryScoringRule.LR2).status() == ReplayLoadStatus.INVALID,
					"S2 directory-named replay_lr2.db returns INVALID");
			check(pda.readReplayData(m1, 0, 0, SecondaryScoringRule.LR2) == null, "S2 directory-named replay_lr2.db returns null");
		}

		// 2d. Filename whitelist: backup/preserved/tmp/hidden files are NEVER indexed or imported
		Path wlProfile = Files.createDirectories(players.resolve("whitelist"));
		Path wlStd = Files.createDirectories(wlProfile.resolve("replay"));
		Path wlLr2 = Files.createDirectories(wlProfile.resolve("replay_lr2"));
		String h = m1.getSHA256();
		ReplayData validStd = makeReplay("beatoraja", m1, 2030);
		ReplayData validLr2 = makeReplay("lr2", m1, 2031);
		List<String> ignoredNames = List.of(
				".preserved-invalid.brd",
				h + ".preserved-unsupported-pulsus.brd",
				h + ".legacy-lr2-backup.brd",
				h + ".legacy-lr2-backup.1.brd",
				".replay-123.tmp",
				h + ".brd.tmp",
				".hidden.brd");
		for (String name : ignoredNames) {
			writeLegacyBrd(wlStd.resolve(name), validStd);
			writeLegacyBrd(wlLr2.resolve(name), validLr2);
		}
		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "whitelist"))) {
			check(!pda.existsReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA)
					&& !pda.existsReplayData(m1, 0, 0, SecondaryScoringRule.LR2),
					"S2 ignored filenames never show up in existsReplayData");
			check(pda.getReplayStore().legacyBrdHeaderReads() == 0,
					"S2 ignored filenames trigger 0 legacyBrdHeaderReads");
			ReplayStore.ImportReport rStd = pda.importLegacyReplays(SecondaryScoringRule.BEATORAJA);
			ReplayStore.ImportReport rLr2 = pda.importLegacyReplays(SecondaryScoringRule.LR2);
			check(rStd.imported() == 0 && rStd.skippedForeignOrInvalid() == 0
					&& rLr2.imported() == 0 && rLr2.skippedForeignOrInvalid() == 0,
					"S2 ignored filenames completely skipped by importLegacyReplays: std=" + rStd + " lr2=" + rLr2);
		}
	}

	// =============================================================================================
	// 3. D2 #leads #288 #2: Dual-Dir Legacy lr2 Precedence + Full Course PK Identity
	// =============================================================================================
	private static void verify3_DualDirLr2PrecedenceAndFullCoursePk(Path dir) throws Exception {
		Path players = Files.createDirectory(dir.resolve("players"));

		// 3a. Dual-dir lr2 deterministic precedence (both valid -> replay_lr2/ wins; corrupt/foreign in replay_lr2/ shadows replay/)
		Path precProfile = Files.createDirectories(players.resolve("lr2_prec"));
		Path stdDir = Files.createDirectories(precProfile.resolve("replay"));
		Path lr2Dir = Files.createDirectories(precProfile.resolve("replay_lr2"));

		BMSModel mBoth = model(hex64(301), false);
		BMSModel mShadowCorrupt = model(hex64(302), false);
		BMSModel mShadowForeign = model(hex64(303), false);
		BMSModel mOrderA = model("ffff" + hex64(304).substring(4), false); // created BEFORE mOrderB, sorts AFTER
		BMSModel mOrderB = model("0000" + hex64(305).substring(4), false);

		// Create in mixed order across dirs
		Path bothStd = stdDir.resolve(mBoth.getSHA256() + ".brd");
		Path bothLr2 = lr2Dir.resolve(mBoth.getSHA256() + ".brd");
		writeLegacyBrd(bothStd, makeReplay("lr2", mBoth, 111));
		writeLegacyBrd(bothLr2, makeReplay("lr2", mBoth, 777));

		// Corrupt replay_lr2/ shadowing valid lr2 in replay/
		Files.writeString(lr2Dir.resolve(mShadowCorrupt.getSHA256() + ".brd"), "corrupt-lr2", StandardCharsets.UTF_8);
		writeLegacyBrd(stdDir.resolve(mShadowCorrupt.getSHA256() + ".brd"), makeReplay("lr2", mShadowCorrupt, 222));

		// Foreign beatoraja in replay_lr2/ shadowing valid lr2 in replay/
		writeLegacyBrd(lr2Dir.resolve(mShadowForeign.getSHA256() + ".brd"), makeReplay("beatoraja", mShadowForeign, 333));
		writeLegacyBrd(stdDir.resolve(mShadowForeign.getSHA256() + ".brd"), makeReplay("lr2", mShadowForeign, 444));

		// Reverse creation order vs sort order
		writeLegacyBrd(lr2Dir.resolve(mOrderA.getSHA256() + ".brd"), makeReplay("lr2", mOrderA, 801));
		writeLegacyBrd(stdDir.resolve(mOrderA.getSHA256() + ".brd"), makeReplay("lr2", mOrderA, 802));
		writeLegacyBrd(stdDir.resolve(mOrderB.getSHA256() + ".brd"), makeReplay("lr2", mOrderB, 902));
		writeLegacyBrd(lr2Dir.resolve(mOrderB.getSHA256() + ".brd"), makeReplay("lr2", mOrderB, 901));

		Map<Path, String> beforeDigests = snapshotAllBrdDigests(precProfile);
		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "lr2_prec"))) {
			// Live reads
			var liveBoth = pda.inspectReplayData(mBoth, 0, 0, SecondaryScoringRule.LR2);
			check(liveBoth.status() == ReplayLoadStatus.OK && liveBoth.data().randomoptionseed == 777,
					"S3 live LR2 prefers replay_lr2/ (seed 777) over replay/ (seed 111)");
			check(pda.inspectReplayData(mShadowCorrupt, 0, 0, SecondaryScoringRule.LR2).status() == ReplayLoadStatus.INVALID,
					"S3 corrupt replay_lr2/ shadows valid replay/ lr2 -> INVALID");
			check(pda.inspectReplayData(mShadowForeign, 0, 0, SecondaryScoringRule.LR2).status() == ReplayLoadStatus.INVALID,
					"S3 foreign beatoraja in replay_lr2/ shadows valid replay/ lr2 -> INVALID");
			check(pda.readReplayData(mOrderA, 0, 0, SecondaryScoringRule.LR2).randomoptionseed == 801
					&& pda.readReplayData(mOrderB, 0, 0, SecondaryScoringRule.LR2).randomoptionseed == 901,
					"S3 replay_lr2/ wins regardless of filesystem creation vs sort order");

			// Import LR2 -> matches live read precedence 100%, leaves ALL .brd byte-identical!
			ReplayStore.ImportReport rep = pda.importLegacyReplays(SecondaryScoringRule.LR2);
			check(rep.imported() == 3 && rep.skippedForeignOrInvalid() == 2,
					"S3 importLegacyReplays(LR2) imports 3 winners & skips 2 shadowed corrupt/foreign: " + rep);
			check(pda.readReplayData(mBoth, 0, 0, SecondaryScoringRule.LR2).randomoptionseed == 777
					&& pda.readReplayData(mOrderA, 0, 0, SecondaryScoringRule.LR2).randomoptionseed == 801
					&& pda.readReplayData(mOrderB, 0, 0, SecondaryScoringRule.LR2).randomoptionseed == 901,
					"S3 imported DB entries match replay_lr2/ winners");
			check(pda.inspectReplayData(mShadowCorrupt, 0, 0, SecondaryScoringRule.LR2).status() == ReplayLoadStatus.INVALID
					&& pda.inspectReplayData(mShadowForeign, 0, 0, SecondaryScoringRule.LR2).status() == ReplayLoadStatus.INVALID,
					"S3 shadowed corrupt/foreign NOT promoted from replay/ by import");
		}
		assertDigestsUnchanged("S3 dual-dir lr2 import zero-touch", beforeDigests);

		// 3b. Course full-sequence PK collision test (IDENTICAL 10-char prefixes across both stages!)
		Path courseProfile = Files.createDirectories(players.resolve("course_pk"));
		String hA1 = "aaaaaaaaaa" + "1".repeat(54);
		String hB1 = "aaaaaaaaaa" + "2".repeat(54);
		String hA2 = "bbbbbbbbbb" + "1".repeat(54);
		String hB2 = "bbbbbbbbbb" + "2".repeat(54);

		BMSModel a1 = model(hA1, false);
		BMSModel a2 = model(hA2, false);
		BMSModel b1 = model(hB1, false);
		BMSModel b2 = model(hB2, false);
		BMSModel a1Ln = model(hA1, true);
		BMSModel[] courseA = {a1, a2};
		BMSModel[] courseB = {b1, b2};
		BMSModel[] courseALn = {a1Ln, a2};

		CourseDataConstraint[] cNone = new CourseDataConstraint[0];
		CourseDataConstraint[] cClass = {CourseDataConstraint.CLASS};
		CourseDataConstraint[] cMirror = {CourseDataConstraint.MIRROR};
		CourseDataConstraint[] cRandom = {CourseDataConstraint.RANDOM};
		CourseDataConstraint[] cNoSpeed = {CourseDataConstraint.NO_SPEED};
		CourseDataConstraint[] cGaugeLr2 = {CourseDataConstraint.GAUGE_LR2};

		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "course_pk"))) {
			// Write CourseA, CourseB (identical 10-char prefixes!), distinct ln/lnmode/constraints/slot, + single replay on a1!
			check(pda.wrireReplayData(coursePair(a1, a2, 5001), courseA, 0, 0, cNone), "write CourseA slot 0");
			check(pda.wrireReplayData(coursePair(b1, b2, 5002), courseB, 0, 0, cNone), "write CourseB slot 0");
			check(pda.wrireReplayData(coursePair(a1, a2, 5003), courseA, 0, 1, cNone), "write CourseA slot 1");
			check(pda.wrireReplayData(coursePair(a1Ln, a2, 5004), courseALn, 0, 0, cNone), "write CourseA ln=true lnmode=0");
			check(pda.wrireReplayData(coursePair(a1Ln, a2, 5005), courseALn, 1, 0, cNone), "write CourseA ln=true lnmode=1");
			check(pda.wrireReplayData(coursePair(a1Ln, a2, 5006), courseALn, 2, 0, cNone), "write CourseA ln=true lnmode=2");
			check(pda.wrireReplayData(coursePair(a1, a2, 5007), courseA, 0, 0, cClass), "write CourseA CLASS");
			check(pda.wrireReplayData(coursePair(a1, a2, 5008), courseA, 0, 0, cMirror), "write CourseA MIRROR");
			check(pda.wrireReplayData(coursePair(a1, a2, 5009), courseA, 0, 0, cRandom), "write CourseA RANDOM");
			check(pda.wrireReplayData(coursePair(a1, a2, 5010), courseA, 0, 0, cNoSpeed), "write CourseA NO_SPEED");
			check(pda.wrireReplayData(coursePair(a1, a2, 5011), courseA, 0, 0, cGaugeLr2), "write CourseA GAUGE_LR2");
			check(pda.wrireReplayData(makeReplay("beatoraja", a1, 5099), a1, 0, 0, SecondaryScoringRule.BEATORAJA), "write single a1");

			// Verify 100% isolation across ALL variants!
			check(pda.readReplayData(courseA, 0, 0, cNone)[0].randomoptionseed == 5001, "CourseA slot 0 isolated");
			check(pda.readReplayData(courseB, 0, 0, cNone)[0].randomoptionseed == 5002, "CourseB slot 0 isolated (NO 10-char collision!)");
			check(pda.readReplayData(courseA, 0, 1, cNone)[0].randomoptionseed == 5003, "CourseA slot 1 isolated");
			check(pda.readReplayData(courseALn, 0, 0, cNone)[0].randomoptionseed == 5004, "CourseA lnmode 0 isolated");
			check(pda.readReplayData(courseALn, 1, 0, cNone)[0].randomoptionseed == 5005, "CourseA lnmode 1 isolated");
			check(pda.readReplayData(courseALn, 2, 0, cNone)[0].randomoptionseed == 5006, "CourseA lnmode 2 isolated");
			check(pda.readReplayData(courseA, 0, 0, cClass)[0].randomoptionseed == 5007, "CourseA CLASS isolated");
			check(pda.readReplayData(courseA, 0, 0, cMirror)[0].randomoptionseed == 5008, "CourseA MIRROR isolated");
			check(pda.readReplayData(courseA, 0, 0, cRandom)[0].randomoptionseed == 5009, "CourseA RANDOM isolated");
			check(pda.readReplayData(courseA, 0, 0, cNoSpeed)[0].randomoptionseed == 5010, "CourseA NO_SPEED isolated");
			check(pda.readReplayData(courseA, 0, 0, cGaugeLr2)[0].randomoptionseed == 5011, "CourseA GAUGE_LR2 isolated");
			check(pda.readReplayData(a1, 0, 0, SecondaryScoringRule.BEATORAJA).randomoptionseed == 5099, "Single a1 isolated from course");

			// Direct SQLite JDBC verification of full course metadata columns in replay_entry
			try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + courseProfile.resolve("replay.db"));
					PreparedStatement ps = conn.prepareStatement(
							"SELECT course_hashes, course_ln, course_lnmode, course_constraints, slot_index "
									+ "FROM replay_entry WHERE entry_kind = 'COURSE' AND course_hashes = ? AND course_constraints = ?")) {
				ps.setString(1, hA1 + "," + hA2);
				ps.setString(2, "GAUGE_LR2");
				try (ResultSet rs = ps.executeQuery()) {
					check(rs.next() && (hA1 + "," + hA2).equals(rs.getString(1))
							&& rs.getInt(2) == 0 && rs.getInt(3) == 0
							&& "GAUGE_LR2".equals(rs.getString(4)) && rs.getInt(5) == 0,
							"S3 replay_entry stores full course_hashes, course_ln, course_lnmode, course_constraints, slot_index");
				}
			}

			// Deleting CourseA does NOT affect CourseB!
			pda.deleteReplayData(courseA, 0, 0, cNone);
			check(!pda.existsReplayData(courseA, 0, 0, cNone), "CourseA deleted");
			check(pda.existsReplayData(courseB, 0, 0, cNone)
					&& pda.readReplayData(courseB, 0, 0, cNone)[0].randomoptionseed == 5002,
					"Deleting CourseA MUST NOT affect CourseB with same 10-char prefix");
		}

		// 3c. Legacy 10-char course .brd fallback + import (COURSE_LEGACY) + full-key COURSE override & tombstone!
		Path legacyCourseProfile = Files.createDirectories(players.resolve("course_legacy"));
		String legacyCourseStem = hA1.substring(0, 10) + hA2.substring(0, 10);
		Path legacyCourseBrd = legacyCourseProfile.resolve("replay").resolve(legacyCourseStem + ".brd");
		writeLegacyCourseBrd(legacyCourseBrd, coursePair(a1, a2, 6001));
		String legacyCourseDigest = sha256Hex(Files.readAllBytes(legacyCourseBrd));

		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "course_legacy"))) {
			check(pda.existsReplayData(courseA, 0, 0, cNone)
					&& pda.readReplayData(courseA, 0, 0, cNone)[0].randomoptionseed == 6001,
					"S3 legacy course .brd fallback works");
			ReplayStore.ImportReport imp = pda.importLegacyReplays(SecondaryScoringRule.BEATORAJA);
			check(imp.imported() == 1, "S3 importLegacyReplays imports legacy course as COURSE_LEGACY: " + imp);
			check(pda.readReplayData(courseA, 0, 0, cNone)[0].randomoptionseed == 6001, "S3 COURSE_LEGACY readable");

			// Full-key COURSE write overrides COURSE_LEGACY without touching legacy .brd
			check(pda.wrireReplayData(coursePair(a1, a2, 6002), courseA, 0, 0, cNone), "S3 write full-key COURSE");
			check(pda.readReplayData(courseA, 0, 0, cNone)[0].randomoptionseed == 6002, "S3 full-key COURSE beats COURSE_LEGACY");

			// Deleting full-key COURSE writes tombstone suppressing BOTH COURSE_LEGACY and legacy .brd!
			pda.deleteReplayData(courseA, 0, 0, cNone);
			check(!pda.existsReplayData(courseA, 0, 0, cNone)
					&& pda.inspectReplayData(courseA, 0, 0, cNone).status() == ReplayLoadStatus.MISSING,
					"S3 deleted full-key COURSE tombstone suppresses COURSE_LEGACY & legacy .brd");
			check(sha256Hex(Files.readAllBytes(legacyCourseBrd)).equals(legacyCourseDigest),
					"S3 legacy course .brd remained 100% untouched");
		}
	}

	// =============================================================================================
	// 4. D2 #leads #288 #3: Import vs Write/Delete Concurrency, Failed-Write Consistency & WatchService
	// =============================================================================================
	private static void verify4_ConcurrencyFailedWriteAndWatchService(Path dir) throws Exception {
		Path players = Files.createDirectory(dir.resolve("players"));

		// 4a. Concurrent importLegacyReplays vs wrireReplayData/deleteReplayData vs continuous existsReplayData
		Path raceProfile = Files.createDirectories(players.resolve("race"));
		Path raceReplayDir = Files.createDirectories(raceProfile.resolve("replay"));
		BMSModel[] raceModels = new BMSModel[210];
		for (int i = 0; i < 210; i++) {
			raceModels[i] = model(hex64(4000 + i), false);
			if (i < 200) {
				writeLegacyBrd(raceReplayDir.resolve(raceModels[i].getSHA256() + ".brd"),
						makeReplay("beatoraja", raceModels[i], 40_000 + i));
			}
		}
		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "race"))) {
			// Pre-delete 5 slots (indices 0..4) -> tombstones MUST NEVER be resurrected by concurrent import!
			for (int i = 0; i < 5; i++) {
				pda.deleteReplayData(raceModels[i], 0, 0, SecondaryScoringRule.BEATORAJA);
			}

			CyclicBarrier start = new CyclicBarrier(3);
			AtomicBoolean writersDone = new AtomicBoolean(false);
			AtomicReference<Throwable> err1 = new AtomicReference<>();
			AtomicReference<Throwable> err2 = new AtomicReference<>();
			AtomicReference<Throwable> err3 = new AtomicReference<>();

			Thread tImport = new Thread(() -> {
				try {
					start.await(5, TimeUnit.SECONDS);
					pda.importLegacyReplays(SecondaryScoringRule.BEATORAJA);
				} catch (Throwable t) {
					err1.set(t);
				}
			}, "s3b-race-import");

			Thread tMutate = new Thread(() -> {
				try {
					start.await(5, TimeUnit.SECONDS);
					// Overlapping overwrites (5..24), overlapping deletes (25..34), distinct new writes (200..209)
					for (int i = 5; i < 25; i++) {
						pda.wrireReplayData(makeReplay("beatoraja", raceModels[i], 90_000 + i),
								raceModels[i], 0, 0, SecondaryScoringRule.BEATORAJA);
					}
					for (int i = 25; i < 35; i++) {
						pda.deleteReplayData(raceModels[i], 0, 0, SecondaryScoringRule.BEATORAJA);
					}
					for (int i = 200; i < 210; i++) {
						pda.wrireReplayData(makeReplay("beatoraja", raceModels[i], 95_000 + i),
								raceModels[i], 0, 0, SecondaryScoringRule.BEATORAJA);
					}
				} catch (Throwable t) {
					err2.set(t);
				}
			}, "s3b-race-mutate");

			Thread tRead = new Thread(() -> {
				try {
					start.await(5, TimeUnit.SECONDS);
					while (!writersDone.get()) {
						for (int i = 0; i < 5; i++) {
							// Pre-deleted tombstones MUST NEVER transiently resurrect!
							if (pda.existsReplayData(raceModels[i], 0, 0, SecondaryScoringRule.BEATORAJA)) {
								throw new AssertionError("Pre-deleted tombstone transiently resurrected at index " + i);
							}
						}
						for (int i = 5; i < 210; i += 7) {
							pda.existsReplayData(raceModels[i], 0, 0, SecondaryScoringRule.BEATORAJA);
						}
					}
				} catch (Throwable t) {
					err3.set(t);
				}
			}, "s3b-race-reader");

			tImport.start();
			tMutate.start();
			tRead.start();
			tImport.join(15_000);
			tMutate.join(15_000);
			writersDone.set(true);
			tRead.join(5_000);

			check(!tImport.isAlive() && !tMutate.isAlive() && !tRead.isAlive(), "S4 race threads terminated cleanly");
			check(err1.get() == null && err2.get() == null && err3.get() == null,
					"S4 race had zero exceptions: e1=" + err1.get() + " e2=" + err2.get() + " e3=" + err3.get());

			// Compare EVERY slot against a brand-new PlayDataAccessor opened on the same profile!
			try (PlayDataAccessor fresh = new PlayDataAccessor(playerConfig(players, "race"))) {
				for (int i = 0; i < 210; i++) {
					boolean ex1 = pda.existsReplayData(raceModels[i], 0, 0, SecondaryScoringRule.BEATORAJA);
					boolean ex2 = fresh.existsReplayData(raceModels[i], 0, 0, SecondaryScoringRule.BEATORAJA);
					var ins1 = pda.inspectReplayData(raceModels[i], 0, 0, SecondaryScoringRule.BEATORAJA);
					var ins2 = fresh.inspectReplayData(raceModels[i], 0, 0, SecondaryScoringRule.BEATORAJA);
					check(ex1 == ex2 && ins1.status() == ins2.status(),
							"S4 race slot " + i + " parity vs fresh restart: ex=" + ex1 + "/" + ex2 + " st=" + ins1.status() + "/" + ins2.status());
					if (ins1.status() == ReplayLoadStatus.OK) {
						check(ins1.data().randomoptionseed == ins2.data().randomoptionseed,
								"S4 race slot " + i + " seed parity vs fresh restart");
					}
					if (i < 5 || (i >= 25 && i < 35)) {
						check(!ex1 && ins1.status() == ReplayLoadStatus.MISSING, "S4 deleted slot " + i + " stays MISSING");
					}
					if (i >= 5 && i < 25) {
						check(ins1.status() == ReplayLoadStatus.OK && ins1.data().randomoptionseed == 90_000 + i,
								"S4 concurrent write at " + i + " NOT overwritten by import");
					}
				}
			}
		}

		// 4b. Failed write/delete consistency vs fresh restart
		Path failProfile = Files.createDirectories(players.resolve("fail_write"));
		BMSModel mf1 = model(hex64(4501), false);
		BMSModel mf2 = model(hex64(4502), false);
		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "fail_write"))) {
			check(pda.wrireReplayData(makeReplay("beatoraja", mf1, 4501), mf1, 0, 0, SecondaryScoringRule.BEATORAJA), "S4b seed mf1");
			Path dbPath = failProfile.resolve("replay.db");
			try (Connection lockConn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
					Statement stmt = lockConn.createStatement()) {
				stmt.execute("BEGIN EXCLUSIVE");
				try {
					stmt.executeUpdate("UPDATE replay_entry SET updated_at = updated_at");

					check(!pda.wrireReplayData(makeReplay("beatoraja", mf2, 4502), mf2, 0, 0, SecondaryScoringRule.BEATORAJA),
							"S4b locked write mf2 returns false");
					pda.deleteReplayData(mf1, 0, 0, SecondaryScoringRule.BEATORAJA);
				} finally {
					stmt.execute("ROLLBACK");
				}
			}
			// After lock release, in-memory state MUST match fresh restart (mf1 STILL live, mf2 STILL absent!)
			try (PlayDataAccessor fresh = new PlayDataAccessor(playerConfig(players, "fail_write"))) {
				check(pda.existsReplayData(mf1, 0, 0, SecondaryScoringRule.BEATORAJA)
						&& fresh.existsReplayData(mf1, 0, 0, SecondaryScoringRule.BEATORAJA), "S4b failed delete left mf1 live");
				check(!pda.existsReplayData(mf2, 0, 0, SecondaryScoringRule.BEATORAJA)
						&& !fresh.existsReplayData(mf2, 0, 0, SecondaryScoringRule.BEATORAJA), "S4b failed write left mf2 absent");
				check(pda.getReplayStore().liveSlotCount(SecondaryScoringRule.BEATORAJA)
						== fresh.getReplayStore().liveSlotCount(SecondaryScoringRule.BEATORAJA),
						"S4b liveSlotCount matches fresh restart");
			}
		}

		// 4c. WatchService lifecycle & recovery (WITHOUT calling refreshIndex()!)
		// (i) Missing profileDir & replay/ at startup -> create externally -> WatchService detects automatically!
		Path watchProfile = players.resolve("watch_missing_startup");
		// Note: PlayDataAccessor ctor creates score.db only if profileDir exists, so create profileDir WITHOUT replay/ or replay_lr2/,
		// AND also test ReplayStore directly when profileDir itself doesn't exist yet!
		Path nonexistentProfile = dir.resolve("watch_no_profile_dir");
		BMSModel mw0 = model(hex64(4600), false);
		try (ReplayStore rawStore = newReplayStore(nonexistentProfile)) {
			check(!invokeExistsSingle(rawStore, mw0.getSHA256(), SecondaryScoringRule.BEATORAJA), "S4c missing profileDir starts false");
			Files.createDirectories(nonexistentProfile.resolve("replay"));
			writeLegacyBrd(nonexistentProfile.resolve("replay").resolve(mw0.getSHA256() + ".brd"), makeReplay("beatoraja", mw0, 4600));
			awaitCondition(() -> invokeExistsSingle(rawStore, mw0.getSHA256(), SecondaryScoringRule.BEATORAJA),
					"S4c missing profileDir created at runtime detected automatically");
		}

		Files.createDirectories(watchProfile);
		BMSModel mw1 = model(hex64(4601), false);
		BMSModel mw2 = model(hex64(4602), false);
		BMSModel mw3 = model(hex64(4603), false);
		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "watch_missing_startup"))) {
			// replay/ and replay_lr2/ do NOT exist yet at startup
			check(!pda.existsReplayData(mw1, 0, 0, SecondaryScoringRule.BEATORAJA), "S4c missing replay/ starts false");

			// (a) Create replay/ + drop-in .brd -> detected automatically!
			Path replayDir = Files.createDirectories(watchProfile.resolve("replay"));
			Path f1 = replayDir.resolve(mw1.getSHA256() + ".brd");
			writeLegacyBrd(f1, makeReplay("beatoraja", mw1, 4601));
			awaitCondition(() -> pda.existsReplayData(mw1, 0, 0, SecondaryScoringRule.BEATORAJA),
					"S4c drop-in create detected by WatchService");

			// (b) Modify .brd in place: change "beatoraja" -> "lr2" (ensure mtime/size changes) -> flips automatically!
			Thread.sleep(30);
			ReplayData lr2Mod = makeReplay("lr2", mw1, 460199999L);
			lr2Mod.keylog = new KeyInputLog[]{
					new KeyInputLog(1000, 0, true), new KeyInputLog(1500, 1, true), new KeyInputLog(2000, 0, false)
			};
			writeLegacyBrd(f1, lr2Mod);
			awaitCondition(() -> !pda.existsReplayData(mw1, 0, 0, SecondaryScoringRule.BEATORAJA)
							&& pda.existsReplayData(mw1, 0, 0, SecondaryScoringRule.LR2),
					"S4c drop-in modify beatoraja -> lr2 detected by WatchService");

			// Delete .brd -> flips to false automatically!
			Files.delete(f1);
			awaitCondition(() -> !pda.existsReplayData(mw1, 0, 0, SecondaryScoringRule.LR2),
					"S4c drop-in delete detected by WatchService");

			// (c) Wholesale replay/ directory replacement on Windows (move replay/ -> replay_old/, recreate replay/ with mw2!)
			writeLegacyBrd(f1, makeReplay("beatoraja", mw1, 4601));
			awaitCondition(() -> pda.existsReplayData(mw1, 0, 0, SecondaryScoringRule.BEATORAJA),
					"S4c re-seeded mw1 before wholesale replace");
			Path replayOld = watchProfile.resolve("replay_old");
			Files.move(replayDir, replayOld); // MUST NOT throw AccessDeniedException on Windows!
			Path newReplayDir = Files.createDirectories(watchProfile.resolve("replay"));
			writeLegacyBrd(newReplayDir.resolve(mw2.getSHA256() + ".brd"), makeReplay("beatoraja", mw2, 4602));
			awaitCondition(() -> !pda.existsReplayData(mw1, 0, 0, SecondaryScoringRule.BEATORAJA)
							&& pda.existsReplayData(mw2, 0, 0, SecondaryScoringRule.BEATORAJA),
					"S4c wholesale replay/ move+recreate detected by FILE_TREE WatchService without AccessDeniedException");

			// (d) OVERFLOW / external replay.db JDBC insert & delete recovery via simulateWatchOverflowForTest()
			check(pda.wrireReplayData(makeReplay("beatoraja", mw1, 46010), mw1, 0, 0, SecondaryScoringRule.BEATORAJA), "S4c init replay.db");
			Path replayDb = watchProfile.resolve("replay.db");
			byte[] mw3Payload = gzipReplayBytes(makeReplay("beatoraja", mw3, 46030));
			try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + replayDb);
					PreparedStatement ins = conn.prepareStatement(
							"INSERT INTO replay_entry (entry_kind, slot_key, kind, rule_id, deleted, format, payload, blob_sha256, updated_at, slot_index) "
									+ "VALUES ('SINGLE', ?, 0, 'beatoraja', 0, 1, ?, ?, ?, 0)")) {
				ins.setString(1, mw3.getSHA256());
				ins.setBytes(2, mw3Payload);
				ins.setString(3, sha256Hex(mw3Payload));
				ins.setLong(4, System.currentTimeMillis());
				ins.executeUpdate();
			}
			invokeSimulateWatchOverflow(pda.getReplayStore());
			check(pda.existsReplayData(mw3, 0, 0, SecondaryScoringRule.BEATORAJA)
					&& pda.readReplayData(mw3, 0, 0, SecondaryScoringRule.BEATORAJA).randomoptionseed == 46030,
					"S4c simulateWatchOverflowForTest() rebuild picks up external JDBC replay.db insert");

			try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + replayDb);
					PreparedStatement del = conn.prepareStatement("DELETE FROM replay_entry WHERE slot_key = ?")) {
				del.setString(1, mw3.getSHA256());
				del.executeUpdate();
			}
			invokeSimulateWatchOverflow(pda.getReplayStore());
			check(!pda.existsReplayData(mw3, 0, 0, SecondaryScoringRule.BEATORAJA),
					"S4c simulateWatchOverflowForTest() rebuild picks up external JDBC replay.db delete");
		}
	}

	// =============================================================================================
	// 5. D2 #leads #288 #4: 2,000-File Cold/Hot Zero-Decompression, Rule/SHA/Slot Guards & Export Anti-Clobber
	// =============================================================================================
	private static void verify5_ColdHotScaleMetricsRuleShaGuardsAndExport(Path dir) throws Exception {
		Path players = Files.createDirectory(dir.resolve("players"));

		// 5a. Cold vs Hot scale metrics on 2,000 legacy .brd files (1,500 BEATORAJA + 500 LR2 + 500 absent)
		Path scaleProfile = Files.createDirectories(players.resolve("scale2000"));
		Path stdDir = Files.createDirectories(scaleProfile.resolve("replay"));
		Path lr2Dir = Files.createDirectories(scaleProfile.resolve("replay_lr2"));

		BMSModel[] stdModels = new BMSModel[1500];
		BMSModel[] lr2Models = new BMSModel[500];
		BMSModel[] absentModels = new BMSModel[500];
		// Reuse pre-compressed valid payloads with blank sha256? No, set matching sha256 cleanly & fast!
		for (int i = 0; i < 1500; i++) {
			stdModels[i] = model(hex64(50_000 + i), false);
			writeLegacyBrd(stdDir.resolve(stdModels[i].getSHA256() + ".brd"),
					makeReplay("beatoraja", stdModels[i], 50_000 + i));
		}
		for (int i = 0; i < 500; i++) {
			lr2Models[i] = model(hex64(60_000 + i), false);
			writeLegacyBrd(lr2Dir.resolve(lr2Models[i].getSHA256() + ".brd"),
					makeReplay("lr2", lr2Models[i], 60_000 + i));
		}
		for (int i = 0; i < 500; i++) {
			absentModels[i] = model(hex64(70_000 + i), false);
		}

		// Legacy-only cold open & hot repeat
		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "scale2000"))) {
			ReplayStore store = pda.getReplayStore();
			long t0 = System.nanoTime();
			// Query an absent song first -> triggers initial filename-only directory index scan of BOTH replay/ and replay_lr2/!
			check(!pda.existsReplayData(absentModels[0], 0, 0, SecondaryScoringRule.BEATORAJA), "S5 absent std=false");
			check(!pda.existsReplayData(absentModels[0], 0, 0, SecondaryScoringRule.LR2), "S5 absent lr2=false");
			long coldIndexMs = (System.nanoTime() - t0) / 1_000_000L;

			check(store.legacyDirScans() == 2, "S5 cold open legacyDirScans MUST be 2, got " + store.legacyDirScans());
			check(store.legacyBrdHeaderReads() == 0,
					"S5 cold open of 2,000-file legacy dir MUST execute 0 .brd decompressions, got " + store.legacyBrdHeaderReads());

			// Cold check of 12 distinct legacy .brd slots (8 BEATORAJA + 4 LR2)
			long t1 = System.nanoTime();
			for (int i = 0; i < 8; i++) {
				check(pda.existsReplayData(stdModels[i], 0, 0, SecondaryScoringRule.BEATORAJA), "S5 cold hit std " + i);
			}
			for (int i = 0; i < 4; i++) {
				check(pda.existsReplayData(lr2Models[i], 0, 0, SecondaryScoringRule.LR2), "S5 cold hit lr2 " + i);
			}
			long cold12Ms = (System.nanoTime() - t1) / 1_000_000L;
			check(store.legacyBrdHeaderReads() == 12,
					"S5 cold check of 12 distinct legacy .brd slots MUST do exactly 12 header reads, got " + store.legacyBrdHeaderReads());

			// Hot repeat: 12 slots x 100 iterations (1,200 checks) + 2,000 absent checks (500 absent x 4 slots x 2 rules = 4,000 + 4,000 = 8,000 checks)
			long readsBeforeHot = store.legacyBrdHeaderReads();
			long scansBeforeHot = store.legacyDirScans();
			long dbLoadsBeforeHot = store.dbIndexLoads();
			long t2 = System.nanoTime();
			for (int iter = 0; iter < 100; iter++) {
				for (int i = 0; i < 8; i++) {
					check(pda.existsReplayData(stdModels[i], 0, 0, SecondaryScoringRule.BEATORAJA), "S5 hot hit std");
				}
				for (int i = 0; i < 4; i++) {
					check(pda.existsReplayData(lr2Models[i], 0, 0, SecondaryScoringRule.LR2), "S5 hot hit lr2");
				}
			}
			for (int i = 0; i < 500; i++) {
				for (int slot = 0; slot < 4; slot++) {
					check(!pda.existsReplayData(absentModels[i], 0, slot, SecondaryScoringRule.BEATORAJA), "S5 hot absent std");
					check(!pda.existsReplayData(absentModels[i], 0, slot, SecondaryScoringRule.LR2), "S5 hot absent lr2");
				}
			}
			// Also check 1,500 stdModels on slots 1..3 (absent) + 500 lr2Models on slots 1..3 (absent) -> >8,000 absent checks total
			for (int i = 0; i < 1500; i++) {
				for (int slot = 1; slot < 4; slot++) {
					check(!pda.existsReplayData(stdModels[i], 0, slot, SecondaryScoringRule.BEATORAJA), "S5 hot absent std slot");
				}
			}
			long hotLegacyMs = (System.nanoTime() - t2) / 1_000_000L;

			check(store.legacyBrdHeaderReads() == readsBeforeHot
					&& store.legacyDirScans() == scansBeforeHot
					&& store.dbIndexLoads() == dbLoadsBeforeHot,
					"S5 hot legacy repeats MUST have 0 headerRead / 0 dirScan / 0 dbLoad deltas");

			// Import all 2,000 legacy replays into replay.db + replay_lr2.db
			ReplayStore.ImportReport impStd = pda.importLegacyReplays(SecondaryScoringRule.BEATORAJA);
			ReplayStore.ImportReport impLr2 = pda.importLegacyReplays(SecondaryScoringRule.LR2);
			check(impStd.imported() == 1500 && impLr2.imported() == 500,
					"S5 imported 1500 std + 500 lr2: std=" + impStd + " lr2=" + impLr2);

			System.out.println("Stage3B_METRICS legacy_cold_dir_scan_2000_ms=" + coldIndexMs
					+ " legacy_cold_dir_scans=" + scansBeforeHot
					+ " legacy_cold_header_reads_on_open=0"
					+ " legacy_cold_12_hits_ms=" + cold12Ms
					+ " legacy_cold_12_header_reads=" + readsBeforeHot
					+ " legacy_hot_9700_checks_ms=" + hotLegacyMs
					+ " legacy_hot_header_read_delta=0");
		}

		// Restart with DB-backed replays: 2,000 songs x 4 slots = 8,000 checks (cold DB load + hot repeat)
		try (PlayDataAccessor dbPda = new PlayDataAccessor(playerConfig(players, "scale2000"))) {
			ReplayStore store = dbPda.getReplayStore();
			long tColdDb = System.nanoTime();
			for (int i = 0; i < 1500; i++) {
				check(dbPda.existsReplayData(stdModels[i], 0, 0, SecondaryScoringRule.BEATORAJA), "S5 db cold std slot 0");
				for (int slot = 1; slot < 4; slot++) {
					check(!dbPda.existsReplayData(stdModels[i], 0, slot, SecondaryScoringRule.BEATORAJA), "S5 db cold std slot " + slot);
				}
			}
			for (int i = 0; i < 500; i++) {
				check(dbPda.existsReplayData(lr2Models[i], 0, 0, SecondaryScoringRule.LR2), "S5 db cold lr2 slot 0");
				for (int slot = 1; slot < 4; slot++) {
					check(!dbPda.existsReplayData(lr2Models[i], 0, slot, SecondaryScoringRule.LR2), "S5 db cold lr2 slot " + slot);
				}
			}
			long coldDbMs = (System.nanoTime() - tColdDb) / 1_000_000L;
			check(store.legacyBrdHeaderReads() == 0,
					"S5 DB-backed restart MUST do 0 legacy .brd header reads, got " + store.legacyBrdHeaderReads());
			check(store.dbIndexLoads() == 2,
					"S5 DB-backed restart MUST do exactly 1 dbIndexLoad per rule (2 total), got " + store.dbIndexLoads());

			long dbLoadsBefore = store.dbIndexLoads();
			long tHotDb = System.nanoTime();
			for (int i = 0; i < 1500; i++) {
				for (int slot = 0; slot < 4; slot++) {
					boolean expected = (slot == 0);
					check(dbPda.existsReplayData(stdModels[i], 0, slot, SecondaryScoringRule.BEATORAJA) == expected, "S5 db hot std");
				}
			}
			for (int i = 0; i < 500; i++) {
				for (int slot = 0; slot < 4; slot++) {
					boolean expected = (slot == 0);
					check(dbPda.existsReplayData(lr2Models[i], 0, slot, SecondaryScoringRule.LR2) == expected, "S5 db hot lr2");
				}
			}
			long hotDbMs = (System.nanoTime() - tHotDb) / 1_000_000L;
			check(store.dbIndexLoads() == dbLoadsBefore && store.legacyBrdHeaderReads() == 0,
					"S5 DB-backed hot repeat has 0 dbIndexLoad delta & 0 .brd header reads");

			System.out.println("Stage3B_METRICS db_cold_8000_checks_ms=" + coldDbMs
					+ " db_cold_index_loads=" + dbLoadsBefore
					+ " db_hot_8000_checks_ms=" + hotDbMs
					+ " db_hot_index_load_delta=0"
					+ " db_legacy_brd_header_reads=0");
		}

		// 5b. Rule / SHA / Slot mismatch guards + replay_preserved archiving
		Path guardProfile = Files.createDirectories(players.resolve("guards"));
		BMSModel mg1 = model(hex64(5101), false);
		BMSModel mg2 = model(hex64(5102), false);
		BMSModel mgWrong = model(hex64(5199), false);
		CourseDataConstraint[] noConstraints = new CourseDataConstraint[0];

		// Legacy .brd with mismatched rd.sha256 -> inspect INVALID, read null, import skips as skippedForeignOrInvalid!
		ReplayData mismatchedBrd = makeReplay("beatoraja", mgWrong, 5101); // rd.sha256 = mgWrong, stored under mg1!
		writeLegacyBrd(guardProfile.resolve("replay").resolve(mg1.getSHA256() + ".brd"), mismatchedBrd);

		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "guards"))) {
			check(pda.inspectReplayData(mg1, 0, 0, SecondaryScoringRule.BEATORAJA).status() == ReplayLoadStatus.INVALID,
					"S5b mismatched sha256 in legacy .brd returns INVALID");
			check(pda.readReplayData(mg1, 0, 0, SecondaryScoringRule.BEATORAJA) == null,
					"S5b mismatched sha256 in legacy .brd read returns null");
			ReplayStore.ImportReport imp = pda.importLegacyReplays(SecondaryScoringRule.BEATORAJA);
			check(imp.imported() == 0 && imp.skippedForeignOrInvalid() == 1,
					"S5b importLegacyReplays skips mismatched-SHA .brd as skippedForeignOrInvalid: " + imp);

			// Single replay with mismatched sha256: wrireReplayData rejects pre-commit; raw DB row -> INVALID / null,
			// and overwriting it with a valid replay archives the corrupted DB row into replay_preserved (L2)!
			check(!pda.wrireReplayData(mismatchedBrd, mg2, 0, 0, SecondaryScoringRule.BEATORAJA),
					"S5b wrireReplayData rejects mismatched-SHA single replay pre-commit");
			seedRawSingleReplayRow(guardProfile.resolve("replay.db"), mg2.getSHA256(), "beatoraja", mismatchedBrd, 0);
			pda.getReplayStore().refreshIndex();
			check(pda.inspectReplayData(mg2, 0, 0, SecondaryScoringRule.BEATORAJA).status() == ReplayLoadStatus.INVALID
					&& pda.readReplayData(mg2, 0, 0, SecondaryScoringRule.BEATORAJA) == null,
					"S5b mismatched sha256 in DB returns INVALID / null");
			int presShaBefore = pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA);
			check(pda.wrireReplayData(makeReplay("beatoraja", mg2, 5102), mg2, 0, 0, SecondaryScoringRule.BEATORAJA),
					"S5b overwrite mismatched-SHA DB row with valid replay");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA) == presShaBefore + 1,
					"S5b L2 overwriting SHA-mismatched single DB row archives it into replay_preserved");

			// Course replay with mismatched stage sha256 OR an "lr2"-tagged stage: wrireReplayData rejects pre-commit;
			// raw corrupted DB rows return INVALID / null!
			BMSModel[] cm = {mg1, mg2};
			String cmHashes = mg1.getSHA256() + "," + mg2.getSHA256();
			check(!pda.wrireReplayData(new ReplayData[]{makeReplay("beatoraja", mg1, 1), makeReplay("beatoraja", mgWrong, 2)},
					cm, 0, 0, noConstraints), "S5b wrireReplayData rejects mismatched stage sha course pre-commit");
			seedRawCourseReplayRow(guardProfile.resolve("replay.db"),
					"v1|ln=0|lnmode=0|idx=0|c=|h=" + cmHashes, "beatoraja",
					new ReplayData[]{makeReplay("beatoraja", mg1, 1), makeReplay("beatoraja", mgWrong, 2)}, cmHashes, 0);
			pda.getReplayStore().refreshIndex();
			check(pda.inspectReplayData(cm, 0, 0, noConstraints).status() == ReplayLoadStatus.INVALID
					&& pda.readReplayData(cm, 0, 0, noConstraints) == null,
					"S5b mismatched stage sha in course returns INVALID / null");

			check(!pda.wrireReplayData(new ReplayData[]{makeReplay("beatoraja", mg1, 1), makeReplay("lr2", mg2, 2)},
					cm, 0, 1, noConstraints), "S5b wrireReplayData rejects lr2-stage course pre-commit");
			seedRawCourseReplayRow(guardProfile.resolve("replay.db"),
					"v1|ln=0|lnmode=0|idx=1|c=|h=" + cmHashes, "beatoraja",
					new ReplayData[]{makeReplay("beatoraja", mg1, 1), makeReplay("lr2", mg2, 2)}, cmHashes, 1);
			pda.getReplayStore().refreshIndex();
			check(pda.inspectReplayData(cm, 0, 1, noConstraints).status() == ReplayLoadStatus.INVALID
					&& pda.readReplayData(cm, 0, 1, noConstraints) == null,
					"S5b lr2-tagged stage in course returns INVALID / null");

			// Foreign "lr2" row in replay.db & foreign "beatoraja"/"pulsus" rows in replay_lr2.db:
			// wrireReplayData rejects pre-commit; raw bad DB rows never play under the other rule;
			// overwriting archives bad row into replay_preserved, while valid-over-valid creates 0!
			BMSModel mg3 = model(hex64(5103), false);
			BMSModel mg4 = model(hex64(5104), false);
			check(!pda.wrireReplayData(makeReplay("lr2", mg3, 5103), mg3, 0, 0, SecondaryScoringRule.BEATORAJA),
					"S5b wrireReplayData rejects foreign lr2 in replay.db pre-commit");
			seedRawSingleReplayRow(guardProfile.resolve("replay.db"), mg3.getSHA256(), "lr2", makeReplay("lr2", mg3, 5103), 0);
			pda.getReplayStore().refreshIndex();
			check(pda.inspectReplayData(mg3, 0, 0, SecondaryScoringRule.BEATORAJA).status() == ReplayLoadStatus.INVALID,
					"S5b foreign lr2 row in replay.db is INVALID under BEATORAJA");
			int presStdBefore = pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA);
			check(pda.wrireReplayData(makeReplay("beatoraja", mg3, 51031), mg3, 0, 0, SecondaryScoringRule.BEATORAJA), "overwrite foreign lr2 with valid std");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA) == presStdBefore + 1,
					"S5b overwriting foreign row in replay.db archives it to replay_preserved");
			// Valid-over-valid creates 0 preserved rows
			check(pda.wrireReplayData(makeReplay("beatoraja", mg3, 51032), mg3, 0, 0, SecondaryScoringRule.BEATORAJA), "overwrite valid std with valid std");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA) == presStdBefore + 1,
					"S5b valid-over-valid overwrite creates 0 extra preserved rows");

			check(!pda.wrireReplayData(makeReplay("beatoraja", mg3, 51033), mg3, 0, 0, SecondaryScoringRule.LR2),
					"S5b wrireReplayData rejects foreign std in replay_lr2.db pre-commit");
			check(!pda.wrireReplayData(makeReplay("pulsus", mg4, 51040), mg4, 0, 0, SecondaryScoringRule.LR2),
					"S5b wrireReplayData rejects pulsus in replay_lr2.db pre-commit");
			seedRawSingleReplayRow(guardProfile.resolve("replay_lr2.db"), mg3.getSHA256(), "beatoraja", makeReplay("beatoraja", mg3, 51033), 0);
			seedRawSingleReplayRow(guardProfile.resolve("replay_lr2.db"), mg4.getSHA256(), "pulsus", makeReplay("pulsus", mg4, 51040), 0);
			pda.getReplayStore().refreshIndex();
			check(pda.inspectReplayData(mg3, 0, 0, SecondaryScoringRule.LR2).status() == ReplayLoadStatus.INVALID,
					"S5b foreign beatoraja row in replay_lr2.db is INVALID under LR2");
			check(pda.inspectReplayData(mg4, 0, 0, SecondaryScoringRule.LR2).status() == ReplayLoadStatus.UNSUPPORTED_RULE,
					"S5b pulsus row in replay_lr2.db is UNSUPPORTED_RULE under LR2");
			int presLr2Before = pda.getReplayStore().preservedRowCount(SecondaryScoringRule.LR2);
			check(pda.wrireReplayData(makeReplay("lr2", mg3, 51034), mg3, 0, 0, SecondaryScoringRule.LR2), "overwrite foreign std in replay_lr2.db");
			check(pda.wrireReplayData(makeReplay("lr2", mg4, 51041), mg4, 0, 0, SecondaryScoringRule.LR2), "overwrite pulsus in replay_lr2.db");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.LR2) == presLr2Before + 2,
					"S5b overwriting foreign & pulsus rows in replay_lr2.db archives both into replay_preserved");
			check(pda.wrireReplayData(makeReplay("lr2", mg4, 51042), mg4, 0, 0, SecondaryScoringRule.LR2), "valid-over-valid lr2");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.LR2) == presLr2Before + 2,
					"S5b valid-over-valid lr2 overwrite creates 0 extra preserved rows");

			// L3: raw SQL foreign rule_id='beatoraja' live row in replay_lr2.db MUST shadow a valid legacy lr2 .brd
			//     in replay/ so existsReplayData(..., LR2) returns false and tombstoneCount(LR2) is unchanged!
			BMSModel mg5 = model(hex64(5105), false);
			writeLegacyBrd(guardProfile.resolve("replay").resolve(mg5.getSHA256() + ".brd"), makeReplay("lr2", mg5, 5105));
			pda.getReplayStore().refreshIndex();
			check(pda.existsReplayData(mg5, 0, 0, SecondaryScoringRule.LR2),
					"S5b L3 precondition: legacy lr2 .brd visible before raw foreign DB row");
			int tombsBeforeL3 = pda.getReplayStore().tombstoneCount(SecondaryScoringRule.LR2);
			try (var conn = DriverManager.getConnection("jdbc:sqlite:" + guardProfile.resolve("replay_lr2.db"));
					var ps = conn.prepareStatement("""
							INSERT INTO replay_entry
							(entry_kind, slot_key, kind, rule_id, deleted, format, payload, blob_sha256, updated_at, slot_index)
							VALUES ('SINGLE', ?, 0, 'beatoraja', 0, 1, ?, 'deadbeef', 1, 0)
							""")) {
				ps.setString(1, mg5.getSHA256());
				ps.setBytes(2, Files.readAllBytes(guardProfile.resolve("replay").resolve(mg5.getSHA256() + ".brd")));
				ps.executeUpdate();
			}
			pda.getReplayStore().refreshIndex();
			check(!pda.existsReplayData(mg5, 0, 0, SecondaryScoringRule.LR2),
					"S5b L3 foreign rule_id row in replay_lr2.db MUST block fallback to legacy replay/ .brd");
			check(pda.getReplayStore().tombstoneCount(SecondaryScoringRule.LR2) == tombsBeforeL3,
					"S5b L3 blocked foreign row MUST NOT inflate tombstoneCount(LR2)");
		}

		// 5c. Export anti-clobber & round-trip (single & course + missing/tombstoned/invalid)
		Path exportProfile = Files.createDirectories(players.resolve("export_test"));
		Path exportDir = Files.createDirectory(dir.resolve("exports"));
		BMSModel me1 = model(hex64(5201), false);
		BMSModel me2 = model(hex64(5202), false);
		BMSModel[] expCourse = {me1, me2};

		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "export_test"))) {
			check(pda.wrireReplayData(makeReplay("beatoraja", me1, 5201), me1, 0, 0, SecondaryScoringRule.BEATORAJA), "seed export single");
			check(pda.wrireReplayData(coursePair(me1, me2, 5202), expCourse, 0, 0, noConstraints), "seed export course");

			// Existing file at target -> default overwrite=false returns false & leaves file byte-identical!
			Path existingSingle = exportDir.resolve("existing_single.brd");
			Files.writeString(existingSingle, "DO-NOT-CLOBBER-SINGLE", StandardCharsets.UTF_8);
			String existingSingleDigest = sha256Hex(Files.readAllBytes(existingSingle));
			check(!pda.exportReplayData(me1, 0, 0, SecondaryScoringRule.BEATORAJA, existingSingle),
					"S5c export single overwrite=false MUST refuse clobbering existing file");
			check(sha256Hex(Files.readAllBytes(existingSingle)).equals(existingSingleDigest),
					"S5c refused export left existing single file byte-identical");

			// Explicit overwrite=true replaces atomically, 0 .tmp residue, readable by ReplayStore.readReplayFile!
			check(pda.exportReplayData(me1, 0, 0, SecondaryScoringRule.BEATORAJA, existingSingle, true),
					"S5c export single overwrite=true succeeds");
			ReplayData readBackSingle = invokeReadReplayFile(existingSingle, ReplayData.class);
			check(readBackSingle != null && readBackSingle.randomoptionseed == 5201,
					"S5c exported single .brd round-trips cleanly via ReplayStore.readReplayFile");

			// Course export anti-clobber + fresh path round-trip
			Path existingCourse = exportDir.resolve("existing_course.brd");
			Files.writeString(existingCourse, "DO-NOT-CLOBBER-COURSE", StandardCharsets.UTF_8);
			String existingCourseDigest = sha256Hex(Files.readAllBytes(existingCourse));
			check(!pda.exportReplayData(expCourse, 0, 0, noConstraints, existingCourse),
					"S5c export course overwrite=false MUST refuse clobbering existing file");
			check(sha256Hex(Files.readAllBytes(existingCourse)).equals(existingCourseDigest),
					"S5c refused course export left existing file byte-identical");

			Path freshCourseOut = exportDir.resolve("fresh_course.brd");
			check(pda.exportReplayData(expCourse, 0, 0, noConstraints, freshCourseOut),
					"S5c export course to fresh path succeeds");
			ReplayData[] readBackCourse = invokeReadReplayFile(freshCourseOut, ReplayData[].class);
			check(readBackCourse != null && readBackCourse.length == 2 && readBackCourse[0].randomoptionseed == 5202,
					"S5c exported course .brd round-trips cleanly via ReplayStore.readReplayFile");
			checkNoTmpFiles(exportDir);

			// Export on tombstoned, missing, or invalid slot returns false and creates ZERO files & ZERO DBs!
			pda.deleteReplayData(me1, 0, 0, SecondaryScoringRule.BEATORAJA);
			Path tombOut = exportDir.resolve("tomb_out.brd");
			Path missOut = exportDir.resolve("miss_out.brd");
			check(!pda.exportReplayData(me1, 0, 0, SecondaryScoringRule.BEATORAJA, tombOut), "S5c export tombstoned=false");
			check(!pda.exportReplayData(me2, 0, 0, SecondaryScoringRule.LR2, missOut), "S5c export missing LR2=false");
			check(!Files.exists(tombOut) && !Files.exists(missOut) && !Files.exists(exportProfile.resolve("replay_lr2.db")),
					"S5c failed exports create ZERO files and ZERO DBs");
		}
	}

	// =============================================================================================
	// 6. Idempotent Non-Destructive Import + Zero-Touch Legacy Verification
	// =============================================================================================
	private static void verify6_IdempotentImportAndZeroTouchLegacy(Path dir) throws Exception {
		Path players = Files.createDirectory(dir.resolve("players"));
		Path profile = Files.createDirectories(players.resolve("idem"));
		Path stdDir = Files.createDirectories(profile.resolve("replay"));
		Path lr2Dir = Files.createDirectories(profile.resolve("replay_lr2"));

		BMSModel[] stdModels = new BMSModel[6];
		BMSModel[] lr2Models = new BMSModel[4];
		for (int i = 0; i < 6; i++) {
			stdModels[i] = model(hex64(6100 + i), false);
			writeLegacyBrd(stdDir.resolve(stdModels[i].getSHA256() + ".brd"),
					makeReplay("beatoraja", stdModels[i], 6100 + i));
		}
		for (int i = 0; i < 4; i++) {
			lr2Models[i] = model(hex64(6200 + i), false);
			writeLegacyBrd(lr2Dir.resolve(lr2Models[i].getSHA256() + ".brd"),
					makeReplay("lr2", lr2Models[i], 6200 + i));
		}

		Map<Path, String> snapshotBefore = snapshotAllBrdDigests(profile);
		check(snapshotBefore.size() == 10, "S6 snapshot has 10 legacy .brd files");

		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "idem"))) {
			// Delete stdModels[0] & lr2Models[0] before first import (tombstones)
			pda.deleteReplayData(stdModels[0], 0, 0, SecondaryScoringRule.BEATORAJA);
			pda.deleteReplayData(lr2Models[0], 0, 0, SecondaryScoringRule.LR2);
			assertDigestsUnchanged("S6 after delete", snapshotBefore);

			// First import: skips tombstoned slots, imports remaining 5 std & 3 lr2
			ReplayStore.ImportReport impStd1 = pda.importLegacyReplays(SecondaryScoringRule.BEATORAJA);
			ReplayStore.ImportReport impLr21 = pda.importLegacyReplays(SecondaryScoringRule.LR2);
			check(impStd1.imported() == 5 && impStd1.skippedTombstoned() == 1 && impStd1.skippedExisting() == 0,
					"S6 first std import: " + impStd1);
			check(impLr21.imported() == 3 && impLr21.skippedTombstoned() == 1 && impLr21.skippedExisting() == 0,
					"S6 first lr2 import: " + impLr21);
			assertDigestsUnchanged("S6 after first import", snapshotBefore);

			// Overwrite stdModels[1] & delete stdModels[2] via DB
			check(pda.wrireReplayData(makeReplay("beatoraja", stdModels[1], 99999), stdModels[1], 0, 0, SecondaryScoringRule.BEATORAJA),
					"S6 overwrite stdModels[1]");
			pda.deleteReplayData(stdModels[2], 0, 0, SecondaryScoringRule.BEATORAJA);
			assertDigestsUnchanged("S6 after DB write & delete", snapshotBefore);

			// Second import: imported == 0, skippedExisting + skippedTombstoned match exact counts, ZERO tombstone resurrection!
			ReplayStore.ImportReport impStd2 = pda.importLegacyReplays(SecondaryScoringRule.BEATORAJA);
			ReplayStore.ImportReport impLr22 = pda.importLegacyReplays(SecondaryScoringRule.LR2);
			check(impStd2.imported() == 0 && impStd2.skippedExisting() == 4 && impStd2.skippedTombstoned() == 2,
					"S6 second std import idempotent: " + impStd2);
			check(impLr22.imported() == 0 && impLr22.skippedExisting() == 3 && impLr22.skippedTombstoned() == 1,
					"S6 second lr2 import idempotent: " + impLr22);
			check(!pda.existsReplayData(stdModels[0], 0, 0, SecondaryScoringRule.BEATORAJA)
					&& !pda.existsReplayData(stdModels[2], 0, 0, SecondaryScoringRule.BEATORAJA)
					&& !pda.existsReplayData(lr2Models[0], 0, 0, SecondaryScoringRule.LR2),
					"S6 tombstoned slots NEVER resurrected on repeated import");
			check(pda.readReplayData(stdModels[1], 0, 0, SecondaryScoringRule.BEATORAJA).randomoptionseed == 99999,
					"S6 overwritten DB entry preserved across repeated import");
		}
		assertDigestsUnchanged("S6 final zero-touch check across all operations", snapshotBefore);
	}

	// =============================================================================================
	// 7. D2 T431 Dedicated Exact Repro Tests (Findings 1 through 7)
	// =============================================================================================
	private static void verify7_T431_AllSevenRepros(Path dir) throws Exception {
		verify7a_T431_PreCommitValidation(Files.createDirectory(dir.resolve("t431_1")));
		verify7b_T431_BidirectionalRuleIdMismatch(Files.createDirectory(dir.resolve("t431_2")));
		verify7c_T431_ZeroByteAndSchemaLessDbError(Files.createDirectory(dir.resolve("t431_3")));
		verify7d_T431_CrossInstanceNoRefreshRepro(Files.createDirectory(dir.resolve("t431_4")));
		verify7e_T431_PreviewGuardBlocksExport(Files.createDirectory(dir.resolve("t431_5")));
		verify7f_T431_StrictStemWhitelistImport(Files.createDirectory(dir.resolve("t431_6")));
		verify7g_T431_BoundedMultiBatchImport(Files.createDirectory(dir.resolve("t431_7")));
	}

	private static void verify7a_T431_PreCommitValidation(Path dir) throws Exception {
		Path players = Files.createDirectory(dir.resolve("players"));
		Files.createDirectories(players.resolve("p1"));
		BMSModel m1 = model(hex64(7101), false);
		BMSModel m2 = model(hex64(7102), false);
		BMSModel mWrong = model(hex64(7199), false);
		BMSModel[] course = {m1, m2};
		CourseDataConstraint[] noConstraints = new CourseDataConstraint[0];

		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "p1"))) {
			check(pda.wrireReplayData(makeReplay("lr2", m1, 71001), m1, 0, 0, SecondaryScoringRule.LR2), "T431-1 seed valid LR2");
			check(pda.wrireReplayData(makeReplay("beatoraja", m1, 71002), m1, 0, 0, SecondaryScoringRule.BEATORAJA), "T431-1 seed valid STD");
			check(pda.wrireReplayData(coursePair(m1, m2, 71003), course, 0, 0, noConstraints), "T431-1 seed valid course");

			// (a) Empty-keylog LR2 replay -> rejected pre-commit, original intact, preserved == 0
			ReplayData emptyLr2 = makeReplay("lr2", m1, 99001);
			emptyLr2.keylog = new KeyInputLog[0];
			check(!pda.wrireReplayData(emptyLr2, m1, 0, 0, SecondaryScoringRule.LR2), "T431-1a empty-keylog LR2 rejected");
			var insLr2 = pda.inspectReplayData(m1, 0, 0, SecondaryScoringRule.LR2);
			check(insLr2.status() == ReplayLoadStatus.OK && insLr2.data().randomoptionseed == 71001
					&& insLr2.data().keylog != null && insLr2.data().keylog.length > 0, "T431-1a original LR2 intact");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.LR2) == 0, "T431-1a preserved LR2 == 0");

			// (b) Foreign-rule writes (beatoraja->LR2, lr2->BEATORAJA, pulsus->either) -> rejected, originals intact, preserved == 0
			check(!pda.wrireReplayData(makeReplay("beatoraja", m1, 99002), m1, 0, 0, SecondaryScoringRule.LR2),
					"T431-1b beatoraja into LR2 rejected");
			check(!pda.wrireReplayData(makeReplay("lr2", m1, 99003), m1, 0, 0, SecondaryScoringRule.BEATORAJA),
					"T431-1b lr2 into BEATORAJA rejected");
			check(!pda.wrireReplayData(makeReplay("pulsus", m1, 99004), m1, 0, 0, SecondaryScoringRule.LR2),
					"T431-1b pulsus into LR2 rejected");
			check(!pda.wrireReplayData(makeReplay("pulsus", m1, 99005), m1, 0, 0, SecondaryScoringRule.BEATORAJA),
					"T431-1b pulsus into BEATORAJA rejected");
			check(pda.readReplayData(m1, 0, 0, SecondaryScoringRule.LR2).randomoptionseed == 71001, "T431-1b LR2 untouched");
			check(pda.readReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA).randomoptionseed == 71002, "T431-1b STD untouched");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.LR2) == 0
					&& pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA) == 0, "T431-1b preserved == 0");

			// (c) Mismatched rd.sha256 -> rejected, originals untouched
			check(!pda.wrireReplayData(makeReplay("beatoraja", mWrong, 99006), m1, 0, 0, SecondaryScoringRule.BEATORAJA),
					"T431-1c mismatched sha STD rejected");
			check(!pda.wrireReplayData(makeReplay("lr2", mWrong, 99007), m1, 0, 0, SecondaryScoringRule.LR2),
					"T431-1c mismatched sha LR2 rejected");
			check(pda.readReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA).randomoptionseed == 71002, "T431-1c STD untouched");
			check(pda.readReplayData(m1, 0, 0, SecondaryScoringRule.LR2).randomoptionseed == 71001, "T431-1c LR2 untouched");

			// (d) Course bad payloads (1 stage, 3 stages, empty keylog stage, "lr2" stage) -> rejected, original course intact
			check(!pda.wrireReplayData(new ReplayData[]{makeReplay("beatoraja", m1, 99010)}, course, 0, 0, noConstraints),
					"T431-1d 1-stage course rejected");
			check(!pda.wrireReplayData(new ReplayData[]{makeReplay("beatoraja", m1, 99011), makeReplay("beatoraja", m2, 99012),
					makeReplay("beatoraja", m2, 99013)}, course, 0, 0, noConstraints), "T431-1d 3-stage course rejected");
			ReplayData emptyStage = makeReplay("beatoraja", m2, 99014);
			emptyStage.keylog = new KeyInputLog[0];
			check(!pda.wrireReplayData(new ReplayData[]{makeReplay("beatoraja", m1, 99014), emptyStage}, course, 0, 0, noConstraints),
					"T431-1d empty-keylog course stage rejected");
			check(!pda.wrireReplayData(new ReplayData[]{makeReplay("beatoraja", m1, 99015), makeReplay("lr2", m2, 99015)},
					course, 0, 0, noConstraints), "T431-1d lr2 course stage rejected");
			var insCourse = pda.inspectReplayData(course, 0, 0, noConstraints);
			check(insCourse.status() == ReplayLoadStatus.OK && insCourse.data().length == 2
					&& insCourse.data()[0].randomoptionseed == 71003, "T431-1d original course intact");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA) == 0, "T431-1d preserved == 0");
		}

		// (e) On an empty profile, rejected bad writes create ZERO DB files and keep exists == false
		Path emptyProfile = Files.createDirectories(players.resolve("empty_bad"));
		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "empty_bad"))) {
			ReplayData emptyLr2 = makeReplay("lr2", m1, 99020);
			emptyLr2.keylog = new KeyInputLog[0];
			check(!pda.wrireReplayData(emptyLr2, m1, 0, 0, SecondaryScoringRule.LR2), "T431-1e bad LR2 rejected");
			check(!pda.wrireReplayData(makeReplay("lr2", m1, 99021), m1, 0, 0, SecondaryScoringRule.BEATORAJA), "T431-1e bad STD rejected");
			check(!pda.wrireReplayData(new ReplayData[]{makeReplay("beatoraja", m1, 99022)}, course, 0, 0, noConstraints),
					"T431-1e bad course rejected");
			check(!Files.exists(emptyProfile.resolve("replay.db")) && !Files.exists(emptyProfile.resolve("replay_lr2.db")),
					"T431-1e rejected bad writes create ZERO DB files");
			check(!pda.existsReplayData(m1, 0, 0, SecondaryScoringRule.LR2)
					&& !pda.existsReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA)
					&& !pda.existsReplayData(course, 0, 0, noConstraints), "T431-1e exists stays false");
		}
	}

	private static void verify7b_T431_BidirectionalRuleIdMismatch(Path dir) throws Exception {
		Path players = Files.createDirectory(dir.resolve("players"));
		Path profile = Files.createDirectories(players.resolve("p1"));
		Path exportDir = Files.createDirectory(dir.resolve("exports"));
		BMSModel mA = model(hex64(7201), false);
		BMSModel mB1 = model(hex64(7202), false);
		BMSModel mB2 = model(hex64(7203), false);
		BMSModel[] cm = {mB1, mB2};
		CourseDataConstraint[] noConstraints = new CourseDataConstraint[0];

		// Seed valid legacy .brd files on disk to prove mismatched DB rule_id rows NEVER fall through to legacy .brd!
		writeLegacyBrd(profile.resolve("replay").resolve(mA.getSHA256() + ".brd"), makeReplay("lr2", mA, 72000));
		writeLegacyBrd(profile.resolve("replay").resolve(mB1.getSHA256() + ".brd"), makeReplay("beatoraja", mB1, 72010));
		writeLegacyCourseBrd(profile.resolve("replay").resolve(mB1.getSHA256().substring(0, 10) + mB2.getSHA256().substring(0, 10) + ".brd"),
				coursePair(mB1, mB2, 72020));

		Path stdDb = profile.resolve("replay.db");
		Path lr2Db = profile.resolve("replay_lr2.db");

		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "p1"))) {
			// Direction A (replay_lr2.db): valid LR2 payload, mutate rule_id -> 'beatoraja'
			check(pda.wrireReplayData(makeReplay("lr2", mA, 72001), mA, 0, 0, SecondaryScoringRule.LR2), "T431-2A seed LR2");
			executeSql(lr2Db, "UPDATE replay_entry SET rule_id = 'beatoraja' WHERE entry_kind = 'SINGLE' AND slot_key = '" + mA.getSHA256() + "'");
			pda.getReplayStore().refreshIndex();

			Path outA = exportDir.resolve("dirA_should_not_exist.brd");
			check(!pda.existsReplayData(mA, 0, 0, SecondaryScoringRule.LR2), "T431-2A exists == false (no legacy fallback)");
			check(pda.inspectReplayData(mA, 0, 0, SecondaryScoringRule.LR2).status() == ReplayLoadStatus.INVALID, "T431-2A inspect == INVALID");
			check(pda.readReplayData(mA, 0, 0, SecondaryScoringRule.LR2) == null, "T431-2A read == null");
			check(!pda.exportReplayData(mA, 0, 0, SecondaryScoringRule.LR2, outA) && !Files.exists(outA), "T431-2A export == false & 0 file");
			pda.deleteReplayData(mA, 0, 0, SecondaryScoringRule.LR2);
			check("1".equals(querySingleString(lr2Db,
					"SELECT COUNT(*) FROM replay_entry WHERE entry_kind='SINGLE' AND slot_key='" + mA.getSHA256() + "' AND deleted=0")),
					"T431-2A delete refuses to delete mismatched row");
			int presLr2Before = pda.getReplayStore().preservedRowCount(SecondaryScoringRule.LR2);
			check(pda.wrireReplayData(makeReplay("lr2", mA, 72002), mA, 0, 0, SecondaryScoringRule.LR2), "T431-2A overwrite succeeds");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.LR2) == presLr2Before + 1, "T431-2A archived into replay_preserved");
			check("foreign-beatoraja".equals(querySingleString(lr2Db,
					"SELECT tag FROM replay_preserved WHERE slot_key='" + mA.getSHA256() + "' ORDER BY id DESC LIMIT 1")),
					"T431-2A preserved tag == foreign-beatoraja");

			// Direction B1 (replay.db single): valid BEATORAJA payload, mutate rule_id -> 'lr2'
			check(pda.wrireReplayData(makeReplay("beatoraja", mB1, 72011), mB1, 0, 0, SecondaryScoringRule.BEATORAJA), "T431-2B1 seed STD");
			executeSql(stdDb, "UPDATE replay_entry SET rule_id = 'lr2' WHERE entry_kind = 'SINGLE' AND slot_key = '" + mB1.getSHA256() + "'");
			pda.getReplayStore().refreshIndex();

			Path outB1 = exportDir.resolve("dirB1_should_not_exist.brd");
			check(!pda.existsReplayData(mB1, 0, 0, SecondaryScoringRule.BEATORAJA), "T431-2B1 exists == false (no legacy fallback)");
			check(pda.inspectReplayData(mB1, 0, 0, SecondaryScoringRule.BEATORAJA).status() == ReplayLoadStatus.INVALID, "T431-2B1 inspect == INVALID");
			check(pda.readReplayData(mB1, 0, 0, SecondaryScoringRule.BEATORAJA) == null, "T431-2B1 read == null");
			check(!pda.exportReplayData(mB1, 0, 0, SecondaryScoringRule.BEATORAJA, outB1) && !Files.exists(outB1), "T431-2B1 export == false & 0 file");
			pda.deleteReplayData(mB1, 0, 0, SecondaryScoringRule.BEATORAJA);
			check("1".equals(querySingleString(stdDb,
					"SELECT COUNT(*) FROM replay_entry WHERE entry_kind='SINGLE' AND slot_key='" + mB1.getSHA256() + "' AND deleted=0")),
					"T431-2B1 delete refuses");
			int presStdBefore = pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA);
			check(pda.wrireReplayData(makeReplay("beatoraja", mB1, 72012), mB1, 0, 0, SecondaryScoringRule.BEATORAJA), "T431-2B1 overwrite succeeds");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA) == presStdBefore + 1, "T431-2B1 preserved++");
			check("foreign-lr2".equals(querySingleString(stdDb,
					"SELECT tag FROM replay_preserved WHERE slot_key='" + mB1.getSHA256() + "' ORDER BY id DESC LIMIT 1")),
					"T431-2B1 preserved tag == foreign-lr2");

			// Direction B2 (replay.db single): valid BEATORAJA payload, mutate rule_id -> 'pulsus'
			check(pda.wrireReplayData(makeReplay("beatoraja", mB2, 72015), mB2, 0, 0, SecondaryScoringRule.BEATORAJA), "T431-2B2 seed STD");
			executeSql(stdDb, "UPDATE replay_entry SET rule_id = 'pulsus' WHERE entry_kind = 'SINGLE' AND slot_key = '" + mB2.getSHA256() + "'");
			pda.getReplayStore().refreshIndex();

			Path outB2 = exportDir.resolve("dirB2_should_not_exist.brd");
			var insPulsus = pda.inspectReplayData(mB2, 0, 0, SecondaryScoringRule.BEATORAJA);
			check(insPulsus.status() == ReplayLoadStatus.UNSUPPORTED_RULE && "pulsus".equals(insPulsus.unsupportedRule()),
					"T431-2B2 inspect == UNSUPPORTED_RULE(pulsus): " + insPulsus);
			check(pda.readReplayData(mB2, 0, 0, SecondaryScoringRule.BEATORAJA) == null, "T431-2B2 read == null");
			check(!pda.exportReplayData(mB2, 0, 0, SecondaryScoringRule.BEATORAJA, outB2) && !Files.exists(outB2), "T431-2B2 export == false & 0 file");
			pda.deleteReplayData(mB2, 0, 0, SecondaryScoringRule.BEATORAJA);
			check("1".equals(querySingleString(stdDb,
					"SELECT COUNT(*) FROM replay_entry WHERE entry_kind='SINGLE' AND slot_key='" + mB2.getSHA256() + "' AND deleted=0")),
					"T431-2B2 delete refuses");
			int presPulsusBefore = pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA);
			check(pda.wrireReplayData(makeReplay("beatoraja", mB2, 72016), mB2, 0, 0, SecondaryScoringRule.BEATORAJA), "T431-2B2 overwrite succeeds");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA) == presPulsusBefore + 1, "T431-2B2 preserved++");
			check("unsupported-pulsus".equals(querySingleString(stdDb,
					"SELECT tag FROM replay_preserved WHERE slot_key='" + mB2.getSHA256() + "' ORDER BY id DESC LIMIT 1")),
					"T431-2B2 preserved tag == unsupported-pulsus");

			// Direction B3 (replay.db course): valid course payload, mutate rule_id -> 'lr2'
			check(pda.wrireReplayData(coursePair(mB1, mB2, 72021), cm, 0, 0, noConstraints), "T431-2B3 seed course");
			executeSql(stdDb, "UPDATE replay_entry SET rule_id = 'lr2' WHERE entry_kind = 'COURSE'");
			pda.getReplayStore().refreshIndex();

			Path outB3 = exportDir.resolve("dirB3_should_not_exist.brd");
			check(!pda.existsReplayData(cm, 0, 0, noConstraints), "T431-2B3 existsCourse == false (no legacy fallback)");
			check(pda.inspectReplayData(cm, 0, 0, noConstraints).status() == ReplayLoadStatus.INVALID, "T431-2B3 inspectCourse == INVALID");
			check(pda.readReplayData(cm, 0, 0, noConstraints) == null, "T431-2B3 readCourse == null");
			check(!pda.exportReplayData(cm, 0, 0, noConstraints, outB3) && !Files.exists(outB3), "T431-2B3 exportCourse == false & 0 file");
			pda.deleteReplayData(cm, 0, 0, noConstraints);
			check("1".equals(querySingleString(stdDb, "SELECT COUNT(*) FROM replay_entry WHERE entry_kind='COURSE' AND deleted=0")),
					"T431-2B3 deleteCourse refuses");
			int presCourseBefore = pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA);
			check(pda.wrireReplayData(coursePair(mB1, mB2, 72022), cm, 0, 0, noConstraints), "T431-2B3 overwrite course succeeds");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA) == presCourseBefore + 1, "T431-2B3 preserved++");
			check("foreign-lr2".equals(querySingleString(stdDb,
					"SELECT tag FROM replay_preserved WHERE kind=1 ORDER BY id DESC LIMIT 1")),
					"T431-2B3 course preserved tag == foreign-lr2");
		}
	}

	private static void verify7c_T431_ZeroByteAndSchemaLessDbError(Path dir) throws Exception {
		Path players = Files.createDirectory(dir.resolve("players"));
		Path exportDir = Files.createDirectory(dir.resolve("exports"));
		BMSModel m = model(hex64(7301), false);

		// Subcase A: 0-byte replay.db and 0-byte replay_lr2.db
		Path zeroProfile = Files.createDirectories(players.resolve("zero_byte"));
		writeLegacyBrd(zeroProfile.resolve("replay").resolve(m.getSHA256() + ".brd"), makeReplay("beatoraja", m, 73001));
		writeLegacyBrd(zeroProfile.resolve("replay_lr2").resolve(m.getSHA256() + ".brd"), makeReplay("lr2", m, 73002));
		Path zeroStdDb = zeroProfile.resolve("replay.db");
		Path zeroLr2Db = zeroProfile.resolve("replay_lr2.db");
		Files.write(zeroStdDb, new byte[0]);
		Files.write(zeroLr2Db, new byte[0]);
		String zeroStdDigest = sha256Hex(Files.readAllBytes(zeroStdDb));
		String zeroLr2Digest = sha256Hex(Files.readAllBytes(zeroLr2Db));

		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "zero_byte"))) {
			for (SecondaryScoringRule rule : SecondaryScoringRule.values()) {
				Path out = exportDir.resolve("zero_" + rule.id() + ".brd");
				check(!pda.existsReplayData(m, 0, 0, rule), "T431-3 zero-byte DB exists == false (" + rule + ")");
				check(pda.inspectReplayData(m, 0, 0, rule).status() == ReplayLoadStatus.INVALID, "T431-3 zero-byte DB inspect == INVALID");
				check(pda.readReplayData(m, 0, 0, rule) == null, "T431-3 zero-byte DB read == null");
				check(!pda.exportReplayData(m, 0, 0, rule, out) && !Files.exists(out), "T431-3 zero-byte DB export == false");
				check(!pda.wrireReplayData(makeReplay(rule.id(), m, 73099), m, 0, 0, rule), "T431-3 zero-byte DB write fails");
				pda.deleteReplayData(m, 0, 0, rule);
				check(pda.importLegacyReplays(rule).imported() == 0, "T431-3 zero-byte DB import == 0");
			}
		}
		check(Files.size(zeroStdDb) == 0 && sha256Hex(Files.readAllBytes(zeroStdDb)).equals(zeroStdDigest),
				"T431-3 zero-byte replay.db byte-for-byte unchanged");
		check(Files.size(zeroLr2Db) == 0 && sha256Hex(Files.readAllBytes(zeroLr2Db)).equals(zeroLr2Digest),
				"T431-3 zero-byte replay_lr2.db byte-for-byte unchanged");

		// Subcase B: existing valid SQLite DB with unrelated table CREATE TABLE other(x INT) and NO replay_entry
		Path noSchemaProfile = Files.createDirectories(players.resolve("no_schema"));
		writeLegacyBrd(noSchemaProfile.resolve("replay").resolve(m.getSHA256() + ".brd"), makeReplay("beatoraja", m, 73003));
		writeLegacyBrd(noSchemaProfile.resolve("replay_lr2").resolve(m.getSHA256() + ".brd"), makeReplay("lr2", m, 73004));
		Path otherStdDb = noSchemaProfile.resolve("replay.db");
		Path otherLr2Db = noSchemaProfile.resolve("replay_lr2.db");
		for (Path db : List.of(otherStdDb, otherLr2Db)) {
			try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db);
					Statement st = conn.createStatement()) {
				st.execute("CREATE TABLE other(x INT)");
				st.execute("INSERT INTO other VALUES (42)");
			}
		}
		String otherStdDigest = sha256Hex(Files.readAllBytes(otherStdDb));
		String otherLr2Digest = sha256Hex(Files.readAllBytes(otherLr2Db));

		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "no_schema"))) {
			for (SecondaryScoringRule rule : SecondaryScoringRule.values()) {
				Path out = exportDir.resolve("noschema_" + rule.id() + ".brd");
				check(!pda.existsReplayData(m, 0, 0, rule), "T431-3 schema-less DB exists == false (" + rule + ")");
				check(pda.inspectReplayData(m, 0, 0, rule).status() == ReplayLoadStatus.INVALID, "T431-3 schema-less DB inspect == INVALID");
				check(pda.readReplayData(m, 0, 0, rule) == null, "T431-3 schema-less DB read == null");
				check(!pda.exportReplayData(m, 0, 0, rule, out) && !Files.exists(out), "T431-3 schema-less DB export == false");
				check(!pda.wrireReplayData(makeReplay(rule.id(), m, 73199), m, 0, 0, rule), "T431-3 schema-less DB write fails");
				pda.deleteReplayData(m, 0, 0, rule);
				check(pda.importLegacyReplays(rule).imported() == 0, "T431-3 schema-less DB import == 0");
			}
		}
		check(sha256Hex(Files.readAllBytes(otherStdDb)).equals(otherStdDigest), "T431-3 schema-less replay.db byte-for-byte unchanged");
		check(sha256Hex(Files.readAllBytes(otherLr2Db)).equals(otherLr2Digest), "T431-3 schema-less replay_lr2.db byte-for-byte unchanged");
	}

	private static void verify7d_T431_CrossInstanceNoRefreshRepro(Path dir) throws Exception {
		Path players = Files.createDirectory(dir.resolve("players"));
		Path profile = Files.createDirectories(players.resolve("shared"));
		BMSModel m0 = model(hex64(7400), false);
		BMSModel m1 = model(hex64(7401), false);
		BMSModel m2 = model(hex64(7402), false);
		BMSModel m3 = model(hex64(7403), false);
		BMSModel m4 = model(hex64(7404), false);
		BMSModel m5 = model(hex64(7405), false);
		BMSModel m6 = model(hex64(7406), false);

		// 1) A writes m0 & warms exists; B deletes m0 & writes m1; A writes m2 WITHOUT refreshIndex() -> A sees all 3 accurately!
		try (PlayDataAccessor a = new PlayDataAccessor(playerConfig(players, "shared"));
				PlayDataAccessor b = new PlayDataAccessor(playerConfig(players, "shared"))) {
			check(a.wrireReplayData(makeReplay("beatoraja", m0, 74000), m0, 0, 0, SecondaryScoringRule.BEATORAJA), "T431-4 A writes m0");
			check(a.existsReplayData(m0, 0, 0, SecondaryScoringRule.BEATORAJA)
					&& !a.existsReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA)
					&& !a.existsReplayData(m2, 0, 0, SecondaryScoringRule.BEATORAJA), "T431-4 A warms exists");

			b.deleteReplayData(m0, 0, 0, SecondaryScoringRule.BEATORAJA);
			check(b.wrireReplayData(makeReplay("beatoraja", m1, 74001), m1, 0, 0, SecondaryScoringRule.BEATORAJA), "T431-4 B writes m1");

			// Immediately (NO refreshIndex() on A!) A writes m2:
			check(a.wrireReplayData(makeReplay("beatoraja", m2, 74002), m2, 0, 0, SecondaryScoringRule.BEATORAJA), "T431-4 A writes m2");
			check(!a.existsReplayData(m0, 0, 0, SecondaryScoringRule.BEATORAJA)
					&& a.inspectReplayData(m0, 0, 0, SecondaryScoringRule.BEATORAJA).status() == ReplayLoadStatus.MISSING,
					"T431-4 A immediately sees m0 deleted by B");
			var insM1 = a.inspectReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA);
			check(a.existsReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA)
					&& insM1.status() == ReplayLoadStatus.OK && insM1.data().randomoptionseed == 74001,
					"T431-4 A immediately sees m1 written by B");
			var insM2 = a.inspectReplayData(m2, 0, 0, SecondaryScoringRule.BEATORAJA);
			check(a.existsReplayData(m2, 0, 0, SecondaryScoringRule.BEATORAJA)
					&& insM2.status() == ReplayLoadStatus.OK && insM2.data().randomoptionseed == 74002,
					"T431-4 A immediately sees m2 written by A");

			// 2) Same cross-instance pattern for A deleting m4 after B writes m3:
			check(a.wrireReplayData(makeReplay("beatoraja", m4, 74004), m4, 0, 0, SecondaryScoringRule.BEATORAJA), "T431-4 A seeds m4");
			check(a.existsReplayData(m4, 0, 0, SecondaryScoringRule.BEATORAJA)
					&& !a.existsReplayData(m3, 0, 0, SecondaryScoringRule.BEATORAJA), "T431-4 A warms before B writes m3");
			check(b.wrireReplayData(makeReplay("beatoraja", m3, 74003), m3, 0, 0, SecondaryScoringRule.BEATORAJA), "T431-4 B writes m3");
			a.deleteReplayData(m4, 0, 0, SecondaryScoringRule.BEATORAJA);
			check(!a.existsReplayData(m4, 0, 0, SecondaryScoringRule.BEATORAJA)
					&& a.inspectReplayData(m4, 0, 0, SecondaryScoringRule.BEATORAJA).status() == ReplayLoadStatus.MISSING,
					"T431-4 A immediately sees m4 deleted");
			check(a.existsReplayData(m3, 0, 0, SecondaryScoringRule.BEATORAJA)
					&& a.readReplayData(m3, 0, 0, SecondaryScoringRule.BEATORAJA).randomoptionseed == 74003,
					"T431-4 A immediately sees m3 written by B after A's delete");

			// 3) Same cross-instance pattern for A running importLegacyReplays after B writes m6 & deletes m2:
			writeLegacyBrd(profile.resolve("replay").resolve(m5.getSHA256() + ".brd"), makeReplay("beatoraja", m5, 74005));
			check(a.existsReplayData(m2, 0, 0, SecondaryScoringRule.BEATORAJA)
					&& !a.existsReplayData(m6, 0, 0, SecondaryScoringRule.BEATORAJA), "T431-4 A warms before B mutates + A imports");
			b.deleteReplayData(m2, 0, 0, SecondaryScoringRule.BEATORAJA);
			check(b.wrireReplayData(makeReplay("beatoraja", m6, 74006), m6, 0, 0, SecondaryScoringRule.BEATORAJA), "T431-4 B writes m6");
			ReplayStore.ImportReport imp = a.importLegacyReplays(SecondaryScoringRule.BEATORAJA);
			check(imp.imported() == 1, "T431-4 A imports m5: " + imp);
			check(!a.existsReplayData(m2, 0, 0, SecondaryScoringRule.BEATORAJA)
					&& a.inspectReplayData(m2, 0, 0, SecondaryScoringRule.BEATORAJA).status() == ReplayLoadStatus.MISSING,
					"T431-4 A immediately sees m2 deleted by B after A's import");
			check(a.existsReplayData(m5, 0, 0, SecondaryScoringRule.BEATORAJA)
					&& a.readReplayData(m5, 0, 0, SecondaryScoringRule.BEATORAJA).randomoptionseed == 74005,
					"T431-4 A immediately sees imported m5");
			check(a.existsReplayData(m6, 0, 0, SecondaryScoringRule.BEATORAJA)
					&& a.readReplayData(m6, 0, 0, SecondaryScoringRule.BEATORAJA).randomoptionseed == 74006,
					"T431-4 A immediately sees m6 written by B after A's import");
		}
	}

	private static void verify7e_T431_PreviewGuardBlocksExport(Path dir) throws Exception {
		Path players = Files.createDirectory(dir.resolve("players"));
		Files.createDirectories(players.resolve("p1"));
		Path exportDir = Files.createDirectory(dir.resolve("exports"));
		BMSModel m1 = model(hex64(7501), false);
		BMSModel m2 = model(hex64(7502), false);
		BMSModel[] cm = {m1, m2};
		CourseDataConstraint[] noConstraints = new CourseDataConstraint[0];

		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "p1"))) {
			check(pda.wrireReplayData(makeReplay("beatoraja", m1, 75001), m1, 0, 0, SecondaryScoringRule.BEATORAJA), "T431-5 seed STD");
			check(pda.wrireReplayData(makeReplay("lr2", m1, 75002), m1, 0, 0, SecondaryScoringRule.LR2), "T431-5 seed LR2");
			check(pda.wrireReplayData(coursePair(m1, m2, 75003), cm, 0, 0, noConstraints), "T431-5 seed course");

			Path outStdFalse = exportDir.resolve("pg_std_false.brd");
			Path outStdTrue = exportDir.resolve("pg_std_true.brd");
			Path outLr2False = exportDir.resolve("pg_lr2_false.brd");
			Path outLr2True = exportDir.resolve("pg_lr2_true.brd");
			Path outCourseFalse = exportDir.resolve("pg_course_false.brd");
			Path outCourseTrue = exportDir.resolve("pg_course_true.brd");
			Path existingSentinel = exportDir.resolve("pg_existing.brd");
			Files.writeString(existingSentinel, "KEEP-UNDER-PREVIEW", StandardCharsets.UTF_8);
			String sentinelDigest = sha256Hex(Files.readAllBytes(existingSentinel));

			boolean anySucceeded = PreviewGuard.call(new PreviewSandbox(), () ->
					pda.exportReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA, outStdFalse, false)
							|| pda.exportReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA, outStdTrue, true)
							|| pda.exportReplayData(m1, 0, 0, SecondaryScoringRule.LR2, outLr2False, false)
							|| pda.exportReplayData(m1, 0, 0, SecondaryScoringRule.LR2, outLr2True, true)
							|| pda.exportReplayData(cm, 0, 0, noConstraints, outCourseFalse, false)
							|| pda.exportReplayData(cm, 0, 0, noConstraints, outCourseTrue, true)
							|| pda.exportReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA, existingSentinel, true));
			check(!anySucceeded, "T431-5 PreviewGuard blocks ALL single & course exportReplayData calls");
			for (Path p : List.of(outStdFalse, outStdTrue, outLr2False, outLr2True, outCourseFalse, outCourseTrue)) {
				check(!Files.exists(p), "T431-5 PreviewGuard created zero file: " + p);
			}
			check(sha256Hex(Files.readAllBytes(existingSentinel)).equals(sentinelDigest),
					"T431-5 PreviewGuard left existing sentinel file untouched");

			// Outside PreviewGuard: normal exports succeed and round-trip cleanly
			check(pda.exportReplayData(m1, 0, 0, SecondaryScoringRule.BEATORAJA, outStdFalse), "T431-5 normal STD export succeeds");
			check(pda.exportReplayData(m1, 0, 0, SecondaryScoringRule.LR2, outLr2False), "T431-5 normal LR2 export succeeds");
			check(pda.exportReplayData(cm, 0, 0, noConstraints, outCourseFalse), "T431-5 normal course export succeeds");
			check(invokeReadReplayFile(outStdFalse, ReplayData.class).randomoptionseed == 75001, "T431-5 STD round-trip");
			check(invokeReadReplayFile(outLr2False, ReplayData.class).randomoptionseed == 75002, "T431-5 LR2 round-trip");
			check(invokeReadReplayFile(outCourseFalse, ReplayData[].class)[0].randomoptionseed == 75003, "T431-5 course round-trip");
		}
	}

	private static void verify7f_T431_StrictStemWhitelistImport(Path dir) throws Exception {
		Path players = Files.createDirectory(dir.resolve("players"));

		// BEATORAJA strict whitelist
		Path stdProfile = Files.createDirectories(players.resolve("wl_std"));
		Path stdDir = Files.createDirectories(stdProfile.resolve("replay"));
		BMSModel mA = model("aaaaaaaaaa" + hex64(7601).substring(10), false);
		BMSModel mB = model("bbbbbbbbbb" + hex64(7602).substring(10), false);
		BMSModel mBad = model("cccccccccc" + hex64(7603).substring(10), false);
		BMSModel mWrong = model("ffffffffff" + hex64(7699).substring(10), false);

		String h1 = mA.getSHA256().substring(0, 10);
		String h2 = mB.getSHA256().substring(0, 10);
		String hWrong = mWrong.getSHA256().substring(0, 10);

		// Invalid canonical single stems (4 -> skippedForeignOrInvalid)
		writeLegacyBrd(stdDir.resolve("shared.brd"), makeReplay("beatoraja", mBad, 76101));
		writeLegacyBrd(stdDir.resolve(mBad.getSHA256() + "_0.brd"), makeReplay("beatoraja", mBad, 76102));
		writeLegacyBrd(stdDir.resolve(mBad.getSHA256() + "_4.brd"), makeReplay("beatoraja", mBad, 76103));
		writeLegacyBrd(stdDir.resolve(mBad.getSHA256() + "_9.brd"), makeReplay("beatoraja", mBad, 76104));
		// Non-canonical dotted backup/preserved names (ignored before candidate parsing)
		writeLegacyBrd(stdDir.resolve(mBad.getSHA256() + ".preserved-1.brd"), makeReplay("beatoraja", mBad, 76105));
		writeLegacyBrd(stdDir.resolve(mBad.getSHA256() + ".legacy-lr2-backup.brd"), makeReplay("beatoraja", mBad, 76106));
		// Invalid canonical course stems (5 -> skippedForeignOrInvalid)
		writeLegacyCourseBrd(stdDir.resolve("badcourse.brd"), coursePair(mA, mB, 76107));
		writeLegacyCourseBrd(stdDir.resolve(h1 + h2 + "_0.brd"), coursePair(mA, mB, 76108));
		writeLegacyCourseBrd(stdDir.resolve(h1 + h2 + "_9.brd"), coursePair(mA, mB, 76109));
		writeLegacyCourseBrd(stdDir.resolve(h1 + h2 + "_123.brd"), coursePair(mA, mB, 76110));
		writeLegacyCourseBrd(stdDir.resolve(hWrong + h2 + ".brd"), coursePair(mA, mB, 76111));
		// Valid slots: 2 single (slot 0, slot 3) + 1 valid 2-stage course (slot 2)
		writeLegacyBrd(stdDir.resolve(mA.getSHA256() + ".brd"), makeReplay("beatoraja", mA, 76201));
		writeLegacyBrd(stdDir.resolve(mB.getSHA256() + "_3.brd"), makeReplay("beatoraja", mB, 76202));
		String validCourseStem = h1 + h2 + "_04_2";
		writeLegacyCourseBrd(stdDir.resolve(validCourseStem + ".brd"), coursePair(mA, mB, 76203));

		Map<Path, String> stdDigests = snapshotAllBrdDigests(stdProfile);
		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "wl_std"))) {
			ReplayStore.ImportReport imp = pda.importLegacyReplays(SecondaryScoringRule.BEATORAJA);
			check(imp.imported() == 3 && imp.skippedForeignOrInvalid() == 9
					&& imp.skippedExisting() == 0 && imp.skippedTombstoned() == 0,
					"T431-6 STD strict whitelist report exact: " + imp);

			Path stdDb = stdProfile.resolve("replay.db");
			check("0".equals(querySingleString(stdDb,
					"SELECT slot_index FROM replay_entry WHERE entry_kind='SINGLE' AND slot_key='" + mA.getSHA256() + "'")),
					"T431-6 STD slot 0 slot_index == 0");
			check("3".equals(querySingleString(stdDb,
					"SELECT slot_index FROM replay_entry WHERE entry_kind='SINGLE' AND slot_key='" + mB.getSHA256() + "_3'")),
					"T431-6 STD slot 3 slot_index == 3");
			check("2".equals(querySingleString(stdDb,
					"SELECT slot_index FROM replay_entry WHERE entry_kind='COURSE_LEGACY' AND slot_key='" + validCourseStem + "'")),
					"T431-6 STD course slot 2 slot_index == 2");
			check("3".equals(querySingleString(stdDb, "SELECT COUNT(*) FROM replay_entry")),
					"T431-6 STD total DB rows == 3");
		}
		assertDigestsUnchanged("T431-6 STD all legacy .brd untouched", stdDigests);

		// LR2 strict whitelist
		Path lr2Profile = Files.createDirectories(players.resolve("wl_lr2"));
		Path lr2Dir = Files.createDirectories(lr2Profile.resolve("replay_lr2"));
		BMSModel mL = model(hex64(7650), false);
		writeLegacyBrd(lr2Dir.resolve("shared.brd"), makeReplay("lr2", mL, 76501));
		writeLegacyBrd(lr2Dir.resolve(mL.getSHA256() + "_0.brd"), makeReplay("lr2", mL, 76502));
		writeLegacyBrd(lr2Dir.resolve(mL.getSHA256() + "_9.brd"), makeReplay("lr2", mL, 76503));
		writeLegacyBrd(lr2Dir.resolve(mL.getSHA256() + "_1.brd"), makeReplay("lr2", mL, 76504));

		Map<Path, String> lr2Digests = snapshotAllBrdDigests(lr2Profile);
		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "wl_lr2"))) {
			ReplayStore.ImportReport imp = pda.importLegacyReplays(SecondaryScoringRule.LR2);
			check(imp.imported() == 1 && imp.skippedForeignOrInvalid() == 3
					&& imp.skippedExisting() == 0 && imp.skippedTombstoned() == 0,
					"T431-6 LR2 strict whitelist report exact: " + imp);
			check("1".equals(querySingleString(lr2Profile.resolve("replay_lr2.db"),
					"SELECT slot_index FROM replay_entry WHERE entry_kind='SINGLE' AND slot_key='" + mL.getSHA256() + "_1'")),
					"T431-6 LR2 slot 1 slot_index == 1");
			check(pda.readReplayData(mL, 0, 1, SecondaryScoringRule.LR2).randomoptionseed == 76504,
					"T431-6 LR2 slot 1 readable");
		}
		assertDigestsUnchanged("T431-6 LR2 all legacy .brd untouched", lr2Digests);
	}

	private static void verify7g_T431_BoundedMultiBatchImport(Path dir) throws Exception {
		Path players = Files.createDirectory(dir.resolve("players"));
		Path profile = Files.createDirectories(players.resolve("batch_320"));
		Path stdDir = Files.createDirectories(profile.resolve("replay"));

		BMSModel[] models = new BMSModel[320];
		for (int i = 0; i < 320; i++) {
			models[i] = model(hex64(77_000 + i), false);
			writeLegacyBrd(stdDir.resolve(models[i].getSHA256() + ".brd"), makeReplay("beatoraja", models[i], 77_000 + i));
		}

		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "batch_320"))) {
			// Pre-populate 10 live rows (0..9) and 10 tombstoned rows (10..19)
			for (int i = 0; i < 10; i++) {
				check(pda.wrireReplayData(makeReplay("beatoraja", models[i], 88_000 + i), models[i], 0, 0, SecondaryScoringRule.BEATORAJA),
						"T431-7 seed live " + i);
			}
			for (int i = 10; i < 20; i++) {
				pda.deleteReplayData(models[i], 0, 0, SecondaryScoringRule.BEATORAJA);
			}

			ReplayStore.ImportReport imp1 = pda.importLegacyReplays(SecondaryScoringRule.BEATORAJA);
			check(imp1.imported() == 300 && imp1.skippedExisting() == 10
					&& imp1.skippedTombstoned() == 10 && imp1.skippedForeignOrInvalid() == 0,
					"T431-7 multi-batch 320 import exact: " + imp1);

			for (int i = 0; i < 10; i++) {
				check(pda.readReplayData(models[i], 0, 0, SecondaryScoringRule.BEATORAJA).randomoptionseed == 88_000 + i,
						"T431-7 pre-existing slot preserved: " + i);
			}
			for (int i = 10; i < 20; i++) {
				check(!pda.existsReplayData(models[i], 0, 0, SecondaryScoringRule.BEATORAJA)
						&& pda.inspectReplayData(models[i], 0, 0, SecondaryScoringRule.BEATORAJA).status() == ReplayLoadStatus.MISSING,
						"T431-7 tombstoned slot stays MISSING: " + i);
			}
			for (int i = 20; i < 320; i++) {
				check(pda.existsReplayData(models[i], 0, 0, SecondaryScoringRule.BEATORAJA)
						&& pda.readReplayData(models[i], 0, 0, SecondaryScoringRule.BEATORAJA).randomoptionseed == 77_000 + i,
						"T431-7 newly imported slot readable: " + i);
			}

			// Re-run import -> 0 imported, 310 skippedExisting, 10 skippedTombstoned
			ReplayStore.ImportReport imp2 = pda.importLegacyReplays(SecondaryScoringRule.BEATORAJA);
			check(imp2.imported() == 0 && imp2.skippedExisting() == 310
					&& imp2.skippedTombstoned() == 10 && imp2.skippedForeignOrInvalid() == 0,
					"T431-7 idempotent re-import exact: " + imp2);
		}
	}

	// =============================================================================================
	// Helpers
	// =============================================================================================
	private static Config playerConfig(Path playersDir, String name) {
		Config cfg = new Config();
		cfg.setPlayerpath(playersDir.toString());
		cfg.setPlayername(name);
		return cfg;
	}

	private static BMSModel model(String sha256, boolean undefLn) {
		BMSModel m = new BMSModel();
		m.setMode(Mode.BEAT_7K);
		m.setSHA256(sha256);
		m.setMD5(sha256.substring(0, 32));
		if (undefLn) {
			TimeLine tl1 = new TimeLine(0, 1_000_000L, Mode.BEAT_7K.key);
			TimeLine tl2 = new TimeLine(1, 2_000_000L, Mode.BEAT_7K.key);
			LongNote s = new LongNote(1);
			LongNote e = new LongNote(1);
			s.setType(LongNote.TYPE_UNDEFINED);
			e.setType(LongNote.TYPE_UNDEFINED);
			s.setPair(e);
			e.setPair(s);
			tl1.setNote(0, s);
			tl2.setNote(0, e);
			m.setAllTimeLine(new TimeLine[]{tl1, tl2});
		} else {
			TimeLine tl = new TimeLine(0, 1_000_000L, Mode.BEAT_7K.key);
			tl.setNote(0, new NormalNote(1));
			m.setAllTimeLine(new TimeLine[]{tl});
		}
		return m;
	}

	private static ReplayData makeReplay(String ruleId, BMSModel model, long seed) {
		ReplayData rd = new ReplayData();
		rd.primaryScoringRuleId = ruleId;
		rd.sha256 = model.getSHA256();
		rd.randomoption = 1;
		rd.randomoptionseed = seed;
		rd.gauge = AbstractGrooveGauge.NORMAL;
		rd.keylog = new KeyInputLog[]{new KeyInputLog(1000, 0, true), new KeyInputLog(2000, 0, false)};
		return rd;
	}

	private static ReplayData[] coursePair(BMSModel m1, BMSModel m2, long seed) {
		return new ReplayData[]{makeReplay("beatoraja", m1, seed), makeReplay("beatoraja", m2, seed + 100)};
	}

	private static void writeLegacyBrd(Path target, ReplayData rd) throws IOException {
		Files.createDirectories(target.getParent());
		rd.shrink();
		Json json = new Json();
		json.setOutputType(OutputType.json);
		writeGzipText(target, json.prettyPrint(rd));
	}

	private static void writeLegacyCourseBrd(Path target, ReplayData[] rds) throws IOException {
		Files.createDirectories(target.getParent());
		for (ReplayData rd : rds) rd.shrink();
		Json json = new Json();
		json.setOutputType(OutputType.json);
		writeGzipText(target, json.prettyPrint(rds));
	}

	private static byte[] gzipReplayBytes(ReplayData rd) throws IOException {
		rd.shrink();
		Json json = new Json();
		json.setOutputType(OutputType.json);
		var baos = new java.io.ByteArrayOutputStream();
		try (var writer = new OutputStreamWriter(new GZIPOutputStream(baos), StandardCharsets.UTF_8)) {
			writer.write(json.prettyPrint(rd));
		}
		return baos.toByteArray();
	}

	private static void writeGzipText(Path target, String text) throws IOException {
		Path tmp = Files.createTempFile(target.getParent(), ".fixture-", ".tmp");
		try {
			try (var writer = new OutputStreamWriter(
					new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(tmp))), StandardCharsets.UTF_8)) {
				writer.write(text);
			}
			Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
			tmp = null;
		} finally {
			if (tmp != null) Files.deleteIfExists(tmp);
		}
	}

	private static Map<Path, String> snapshotAllBrdDigests(Path root) throws Exception {
		Map<Path, String> out = new LinkedHashMap<>();
		try (var stream = Files.walk(root)) {
			for (Path p : stream.filter(Files::isRegularFile).filter(f -> f.getFileName().toString().endsWith(".brd")).sorted().toList()) {
				out.put(p, sha256Hex(Files.readAllBytes(p)));
			}
		}
		return out;
	}

	private static void assertDigestsUnchanged(String label, Map<Path, String> expected) throws Exception {
		for (Map.Entry<Path, String> e : expected.entrySet()) {
			check(Files.isRegularFile(e.getKey()), label + ": legacy file vanished: " + e.getKey());
			String actual = sha256Hex(Files.readAllBytes(e.getKey()));
			check(e.getValue().equals(actual), label + ": legacy file bytes mutated: " + e.getKey());
		}
	}

	private static void executeSql(Path dbPath, String sql) throws Exception {
		try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
				Statement stmt = conn.createStatement()) {
			stmt.executeUpdate(sql);
		}
	}

	private static String querySingleString(Path dbPath, String sql) throws Exception {
		try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
				Statement stmt = conn.createStatement();
				ResultSet rs = stmt.executeQuery(sql)) {
			return rs.next() ? rs.getString(1) : null;
		}
	}

	private static ReplayStore newReplayStore(Path profileDir) throws Exception {
		java.lang.reflect.Constructor<ReplayStore> c = ReplayStore.class.getDeclaredConstructor(Path.class);
		c.setAccessible(true);
		return c.newInstance(profileDir);
	}

	private static boolean invokeExistsSingle(ReplayStore store, String slotKey, SecondaryScoringRule rule) {
		try {
			Method m = ReplayStore.class.getDeclaredMethod("existsSingle", String.class, SecondaryScoringRule.class);
			m.setAccessible(true);
			return (Boolean) m.invoke(store, slotKey, rule);
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	private static void invokeSimulateWatchOverflow(ReplayStore store) throws Exception {
		Method m = ReplayStore.class.getDeclaredMethod("simulateWatchOverflowForTest");
		m.setAccessible(true);
		m.invoke(store);
	}

	@SuppressWarnings("unchecked")
	private static <T> T invokeReadReplayFile(Path path, Class<T> type) throws Exception {
		Method m = ReplayStore.class.getDeclaredMethod("readReplayFile", Path.class, Class.class);
		m.setAccessible(true);
		return (T) m.invoke(null, path, type);
	}

	private static void awaitCondition(BooleanSupplier cond, String msg) throws Exception {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
		while (System.nanoTime() < deadline) {
			if (cond.getAsBoolean()) {
				return;
			}
			Thread.sleep(25);
		}
		check(cond.getAsBoolean(), "Timed out waiting for WatchService condition: " + msg);
	}

	private static void checkNoTmpFiles(Path dir) throws IOException {
		try (var s = Files.list(dir)) {
			List<Path> tmps = s.filter(p -> p.getFileName().toString().endsWith(".tmp")).toList();
			check(tmps.isEmpty(), "Zero .tmp files allowed in " + dir + ": " + tmps);
		}
	}

	private static String hex64(int n) {
		return String.format("%064x", n);
	}

	private static String sha256Hex(byte[] bytes) throws Exception {
		return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
	}

	private static void deleteTree(Path root) throws IOException {
		if (!Files.exists(root)) return;
		try (var stream = Files.walk(root)) {
			for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
				Files.delete(path);
			}
		}
	}

	private static byte[] gzipReplayJson(Object obj) throws Exception {
		if (obj instanceof ReplayData rd) {
			rd.shrink();
		} else if (obj instanceof ReplayData[] arr) {
			for (ReplayData rd : arr) {
				if (rd != null) rd.shrink();
			}
		}
		Json json = new Json();
		json.setOutputType(OutputType.json);
		var baos = new java.io.ByteArrayOutputStream();
		try (var writer = new OutputStreamWriter(new GZIPOutputStream(baos), StandardCharsets.UTF_8)) {
			writer.write(json.toJson(obj));
			writer.flush();
		}
		return baos.toByteArray();
	}

	private static void ensureReplayDbSchema(java.sql.Connection conn) throws Exception {
		try (var st = conn.createStatement()) {
			st.executeUpdate("""
					CREATE TABLE IF NOT EXISTS replay_entry (
					    entry_kind TEXT NOT NULL, slot_key TEXT NOT NULL, kind INTEGER NOT NULL,
					    rule_id TEXT NOT NULL, deleted INTEGER NOT NULL DEFAULT 0, format INTEGER NOT NULL DEFAULT 1,
					    payload BLOB, blob_sha256 TEXT, updated_at INTEGER NOT NULL,
					    course_hashes TEXT, course_ln INTEGER, course_lnmode INTEGER,
					    course_constraints TEXT, slot_index INTEGER, PRIMARY KEY (entry_kind, slot_key)
					)""");
			st.executeUpdate("""
					CREATE TABLE IF NOT EXISTS replay_preserved (
					    id INTEGER PRIMARY KEY AUTOINCREMENT, slot_key TEXT NOT NULL, kind INTEGER NOT NULL,
					    tag TEXT NOT NULL, payload BLOB, blob_sha256 TEXT, archived_at INTEGER NOT NULL
					)""");
		}
	}

	private static void seedRawSingleReplayRow(Path dbPath, String slotKey, String ruleId, ReplayData rd, int slotIndex) throws Exception {
		Files.createDirectories(dbPath.getParent());
		byte[] payload = gzipReplayJson(rd);
		try (var conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath)) {
			ensureReplayDbSchema(conn);
			try (var ps = conn.prepareStatement("""
					INSERT OR REPLACE INTO replay_entry
					(entry_kind, slot_key, kind, rule_id, deleted, format, payload, blob_sha256, updated_at, slot_index)
					VALUES ('SINGLE', ?, 0, ?, 0, 1, ?, ?, ?, ?)
					""")) {
				ps.setString(1, slotKey);
				ps.setString(2, ruleId);
				ps.setBytes(3, payload);
				ps.setString(4, sha256Hex(payload));
				ps.setLong(5, System.currentTimeMillis());
				ps.setInt(6, slotIndex);
				ps.executeUpdate();
			}
		}
	}

	private static void seedRawCourseReplayRow(Path dbPath, String fullKey, String ruleId, ReplayData[] rd,
			String hashesJoined, int slotIndex) throws Exception {
		Files.createDirectories(dbPath.getParent());
		byte[] payload = gzipReplayJson(rd);
		try (var conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath)) {
			ensureReplayDbSchema(conn);
			try (var ps = conn.prepareStatement("""
					INSERT OR REPLACE INTO replay_entry
					(entry_kind, slot_key, kind, rule_id, deleted, format, payload, blob_sha256, updated_at,
					 course_hashes, course_ln, course_lnmode, course_constraints, slot_index)
					VALUES ('COURSE', ?, 1, ?, 0, 1, ?, ?, ?, ?, 0, 0, '', ?)
					""")) {
				ps.setString(1, fullKey);
				ps.setString(2, ruleId);
				ps.setBytes(3, payload);
				ps.setString(4, sha256Hex(payload));
				ps.setLong(5, System.currentTimeMillis());
				ps.setString(6, hashesJoined);
				ps.setInt(7, slotIndex);
				ps.executeUpdate();
			}
		}
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
