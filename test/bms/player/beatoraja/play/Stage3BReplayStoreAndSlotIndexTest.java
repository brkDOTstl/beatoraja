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
		} finally {
			deleteTree(root);
		}
		System.out.println("Stage3BReplayStoreAndSlotIndexTest passed (4+4 DB split & PreviewGuard, DB error/lock/corrupt vs absent & whitelist, "
				+ "dual-dir lr2 precedence & full course PK, import/write concurrency & Windows FILE_TREE WatchService recovery, "
				+ "2000-file cold/hot zero-decompression & SHA/rule guards & export anti-clobber, idempotent zero-touch import)");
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

			// Single replay with mismatched sha256 inside DB -> INVALID / null, and overwriting it archives into replay_preserved (L2)
			check(pda.wrireReplayData(mismatchedBrd, mg2, 0, 0, SecondaryScoringRule.BEATORAJA), "S5b seed mismatched DB row");
			check(pda.inspectReplayData(mg2, 0, 0, SecondaryScoringRule.BEATORAJA).status() == ReplayLoadStatus.INVALID
					&& pda.readReplayData(mg2, 0, 0, SecondaryScoringRule.BEATORAJA) == null,
					"S5b mismatched sha256 in DB returns INVALID / null");
			int presShaBefore = pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA);
			check(pda.wrireReplayData(makeReplay("beatoraja", mg2, 5102), mg2, 0, 0, SecondaryScoringRule.BEATORAJA),
					"S5b overwrite mismatched-SHA DB row with valid replay");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA) == presShaBefore + 1,
					"S5b L2 overwriting SHA-mismatched single DB row archives it into replay_preserved");

			// Course replay with mismatched stage sha256 OR an "lr2"-tagged stage -> INVALID / null
			BMSModel[] cm = {mg1, mg2};
			check(pda.wrireReplayData(new ReplayData[]{makeReplay("beatoraja", mg1, 1), makeReplay("beatoraja", mgWrong, 2)},
					cm, 0, 0, noConstraints), "S5b write mismatched stage sha course");
			check(pda.inspectReplayData(cm, 0, 0, noConstraints).status() == ReplayLoadStatus.INVALID
					&& pda.readReplayData(cm, 0, 0, noConstraints) == null,
					"S5b mismatched stage sha in course returns INVALID / null");

			check(pda.wrireReplayData(new ReplayData[]{makeReplay("beatoraja", mg1, 1), makeReplay("lr2", mg2, 2)},
					cm, 0, 1, noConstraints), "S5b write lr2-stage course");
			check(pda.inspectReplayData(cm, 0, 1, noConstraints).status() == ReplayLoadStatus.INVALID
					&& pda.readReplayData(cm, 0, 1, noConstraints) == null,
					"S5b lr2-tagged stage in course returns INVALID / null");

			// Foreign "lr2" row in replay.db & foreign "beatoraja"/"pulsus" rows in replay_lr2.db:
			// never played under the other rule; overwriting archives bad row into replay_preserved, while valid-over-valid creates 0!
			BMSModel mg3 = model(hex64(5103), false);
			BMSModel mg4 = model(hex64(5104), false);
			check(pda.wrireReplayData(makeReplay("lr2", mg3, 5103), mg3, 0, 0, SecondaryScoringRule.BEATORAJA), "seed foreign lr2 in replay.db");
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

			check(pda.wrireReplayData(makeReplay("beatoraja", mg3, 51033), mg3, 0, 0, SecondaryScoringRule.LR2), "seed foreign std in replay_lr2.db");
			check(pda.wrireReplayData(makeReplay("pulsus", mg4, 51040), mg4, 0, 0, SecondaryScoringRule.LR2), "seed pulsus in replay_lr2.db");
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

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
