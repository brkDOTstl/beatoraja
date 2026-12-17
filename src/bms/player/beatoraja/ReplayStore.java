package bms.player.beatoraja;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import org.sqlite.SQLiteConfig;

import bms.player.beatoraja.CourseData.CourseDataConstraint;
import bms.player.beatoraja.PlayDataAccessor.ReplayLoadResult;
import bms.player.beatoraja.PlayDataAccessor.ReplayLoadStatus;
import bms.player.beatoraja.play.PrimaryScoringSelection;
import bms.player.beatoraja.play.SecondaryScoringRule;
import bms.player.beatoraja.preview.PreviewGuard;

import com.badlogic.gdx.utils.Json;
import com.badlogic.gdx.utils.JsonWriter.OutputType;

/**
 * Rule-isolated SQLite replay store ({@code replay.db} for BEATORAJA single + course replays,
 * {@code replay_lr2.db} for LR2 single replays) paired with a tear-free immutable in-memory slot index
 * and zero-touch read-only legacy {@code .brd} fallback.
 */
public final class ReplayStore implements AutoCloseable {

	static final String ENTRY_KIND_SINGLE = "SINGLE";
	static final String ENTRY_KIND_COURSE = "COURSE";
	static final String ENTRY_KIND_COURSE_LEGACY = "COURSE_LEGACY";

	private static final String[] LN_PREFIX = { "", "C", "H" };
	private static final Pattern SINGLE_STEM_PATTERN = Pattern.compile("^(?:[CH])?([0-9a-fA-F]{64})(?:_([0-9]+))?$");

	private static final String CREATE_REPLAY_ENTRY_SQL = """
			CREATE TABLE IF NOT EXISTS replay_entry (
			    entry_kind         TEXT    NOT NULL,
			    slot_key           TEXT    NOT NULL,
			    kind               INTEGER NOT NULL,
			    rule_id            TEXT    NOT NULL,
			    deleted            INTEGER NOT NULL DEFAULT 0,
			    format             INTEGER NOT NULL DEFAULT 1,
			    payload            BLOB,
			    blob_sha256        TEXT,
			    updated_at         INTEGER NOT NULL,
			    course_hashes      TEXT,
			    course_ln          INTEGER,
			    course_lnmode      INTEGER,
			    course_constraints TEXT,
			    slot_index         INTEGER,
			    PRIMARY KEY (entry_kind, slot_key)
			)
			""";

	private static final String CREATE_REPLAY_PRESERVED_SQL = """
			CREATE TABLE IF NOT EXISTS replay_preserved (
			    id          INTEGER PRIMARY KEY AUTOINCREMENT,
			    slot_key    TEXT    NOT NULL,
			    kind        INTEGER NOT NULL,
			    tag         TEXT    NOT NULL,
			    payload     BLOB,
			    blob_sha256 TEXT,
			    archived_at INTEGER NOT NULL
			)
			""";

	/** Summary returned by {@link #importLegacyReplays(SecondaryScoringRule)}. */
	public record ImportReport(int imported, int skippedExisting, int skippedTombstoned, int skippedForeignOrInvalid) {}

	/** Full collision-free course slot identity paired with its legacy 10-char-prefix filename stem. */
	record CourseSlotKey(String fullKey, String legacyStem, String[] expectedHashes, String hashesJoined,
			boolean ln, int lnmode, String constraintsSerialized, int slotIndex) {
		CourseSlotKey {
			expectedHashes = expectedHashes != null ? Arrays.copyOf(expectedHashes, expectedHashes.length) : new String[0];
		}
	}

	private enum LegacyClass {
		BEATORAJA,
		LR2,
		OTHER_NON_LR2
	}

	private record LegacyClassification(LegacyClass classification, long mtimeMillis, long size) {}

	private enum DbLookupStatus {
		ABSENT,
		LIVE,
		TOMBSTONE,
		ERROR
	}

	private record DbRowResult(DbLookupStatus status, byte[] payload, String ruleId) {
		static final DbRowResult ABSENT = new DbRowResult(DbLookupStatus.ABSENT, null, null);
		static final DbRowResult TOMBSTONE = new DbRowResult(DbLookupStatus.TOMBSTONE, null, null);
		static final DbRowResult ERROR = new DbRowResult(DbLookupStatus.ERROR, null, null);
	}

	/** Tear-free immutable DB slot snapshot published atomically via volatile reference. */
	private record DbIndexSnapshot(
			long generation,
			String dbHeader,
			Set<String> singleLive,
			Set<String> singleTombstones,
			Set<String> singleBlocked,
			Set<String> courseLive,
			Set<String> courseTombstones,
			Set<String> courseLegacyLive,
			Set<String> courseLegacyTombstones) {

		static DbIndexSnapshot empty(long generation, String dbHeader) {
			return new DbIndexSnapshot(generation, dbHeader,
					Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
		}

		DbIndexSnapshot withSingleUpdate(long newGen, String newHeader, String slotKey,
				boolean addLive, boolean addTombstone, boolean addBlocked) {
			return new DbIndexSnapshot(
					newGen,
					newHeader,
					addLive ? setWith(singleLive, slotKey) : setWithout(singleLive, slotKey),
					addTombstone ? setWith(singleTombstones, slotKey) : setWithout(singleTombstones, slotKey),
					addBlocked ? setWith(singleBlocked, slotKey) : setWithout(singleBlocked, slotKey),
					courseLive,
					courseTombstones,
					courseLegacyLive,
					courseLegacyTombstones);
		}

		DbIndexSnapshot withCourseUpdate(long newGen, String newHeader, String fullKey,
				boolean addLive, boolean addTombstone) {
			return new DbIndexSnapshot(
					newGen,
					newHeader,
					singleLive,
					singleTombstones,
					singleBlocked,
					addLive ? setWith(courseLive, fullKey) : setWithout(courseLive, fullKey),
					addTombstone ? setWith(courseTombstones, fullKey) : setWithout(courseTombstones, fullKey),
					courseLegacyLive,
					courseLegacyTombstones);
		}

		DbIndexSnapshot withImportedBatch(long newGen, String newHeader,
				List<String> newSingleLive, List<String> newCourseLegacyLive) {
			Set<String> nextSingle = singleLive;
			if (!newSingleLive.isEmpty()) {
				Set<String> copy = new HashSet<>(singleLive);
				copy.addAll(newSingleLive);
				nextSingle = Set.copyOf(copy);
			}
			Set<String> nextCourseLegacy = courseLegacyLive;
			if (!newCourseLegacyLive.isEmpty()) {
				Set<String> copy = new HashSet<>(courseLegacyLive);
				copy.addAll(newCourseLegacyLive);
				nextCourseLegacy = Set.copyOf(copy);
			}
			return new DbIndexSnapshot(
					newGen,
					newHeader,
					nextSingle,
					singleTombstones,
					singleBlocked,
					courseLive,
					courseTombstones,
					nextCourseLegacy,
					courseLegacyTombstones);
		}
	}

	private static final class RuleIndex {
		volatile DbIndexSnapshot snapshot;
		boolean schemaInitialized;
		long generation;
		String lastKnownDbHeader;
	}

	private static final class LegacyDirIndex {
		final Path dir;
		final String dirName;
		final AtomicLong eventGen = new AtomicLong();
		boolean scanned;
		boolean dirExists;
		WatchKey watchKey;
		volatile Set<String> presentStems = Set.of();
		volatile ConcurrentHashMap<String, LegacyClassification> classifications = new ConcurrentHashMap<>();

		LegacyDirIndex(Path dir, String dirName) {
			this.dir = dir;
			this.dirName = dirName;
		}
	}

	private final Path profileDir;
	private final EnumMap<SecondaryScoringRule, Object> ruleLocks = new EnumMap<>(SecondaryScoringRule.class);
	private final EnumMap<SecondaryScoringRule, RuleIndex> ruleIndices = new EnumMap<>(SecondaryScoringRule.class);
	private final Object indexLock = new Object();
	private final Object watchLock = new Object();

	private final LegacyDirIndex stdLegacyDir;
	private final LegacyDirIndex lr2LegacyDir;

	private WatchService watchService;
	private WatchKey profileWatchKey;
	private boolean profileTreeWatch;
	private boolean watchInitialized;
	private boolean closed;

	private final AtomicLong legacyBrdHeaderReads = new AtomicLong();
	private final AtomicLong legacyDirScans = new AtomicLong();
	private final AtomicLong dbIndexLoads = new AtomicLong();

	ReplayStore(Path profileDir) {
		this.profileDir = Objects.requireNonNull(profileDir, "profileDir");
		for (SecondaryScoringRule rule : SecondaryScoringRule.values()) {
			ruleLocks.put(rule, new Object());
			ruleIndices.put(rule, new RuleIndex());
		}
		this.stdLegacyDir = new LegacyDirIndex(profileDir.resolve("replay"), "replay");
		this.lr2LegacyDir = new LegacyDirIndex(profileDir.resolve("replay_lr2"), "replay_lr2");
	}

	// =========================================================================
	// Key construction & filename filtering
	// =========================================================================

	static String singleSlotKey(String hash, boolean ln, int lnmode, int index) {
		String prefix = (ln && lnmode >= 0 && lnmode < LN_PREFIX.length) ? LN_PREFIX[lnmode] : "";
		return prefix + hash + (index > 0 ? "_" + index : "");
	}

	static CourseSlotKey courseSlotKey(String[] hashes, boolean ln, int lnmode, int index,
			CourseDataConstraint[] constraint) {
		String[] safeHashes = hashes != null ? Arrays.copyOf(hashes, hashes.length) : new String[0];
		String hashesJoined = String.join(",", safeHashes);
		int effectiveLnMode = ln ? lnmode : 0;

		StringBuilder constraintFull = new StringBuilder();
		StringBuilder constraintLegacy = new StringBuilder();
		if (constraint != null) {
			for (CourseDataConstraint c : constraint) {
				if (c == null) {
					continue;
				}
				if (constraintFull.length() > 0) {
					constraintFull.append(',');
				}
				constraintFull.append(c.name());
				if (c != CourseDataConstraint.CLASS
						&& c != CourseDataConstraint.MIRROR
						&& c != CourseDataConstraint.RANDOM) {
					constraintLegacy.append(String.format("%02d", c.ordinal() + 1));
				}
			}
		}

		StringBuilder legacyPrefixHashes = new StringBuilder();
		for (String h : safeHashes) {
			if (h != null) {
				legacyPrefixHashes.append(h.length() >= 10 ? h.substring(0, 10) : h);
			}
		}
		String lnPrefix = (ln && lnmode >= 0 && lnmode < LN_PREFIX.length) ? LN_PREFIX[lnmode] : "";
		String legacyStem = lnPrefix + legacyPrefixHashes
				+ (constraintLegacy.length() > 0 ? "_" + constraintLegacy : "")
				+ (index > 0 ? "_" + index : "");
		String fullKey = "v1|ln=" + (ln ? 1 : 0)
				+ "|lnmode=" + effectiveLnMode
				+ "|idx=" + index
				+ "|c=" + constraintFull
				+ "|h=" + hashesJoined;
		return new CourseSlotKey(fullKey, legacyStem, safeHashes, hashesJoined, ln, effectiveLnMode,
				constraintFull.toString(), index);
	}

	/** Strictly accepts canonical {@code .brd} replay filenames, rejecting backups, preserved files, and temps. */
	static boolean isCanonicalLegacyBrdName(String fileName) {
		if (fileName == null || !fileName.endsWith(".brd") || fileName.length() <= 4) {
			return false;
		}
		if (fileName.startsWith(".")) {
			return false;
		}
		String stem = fileName.substring(0, fileName.length() - 4);
		if (stem.contains(".preserved-") || stem.contains(".legacy-lr2-backup") || stem.endsWith(".tmp")) {
			return false;
		}
		return stem.indexOf('.') < 0;
	}

	private Path dbPath(SecondaryScoringRule rule) {
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		String fileName = effective == SecondaryScoringRule.LR2 ? "replay_lr2.db" : "replay.db";
		return profileDir.resolve(fileName);
	}

	// =========================================================================
	// Observability & lifecycle
	// =========================================================================

	public long legacyBrdHeaderReads() {
		return legacyBrdHeaderReads.get();
	}

	public long legacyDirScans() {
		return legacyDirScans.get();
	}

	public long dbIndexLoads() {
		return dbIndexLoads.get();
	}

	public int liveSlotCount(SecondaryScoringRule rule) {
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		ensureWatchersAndLegacyInitialized();
		pollWatchEvents();
		DbIndexSnapshot snap = loadDbSnapshot(effective);
		if (snap == null) {
			return 0;
		}
		return snap.singleLive().size() + snap.courseLive().size() + snap.courseLegacyLive().size();
	}

	public int tombstoneCount(SecondaryScoringRule rule) {
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		ensureWatchersAndLegacyInitialized();
		pollWatchEvents();
		DbIndexSnapshot snap = loadDbSnapshot(effective);
		if (snap == null) {
			return 0;
		}
		return snap.singleTombstones().size() + snap.courseTombstones().size() + snap.courseLegacyTombstones().size();
	}

	public int preservedRowCount(SecondaryScoringRule rule) {
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		Path db = dbPath(effective);
		if (!Files.exists(db) || !Files.isRegularFile(db)) {
			return 0;
		}
		try (Connection conn = openReadOnly(db)) {
			if (!tableExists(conn, "replay_preserved")) {
				return 0;
			}
			try (PreparedStatement stmt = conn.prepareStatement("SELECT COUNT(*) FROM replay_preserved");
					ResultSet rs = stmt.executeQuery()) {
				return rs.next() ? rs.getInt(1) : 0;
			}
		} catch (SQLException e) {
			Logger.getGlobal().log(Level.FINE, "Could not count preserved replay rows in " + db, e);
			return 0;
		}
	}

	/** Forces immediate re-sync of legacy directories, watchers, and DB slot indices. */
	public void refreshIndex() {
		synchronized (watchLock) {
			if (closed) {
				return;
			}
			if (watchInitialized) {
				rebuildWatchersAndLegacyLocked();
			}
		}
		synchronized (indexLock) {
			for (RuleIndex idx : ruleIndices.values()) {
				idx.snapshot = null;
			}
		}
	}

	/** Exercises the exact WatchService {@code OVERFLOW} recovery path deterministically in tests. */
	void simulateWatchOverflowForTest() {
		ensureWatchersAndLegacyInitialized();
		synchronized (watchLock) {
			if (closed) {
				return;
			}
			handleProfileOverflowLocked();
		}
	}

	@Override
	public void close() {
		synchronized (watchLock) {
			closed = true;
			cancelWatchKey(profileWatchKey);
			profileWatchKey = null;
			profileTreeWatch = false;
			cancelWatchKey(stdLegacyDir.watchKey);
			stdLegacyDir.watchKey = null;
			cancelWatchKey(lr2LegacyDir.watchKey);
			lr2LegacyDir.watchKey = null;
			WatchService ws = watchService;
			watchService = null;
			if (ws != null) {
				try {
					ws.close();
				} catch (IOException e) {
					Logger.getGlobal().log(Level.FINE, "Failed to close ReplayStore WatchService", e);
				}
			}
		}
	}

	// =========================================================================
	// Exists (hot-path O(1) tear-free snapshot, 0 stat() & 0 .brd reads when warm)
	// =========================================================================

	boolean existsSingle(String slotKey, SecondaryScoringRule rule) {
		if (slotKey == null || slotKey.isEmpty()) {
			return false;
		}
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		ensureWatchersAndLegacyInitialized();
		pollWatchEvents();
		DbIndexSnapshot snap = loadDbSnapshot(effective);
		if (snap == null) {
			// DB exists on disk but failed to read (or non-regular file): NEVER fall back to legacy .brd!
			return false;
		}
		if (snap.singleTombstones().contains(slotKey) || snap.singleBlocked().contains(slotKey)) {
			return false;
		}
		if (snap.singleLive().contains(slotKey)) {
			return true;
		}
		if (effective == SecondaryScoringRule.LR2) {
			if (lr2LegacyDir.presentStems.contains(slotKey)) {
				return classifyLegacyStem(lr2LegacyDir, slotKey) == LegacyClass.LR2;
			}
			if (stdLegacyDir.presentStems.contains(slotKey)) {
				return classifyLegacyStem(stdLegacyDir, slotKey) == LegacyClass.LR2;
			}
			return false;
		}
		if (!stdLegacyDir.presentStems.contains(slotKey)) {
			return false;
		}
		return classifyLegacyStem(stdLegacyDir, slotKey) != LegacyClass.LR2;
	}

	boolean existsCourse(CourseSlotKey key) {
		if (key == null) {
			return false;
		}
		ensureWatchersAndLegacyInitialized();
		pollWatchEvents();
		DbIndexSnapshot snap = loadDbSnapshot(SecondaryScoringRule.BEATORAJA);
		if (snap == null) {
			// DB exists on disk but failed to read: NEVER fall back to legacy .brd!
			return false;
		}
		if (snap.courseTombstones().contains(key.fullKey())) {
			return false;
		}
		if (snap.courseLive().contains(key.fullKey())) {
			return true;
		}
		if (snap.courseLegacyTombstones().contains(key.legacyStem())) {
			return false;
		}
		if (snap.courseLegacyLive().contains(key.legacyStem())) {
			return true;
		}
		return stdLegacyDir.presentStems.contains(key.legacyStem());
	}

	// =========================================================================
	// Inspect & Read (strictly read-only, zero DB creation)
	// =========================================================================

	ReplayLoadResult<ReplayData> inspectSingle(String slotKey, String expectedSha256, SecondaryScoringRule rule) {
		if (slotKey == null || slotKey.isEmpty()) {
			return ReplayLoadResult.missing();
		}
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		DbRowResult dbRow = readDbRowReadOnly(effective, ENTRY_KIND_SINGLE, slotKey);
		if (dbRow.status() == DbLookupStatus.ERROR) {
			return ReplayLoadResult.invalid();
		}
		if (dbRow.status() == DbLookupStatus.TOMBSTONE) {
			return ReplayLoadResult.missing();
		}
		if (dbRow.status() == DbLookupStatus.LIVE) {
			return validateSinglePayload(dbRow.payload(), effective, expectedSha256,
					dbPath(effective) + "#" + slotKey, true);
		}
		// Transparent zero-touch legacy .brd fallback.
		Path legacyPath = stdLegacyDir.dir.resolve(slotKey + ".brd");
		if (effective == SecondaryScoringRule.LR2) {
			Path lr2Path = lr2LegacyDir.dir.resolve(slotKey + ".brd");
			if (Files.isRegularFile(lr2Path)) {
				byte[] raw = readAllBytesQuietly(lr2Path);
				return validateSinglePayload(raw, SecondaryScoringRule.LR2, expectedSha256, lr2Path.toString(), false);
			}
			if (Files.isRegularFile(legacyPath)) {
				byte[] raw = readAllBytesQuietly(legacyPath);
				ReplayData parsed = raw != null ? readReplayBytes(raw, ReplayData.class, legacyPath.toString()) : null;
				if (!isLr2Owned(parsed)) {
					return ReplayLoadResult.missing();
				}
				return validateSingleObject(parsed, SecondaryScoringRule.LR2, expectedSha256, legacyPath.toString(), false);
			}
			return ReplayLoadResult.missing();
		}
		if (!Files.isRegularFile(legacyPath)) {
			return ReplayLoadResult.missing();
		}
		byte[] raw = readAllBytesQuietly(legacyPath);
		ReplayData parsed = raw != null ? readReplayBytes(raw, ReplayData.class, legacyPath.toString()) : null;
		if (isLr2Owned(parsed)) {
			return ReplayLoadResult.missing();
		}
		return validateSingleObject(parsed, SecondaryScoringRule.BEATORAJA, expectedSha256, legacyPath.toString(), false);
	}

	ReplayLoadResult<ReplayData[]> inspectCourse(CourseSlotKey key) {
		if (key == null || key.expectedHashes().length == 0) {
			return ReplayLoadResult.invalid();
		}
		DbRowResult courseRow = readDbRowReadOnly(SecondaryScoringRule.BEATORAJA, ENTRY_KIND_COURSE, key.fullKey());
		if (courseRow.status() == DbLookupStatus.ERROR) {
			return ReplayLoadResult.invalid();
		}
		if (courseRow.status() == DbLookupStatus.TOMBSTONE) {
			return ReplayLoadResult.missing();
		}
		if (courseRow.status() == DbLookupStatus.LIVE) {
			return validateCoursePayload(courseRow.payload(), key.expectedHashes(),
					dbPath(SecondaryScoringRule.BEATORAJA) + "#" + key.fullKey());
		}
		DbRowResult legacyDbRow = readDbRowReadOnly(SecondaryScoringRule.BEATORAJA, ENTRY_KIND_COURSE_LEGACY, key.legacyStem());
		if (legacyDbRow.status() == DbLookupStatus.ERROR) {
			return ReplayLoadResult.invalid();
		}
		if (legacyDbRow.status() == DbLookupStatus.TOMBSTONE) {
			return ReplayLoadResult.missing();
		}
		if (legacyDbRow.status() == DbLookupStatus.LIVE) {
			return validateCoursePayload(legacyDbRow.payload(), key.expectedHashes(),
					dbPath(SecondaryScoringRule.BEATORAJA) + "#legacy:" + key.legacyStem());
		}
		Path legacyPath = stdLegacyDir.dir.resolve(key.legacyStem() + ".brd");
		if (!Files.isRegularFile(legacyPath)) {
			return ReplayLoadResult.missing();
		}
		return validateCoursePayload(readAllBytesQuietly(legacyPath), key.expectedHashes(), legacyPath.toString());
	}

	ReplayData[] readCourse(CourseSlotKey key) {
		if (key == null || key.expectedHashes().length == 0) {
			return null;
		}
		ReplayLoadResult<ReplayData[]> res = inspectCourse(key);
		return res.status() == ReplayLoadStatus.OK ? res.data() : null;
	}

	// =========================================================================
	// Write (atomic DB transaction + replay_preserved archiving; zero legacy .brd mutation)
	// =========================================================================

	boolean writeSingle(ReplayData rd, String slotKey, String expectedSha256, int slotIndex, SecondaryScoringRule rule) {
		if (PreviewGuard.blocks("replay write") || rd == null || slotKey == null || slotKey.isEmpty()) {
			return false;
		}
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		final String storedRuleId = (rd.primaryScoringRuleId != null && !rd.primaryScoringRuleId.isBlank())
				? rd.primaryScoringRuleId : SecondaryScoringRule.BEATORAJA.id();
		final byte[] payload;
		final String digest;
		try {
			rd.shrink();
			payload = compressJson(rd);
			digest = sha256Hex(payload);
		} catch (IOException | RuntimeException e) {
			Logger.getGlobal().log(Level.WARNING, "Failed to serialize single replay " + slotKey, e);
			return false;
		}
		long now = System.currentTimeMillis();
		Path db = dbPath(effective);

		synchronized (ruleLocks.get(effective)) {
			try {
				ensureParentDir(db);
				try (Connection conn = openWritable(db, effective)) {
					conn.setAutoCommit(false);
					try {
						archiveInvalidExistingSingle(conn, slotKey, expectedSha256, effective, now);
						try (PreparedStatement upsert = conn.prepareStatement("""
								INSERT OR REPLACE INTO replay_entry
								(entry_kind, slot_key, kind, rule_id, deleted, format, payload, blob_sha256, updated_at,
								 course_hashes, course_ln, course_lnmode, course_constraints, slot_index)
								VALUES (?, ?, 0, ?, 0, 1, ?, ?, ?, NULL, NULL, NULL, NULL, ?)
								""")) {
							upsert.setString(1, ENTRY_KIND_SINGLE);
							upsert.setString(2, slotKey);
							upsert.setString(3, storedRuleId);
							upsert.setBytes(4, payload);
							upsert.setString(5, digest);
							upsert.setLong(6, now);
							upsert.setInt(7, slotIndex);
							upsert.executeUpdate();
						}
						conn.commit();
					} catch (SQLException | RuntimeException e) {
						rollbackQuietly(conn, e);
						throw e;
					}
				}
				String newHeader = PlayDataAccessor.readRollbackHeaderStamp(db);
				boolean liveForRule = (effective != SecondaryScoringRule.LR2
						|| SecondaryScoringRule.LR2.id().equals(storedRuleId));
				boolean blockedForRule = !liveForRule;
				synchronized (indexLock) {
					RuleIndex idx = ruleIndices.get(effective);
					idx.generation++;
					idx.lastKnownDbHeader = newHeader;
					DbIndexSnapshot cur = idx.snapshot;
					if (cur != null) {
						idx.snapshot = cur.withSingleUpdate(idx.generation, newHeader, slotKey,
								liveForRule, false, blockedForRule);
					}
				}
				return true;
			} catch (SQLException | IOException | RuntimeException e) {
				Logger.getGlobal().log(Level.WARNING, "Failed to write single replay " + slotKey + " to " + db, e);
				return false;
			}
		}
	}

	boolean writeCourse(ReplayData[] rd, CourseSlotKey key) {
		if (PreviewGuard.blocks("replay write") || rd == null || key == null) {
			return false;
		}
		final byte[] payload;
		final String digest;
		try {
			Stream.of(rd).filter(Objects::nonNull).forEach(ReplayData::shrink);
			payload = compressJson(rd);
			digest = sha256Hex(payload);
		} catch (IOException | RuntimeException e) {
			Logger.getGlobal().log(Level.WARNING, "Failed to serialize course replay " + key.fullKey(), e);
			return false;
		}
		long now = System.currentTimeMillis();
		SecondaryScoringRule effective = SecondaryScoringRule.BEATORAJA;
		Path db = dbPath(effective);

		synchronized (ruleLocks.get(effective)) {
			try {
				ensureParentDir(db);
				try (Connection conn = openWritable(db, effective)) {
					conn.setAutoCommit(false);
					try {
						archiveInvalidExistingCourse(conn, key, now);
						try (PreparedStatement upsert = conn.prepareStatement("""
								INSERT OR REPLACE INTO replay_entry
								(entry_kind, slot_key, kind, rule_id, deleted, format, payload, blob_sha256, updated_at,
								 course_hashes, course_ln, course_lnmode, course_constraints, slot_index)
								VALUES (?, ?, 1, ?, 0, 1, ?, ?, ?, ?, ?, ?, ?, ?)
								""")) {
							upsert.setString(1, ENTRY_KIND_COURSE);
							upsert.setString(2, key.fullKey());
							upsert.setString(3, effective.id());
							upsert.setBytes(4, payload);
							upsert.setString(5, digest);
							upsert.setLong(6, now);
							upsert.setString(7, key.hashesJoined());
							upsert.setInt(8, key.ln() ? 1 : 0);
							upsert.setInt(9, key.lnmode());
							upsert.setString(10, key.constraintsSerialized());
							upsert.setInt(11, key.slotIndex());
							upsert.executeUpdate();
						}
						conn.commit();
					} catch (SQLException | RuntimeException e) {
						rollbackQuietly(conn, e);
						throw e;
					}
				}
				String newHeader = PlayDataAccessor.readRollbackHeaderStamp(db);
				synchronized (indexLock) {
					RuleIndex idx = ruleIndices.get(effective);
					idx.generation++;
					idx.lastKnownDbHeader = newHeader;
					DbIndexSnapshot cur = idx.snapshot;
					if (cur != null) {
						idx.snapshot = cur.withCourseUpdate(idx.generation, newHeader, key.fullKey(), true, false);
					}
				}
				return true;
			} catch (SQLException | IOException | RuntimeException e) {
				Logger.getGlobal().log(Level.WARNING, "Failed to write course replay " + key.fullKey() + " to " + db, e);
				return false;
			}
		}
	}

	// =========================================================================
	// Delete (tombstone when legacy .brd exists, row delete otherwise; NEVER deletes legacy .brd)
	// =========================================================================

	void deleteSingle(String slotKey, int slotIndex, SecondaryScoringRule rule) {
		if (PreviewGuard.blocks("replay write") || slotKey == null || slotKey.isEmpty()) {
			return;
		}
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		Path db = dbPath(effective);

		synchronized (ruleLocks.get(effective)) {
			// Check existing DB row strictly read-only first so we never create DB on no-op delete.
			DbRowResult existingRow = readDbRowReadOnly(effective, ENTRY_KIND_SINGLE, slotKey);
			if (existingRow.status() == DbLookupStatus.ERROR) {
				return;
			}
			boolean hasLiveDbRow = existingRow.status() == DbLookupStatus.LIVE;
			if (hasLiveDbRow) {
				ReplayData parsed = existingRow.payload() != null
						? readReplayBytes(existingRow.payload(), ReplayData.class, db + "#" + slotKey) : null;
				if (!isOwnedByRule(parsed, effective)) {
					// Never silently delete a foreign, unsupported, or unreadable DB row.
					return;
				}
			}

			// Inspect legacy .brd ownership on disk (zero-touch, read-only).
			Path stdPath = stdLegacyDir.dir.resolve(slotKey + ".brd");
			Path lr2Path = lr2LegacyDir.dir.resolve(slotKey + ".brd");
			boolean hasOwnedLegacy;
			if (effective == SecondaryScoringRule.LR2) {
				if (Files.isRegularFile(lr2Path)) {
					if (!isLr2Stamped(lr2Path)) {
						// Never silently suppress/delete a misplaced foreign/unsupported/unreadable file in replay_lr2/.
						if (!hasLiveDbRow) {
							return;
						}
						hasOwnedLegacy = false;
					} else {
						hasOwnedLegacy = true;
					}
				} else {
					hasOwnedLegacy = isLr2Stamped(stdPath);
				}
			} else {
				hasOwnedLegacy = Files.isRegularFile(stdPath)
						&& isBeatorajaOwned(readReplayFile(stdPath, ReplayData.class));
			}

			if (!hasLiveDbRow && !hasOwnedLegacy) {
				return;
			}

			boolean writeTombstone = hasOwnedLegacy
					|| (effective == SecondaryScoringRule.LR2 && (Files.isRegularFile(lr2Path) || isLr2Stamped(stdPath)))
					|| (effective == SecondaryScoringRule.BEATORAJA && Files.isRegularFile(stdPath));
			long now = System.currentTimeMillis();
			try {
				ensureParentDir(db);
				try (Connection conn = openWritable(db, effective)) {
					conn.setAutoCommit(false);
					try {
						if (writeTombstone) {
							try (PreparedStatement stmt = conn.prepareStatement("""
									INSERT OR REPLACE INTO replay_entry
									(entry_kind, slot_key, kind, rule_id, deleted, format, payload, blob_sha256, updated_at,
									 course_hashes, course_ln, course_lnmode, course_constraints, slot_index)
									VALUES (?, ?, 0, ?, 1, 1, NULL, NULL, ?, NULL, NULL, NULL, NULL, ?)
									""")) {
								stmt.setString(1, ENTRY_KIND_SINGLE);
								stmt.setString(2, slotKey);
								stmt.setString(3, effective.id());
								stmt.setLong(4, now);
								stmt.setInt(5, slotIndex);
								stmt.executeUpdate();
							}
						} else {
							try (PreparedStatement stmt = conn.prepareStatement(
									"DELETE FROM replay_entry WHERE entry_kind = ? AND slot_key = ?")) {
								stmt.setString(1, ENTRY_KIND_SINGLE);
								stmt.setString(2, slotKey);
								stmt.executeUpdate();
							}
						}
						conn.commit();
					} catch (SQLException | RuntimeException e) {
						rollbackQuietly(conn, e);
						throw e;
					}
				}
				String newHeader = PlayDataAccessor.readRollbackHeaderStamp(db);
				synchronized (indexLock) {
					RuleIndex idx = ruleIndices.get(effective);
					idx.generation++;
					idx.lastKnownDbHeader = newHeader;
					DbIndexSnapshot cur = idx.snapshot;
					if (cur != null) {
						idx.snapshot = cur.withSingleUpdate(idx.generation, newHeader, slotKey, false, writeTombstone, false);
					}
				}
			} catch (SQLException | IOException | RuntimeException e) {
				Logger.getGlobal().log(Level.WARNING, "Failed to delete single replay " + slotKey + " in " + db, e);
			}
		}
	}

	void deleteCourse(CourseSlotKey key) {
		if (PreviewGuard.blocks("replay write") || key == null) {
			return;
		}
		SecondaryScoringRule effective = SecondaryScoringRule.BEATORAJA;
		Path db = dbPath(effective);

		synchronized (ruleLocks.get(effective)) {
			DbRowResult existingCourse = readDbRowReadOnly(effective, ENTRY_KIND_COURSE, key.fullKey());
			if (existingCourse.status() == DbLookupStatus.ERROR) {
				return;
			}
			DbRowResult existingLegacyDb = readDbRowReadOnly(effective, ENTRY_KIND_COURSE_LEGACY, key.legacyStem());
			if (existingLegacyDb.status() == DbLookupStatus.ERROR) {
				return;
			}
			boolean hasLiveCourse = existingCourse.status() == DbLookupStatus.LIVE;
			if (hasLiveCourse) {
				ReplayData[] parsed = existingCourse.payload() != null
						? readReplayBytes(existingCourse.payload(), ReplayData[].class, db + "#" + key.fullKey()) : null;
				if (!isOwnedCourse(parsed)) {
					return;
				}
			}
			boolean hasLegacyDb = existingLegacyDb.status() == DbLookupStatus.LIVE;
			Path legacyPath = stdLegacyDir.dir.resolve(key.legacyStem() + ".brd");
			boolean hasLegacyFile = Files.isRegularFile(legacyPath);
			boolean hasOwnedLegacyFile = hasLegacyFile && isOwnedCourse(readReplayFile(legacyPath, ReplayData[].class));
			boolean hasOwnedLegacyDb = hasLegacyDb
					&& existingLegacyDb.payload() != null
					&& isOwnedCourse(readReplayBytes(existingLegacyDb.payload(), ReplayData[].class,
							db + "#legacy:" + key.legacyStem()));

			if (!hasLiveCourse && !hasOwnedLegacyDb && !hasOwnedLegacyFile) {
				return;
			}

			boolean writeTombstone = hasLegacyDb || hasLegacyFile;
			long now = System.currentTimeMillis();
			try {
				ensureParentDir(db);
				try (Connection conn = openWritable(db, effective)) {
					conn.setAutoCommit(false);
					try {
						if (writeTombstone) {
							try (PreparedStatement stmt = conn.prepareStatement("""
									INSERT OR REPLACE INTO replay_entry
									(entry_kind, slot_key, kind, rule_id, deleted, format, payload, blob_sha256, updated_at,
									 course_hashes, course_ln, course_lnmode, course_constraints, slot_index)
									VALUES (?, ?, 1, ?, 1, 1, NULL, NULL, ?, ?, ?, ?, ?, ?)
									""")) {
								stmt.setString(1, ENTRY_KIND_COURSE);
								stmt.setString(2, key.fullKey());
								stmt.setString(3, effective.id());
								stmt.setLong(4, now);
								stmt.setString(5, key.hashesJoined());
								stmt.setInt(6, key.ln() ? 1 : 0);
								stmt.setInt(7, key.lnmode());
								stmt.setString(8, key.constraintsSerialized());
								stmt.setInt(9, key.slotIndex());
								stmt.executeUpdate();
							}
						} else {
							try (PreparedStatement stmt = conn.prepareStatement(
									"DELETE FROM replay_entry WHERE entry_kind = ? AND slot_key = ?")) {
								stmt.setString(1, ENTRY_KIND_COURSE);
								stmt.setString(2, key.fullKey());
								stmt.executeUpdate();
							}
						}
						conn.commit();
					} catch (SQLException | RuntimeException e) {
						rollbackQuietly(conn, e);
						throw e;
					}
				}
				String newHeader = PlayDataAccessor.readRollbackHeaderStamp(db);
				synchronized (indexLock) {
					RuleIndex idx = ruleIndices.get(effective);
					idx.generation++;
					idx.lastKnownDbHeader = newHeader;
					DbIndexSnapshot cur = idx.snapshot;
					if (cur != null) {
						idx.snapshot = cur.withCourseUpdate(idx.generation, newHeader, key.fullKey(), false, writeTombstone);
					}
				}
			} catch (SQLException | IOException | RuntimeException e) {
				Logger.getGlobal().log(Level.WARNING, "Failed to delete course replay " + key.fullKey() + " in " + db, e);
			}
		}
	}

	// =========================================================================
	// Export (strictly read-only DB access + anti-clobber atomic write)
	// =========================================================================

	boolean exportSingle(String slotKey, String expectedSha256, SecondaryScoringRule rule,
			Path outputPath, boolean overwrite) {
		if (slotKey == null || slotKey.isEmpty() || outputPath == null) {
			return false;
		}
		if (!overwrite && Files.exists(outputPath)) {
			return false;
		}
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		DbRowResult dbRow = readDbRowReadOnly(effective, ENTRY_KIND_SINGLE, slotKey);
		if (dbRow.status() == DbLookupStatus.ERROR || dbRow.status() == DbLookupStatus.TOMBSTONE) {
			return false;
		}
		byte[] bytes = null;
		String sourceDesc = null;
		boolean fromDb = false;
		if (dbRow.status() == DbLookupStatus.LIVE) {
			bytes = dbRow.payload();
			sourceDesc = dbPath(effective) + "#" + slotKey;
			fromDb = true;
		} else {
			Path legacyPath = stdLegacyDir.dir.resolve(slotKey + ".brd");
			if (effective == SecondaryScoringRule.LR2) {
				Path lr2Path = lr2LegacyDir.dir.resolve(slotKey + ".brd");
				if (Files.isRegularFile(lr2Path)) {
					bytes = readAllBytesQuietly(lr2Path);
					sourceDesc = lr2Path.toString();
				} else if (Files.isRegularFile(legacyPath)) {
					bytes = readAllBytesQuietly(legacyPath);
					ReplayData parsed = bytes != null ? readReplayBytes(bytes, ReplayData.class, legacyPath.toString()) : null;
					if (!isLr2Owned(parsed)) {
						return false;
					}
					sourceDesc = legacyPath.toString();
				} else {
					return false;
				}
			} else {
				if (!Files.isRegularFile(legacyPath)) {
					return false;
				}
				bytes = readAllBytesQuietly(legacyPath);
				ReplayData parsed = bytes != null ? readReplayBytes(bytes, ReplayData.class, legacyPath.toString()) : null;
				if (isLr2Owned(parsed)) {
					return false;
				}
				sourceDesc = legacyPath.toString();
			}
		}
		if (bytes == null) {
			return false;
		}
		ReplayLoadResult<ReplayData> validated = validateSinglePayload(bytes, effective, expectedSha256, sourceDesc, fromDb);
		if (validated.status() != ReplayLoadStatus.OK) {
			return false;
		}
		return writeBytesAtomically(outputPath, bytes, overwrite);
	}

	boolean exportCourse(CourseSlotKey key, Path outputPath, boolean overwrite) {
		if (key == null || key.expectedHashes().length == 0 || outputPath == null) {
			return false;
		}
		if (!overwrite && Files.exists(outputPath)) {
			return false;
		}
		DbRowResult courseRow = readDbRowReadOnly(SecondaryScoringRule.BEATORAJA, ENTRY_KIND_COURSE, key.fullKey());
		if (courseRow.status() == DbLookupStatus.ERROR || courseRow.status() == DbLookupStatus.TOMBSTONE) {
			return false;
		}
		byte[] bytes = null;
		String sourceDesc = null;
		if (courseRow.status() == DbLookupStatus.LIVE) {
			bytes = courseRow.payload();
			sourceDesc = dbPath(SecondaryScoringRule.BEATORAJA) + "#" + key.fullKey();
		} else {
			DbRowResult legacyDbRow = readDbRowReadOnly(SecondaryScoringRule.BEATORAJA, ENTRY_KIND_COURSE_LEGACY, key.legacyStem());
			if (legacyDbRow.status() == DbLookupStatus.ERROR || legacyDbRow.status() == DbLookupStatus.TOMBSTONE) {
				return false;
			}
			if (legacyDbRow.status() == DbLookupStatus.LIVE) {
				bytes = legacyDbRow.payload();
				sourceDesc = dbPath(SecondaryScoringRule.BEATORAJA) + "#legacy:" + key.legacyStem();
			} else {
				Path legacyPath = stdLegacyDir.dir.resolve(key.legacyStem() + ".brd");
				if (!Files.isRegularFile(legacyPath)) {
					return false;
				}
				bytes = readAllBytesQuietly(legacyPath);
				sourceDesc = legacyPath.toString();
			}
		}
		if (bytes == null) {
			return false;
		}
		ReplayLoadResult<ReplayData[]> validated = validateCoursePayload(bytes, key.expectedHashes(), sourceDesc);
		if (validated.status() != ReplayLoadStatus.OK) {
			return false;
		}
		return writeBytesAtomically(outputPath, bytes, overwrite);
	}

	// =========================================================================
	// Non-destructive Batched Legacy Import (disk scan outside lock, DB commit serialized)
	// =========================================================================

	public ImportReport importLegacyReplays(SecondaryScoringRule rule) {
		if (PreviewGuard.blocks("replay write")) {
			return new ImportReport(0, 0, 0, 0);
		}
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		Path db = dbPath(effective);

		record ImportCandidate(String entryKind, String slotKey, int kind, byte[] payload, String sha256, Integer slotIndex) {}

		// 1) Read-only deterministic candidate scan & validation OUTSIDE ruleLocks so concurrent single
		//    writes/deletes can overlap disk scanning while DB+index commit remains strictly serialized.
		Map<String, Path> candidatePaths = new LinkedHashMap<>();
		if (effective == SecondaryScoringRule.LR2) {
			collectSortedCanonicalBrds(lr2LegacyDir.dir, candidatePaths, true);
			collectSortedCanonicalBrds(stdLegacyDir.dir, candidatePaths, false);
		} else {
			collectSortedCanonicalBrds(stdLegacyDir.dir, candidatePaths, true);
		}

		int skippedForeignOrInvalid = 0;
		List<ImportCandidate> validCandidates = new ArrayList<>();
		for (Map.Entry<String, Path> entry : candidatePaths.entrySet()) {
			String stem = entry.getKey();
			Path file = entry.getValue();
			byte[] rawBytes = readAllBytesQuietly(file);
			if (rawBytes == null || rawBytes.length == 0) {
				skippedForeignOrInvalid++;
				continue;
			}
			String jsonText = decompressToString(rawBytes, file.toString());
			if (jsonText == null) {
				skippedForeignOrInvalid++;
				continue;
			}
			String trimmed = jsonText.trim();
			if (trimmed.isEmpty()) {
				skippedForeignOrInvalid++;
				continue;
			}
			boolean isArray = trimmed.startsWith("[");
			if (effective == SecondaryScoringRule.LR2) {
				if (isArray) {
					skippedForeignOrInvalid++;
					continue;
				}
				ReplayData rd = parseJson(trimmed, ReplayData.class, file.toString());
				if (!isLr2Owned(rd)
						|| PrimaryScoringSelection.unsupportedReplayRule(rd) != null
						|| !isValidReplay(rd, file.toString())) {
					skippedForeignOrInvalid++;
					continue;
				}
				Integer parsedSlot = validateSingleStemAndSlot(stem, rd);
				if (parsedSlot != null && parsedSlot < 0) {
					skippedForeignOrInvalid++;
					continue;
				}
				validCandidates.add(new ImportCandidate(ENTRY_KIND_SINGLE, stem, 0, rawBytes, sha256Hex(rawBytes), parsedSlot));
			} else {
				if (isArray) {
					ReplayData[] arr = parseJson(trimmed, ReplayData[].class, file.toString());
					if (arr == null || arr.length == 0 || !isValidOwnedCourse(arr, file.toString())) {
						skippedForeignOrInvalid++;
						continue;
					}
					validCandidates.add(new ImportCandidate(ENTRY_KIND_COURSE_LEGACY, stem, 1, rawBytes, sha256Hex(rawBytes), null));
				} else {
					ReplayData rd = parseJson(trimmed, ReplayData.class, file.toString());
					if (!isBeatorajaOwned(rd)
							|| PrimaryScoringSelection.unsupportedReplayRule(rd) != null
							|| !isValidReplay(rd, file.toString())) {
						skippedForeignOrInvalid++;
						continue;
					}
					Integer parsedSlot = validateSingleStemAndSlot(stem, rd);
					if (parsedSlot != null && parsedSlot < 0) {
						skippedForeignOrInvalid++;
						continue;
					}
					validCandidates.add(new ImportCandidate(ENTRY_KIND_SINGLE, stem, 0, rawBytes, sha256Hex(rawBytes), parsedSlot));
				}
			}
		}

		if (validCandidates.isEmpty()) {
			return new ImportReport(0, 0, 0, skippedForeignOrInvalid);
		}

		// 2) Serialize DB check + insert + commit + atomic DbIndexSnapshot update under ruleLocks.
		synchronized (ruleLocks.get(effective)) {
			int imported = 0;
			int skippedExisting = 0;
			int skippedTombstoned = 0;
			List<String> committedSingles = new ArrayList<>();
			List<String> committedLegacyCourses = new ArrayList<>();
			long now = System.currentTimeMillis();

			try {
				ensureParentDir(db);
				try (Connection conn = openWritable(db, effective)) {
					conn.setAutoCommit(false);
					try {
						Map<String, Integer> existingDeletedByKey = new HashMap<>();
						try (PreparedStatement sel = conn.prepareStatement(
								"SELECT entry_kind, slot_key, deleted FROM replay_entry");
								ResultSet rs = sel.executeQuery()) {
							while (rs.next()) {
								existingDeletedByKey.put(rs.getString(1) + "\0" + rs.getString(2), rs.getInt(3));
							}
						}
						try (PreparedStatement insert = conn.prepareStatement("""
								INSERT INTO replay_entry
								(entry_kind, slot_key, kind, rule_id, deleted, format, payload, blob_sha256, updated_at,
								 course_hashes, course_ln, course_lnmode, course_constraints, slot_index)
								VALUES (?, ?, ?, ?, 0, 1, ?, ?, ?, NULL, NULL, NULL, NULL, ?)
								""")) {
							for (ImportCandidate cand : validCandidates) {
								Integer existingDeleted = existingDeletedByKey.get(cand.entryKind() + "\0" + cand.slotKey());
								if (existingDeleted != null) {
									if (existingDeleted != 0) {
										skippedTombstoned++;
									} else {
										skippedExisting++;
									}
									continue;
								}
								insert.setString(1, cand.entryKind());
								insert.setString(2, cand.slotKey());
								insert.setInt(3, cand.kind());
								insert.setString(4, effective.id());
								insert.setBytes(5, cand.payload());
								insert.setString(6, cand.sha256());
								insert.setLong(7, now);
								if (cand.slotIndex() != null) {
									insert.setInt(8, cand.slotIndex());
								} else {
									insert.setNull(8, Types.INTEGER);
								}
								insert.executeUpdate();
								existingDeletedByKey.put(cand.entryKind() + "\0" + cand.slotKey(), 0);
								if (ENTRY_KIND_SINGLE.equals(cand.entryKind())) {
									committedSingles.add(cand.slotKey());
								} else if (ENTRY_KIND_COURSE_LEGACY.equals(cand.entryKind())) {
									committedLegacyCourses.add(cand.slotKey());
								}
								imported++;
							}
						}
						conn.commit();
					} catch (SQLException | RuntimeException e) {
						rollbackQuietly(conn, e);
						throw e;
					}
				}
				String newHeader = PlayDataAccessor.readRollbackHeaderStamp(db);
				synchronized (indexLock) {
					RuleIndex idx = ruleIndices.get(effective);
					idx.generation++;
					idx.lastKnownDbHeader = newHeader;
					DbIndexSnapshot cur = idx.snapshot;
					if (cur != null) {
						idx.snapshot = cur.withImportedBatch(idx.generation, newHeader,
								committedSingles, committedLegacyCourses);
					}
				}
				return new ImportReport(imported, skippedExisting, skippedTombstoned, skippedForeignOrInvalid);
			} catch (SQLException | IOException | RuntimeException e) {
				Logger.getGlobal().log(Level.WARNING, "Failed to import legacy replays into " + db, e);
				return new ImportReport(0, skippedExisting, skippedTombstoned, skippedForeignOrInvalid);
			}
		}
	}

	/**
	 * For canonical single-song stems matching {@code [C|H]<64-hex>[_<slot>]}, verifies non-blank {@code rd.sha256}
	 * matches the stem hash and returns the parsed slot index (default {@code 0}). Returns {@code -1} on SHA mismatch
	 * or invalid slot index, and {@code null} for non-64-hex custom stems.
	 */
	private static Integer validateSingleStemAndSlot(String stem, ReplayData rd) {
		Matcher m = SINGLE_STEM_PATTERN.matcher(stem);
		if (!m.matches()) {
			return null;
		}
		String stemSha = m.group(1);
		if (rd.sha256 != null && !rd.sha256.isBlank() && !stemSha.equalsIgnoreCase(rd.sha256)) {
			return -1;
		}
		String idxGroup = m.group(2);
		if (idxGroup == null) {
			return 0;
		}
		try {
			int parsed = Integer.parseInt(idxGroup);
			return parsed >= 0 ? parsed : -1;
		} catch (NumberFormatException e) {
			return -1;
		}
	}

	private static void collectSortedCanonicalBrds(Path dir, Map<String, Path> out, boolean overwriteExisting) {
		if (!Files.isDirectory(dir)) {
			return;
		}
		List<String> names = new ArrayList<>();
		try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.brd")) {
			for (Path p : stream) {
				if (!Files.isRegularFile(p)) {
					continue;
				}
				String name = p.getFileName().toString();
				if (isCanonicalLegacyBrdName(name)) {
					names.add(name);
				}
			}
		} catch (IOException e) {
			Logger.getGlobal().log(Level.FINE, "Failed to scan legacy replay dir " + dir, e);
			return;
		}
		names.sort(Comparator.naturalOrder());
		for (String name : names) {
			String stem = name.substring(0, name.length() - 4);
			Path full = dir.resolve(name);
			if (overwriteExisting) {
				out.put(stem, full);
			} else {
				out.putIfAbsent(stem, full);
			}
		}
	}

	// =========================================================================
	// Tear-free DB index snapshot loading & read-only row lookup
	// =========================================================================

	/**
	 * Returns a non-null immutable {@link DbIndexSnapshot}, retrying cleanly if a concurrent writer bumped
	 * {@code generation} before publication. Returns {@code null} ONLY on genuine DB read error or non-regular file.
	 */
	private DbIndexSnapshot loadDbSnapshot(SecondaryScoringRule effective) {
		RuleIndex idx = ruleIndices.get(effective);
		for (;;) {
			DbIndexSnapshot existing = idx.snapshot;
			if (existing != null) {
				return existing;
			}
			final long startGen;
			synchronized (indexLock) {
				existing = idx.snapshot;
				if (existing != null) {
					return existing;
				}
				startGen = idx.generation;
			}

			Path db = dbPath(effective);
			if (!Files.exists(db)) {
				synchronized (indexLock) {
					if (idx.snapshot != null) {
						return idx.snapshot;
					}
					if (idx.generation == startGen) {
						DbIndexSnapshot empty = DbIndexSnapshot.empty(startGen, "absent");
						idx.lastKnownDbHeader = "absent";
						idx.snapshot = empty;
						return empty;
					}
				}
				continue;
			}
			if (!Files.isRegularFile(db)) {
				Logger.getGlobal().log(Level.WARNING, "Replay DB path is not a regular file: " + db);
				return null;
			}

			Set<String> singleLive = new HashSet<>();
			Set<String> singleTombstones = new HashSet<>();
			Set<String> singleBlocked = new HashSet<>();
			Set<String> courseLive = new HashSet<>();
			Set<String> courseTombstones = new HashSet<>();
			Set<String> courseLegacyLive = new HashSet<>();
			Set<String> courseLegacyTombstones = new HashSet<>();

			String headerBefore = PlayDataAccessor.readRollbackHeaderStamp(db);
			try (Connection conn = openReadOnly(db)) {
				dbIndexLoads.incrementAndGet();
				if (tableExists(conn, "replay_entry")) {
					try (PreparedStatement stmt = conn.prepareStatement(
							"SELECT entry_kind, slot_key, rule_id, deleted FROM replay_entry");
							ResultSet rs = stmt.executeQuery()) {
						while (rs.next()) {
							String entryKind = rs.getString(1);
							String slotKey = rs.getString(2);
							String ruleId = rs.getString(3);
							boolean deleted = rs.getInt(4) != 0;
							if (slotKey == null) {
								continue;
							}
							if (ENTRY_KIND_SINGLE.equals(entryKind)) {
								if (deleted) {
									singleTombstones.add(slotKey);
								} else if (effective != SecondaryScoringRule.LR2
										|| SecondaryScoringRule.LR2.id().equals(ruleId)) {
									singleLive.add(slotKey);
								} else {
									singleBlocked.add(slotKey);
								}
							} else if (ENTRY_KIND_COURSE.equals(entryKind)) {
								if (deleted) {
									courseTombstones.add(slotKey);
								} else {
									courseLive.add(slotKey);
								}
							} else if (ENTRY_KIND_COURSE_LEGACY.equals(entryKind)) {
								if (deleted) {
									courseLegacyTombstones.add(slotKey);
								} else {
									courseLegacyLive.add(slotKey);
								}
							}
						}
					}
				}
			} catch (SQLException e) {
				Logger.getGlobal().log(Level.WARNING, "Failed to load replay index from " + db, e);
				return null;
			}
			String headerAfter = PlayDataAccessor.readRollbackHeaderStamp(db);
			String stableHeader = (headerBefore != null && headerBefore.equals(headerAfter)) ? headerAfter : null;

			synchronized (indexLock) {
				if (idx.snapshot != null) {
					return idx.snapshot;
				}
				if (idx.generation == startGen) {
					DbIndexSnapshot built = new DbIndexSnapshot(
							startGen,
							stableHeader,
							Set.copyOf(singleLive),
							Set.copyOf(singleTombstones),
							Set.copyOf(singleBlocked),
							Set.copyOf(courseLive),
							Set.copyOf(courseTombstones),
							Set.copyOf(courseLegacyLive),
							Set.copyOf(courseLegacyTombstones));
					idx.lastKnownDbHeader = stableHeader;
					idx.snapshot = built;
					return built;
				}
			}
			// A writer committed while we were reading SQLite and snapshot is still null: loop and re-read.
		}
	}

	private DbRowResult readDbRowReadOnly(SecondaryScoringRule effective, String entryKind, String slotKey) {
		Path db = dbPath(effective);
		if (!Files.exists(db)) {
			return DbRowResult.ABSENT;
		}
		if (!Files.isRegularFile(db)) {
			Logger.getGlobal().log(Level.WARNING, "Replay DB path is not a regular file: " + db);
			return DbRowResult.ERROR;
		}
		try (Connection conn = openReadOnly(db)) {
			if (!tableExists(conn, "replay_entry")) {
				return DbRowResult.ABSENT;
			}
			try (PreparedStatement stmt = conn.prepareStatement(
					"SELECT deleted, payload, rule_id FROM replay_entry WHERE entry_kind = ? AND slot_key = ?")) {
				stmt.setString(1, entryKind);
				stmt.setString(2, slotKey);
				try (ResultSet rs = stmt.executeQuery()) {
					if (!rs.next()) {
						return DbRowResult.ABSENT;
					}
					boolean deleted = rs.getInt(1) != 0;
					if (deleted) {
						return DbRowResult.TOMBSTONE;
					}
					return new DbRowResult(DbLookupStatus.LIVE, rs.getBytes(2), rs.getString(3));
				}
			}
		} catch (SQLException e) {
			Logger.getGlobal().log(Level.WARNING, "Failed to read replay row from " + db + " (" + entryKind + ":" + slotKey + ")", e);
			return DbRowResult.ERROR;
		}
	}

	// =========================================================================
	// WatchService (FILE_TREE on Windows so replay/ & replay_lr2/ can be moved/replaced cleanly!)
	// =========================================================================

	private void ensureWatchersAndLegacyInitialized() {
		if (watchInitialized) {
			return;
		}
		synchronized (watchLock) {
			if (watchInitialized || closed) {
				return;
			}
			try {
				watchService = FileSystems.getDefault().newWatchService();
			} catch (IOException | UnsupportedOperationException e) {
				Logger.getGlobal().log(Level.FINE, "WatchService unavailable for ReplayStore", e);
				watchService = null;
			}
			registerProfileWatcherLocked();
			syncLegacyDirLocked(stdLegacyDir);
			syncLegacyDirLocked(lr2LegacyDir);
			watchInitialized = true;
		}
	}

	private void handleProfileOverflowLocked() {
		rebuildWatchersAndLegacyLocked();
		invalidateBothDbIndicesIfExternallyChanged();
	}

	private void rebuildWatchersAndLegacyLocked() {
		cancelWatchKey(profileWatchKey);
		profileWatchKey = null;
		profileTreeWatch = false;
		registerProfileWatcherLocked();
		syncLegacyDirLocked(stdLegacyDir);
		syncLegacyDirLocked(lr2LegacyDir);
	}

	private void registerProfileWatcherLocked() {
		if (watchService == null || closed || !Files.isDirectory(profileDir)) {
			profileTreeWatch = false;
			return;
		}
		WatchEvent.Kind<?>[] kinds = new WatchEvent.Kind<?>[] {
				StandardWatchEventKinds.ENTRY_CREATE,
				StandardWatchEventKinds.ENTRY_DELETE,
				StandardWatchEventKinds.ENTRY_MODIFY
		};
		try {
			// On Windows, FILE_TREE watches profileDir recursively without holding open OS handles on
			// replay/ or replay_lr2/, allowing wholesale directory rename/replacement without AccessDeniedException.
			profileWatchKey = profileDir.register(watchService, kinds,
					com.sun.nio.file.ExtendedWatchEventModifier.FILE_TREE);
			profileTreeWatch = true;
		} catch (UnsupportedOperationException e) {
			try {
				profileWatchKey = profileDir.register(watchService, kinds);
				profileTreeWatch = false;
			} catch (IOException io) {
				Logger.getGlobal().log(Level.FINE, "Could not watch profile dir " + profileDir, io);
				profileWatchKey = null;
				profileTreeWatch = false;
			}
		} catch (IOException e) {
			Logger.getGlobal().log(Level.FINE, "Could not watch profile dir " + profileDir, e);
			profileWatchKey = null;
			profileTreeWatch = false;
		}
	}

	private void syncLegacyDirLocked(LegacyDirIndex legacy) {
		cancelWatchKey(legacy.watchKey);
		legacy.watchKey = null;
		legacy.eventGen.incrementAndGet();
		legacy.scanned = true;
		if (!Files.isDirectory(legacy.dir)) {
			legacy.dirExists = false;
			legacy.presentStems = Set.of();
			legacy.classifications = new ConcurrentHashMap<>();
			return;
		}
		legacy.dirExists = true;
		if (!profileTreeWatch && watchService != null && !closed) {
			try {
				legacy.watchKey = legacy.dir.register(watchService,
						StandardWatchEventKinds.ENTRY_CREATE,
						StandardWatchEventKinds.ENTRY_DELETE,
						StandardWatchEventKinds.ENTRY_MODIFY);
			} catch (IOException e) {
				Logger.getGlobal().log(Level.FINE, "Could not watch legacy dir " + legacy.dir, e);
				legacy.watchKey = null;
			}
		}
		// Filenames-only directory scan: ZERO file opens, ZERO gzip decompressions; swap atomically.
		legacyDirScans.incrementAndGet();
		Set<String> freshStems = new HashSet<>();
		try (DirectoryStream<Path> stream = Files.newDirectoryStream(legacy.dir, "*.brd")) {
			for (Path p : stream) {
				String name = p.getFileName().toString();
				if (isCanonicalLegacyBrdName(name)) {
					freshStems.add(name.substring(0, name.length() - 4));
				}
			}
		} catch (IOException e) {
			Logger.getGlobal().log(Level.FINE, "Could not scan legacy dir " + legacy.dir, e);
		}
		legacy.presentStems = Set.copyOf(freshStems);
		legacy.classifications = new ConcurrentHashMap<>();
	}

	private void pollWatchEvents() {
		if (!watchInitialized || closed) {
			return;
		}
		synchronized (watchLock) {
			if (closed || watchService == null) {
				return;
			}
			// 1) Poll profileDir WatchKey (detects replay/ & replay_lr2/ creation/replacement, tree events, & DB edits).
			if (profileWatchKey != null) {
				if (!profileWatchKey.isValid()) {
					handleProfileOverflowLocked();
					return;
				}
				boolean overflow = false;
				boolean syncStd = false;
				boolean syncLr2 = false;
				boolean checkStdDb = false;
				boolean checkLr2Db = false;
				List<WatchEvent<?>> stdFileEvents = null;
				List<WatchEvent<?>> lr2FileEvents = null;

				for (WatchEvent<?> ev : profileWatchKey.pollEvents()) {
					WatchEvent.Kind<?> kind = ev.kind();
					if (kind == StandardWatchEventKinds.OVERFLOW) {
						overflow = true;
						break;
					}
					Object ctx = ev.context();
					if (!(ctx instanceof Path relPath)) {
						continue;
					}
					int count = relPath.getNameCount();
					if (count == 1) {
						String name = relPath.getName(0).toString();
						if ("replay".equalsIgnoreCase(name)) {
							syncStd = true;
						} else if ("replay_lr2".equalsIgnoreCase(name)) {
							syncLr2 = true;
						} else if (name.startsWith("replay.db")) {
							checkStdDb = true;
						} else if (name.startsWith("replay_lr2.db")) {
							checkLr2Db = true;
						}
					} else if (count == 2 && profileTreeWatch) {
						String dirSeg = relPath.getName(0).toString();
						if ("replay".equalsIgnoreCase(dirSeg)) {
							if (!stdLegacyDir.dirExists) {
								syncStd = true;
							} else if (!syncStd) {
								if (stdFileEvents == null) stdFileEvents = new ArrayList<>();
								stdFileEvents.add(ev);
							}
						} else if ("replay_lr2".equalsIgnoreCase(dirSeg)) {
							if (!lr2LegacyDir.dirExists) {
								syncLr2 = true;
							} else if (!syncLr2) {
								if (lr2FileEvents == null) lr2FileEvents = new ArrayList<>();
								lr2FileEvents.add(ev);
							}
						}
					}
				}
				boolean stillValid = profileWatchKey.reset();
				if (overflow || !stillValid) {
					handleProfileOverflowLocked();
					return;
				}
				if (syncStd) {
					syncLegacyDirLocked(stdLegacyDir);
				} else if (stdFileEvents != null) {
					applySubdirFileEventsLocked(stdLegacyDir, stdFileEvents);
				}
				if (syncLr2) {
					syncLegacyDirLocked(lr2LegacyDir);
				} else if (lr2FileEvents != null) {
					applySubdirFileEventsLocked(lr2LegacyDir, lr2FileEvents);
				}
				if (checkStdDb) {
					invalidateDbIndexIfExternallyChanged(SecondaryScoringRule.BEATORAJA);
				}
				if (checkLr2Db) {
					invalidateDbIndexIfExternallyChanged(SecondaryScoringRule.LR2);
				}
			} else if (Files.isDirectory(profileDir)) {
				// profileDir was created after startup: attach watcher and scan everything!
				handleProfileOverflowLocked();
				return;
			}

			// 2) Fallback subdir WatchKeys (only active on platforms without FILE_TREE).
			if (!profileTreeWatch) {
				pollLegacySubdirLocked(stdLegacyDir);
				pollLegacySubdirLocked(lr2LegacyDir);
			}
		}
	}

	private void applySubdirFileEventsLocked(LegacyDirIndex legacy, List<WatchEvent<?>> events) {
		Set<String> stems = new HashSet<>(legacy.presentStems);
		boolean changed = false;
		boolean invalidatedAny = false;
		ConcurrentHashMap<String, LegacyClassification> clsMap = legacy.classifications;
		for (WatchEvent<?> ev : events) {
			Object ctx = ev.context();
			if (!(ctx instanceof Path relPath)) {
				continue;
			}
			Path fileNamePath = relPath.getFileName();
			if (fileNamePath == null) {
				continue;
			}
			String name = fileNamePath.toString();
			if (!isCanonicalLegacyBrdName(name)) {
				continue;
			}
			String stem = name.substring(0, name.length() - 4);
			WatchEvent.Kind<?> kind = ev.kind();
			if (kind == StandardWatchEventKinds.ENTRY_DELETE) {
				changed |= stems.remove(stem);
				clsMap.remove(stem);
				invalidatedAny = true;
			} else if (kind == StandardWatchEventKinds.ENTRY_CREATE
					|| kind == StandardWatchEventKinds.ENTRY_MODIFY) {
				changed |= stems.add(stem);
				clsMap.remove(stem);
				invalidatedAny = true;
			}
		}
		if (invalidatedAny) {
			legacy.eventGen.incrementAndGet();
		}
		if (changed) {
			legacy.presentStems = Set.copyOf(stems);
		}
	}

	private void pollLegacySubdirLocked(LegacyDirIndex legacy) {
		WatchKey key = legacy.watchKey;
		if (key == null) {
			return;
		}
		if (!key.isValid()) {
			syncLegacyDirLocked(legacy);
			return;
		}
		boolean overflow = false;
		List<WatchEvent<?>> fileEvents = null;
		for (WatchEvent<?> ev : key.pollEvents()) {
			if (ev.kind() == StandardWatchEventKinds.OVERFLOW) {
				overflow = true;
				break;
			}
			if (fileEvents == null) {
				fileEvents = new ArrayList<>();
			}
			fileEvents.add(ev);
		}
		boolean stillValid = key.reset();
		if (overflow || !stillValid) {
			syncLegacyDirLocked(legacy);
		} else if (fileEvents != null) {
			applySubdirFileEventsLocked(legacy, fileEvents);
		}
	}

	private boolean isWatcherActive(LegacyDirIndex legacy) {
		return (profileTreeWatch && profileWatchKey != null && profileWatchKey.isValid())
				|| (legacy.watchKey != null && legacy.watchKey.isValid());
	}

	private void invalidateBothDbIndicesIfExternallyChanged() {
		invalidateDbIndexIfExternallyChanged(SecondaryScoringRule.BEATORAJA);
		invalidateDbIndexIfExternallyChanged(SecondaryScoringRule.LR2);
	}

	private void invalidateDbIndexIfExternallyChanged(SecondaryScoringRule rule) {
		String liveHeader = PlayDataAccessor.readRollbackHeaderStamp(dbPath(rule));
		synchronized (indexLock) {
			RuleIndex idx = ruleIndices.get(rule);
			if (idx.snapshot == null) {
				return;
			}
			if (liveHeader == null || idx.lastKnownDbHeader == null || !liveHeader.equals(idx.lastKnownDbHeader)) {
				idx.snapshot = null;
			}
		}
	}

	private LegacyClass classifyLegacyStem(LegacyDirIndex legacy, String stem) {
		final long genBefore = legacy.eventGen.get();
		final ConcurrentHashMap<String, LegacyClassification> clsMap = legacy.classifications;
		LegacyClassification cached = clsMap.get(stem);
		Path file = legacy.dir.resolve(stem + ".brd");
		if (cached != null) {
			if (isWatcherActive(legacy)) {
				// Active watcher reported no event for this stem -> 0 stat(), 0 disk reads!
				return cached.classification();
			}
			// Fallback when WatchService is unavailable: verify (mtime, size) before returning cached class.
			try {
				if (Files.isRegularFile(file)
						&& Files.size(file) == cached.size()
						&& Files.getLastModifiedTime(file).toMillis() == cached.mtimeMillis()) {
					return cached.classification();
				}
			} catch (IOException ignored) {
				// Re-classify below.
			}
		}
		long size;
		long mtime;
		try {
			if (!Files.isRegularFile(file)) {
				synchronized (watchLock) {
					legacy.presentStems = setWithout(legacy.presentStems, stem);
					legacy.classifications.remove(stem);
				}
				return LegacyClass.OTHER_NON_LR2;
			}
			size = Files.size(file);
			mtime = Files.getLastModifiedTime(file).toMillis();
		} catch (IOException e) {
			return LegacyClass.OTHER_NON_LR2;
		}
		legacyBrdHeaderReads.incrementAndGet();
		ReplayData raw = readReplayFile(file, ReplayData.class);
		LegacyClass cls;
		if (isLr2Owned(raw)) {
			cls = LegacyClass.LR2;
		} else if (isBeatorajaOwned(raw)) {
			cls = LegacyClass.BEATORAJA;
		} else {
			cls = LegacyClass.OTHER_NON_LR2;
		}
		if (legacy.eventGen.get() == genBefore && legacy.classifications == clsMap) {
			clsMap.put(stem, new LegacyClassification(cls, mtime, size));
		}
		return cls;
	}

	private static void cancelWatchKey(WatchKey key) {
		if (key != null) {
			try {
				key.cancel();
			} catch (RuntimeException ignored) {
				// Best-effort cleanup.
			}
		}
	}

	// =========================================================================
	// Preservation archiving before DB overwrite
	// =========================================================================

	private void archiveInvalidExistingSingle(Connection conn, String slotKey, String expectedSha256,
			SecondaryScoringRule effective, long archivedAt) throws SQLException {
		byte[] existingPayload = null;
		String existingSha = null;
		try (PreparedStatement sel = conn.prepareStatement(
				"SELECT deleted, payload, blob_sha256 FROM replay_entry WHERE entry_kind = ? AND slot_key = ?")) {
			sel.setString(1, ENTRY_KIND_SINGLE);
			sel.setString(2, slotKey);
			try (ResultSet rs = sel.executeQuery()) {
				if (!rs.next() || rs.getInt(1) != 0) {
					return;
				}
				existingPayload = rs.getBytes(2);
				existingSha = rs.getString(3);
			}
		}
		if (existingPayload == null) {
			return;
		}
		String tag = classifyPreserveTagSingle(existingPayload, effective, expectedSha256, slotKey);
		if (tag != null) {
			insertPreservedRow(conn, slotKey, 0, tag, existingPayload,
					existingSha != null ? existingSha : sha256Hex(existingPayload), archivedAt);
		}
	}

	private void archiveInvalidExistingCourse(Connection conn, CourseSlotKey key, long archivedAt) throws SQLException {
		byte[] existingPayload = null;
		String existingSha = null;
		try (PreparedStatement sel = conn.prepareStatement(
				"SELECT deleted, payload, blob_sha256 FROM replay_entry WHERE entry_kind = ? AND slot_key = ?")) {
			sel.setString(1, ENTRY_KIND_COURSE);
			sel.setString(2, key.fullKey());
			try (ResultSet rs = sel.executeQuery()) {
				if (!rs.next() || rs.getInt(1) != 0) {
					return;
				}
				existingPayload = rs.getBytes(2);
				existingSha = rs.getString(3);
			}
		}
		if (existingPayload == null) {
			return;
		}
		String tag = classifyPreserveTagCourse(existingPayload, key.expectedHashes(), key.fullKey());
		if (tag != null) {
			insertPreservedRow(conn, key.fullKey(), 1, tag, existingPayload,
					existingSha != null ? existingSha : sha256Hex(existingPayload), archivedAt);
		}
	}

	private static String classifyPreserveTagSingle(byte[] payload, SecondaryScoringRule effective,
			String expectedSha256, String desc) {
		ReplayData raw = readReplayBytes(payload, ReplayData.class, desc);
		if (raw == null) {
			return "unreadable";
		}
		String unsupported = PrimaryScoringSelection.unsupportedReplayRule(raw);
		if (unsupported != null) {
			return "unsupported-" + sanitizeArchiveTag(unsupported);
		}
		if (effective == SecondaryScoringRule.BEATORAJA) {
			if (isLr2Owned(raw)) {
				return "foreign-lr2";
			}
		} else if (!isLr2Owned(raw)) {
			return "foreign-beatoraja";
		}
		if (expectedSha256 != null && !expectedSha256.isBlank()
				&& raw.sha256 != null && !raw.sha256.isBlank()
				&& !expectedSha256.equalsIgnoreCase(raw.sha256)) {
			return "invalid";
		}
		return isValidReplay(raw, desc) ? null : "invalid";
	}

	private static String classifyPreserveTagCourse(byte[] payload, String[] expectedHashes, String desc) {
		ReplayData[] raw = readReplayBytes(payload, ReplayData[].class, desc);
		if (raw == null) {
			return "unreadable";
		}
		for (ReplayData rd : raw) {
			String unsupported = PrimaryScoringSelection.unsupportedReplayRule(rd);
			if (unsupported != null) {
				return "unsupported-" + sanitizeArchiveTag(unsupported);
			}
		}
		for (ReplayData rd : raw) {
			if (!isBeatorajaOwned(rd)) {
				return "foreign-lr2";
			}
		}
		if (expectedHashes == null || expectedHashes.length == 0 || raw.length != expectedHashes.length) {
			return "invalid";
		}
		for (int i = 0; i < raw.length; i++) {
			ReplayData rd = raw[i];
			String expectedSha = expectedHashes[i];
			if (expectedSha != null && !expectedSha.isBlank()
					&& rd.sha256 != null && !rd.sha256.isBlank()
					&& !expectedSha.equalsIgnoreCase(rd.sha256)) {
				return "invalid";
			}
			if (!isValidReplay(rd, desc)) {
				return "invalid";
			}
		}
		return null;
	}

	private static void insertPreservedRow(Connection conn, String slotKey, int kind, String tag,
			byte[] payload, String blobSha256, long archivedAt) throws SQLException {
		try (PreparedStatement stmt = conn.prepareStatement("""
				INSERT INTO replay_preserved (slot_key, kind, tag, payload, blob_sha256, archived_at)
				VALUES (?, ?, ?, ?, ?, ?)
				""")) {
			stmt.setString(1, slotKey);
			stmt.setInt(2, kind);
			stmt.setString(3, tag);
			if (payload != null) {
				stmt.setBytes(4, payload);
			} else {
				stmt.setNull(4, Types.BLOB);
			}
			stmt.setString(5, blobSha256);
			stmt.setLong(6, archivedAt);
			stmt.executeUpdate();
		}
	}

	// =========================================================================
	// Validation, ownership, SQLite & compression helpers
	// =========================================================================

	private static ReplayLoadResult<ReplayData> validateSinglePayload(byte[] payload, SecondaryScoringRule effective,
			String expectedSha256, String sourceDesc, boolean fromDb) {
		if (payload == null) {
			return ReplayLoadResult.invalid();
		}
		ReplayData parsed = readReplayBytes(payload, ReplayData.class, sourceDesc);
		return validateSingleObject(parsed, effective, expectedSha256, sourceDesc, fromDb);
	}

	private static ReplayLoadResult<ReplayData> validateSingleObject(ReplayData result, SecondaryScoringRule effective,
			String expectedSha256, String sourceDesc, boolean fromDb) {
		if (result == null) {
			return ReplayLoadResult.invalid();
		}
		String unsupported = PrimaryScoringSelection.unsupportedReplayRule(result);
		if (unsupported != null) {
			return ReplayLoadResult.unsupportedRule(unsupported);
		}
		if (effective == SecondaryScoringRule.LR2 && !isLr2Owned(result)) {
			Logger.getGlobal().warning("LR2 replay slot contains non-LR2 payload: " + sourceDesc
					+ " (primaryScoringRuleId=" + result.primaryScoringRuleId + ")");
			return ReplayLoadResult.invalid();
		}
		if (fromDb && effective == SecondaryScoringRule.BEATORAJA && isLr2Owned(result)) {
			Logger.getGlobal().warning("BEATORAJA replay DB slot contains LR2 payload: " + sourceDesc);
			return ReplayLoadResult.invalid();
		}
		if (expectedSha256 != null && !expectedSha256.isBlank()
				&& result.sha256 != null && !result.sha256.isBlank()
				&& !expectedSha256.equalsIgnoreCase(result.sha256)) {
			Logger.getGlobal().warning("Replay sha256 mismatch at " + sourceDesc
					+ " (expected=" + expectedSha256 + ", actual=" + result.sha256 + ")");
			return ReplayLoadResult.invalid();
		}
		if (!isValidReplay(result, sourceDesc)) {
			return ReplayLoadResult.invalid();
		}
		return ReplayLoadResult.ok(result);
	}

	private static ReplayLoadResult<ReplayData[]> validateCoursePayload(byte[] payload, String[] expectedHashes,
			String sourceDesc) {
		if (payload == null || expectedHashes == null || expectedHashes.length == 0) {
			return ReplayLoadResult.invalid();
		}
		ReplayData[] result = readReplayBytes(payload, ReplayData[].class, sourceDesc);
		if (result == null) {
			return ReplayLoadResult.invalid();
		}
		// 1) Check removed/unsupported rules FIRST across all stages (Stage 1 priority).
		for (ReplayData rd : result) {
			String unsupported = PrimaryScoringSelection.unsupportedReplayRule(rd);
			if (unsupported != null) {
				return ReplayLoadResult.unsupportedRule(unsupported);
			}
		}
		// 2) Reject foreign (LR2) stages inside BEATORAJA course replays.
		for (ReplayData rd : result) {
			if (!isBeatorajaOwned(rd)) {
				Logger.getGlobal().warning("コースリプレイに BEATORAJA 以外のルールが含まれています : " + sourceDesc
						+ " (primaryScoringRuleId=" + (rd != null ? rd.primaryScoringRuleId : null) + ")");
				return ReplayLoadResult.invalid();
			}
		}
		// 3) Check stage count.
		if (result.length != expectedHashes.length) {
			Logger.getGlobal().warning("コースリプレイの曲数が一致しません : " + sourceDesc
					+ " (expected=" + expectedHashes.length + ", actual=" + result.length + ")");
			return ReplayLoadResult.invalid();
		}
		// 4) Check per-stage SHA (when non-blank) and validate().
		for (int i = 0; i < result.length; i++) {
			ReplayData rd = result[i];
			String expectedSha = expectedHashes[i];
			if (expectedSha != null && !expectedSha.isBlank()
					&& rd.sha256 != null && !rd.sha256.isBlank()
					&& !expectedSha.equalsIgnoreCase(rd.sha256)) {
				Logger.getGlobal().warning("コースリプレイの stage " + i + " sha256 不一致 : " + sourceDesc
						+ " (expected=" + expectedSha + ", actual=" + rd.sha256 + ")");
				return ReplayLoadResult.invalid();
			}
			if (!isValidReplay(rd, sourceDesc)) {
				return ReplayLoadResult.invalid();
			}
		}
		return ReplayLoadResult.ok(result);
	}

	static boolean isLr2Owned(ReplayData raw) {
		return raw != null && SecondaryScoringRule.LR2.id().equals(raw.primaryScoringRuleId);
	}

	static boolean isBeatorajaOwned(ReplayData raw) {
		if (raw == null) {
			return false;
		}
		String id = raw.primaryScoringRuleId;
		return id == null || id.isBlank() || SecondaryScoringRule.BEATORAJA.id().equals(id);
	}

	private static boolean isOwnedByRule(ReplayData raw, SecondaryScoringRule rule) {
		return rule == SecondaryScoringRule.LR2 ? isLr2Owned(raw) : isBeatorajaOwned(raw);
	}

	private static boolean isOwnedCourse(ReplayData[] raw) {
		if (raw == null || raw.length == 0) {
			return false;
		}
		for (ReplayData rd : raw) {
			if (PrimaryScoringSelection.unsupportedReplayRule(rd) != null || !isBeatorajaOwned(rd)) {
				return false;
			}
		}
		return true;
	}

	private static boolean isValidOwnedCourse(ReplayData[] raw, String desc) {
		if (raw == null || raw.length == 0) {
			return false;
		}
		for (ReplayData rd : raw) {
			if (PrimaryScoringSelection.unsupportedReplayRule(rd) != null
					|| !isBeatorajaOwned(rd)
					|| !isValidReplay(rd, desc)) {
				return false;
			}
		}
		return true;
	}

	private static boolean isLr2Stamped(Path path) {
		return Files.isRegularFile(path) && isLr2Owned(readReplayFile(path, ReplayData.class));
	}

	private static boolean isValidReplay(ReplayData replay, String sourceDesc) {
		if (replay == null) {
			return false;
		}
		try {
			return replay.validate();
		} catch (RuntimeException e) {
			Logger.getGlobal().warning("リプレイデータ検証失敗 : " + sourceDesc + " : " + e.getMessage());
			return false;
		}
	}

	private static Set<String> setWith(Set<String> base, String value) {
		if (base.contains(value)) {
			return base;
		}
		Set<String> copy = new HashSet<>(base);
		copy.add(value);
		return Set.copyOf(copy);
	}

	private static Set<String> setWithout(Set<String> base, String value) {
		if (!base.contains(value)) {
			return base;
		}
		Set<String> copy = new HashSet<>(base);
		copy.remove(value);
		return Set.copyOf(copy);
	}

	private Connection openReadOnly(Path db) throws SQLException {
		SQLiteConfig cfg = new SQLiteConfig();
		cfg.setReadOnly(true);
		cfg.setBusyTimeout(1_000);
		cfg.setTransactionMode(SQLiteConfig.TransactionMode.DEFERRED);
		return cfg.createConnection("jdbc:sqlite:" + db.toAbsolutePath());
	}

	private Connection openWritable(Path db, SecondaryScoringRule rule) throws SQLException {
		SQLiteConfig cfg = new SQLiteConfig();
		cfg.setBusyTimeout(1_000);
		cfg.setJournalMode(SQLiteConfig.JournalMode.DELETE);
		cfg.setSynchronous(SQLiteConfig.SynchronousMode.NORMAL);
		cfg.setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE);
		Connection conn = cfg.createConnection("jdbc:sqlite:" + db.toAbsolutePath());
		try {
			RuleIndex idx = ruleIndices.get(rule);
			if (!idx.schemaInitialized || !tableExists(conn, "replay_entry") || !tableExists(conn, "replay_preserved")) {
				try (var stmt = conn.createStatement()) {
					stmt.executeUpdate(CREATE_REPLAY_ENTRY_SQL);
					stmt.executeUpdate(CREATE_REPLAY_PRESERVED_SQL);
				}
				idx.schemaInitialized = true;
			}
			return conn;
		} catch (SQLException | RuntimeException e) {
			try {
				conn.close();
			} catch (SQLException suppressed) {
				e.addSuppressed(suppressed);
			}
			throw e;
		}
	}

	private static boolean tableExists(Connection conn, String tableName) throws SQLException {
		try (PreparedStatement stmt = conn.prepareStatement(
				"SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?")) {
			stmt.setString(1, tableName);
			try (ResultSet rs = stmt.executeQuery()) {
				return rs.next();
			}
		}
	}

	private static void rollbackQuietly(Connection conn, Throwable primary) {
		try {
			conn.rollback();
		} catch (SQLException rb) {
			primary.addSuppressed(rb);
		}
	}

	private static void ensureParentDir(Path db) throws IOException {
		Path parent = db.getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
	}

	static <T> T readReplayFile(Path path, Class<T> type) {
		Json json = new Json();
		json.setIgnoreUnknownFields(true);
		try (InputStream raw = Files.newInputStream(path);
				InputStream gzip = new GZIPInputStream(raw);
				InputStream input = new BufferedInputStream(gzip)) {
			return json.fromJson(type, input);
		} catch (IOException | RuntimeException e) {
			Logger.getGlobal().warning("リプレイデータ読み込み失敗 : " + path + " : " + e.getMessage());
			return null;
		}
	}

	private static <T> T readReplayBytes(byte[] gzipBytes, Class<T> type, String desc) {
		Json json = new Json();
		json.setIgnoreUnknownFields(true);
		try (InputStream raw = new ByteArrayInputStream(gzipBytes);
				InputStream gzip = new GZIPInputStream(raw);
				InputStream input = new BufferedInputStream(gzip)) {
			return json.fromJson(type, input);
		} catch (IOException | RuntimeException e) {
			Logger.getGlobal().warning("リプレイデータ読み込み失敗 : " + desc + " : " + e.getMessage());
			return null;
		}
	}

	private static String decompressToString(byte[] gzipBytes, String desc) {
		try (InputStream raw = new ByteArrayInputStream(gzipBytes);
				InputStream gzip = new GZIPInputStream(raw)) {
			return new String(gzip.readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException | RuntimeException e) {
			Logger.getGlobal().log(Level.FINE, "Could not decompress legacy replay " + desc, e);
			return null;
		}
	}

	private static <T> T parseJson(String jsonText, Class<T> type, String desc) {
		Json json = new Json();
		json.setIgnoreUnknownFields(true);
		try {
			return json.fromJson(type, jsonText);
		} catch (RuntimeException e) {
			Logger.getGlobal().log(Level.FINE, "Could not parse replay JSON " + desc, e);
			return null;
		}
	}

	private static byte[] compressJson(Object obj) throws IOException {
		Json json = new Json();
		json.setOutputType(OutputType.json);
		String jsonText = json.toJson(obj);
		ByteArrayOutputStream baos = new ByteArrayOutputStream(1024);
		try (var writer = new OutputStreamWriter(new GZIPOutputStream(baos), StandardCharsets.UTF_8)) {
			writer.write(jsonText);
			writer.flush();
		}
		return baos.toByteArray();
	}

	private static byte[] readAllBytesQuietly(Path path) {
		try {
			return Files.readAllBytes(path);
		} catch (IOException e) {
			Logger.getGlobal().warning("リプレイファイル読み込み失敗 : " + path + " : " + e.getMessage());
			return null;
		}
	}

	private static boolean writeBytesAtomically(Path target, byte[] bytes, boolean overwrite) {
		if (!overwrite && Files.exists(target)) {
			return false;
		}
		Path parent = target.toAbsolutePath().getParent();
		Path tmp = null;
		try {
			if (parent != null) {
				Files.createDirectories(parent);
			}
			tmp = Files.createTempFile(parent, ".replay-export-", ".tmp");
			Files.write(tmp, bytes);
			if (overwrite) {
				try {
					Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
				} catch (AtomicMoveNotSupportedException e) {
					Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
				}
			} else {
				try {
					Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
				} catch (AtomicMoveNotSupportedException e) {
					Files.move(tmp, target);
				}
			}
			tmp = null;
			return true;
		} catch (FileAlreadyExistsException e) {
			return false;
		} catch (IOException | RuntimeException e) {
			Logger.getGlobal().log(Level.WARNING, "Failed to export replay to " + target, e);
			return false;
		} finally {
			if (tmp != null) {
				try {
					Files.deleteIfExists(tmp);
				} catch (IOException ignored) {
					// Best-effort temp cleanup.
				}
			}
		}
	}

	private static String sanitizeArchiveTag(String value) {
		if (value == null || value.isBlank()) {
			return "unknown";
		}
		String cleaned = value.replaceAll("[^A-Za-z0-9._-]", "_");
		return cleaned.length() > 32 ? cleaned.substring(0, 32) : cleaned;
	}

	private static String sha256Hex(byte[] data) {
		if (data == null) {
			return null;
		}
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			byte[] digest = md.digest(data);
			StringBuilder sb = new StringBuilder(digest.length * 2);
			for (byte b : digest) {
				sb.append(Character.forDigit((b >>> 4) & 0xf, 16));
				sb.append(Character.forDigit(b & 0xf, 16));
			}
			return sb.toString();
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 unavailable", e);
		}
	}
}
