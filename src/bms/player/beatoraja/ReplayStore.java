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
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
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

	private static final int IMPORT_BATCH_MAX_ITEMS = 256;
	private static final long IMPORT_BATCH_MAX_BYTES = 4L * 1024L * 1024L;

	private static final String[] LN_PREFIX = { "", "C", "H" };
	private static final Pattern IMPORT_SINGLE_STEM_PATTERN = Pattern.compile("^(?:[CH])?([0-9a-fA-F]{64})(?:_([1-3]))?$");
	private static final Pattern COURSE_SLOT_SEGMENT = Pattern.compile("^[1-3]$");
	private static final Pattern COURSE_CONSTRAINT_SEGMENT = Pattern.compile("^(?:[0-9]{2})+$");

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

	private enum RuleIdCheck {
		OK,
		FOREIGN_BEATORAJA,
		FOREIGN_LR2,
		UNSUPPORTED
	}

	private record RuleIdVerdict(RuleIdCheck check, String unsupportedRuleId) {
		static final RuleIdVerdict OK = new RuleIdVerdict(RuleIdCheck.OK, null);
		static final RuleIdVerdict FOREIGN_BEATORAJA = new RuleIdVerdict(RuleIdCheck.FOREIGN_BEATORAJA, null);
		static final RuleIdVerdict FOREIGN_LR2 = new RuleIdVerdict(RuleIdCheck.FOREIGN_LR2, null);
	}

	private record WritableTx(Connection conn, String preWriteHeader, boolean createdNewFile) {}

	private record ImportCandidate(String entryKind, String slotKey, int kind, byte[] payload, String sha256, int slotIndex) {}

	/** Tear-free immutable DB slot snapshot published atomically via volatile reference. */
	private record DbIndexSnapshot(
			long generation,
			String dbHeader,
			Set<String> singleLive,
			Set<String> singleTombstones,
			Set<String> singleBlocked,
			Set<String> courseLive,
			Set<String> courseTombstones,
			Set<String> courseBlocked,
			Set<String> courseLegacyLive,
			Set<String> courseLegacyTombstones,
			Set<String> courseLegacyBlocked) {

		static DbIndexSnapshot empty(long generation, String dbHeader) {
			return new DbIndexSnapshot(generation, dbHeader,
					Set.of(), Set.of(), Set.of(),
					Set.of(), Set.of(), Set.of(),
					Set.of(), Set.of(), Set.of());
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
					courseBlocked,
					courseLegacyLive,
					courseLegacyTombstones,
					courseLegacyBlocked);
		}

		DbIndexSnapshot withCourseUpdate(long newGen, String newHeader, String fullKey,
				boolean addLive, boolean addTombstone, boolean addBlocked) {
			return new DbIndexSnapshot(
					newGen,
					newHeader,
					singleLive,
					singleTombstones,
					singleBlocked,
					addLive ? setWith(courseLive, fullKey) : setWithout(courseLive, fullKey),
					addTombstone ? setWith(courseTombstones, fullKey) : setWithout(courseTombstones, fullKey),
					addBlocked ? setWith(courseBlocked, fullKey) : setWithout(courseBlocked, fullKey),
					courseLegacyLive,
					courseLegacyTombstones,
					courseLegacyBlocked);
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
					courseBlocked,
					nextCourseLegacy,
					courseLegacyTombstones,
					courseLegacyBlocked);
		}
	}

	private static final class RuleIndex {
		volatile DbIndexSnapshot snapshot;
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

	private static RuleIdVerdict checkRuleIdColumn(String ruleId, SecondaryScoringRule effective) {
		if (ruleId == null || ruleId.isBlank()) {
			return effective == SecondaryScoringRule.LR2 ? RuleIdVerdict.FOREIGN_BEATORAJA : RuleIdVerdict.OK;
		}
		SecondaryScoringRule parsed = SecondaryScoringRule.byId(ruleId);
		if (parsed == null) {
			return new RuleIdVerdict(RuleIdCheck.UNSUPPORTED, ruleId);
		}
		if (effective == SecondaryScoringRule.LR2) {
			return parsed == SecondaryScoringRule.LR2 ? RuleIdVerdict.OK : RuleIdVerdict.FOREIGN_BEATORAJA;
		}
		return parsed == SecondaryScoringRule.BEATORAJA ? RuleIdVerdict.OK : RuleIdVerdict.FOREIGN_LR2;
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
		try {
			if (Files.size(db) == 0L) {
				return 0;
			}
		} catch (IOException e) {
			return 0;
		}
		try (Connection conn = openReadOnly(db)) {
			if (!tableExists(conn, "replay_entry") || !tableExists(conn, "replay_preserved")) {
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
				idx.lastKnownDbHeader = null;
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
			// DB exists on disk but failed to read (0-byte, corrupt, missing schema, busy, or non-regular): NEVER fall back!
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
		return existsCourse(key, SecondaryScoringRule.BEATORAJA);
	}

	boolean existsCourse(CourseSlotKey key, SecondaryScoringRule rule) {
		if (key == null) {
			return false;
		}
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		ensureWatchersAndLegacyInitialized();
		pollWatchEvents();
		DbIndexSnapshot snap = loadDbSnapshot(effective);
		if (snap == null) {
			// DB exists on disk but failed to read: NEVER fall back to legacy .brd!
			return false;
		}
		if (snap.courseTombstones().contains(key.fullKey()) || snap.courseBlocked().contains(key.fullKey())) {
			return false;
		}
		if (snap.courseLive().contains(key.fullKey())) {
			return true;
		}
		if (effective == SecondaryScoringRule.LR2) {
			return false;
		}
		if (snap.courseLegacyTombstones().contains(key.legacyStem()) || snap.courseLegacyBlocked().contains(key.legacyStem())) {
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
					dbPath(effective) + "#" + slotKey, true, dbRow.ruleId());
		}
		// Transparent zero-touch legacy .brd fallback.
		Path legacyPath = stdLegacyDir.dir.resolve(slotKey + ".brd");
		if (effective == SecondaryScoringRule.LR2) {
			Path lr2Path = lr2LegacyDir.dir.resolve(slotKey + ".brd");
			if (Files.isRegularFile(lr2Path)) {
				byte[] raw = readAllBytesQuietly(lr2Path);
				return validateSinglePayload(raw, SecondaryScoringRule.LR2, expectedSha256, lr2Path.toString(), false, null);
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
		return inspectCourse(key, SecondaryScoringRule.BEATORAJA);
	}

	ReplayLoadResult<ReplayData[]> inspectCourse(CourseSlotKey key, SecondaryScoringRule rule) {
		if (key == null || key.expectedHashes().length == 0) {
			return ReplayLoadResult.invalid();
		}
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		DbRowResult courseRow = readDbRowReadOnly(effective, ENTRY_KIND_COURSE, key.fullKey());
		if (courseRow.status() == DbLookupStatus.ERROR) {
			return ReplayLoadResult.invalid();
		}
		if (courseRow.status() == DbLookupStatus.TOMBSTONE) {
			return ReplayLoadResult.missing();
		}
		if (courseRow.status() == DbLookupStatus.LIVE) {
			return validateCoursePayload(courseRow.payload(), effective, key.expectedHashes(),
					dbPath(effective) + "#" + key.fullKey(), true, courseRow.ruleId());
		}
		if (effective == SecondaryScoringRule.LR2) {
			return ReplayLoadResult.missing();
		}
		DbRowResult legacyDbRow = readDbRowReadOnly(SecondaryScoringRule.BEATORAJA, ENTRY_KIND_COURSE_LEGACY, key.legacyStem());
		if (legacyDbRow.status() == DbLookupStatus.ERROR) {
			return ReplayLoadResult.invalid();
		}
		if (legacyDbRow.status() == DbLookupStatus.TOMBSTONE) {
			return ReplayLoadResult.missing();
		}
		if (legacyDbRow.status() == DbLookupStatus.LIVE) {
			return validateCoursePayload(legacyDbRow.payload(), SecondaryScoringRule.BEATORAJA, key.expectedHashes(),
					dbPath(SecondaryScoringRule.BEATORAJA) + "#legacy:" + key.legacyStem(), true, legacyDbRow.ruleId());
		}
		Path legacyPath = stdLegacyDir.dir.resolve(key.legacyStem() + ".brd");
		if (!Files.isRegularFile(legacyPath)) {
			return ReplayLoadResult.missing();
		}
		return validateCoursePayload(readAllBytesQuietly(legacyPath), SecondaryScoringRule.BEATORAJA,
				key.expectedHashes(), legacyPath.toString(), false, null);
	}

	ReplayData[] readCourse(CourseSlotKey key) {
		return readCourse(key, SecondaryScoringRule.BEATORAJA);
	}

	ReplayData[] readCourse(CourseSlotKey key, SecondaryScoringRule rule) {
		if (key == null || key.expectedHashes().length == 0) {
			return null;
		}
		ReplayLoadResult<ReplayData[]> res = inspectCourse(key, rule);
		return res.status() == ReplayLoadStatus.OK ? res.data() : null;
	}

	// =========================================================================
	// Write (pre-commit validation + BEGIN IMMEDIATE preWriteHeader + replay_preserved archiving)
	// =========================================================================

	boolean writeSingle(ReplayData rd, String slotKey, String expectedSha256, int slotIndex, SecondaryScoringRule rule) {
		if (PreviewGuard.blocks("replay write") || rd == null || slotKey == null || slotKey.isEmpty() || slotIndex < 0) {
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
		// Pre-commit validation BEFORE opening DB or touching any existing slot.
		ReplayLoadResult<ReplayData> preCheck = validateSinglePayload(payload, effective, expectedSha256, slotKey, true, storedRuleId);
		if (preCheck.status() != ReplayLoadStatus.OK) {
			Logger.getGlobal().warning("Rejected invalid single replay write for " + slotKey + " (status=" + preCheck.status() + ")");
			return false;
		}

		long now = System.currentTimeMillis();
		Path db = dbPath(effective);

		synchronized (ruleLocks.get(effective)) {
			WritableTx tx = null;
			try {
				tx = openAndBeginImmediate(db);
				archiveInvalidExistingSingle(tx.conn(), slotKey, expectedSha256, effective, now);
				try (PreparedStatement upsert = tx.conn().prepareStatement("""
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
				commitAndClose(tx);
				String preHeader = tx.preWriteHeader();
				tx = null;

				String postHeader = PlayDataAccessor.readRollbackHeaderStamp(db);
				synchronized (indexLock) {
					RuleIndex idx = ruleIndices.get(effective);
					idx.generation++;
					DbIndexSnapshot cur = idx.snapshot;
					if (cur != null && cur.dbHeader() != null
							&& preHeader != null && preHeader.equals(cur.dbHeader())
							&& postHeader != null) {
						idx.snapshot = cur.withSingleUpdate(idx.generation, postHeader, slotKey, true, false, false);
						idx.lastKnownDbHeader = postHeader;
					} else {
						idx.snapshot = null;
						idx.lastKnownDbHeader = null;
					}
				}
				return true;
			} catch (SQLException | IOException | RuntimeException e) {
				abortTx(tx, db, e);
				Logger.getGlobal().log(Level.WARNING, "Failed to write single replay " + slotKey + " to " + db, e);
				return false;
			}
		}
	}

	boolean writeCourse(ReplayData[] rd, CourseSlotKey key) {
		return writeCourse(rd, key, SecondaryScoringRule.BEATORAJA);
	}

	boolean writeCourse(ReplayData[] rd, CourseSlotKey key, SecondaryScoringRule rule) {
		if (PreviewGuard.blocks("replay write") || rd == null || key == null || key.slotIndex() < 0) {
			return false;
		}
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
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
		// Pre-commit validation BEFORE opening DB or touching any existing slot.
		ReplayLoadResult<ReplayData[]> preCheck = validateCoursePayload(payload, effective, key.expectedHashes(),
				key.fullKey(), true, effective.id());
		if (preCheck.status() != ReplayLoadStatus.OK) {
			Logger.getGlobal().warning("Rejected invalid course replay write for " + key.fullKey()
					+ " (status=" + preCheck.status() + ")");
			return false;
		}

		long now = System.currentTimeMillis();
		Path db = dbPath(effective);

		synchronized (ruleLocks.get(effective)) {
			WritableTx tx = null;
			try {
				tx = openAndBeginImmediate(db);
				archiveInvalidExistingCourse(tx.conn(), key, effective, now);
				try (PreparedStatement upsert = tx.conn().prepareStatement("""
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
				commitAndClose(tx);
				String preHeader = tx.preWriteHeader();
				tx = null;

				String postHeader = PlayDataAccessor.readRollbackHeaderStamp(db);
				synchronized (indexLock) {
					RuleIndex idx = ruleIndices.get(effective);
					idx.generation++;
					DbIndexSnapshot cur = idx.snapshot;
					if (cur != null && cur.dbHeader() != null
							&& preHeader != null && preHeader.equals(cur.dbHeader())
							&& postHeader != null) {
						idx.snapshot = cur.withCourseUpdate(idx.generation, postHeader, key.fullKey(), true, false, false);
						idx.lastKnownDbHeader = postHeader;
					} else {
						idx.snapshot = null;
						idx.lastKnownDbHeader = null;
					}
				}
				return true;
			} catch (SQLException | IOException | RuntimeException e) {
				abortTx(tx, db, e);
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
			// Fast read-only check so we never create a brand-new DB on a no-op delete.
			DbRowResult preRow = readDbRowReadOnly(effective, ENTRY_KIND_SINGLE, slotKey);
			if (preRow.status() == DbLookupStatus.ERROR) {
				return;
			}
			Path stdPath = stdLegacyDir.dir.resolve(slotKey + ".brd");
			Path lr2Path = lr2LegacyDir.dir.resolve(slotKey + ".brd");
			boolean hasOwnedLegacy = hasOwnedLegacySingle(effective, stdPath, lr2Path);
			if (preRow.status() != DbLookupStatus.LIVE && !hasOwnedLegacy) {
				return;
			}

			WritableTx tx = null;
			try {
				tx = openAndBeginImmediate(db);
				// Re-verify DB row ownership INSIDE BEGIN IMMEDIATE.
				DbRowResult txRow = queryDbRow(tx.conn(), ENTRY_KIND_SINGLE, slotKey);
				boolean hasLiveDbRow = txRow.status() == DbLookupStatus.LIVE;
				if (hasLiveDbRow) {
					if (checkRuleIdColumn(txRow.ruleId(), effective).check() != RuleIdCheck.OK) {
						abortTx(tx, db, null);
						return;
					}
					ReplayData parsed = txRow.payload() != null
							? readReplayBytes(txRow.payload(), ReplayData.class, db + "#" + slotKey) : null;
					if (!isOwnedByRule(parsed, effective)) {
						abortTx(tx, db, null);
						return;
					}
				}
				if (!hasLiveDbRow && !hasOwnedLegacy) {
					abortTx(tx, db, null);
					return;
				}
				// Re-check misplaced foreign legacy file in replay_lr2/ when no live DB row exists.
				if (!hasLiveDbRow && effective == SecondaryScoringRule.LR2
						&& Files.isRegularFile(lr2Path) && !isLr2Stamped(lr2Path)) {
					abortTx(tx, db, null);
					return;
				}

				boolean writeTombstone = hasOwnedLegacy
						|| (effective == SecondaryScoringRule.LR2 && (Files.isRegularFile(lr2Path) || isLr2Stamped(stdPath)))
						|| (effective == SecondaryScoringRule.BEATORAJA && Files.isRegularFile(stdPath));
				long now = System.currentTimeMillis();
				if (writeTombstone) {
					try (PreparedStatement stmt = tx.conn().prepareStatement("""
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
					try (PreparedStatement stmt = tx.conn().prepareStatement(
							"DELETE FROM replay_entry WHERE entry_kind = ? AND slot_key = ?")) {
						stmt.setString(1, ENTRY_KIND_SINGLE);
						stmt.setString(2, slotKey);
						stmt.executeUpdate();
					}
				}
				commitAndClose(tx);
				String preHeader = tx.preWriteHeader();
				tx = null;

				String postHeader = PlayDataAccessor.readRollbackHeaderStamp(db);
				synchronized (indexLock) {
					RuleIndex idx = ruleIndices.get(effective);
					idx.generation++;
					DbIndexSnapshot cur = idx.snapshot;
					if (cur != null && cur.dbHeader() != null
							&& preHeader != null && preHeader.equals(cur.dbHeader())
							&& postHeader != null) {
						idx.snapshot = cur.withSingleUpdate(idx.generation, postHeader, slotKey, false, writeTombstone, false);
						idx.lastKnownDbHeader = postHeader;
					} else {
						idx.snapshot = null;
						idx.lastKnownDbHeader = null;
					}
				}
			} catch (SQLException | IOException | RuntimeException e) {
				abortTx(tx, db, e);
				Logger.getGlobal().log(Level.WARNING, "Failed to delete single replay " + slotKey + " in " + db, e);
			}
		}
	}

	private static boolean hasOwnedLegacySingle(SecondaryScoringRule effective, Path stdPath, Path lr2Path) {
		if (effective == SecondaryScoringRule.LR2) {
			if (Files.isRegularFile(lr2Path)) {
				return isLr2Stamped(lr2Path);
			}
			return isLr2Stamped(stdPath);
		}
		return Files.isRegularFile(stdPath) && isBeatorajaOwned(readReplayFile(stdPath, ReplayData.class));
	}

	void deleteCourse(CourseSlotKey key) {
		deleteCourse(key, SecondaryScoringRule.BEATORAJA);
	}

	void deleteCourse(CourseSlotKey key, SecondaryScoringRule rule) {
		if (PreviewGuard.blocks("replay write") || key == null) {
			return;
		}
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		final boolean allowLegacy = effective != SecondaryScoringRule.LR2;
		Path db = dbPath(effective);

		synchronized (ruleLocks.get(effective)) {
			DbRowResult preCourse = readDbRowReadOnly(effective, ENTRY_KIND_COURSE, key.fullKey());
			if (preCourse.status() == DbLookupStatus.ERROR) {
				return;
			}
			DbRowResult preLegacyDb = allowLegacy
					? readDbRowReadOnly(effective, ENTRY_KIND_COURSE_LEGACY, key.legacyStem())
					: DbRowResult.ABSENT;
			if (preLegacyDb.status() == DbLookupStatus.ERROR) {
				return;
			}
			Path legacyPath = allowLegacy ? stdLegacyDir.dir.resolve(key.legacyStem() + ".brd") : null;
			boolean hasLegacyFile = allowLegacy && Files.isRegularFile(legacyPath);
			boolean hasOwnedLegacyFile = hasLegacyFile
					&& isOwnedCourse(readReplayFile(legacyPath, ReplayData[].class), effective);
			if (preCourse.status() != DbLookupStatus.LIVE
					&& preLegacyDb.status() != DbLookupStatus.LIVE
					&& !hasOwnedLegacyFile) {
				return;
			}

			WritableTx tx = null;
			try {
				tx = openAndBeginImmediate(db);
				DbRowResult txCourse = queryDbRow(tx.conn(), ENTRY_KIND_COURSE, key.fullKey());
				DbRowResult txLegacyDb = allowLegacy
						? queryDbRow(tx.conn(), ENTRY_KIND_COURSE_LEGACY, key.legacyStem())
						: DbRowResult.ABSENT;
				boolean hasLiveCourse = txCourse.status() == DbLookupStatus.LIVE;
				if (hasLiveCourse) {
					if (checkRuleIdColumn(txCourse.ruleId(), effective).check() != RuleIdCheck.OK) {
						abortTx(tx, db, null);
						return;
					}
					ReplayData[] parsed = txCourse.payload() != null
							? readReplayBytes(txCourse.payload(), ReplayData[].class, db + "#" + key.fullKey()) : null;
					if (!isOwnedCourse(parsed, effective)) {
						abortTx(tx, db, null);
						return;
					}
				}
				boolean hasLegacyDb = allowLegacy && txLegacyDb.status() == DbLookupStatus.LIVE;
				boolean hasOwnedLegacyDb = hasLegacyDb
						&& checkRuleIdColumn(txLegacyDb.ruleId(), effective).check() == RuleIdCheck.OK
						&& txLegacyDb.payload() != null
						&& isOwnedCourse(readReplayBytes(txLegacyDb.payload(), ReplayData[].class,
								db + "#legacy:" + key.legacyStem()), effective);

				if (!hasLiveCourse && !hasOwnedLegacyDb && !hasOwnedLegacyFile) {
					abortTx(tx, db, null);
					return;
				}

				boolean writeTombstone = allowLegacy && (hasLegacyDb || hasLegacyFile);
				long now = System.currentTimeMillis();
				if (writeTombstone) {
					try (PreparedStatement stmt = tx.conn().prepareStatement("""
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
					try (PreparedStatement stmt = tx.conn().prepareStatement(
							"DELETE FROM replay_entry WHERE entry_kind = ? AND slot_key = ?")) {
						stmt.setString(1, ENTRY_KIND_COURSE);
						stmt.setString(2, key.fullKey());
						stmt.executeUpdate();
					}
				}
				commitAndClose(tx);
				String preHeader = tx.preWriteHeader();
				tx = null;

				String postHeader = PlayDataAccessor.readRollbackHeaderStamp(db);
				synchronized (indexLock) {
					RuleIndex idx = ruleIndices.get(effective);
					idx.generation++;
					DbIndexSnapshot cur = idx.snapshot;
					if (cur != null && cur.dbHeader() != null
							&& preHeader != null && preHeader.equals(cur.dbHeader())
							&& postHeader != null) {
						idx.snapshot = cur.withCourseUpdate(idx.generation, postHeader, key.fullKey(), false, writeTombstone, false);
						idx.lastKnownDbHeader = postHeader;
					} else {
						idx.snapshot = null;
						idx.lastKnownDbHeader = null;
					}
				}
			} catch (SQLException | IOException | RuntimeException e) {
				abortTx(tx, db, e);
				Logger.getGlobal().log(Level.WARNING, "Failed to delete course replay " + key.fullKey() + " in " + db, e);
			}
		}
	}

	// =========================================================================
	// Export (PreviewGuard + strictly read-only DB access + anti-clobber atomic write)
	// =========================================================================

	boolean exportSingle(String slotKey, String expectedSha256, SecondaryScoringRule rule,
			Path outputPath, boolean overwrite) {
		if (PreviewGuard.blocks("replay write") || slotKey == null || slotKey.isEmpty() || outputPath == null) {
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
		String dbRuleId = null;
		if (dbRow.status() == DbLookupStatus.LIVE) {
			bytes = dbRow.payload();
			sourceDesc = dbPath(effective) + "#" + slotKey;
			fromDb = true;
			dbRuleId = dbRow.ruleId();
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
		ReplayLoadResult<ReplayData> validated = validateSinglePayload(bytes, effective, expectedSha256, sourceDesc, fromDb, dbRuleId);
		if (validated.status() != ReplayLoadStatus.OK) {
			return false;
		}
		return writeBytesAtomically(outputPath, bytes, overwrite);
	}

	boolean exportCourse(CourseSlotKey key, Path outputPath, boolean overwrite) {
		return exportCourse(key, SecondaryScoringRule.BEATORAJA, outputPath, overwrite);
	}

	boolean exportCourse(CourseSlotKey key, SecondaryScoringRule rule, Path outputPath, boolean overwrite) {
		if (PreviewGuard.blocks("replay write") || key == null || key.expectedHashes().length == 0 || outputPath == null) {
			return false;
		}
		if (!overwrite && Files.exists(outputPath)) {
			return false;
		}
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		DbRowResult courseRow = readDbRowReadOnly(effective, ENTRY_KIND_COURSE, key.fullKey());
		if (courseRow.status() == DbLookupStatus.ERROR || courseRow.status() == DbLookupStatus.TOMBSTONE) {
			return false;
		}
		byte[] bytes = null;
		String sourceDesc = null;
		boolean fromDb = false;
		String dbRuleId = null;
		if (courseRow.status() == DbLookupStatus.LIVE) {
			bytes = courseRow.payload();
			sourceDesc = dbPath(effective) + "#" + key.fullKey();
			fromDb = true;
			dbRuleId = courseRow.ruleId();
		} else if (effective == SecondaryScoringRule.LR2) {
			return false;
		} else {
			DbRowResult legacyDbRow = readDbRowReadOnly(SecondaryScoringRule.BEATORAJA, ENTRY_KIND_COURSE_LEGACY, key.legacyStem());
			if (legacyDbRow.status() == DbLookupStatus.ERROR || legacyDbRow.status() == DbLookupStatus.TOMBSTONE) {
				return false;
			}
			if (legacyDbRow.status() == DbLookupStatus.LIVE) {
				bytes = legacyDbRow.payload();
				sourceDesc = dbPath(SecondaryScoringRule.BEATORAJA) + "#legacy:" + key.legacyStem();
				fromDb = true;
				dbRuleId = legacyDbRow.ruleId();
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
		ReplayLoadResult<ReplayData[]> validated = validateCoursePayload(bytes, effective, key.expectedHashes(),
				sourceDesc, fromDb, dbRuleId);
		if (validated.status() != ReplayLoadStatus.OK) {
			return false;
		}
		return writeBytesAtomically(outputPath, bytes, overwrite);
	}

	// =========================================================================
	// Bounded-Batch Streaming Legacy Import (strict stem whitelist, 0 .brd edits)
	// =========================================================================

	public ImportReport importLegacyReplays(SecondaryScoringRule rule) {
		if (PreviewGuard.blocks("replay write")) {
			return new ImportReport(0, 0, 0, 0);
		}
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		Path db = dbPath(effective);

		// 1) Collect sorted canonical candidate paths only (replay_lr2/ beats replay/ for LR2).
		Map<String, Path> candidatePaths = new LinkedHashMap<>();
		if (effective == SecondaryScoringRule.LR2) {
			collectSortedCanonicalBrds(lr2LegacyDir.dir, candidatePaths, true);
			collectSortedCanonicalBrds(stdLegacyDir.dir, candidatePaths, false);
		} else {
			collectSortedCanonicalBrds(stdLegacyDir.dir, candidatePaths, true);
		}

		// 2) Stream candidates in bounded batches (<=256 items OR <=4 MiB) outside ruleLocks,
		//    flushing each batch under ruleLocks so payload bytes are immediately GC-eligible.
		int[] counts = new int[4]; // [imported, skippedExisting, skippedTombstoned, skippedForeignOrInvalid]
		List<ImportCandidate> batch = new ArrayList<>(Math.min(IMPORT_BATCH_MAX_ITEMS, candidatePaths.size()));
		long batchBytes = 0L;

		for (Map.Entry<String, Path> entry : candidatePaths.entrySet()) {
			String stem = entry.getKey();
			Path file = entry.getValue();
			ImportCandidate cand = parseImportCandidate(stem, file, effective);
			if (cand == null) {
				counts[3]++;
				continue;
			}
			batch.add(cand);
			batchBytes += cand.payload().length;
			if (batch.size() >= IMPORT_BATCH_MAX_ITEMS || batchBytes >= IMPORT_BATCH_MAX_BYTES) {
				boolean ok = flushImportBatch(effective, db, batch, counts);
				batch.clear();
				batchBytes = 0L;
				if (!ok) {
					return new ImportReport(counts[0], counts[1], counts[2], counts[3]);
				}
			}
		}
		if (!batch.isEmpty()) {
			flushImportBatch(effective, db, batch, counts);
			batch.clear();
		}
		return new ImportReport(counts[0], counts[1], counts[2], counts[3]);
	}

	private static ImportCandidate parseImportCandidate(String stem, Path file, SecondaryScoringRule effective) {
		byte[] rawBytes = readAllBytesQuietly(file);
		if (rawBytes == null || rawBytes.length == 0) {
			return null;
		}
		String jsonText = decompressToString(rawBytes, file.toString());
		if (jsonText == null) {
			return null;
		}
		String trimmed = jsonText.trim();
		if (trimmed.isEmpty()) {
			return null;
		}
		boolean isArray = trimmed.startsWith("[");
		if (effective == SecondaryScoringRule.LR2) {
			if (isArray) {
				return null;
			}
			ReplayData rd = parseJson(trimmed, ReplayData.class, file.toString());
			if (!isLr2Owned(rd)
					|| PrimaryScoringSelection.unsupportedReplayRule(rd) != null
					|| !isValidReplay(rd, file.toString())) {
				return null;
			}
			int slotIndex = validateImportSingleStem(stem, rd);
			if (slotIndex < 0) {
				return null;
			}
			return new ImportCandidate(ENTRY_KIND_SINGLE, stem, 0, rawBytes, sha256Hex(rawBytes), slotIndex);
		}
		if (isArray) {
			ReplayData[] arr = parseJson(trimmed, ReplayData[].class, file.toString());
			if (arr == null || arr.length == 0 || !isValidOwnedCourse(arr, file.toString())) {
				return null;
			}
			int slotIndex = validateImportCourseLegacyStem(stem, arr);
			if (slotIndex < 0) {
				return null;
			}
			return new ImportCandidate(ENTRY_KIND_COURSE_LEGACY, stem, 1, rawBytes, sha256Hex(rawBytes), slotIndex);
		}
		ReplayData rd = parseJson(trimmed, ReplayData.class, file.toString());
		if (!isBeatorajaOwned(rd)
				|| PrimaryScoringSelection.unsupportedReplayRule(rd) != null
				|| !isValidReplay(rd, file.toString())) {
			return null;
		}
		int slotIndex = validateImportSingleStem(stem, rd);
		if (slotIndex < 0) {
			return null;
		}
		return new ImportCandidate(ENTRY_KIND_SINGLE, stem, 0, rawBytes, sha256Hex(rawBytes), slotIndex);
	}

	private boolean flushImportBatch(SecondaryScoringRule effective, Path db, List<ImportCandidate> batch, int[] counts) {
		synchronized (ruleLocks.get(effective)) {
			WritableTx tx = null;
			int batchImported = 0;
			int batchSkippedExisting = 0;
			int batchSkippedTombstoned = 0;
			List<String> committedSingles = new ArrayList<>();
			List<String> committedLegacyCourses = new ArrayList<>();
			long now = System.currentTimeMillis();

			try {
				tx = openAndBeginImmediate(db);
				try (PreparedStatement check = tx.conn().prepareStatement(
						"SELECT deleted FROM replay_entry WHERE entry_kind = ? AND slot_key = ?");
						PreparedStatement insert = tx.conn().prepareStatement("""
								INSERT INTO replay_entry
								(entry_kind, slot_key, kind, rule_id, deleted, format, payload, blob_sha256, updated_at,
								 course_hashes, course_ln, course_lnmode, course_constraints, slot_index)
								VALUES (?, ?, ?, ?, 0, 1, ?, ?, ?, NULL, NULL, NULL, NULL, ?)
								""")) {
					for (ImportCandidate cand : batch) {
						check.setString(1, cand.entryKind());
						check.setString(2, cand.slotKey());
						Integer existingDeleted = null;
						try (ResultSet rs = check.executeQuery()) {
							if (rs.next()) {
								existingDeleted = rs.getInt(1);
							}
						}
						if (existingDeleted != null) {
							if (existingDeleted != 0) {
								batchSkippedTombstoned++;
							} else {
								batchSkippedExisting++;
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
						insert.setInt(8, cand.slotIndex());
						insert.executeUpdate();
						if (ENTRY_KIND_SINGLE.equals(cand.entryKind())) {
							committedSingles.add(cand.slotKey());
						} else if (ENTRY_KIND_COURSE_LEGACY.equals(cand.entryKind())) {
							committedLegacyCourses.add(cand.slotKey());
						}
						batchImported++;
					}
				}
				commitAndClose(tx);
				String preHeader = tx.preWriteHeader();
				tx = null;

				String postHeader = PlayDataAccessor.readRollbackHeaderStamp(db);
				synchronized (indexLock) {
					RuleIndex idx = ruleIndices.get(effective);
					idx.generation++;
					DbIndexSnapshot cur = idx.snapshot;
					if (cur != null && cur.dbHeader() != null
							&& preHeader != null && preHeader.equals(cur.dbHeader())
							&& postHeader != null) {
						idx.snapshot = cur.withImportedBatch(idx.generation, postHeader,
								committedSingles, committedLegacyCourses);
						idx.lastKnownDbHeader = postHeader;
					} else {
						idx.snapshot = null;
						idx.lastKnownDbHeader = null;
					}
				}
				counts[0] += batchImported;
				counts[1] += batchSkippedExisting;
				counts[2] += batchSkippedTombstoned;
				return true;
			} catch (SQLException | IOException | RuntimeException e) {
				abortTx(tx, db, e);
				Logger.getGlobal().log(Level.WARNING, "Failed to import legacy replay batch into " + db, e);
				return false;
			}
		}
	}

	/**
	 * Strictly validates canonical single-song stems {@code ^(?:[CH])?([0-9a-fA-F]{64})(?:_([1-3]))?$},
	 * rejecting non-canonical names ({@code shared.brd}, {@code _0}, {@code _4.._9}) and SHA mismatches.
	 */
	private static int validateImportSingleStem(String stem, ReplayData rd) {
		Matcher m = IMPORT_SINGLE_STEM_PATTERN.matcher(stem);
		if (!m.matches()) {
			return -1;
		}
		String stemSha = m.group(1);
		if (rd.sha256 != null && !rd.sha256.isBlank() && !stemSha.equalsIgnoreCase(rd.sha256)) {
			return -1;
		}
		String idxGroup = m.group(2);
		return idxGroup == null ? 0 : Integer.parseInt(idxGroup);
	}

	/**
	 * Strictly validates legacy course stems ({@code [C|H]<10*N hex>[_<2-digit constraints>][_<1..3>]})
	 * and verifies each stage's non-blank {@code sha256} prefix matches the corresponding 10-char stem slice.
	 */
	private static int validateImportCourseLegacyStem(String stem, ReplayData[] arr) {
		if (stem == null || stem.isEmpty() || arr == null || arr.length == 0) {
			return -1;
		}
		String[] parts = stem.split("_", -1);
		String head = parts[0];
		int slotIndex;
		if (parts.length == 1) {
			slotIndex = 0;
		} else if (parts.length == 2) {
			String seg1 = parts[1];
			if (COURSE_SLOT_SEGMENT.matcher(seg1).matches()) {
				slotIndex = Integer.parseInt(seg1);
			} else if (COURSE_CONSTRAINT_SEGMENT.matcher(seg1).matches()) {
				slotIndex = 0;
			} else {
				return -1;
			}
		} else if (parts.length == 3) {
			if (!COURSE_CONSTRAINT_SEGMENT.matcher(parts[1]).matches()
					|| !COURSE_SLOT_SEGMENT.matcher(parts[2]).matches()) {
				return -1;
			}
			slotIndex = Integer.parseInt(parts[2]);
		} else {
			return -1;
		}

		int expectedHexLen = arr.length * 10;
		String hexPart;
		if (head.length() == expectedHexLen) {
			hexPart = head;
		} else if (head.length() == expectedHexLen + 1 && (head.charAt(0) == 'C' || head.charAt(0) == 'H')) {
			hexPart = head.substring(1);
		} else {
			return -1;
		}
		for (int i = 0; i < hexPart.length(); i++) {
			char c = hexPart.charAt(i);
			boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
			if (!hex) {
				return -1;
			}
		}
		for (int i = 0; i < arr.length; i++) {
			String stageSha = arr[i].sha256;
			if (stageSha != null && !stageSha.isBlank()) {
				if (stageSha.length() < 10) {
					return -1;
				}
				String slice = hexPart.substring(i * 10, (i + 1) * 10);
				if (!slice.equalsIgnoreCase(stageSha.substring(0, 10))) {
					return -1;
				}
			}
		}
		return slotIndex;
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
	 * {@code generation} before publication. Returns {@code null} ONLY on genuine DB read error, 0-byte DB,
	 * missing {@code replay_entry} schema, or non-regular file.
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
			try {
				if (Files.size(db) == 0L) {
					Logger.getGlobal().log(Level.WARNING, "Replay DB file is 0 bytes (corrupt/truncated): " + db);
					return null;
				}
			} catch (IOException e) {
				Logger.getGlobal().log(Level.WARNING, "Could not stat replay DB file: " + db, e);
				return null;
			}

			Set<String> singleLive = new HashSet<>();
			Set<String> singleTombstones = new HashSet<>();
			Set<String> singleBlocked = new HashSet<>();
			Set<String> courseLive = new HashSet<>();
			Set<String> courseTombstones = new HashSet<>();
			Set<String> courseBlocked = new HashSet<>();
			Set<String> courseLegacyLive = new HashSet<>();
			Set<String> courseLegacyTombstones = new HashSet<>();
			Set<String> courseLegacyBlocked = new HashSet<>();

			String headerBefore = PlayDataAccessor.readRollbackHeaderStamp(db);
			try (Connection conn = openReadOnly(db)) {
				dbIndexLoads.incrementAndGet();
				if (!tableExists(conn, "replay_entry")) {
					Logger.getGlobal().log(Level.WARNING, "Existing replay DB missing replay_entry table: " + db);
					return null;
				}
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
						RuleIdVerdict verdict = checkRuleIdColumn(ruleId, effective);
						boolean isBlocked = (effective == SecondaryScoringRule.LR2)
								? (verdict.check() != RuleIdCheck.OK)
								: (verdict.check() == RuleIdCheck.FOREIGN_LR2);

						if (ENTRY_KIND_SINGLE.equals(entryKind)) {
							if (deleted) {
								singleTombstones.add(slotKey);
							} else if (isBlocked) {
								singleBlocked.add(slotKey);
							} else {
								singleLive.add(slotKey);
							}
						} else if (ENTRY_KIND_COURSE.equals(entryKind)) {
							if (deleted) {
								courseTombstones.add(slotKey);
							} else if (isBlocked) {
								courseBlocked.add(slotKey);
							} else {
								courseLive.add(slotKey);
							}
						} else if (ENTRY_KIND_COURSE_LEGACY.equals(entryKind)) {
							if (deleted) {
								courseLegacyTombstones.add(slotKey);
							} else if (isBlocked) {
								courseLegacyBlocked.add(slotKey);
							} else {
								courseLegacyLive.add(slotKey);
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
							Set.copyOf(courseBlocked),
							Set.copyOf(courseLegacyLive),
							Set.copyOf(courseLegacyTombstones),
							Set.copyOf(courseLegacyBlocked));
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
		try {
			if (Files.size(db) == 0L) {
				Logger.getGlobal().log(Level.WARNING, "Replay DB file is 0 bytes (corrupt/truncated): " + db);
				return DbRowResult.ERROR;
			}
		} catch (IOException e) {
			Logger.getGlobal().log(Level.WARNING, "Could not stat replay DB file: " + db, e);
			return DbRowResult.ERROR;
		}
		try (Connection conn = openReadOnly(db)) {
			if (!tableExists(conn, "replay_entry")) {
				Logger.getGlobal().log(Level.WARNING, "Existing replay DB missing replay_entry table: " + db);
				return DbRowResult.ERROR;
			}
			return queryDbRow(conn, entryKind, slotKey);
		} catch (SQLException e) {
			Logger.getGlobal().log(Level.WARNING, "Failed to read replay row from " + db + " (" + entryKind + ":" + slotKey + ")", e);
			return DbRowResult.ERROR;
		}
	}

	private static DbRowResult queryDbRow(Connection conn, String entryKind, String slotKey) throws SQLException {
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
				handleProfileOverflowLocked();
				return;
			}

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
				idx.lastKnownDbHeader = null;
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
				return cached.classification();
			}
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
		String existingRuleId = null;
		try (PreparedStatement sel = conn.prepareStatement(
				"SELECT deleted, payload, blob_sha256, rule_id FROM replay_entry WHERE entry_kind = ? AND slot_key = ?")) {
			sel.setString(1, ENTRY_KIND_SINGLE);
			sel.setString(2, slotKey);
			try (ResultSet rs = sel.executeQuery()) {
				if (!rs.next() || rs.getInt(1) != 0) {
					return;
				}
				existingPayload = rs.getBytes(2);
				existingSha = rs.getString(3);
				existingRuleId = rs.getString(4);
			}
		}
		String tag = classifyPreserveTagSingle(existingPayload, existingRuleId, effective, expectedSha256, slotKey);
		if (tag != null) {
			insertPreservedRow(conn, slotKey, 0, tag, existingPayload,
					existingSha != null ? existingSha : sha256Hex(existingPayload), archivedAt);
		}
	}

	private void archiveInvalidExistingCourse(Connection conn, CourseSlotKey key, SecondaryScoringRule effective,
			long archivedAt) throws SQLException {
		byte[] existingPayload = null;
		String existingSha = null;
		String existingRuleId = null;
		try (PreparedStatement sel = conn.prepareStatement(
				"SELECT deleted, payload, blob_sha256, rule_id FROM replay_entry WHERE entry_kind = ? AND slot_key = ?")) {
			sel.setString(1, ENTRY_KIND_COURSE);
			sel.setString(2, key.fullKey());
			try (ResultSet rs = sel.executeQuery()) {
				if (!rs.next() || rs.getInt(1) != 0) {
					return;
				}
				existingPayload = rs.getBytes(2);
				existingSha = rs.getString(3);
				existingRuleId = rs.getString(4);
			}
		}
		String tag = classifyPreserveTagCourse(existingPayload, existingRuleId, effective, key.expectedHashes(), key.fullKey());
		if (tag != null) {
			insertPreservedRow(conn, key.fullKey(), 1, tag, existingPayload,
					existingSha != null ? existingSha : sha256Hex(existingPayload), archivedAt);
		}
	}

	private static String classifyPreserveTagSingle(byte[] payload, String ruleIdCol, SecondaryScoringRule effective,
			String expectedSha256, String desc) {
		RuleIdVerdict colVerdict = checkRuleIdColumn(ruleIdCol, effective);
		if (colVerdict.check() == RuleIdCheck.UNSUPPORTED) {
			return "unsupported-" + sanitizeArchiveTag(colVerdict.unsupportedRuleId());
		}
		if (colVerdict.check() == RuleIdCheck.FOREIGN_BEATORAJA) {
			return "foreign-beatoraja";
		}
		if (colVerdict.check() == RuleIdCheck.FOREIGN_LR2) {
			return "foreign-lr2";
		}
		if (payload == null) {
			return "unreadable";
		}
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

	private static String classifyPreserveTagCourse(byte[] payload, String ruleIdCol, SecondaryScoringRule effective,
			String[] expectedHashes, String desc) {
		RuleIdVerdict colVerdict = checkRuleIdColumn(ruleIdCol, effective);
		if (colVerdict.check() == RuleIdCheck.UNSUPPORTED) {
			return "unsupported-" + sanitizeArchiveTag(colVerdict.unsupportedRuleId());
		}
		if (colVerdict.check() == RuleIdCheck.FOREIGN_BEATORAJA) {
			return "foreign-beatoraja";
		}
		if (colVerdict.check() == RuleIdCheck.FOREIGN_LR2) {
			return "foreign-lr2";
		}
		if (payload == null) {
			return "unreadable";
		}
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
			if (effective == SecondaryScoringRule.LR2) {
				if (!isLr2Owned(rd)) {
					return "foreign-beatoraja";
				}
			} else if (!isBeatorajaOwned(rd)) {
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
			if (blobSha256 != null) {
				stmt.setString(5, blobSha256);
			} else {
				stmt.setNull(5, Types.VARCHAR);
			}
			stmt.setLong(6, archivedAt);
			stmt.executeUpdate();
		}
	}

	// =========================================================================
	// Validation, ownership, SQLite transaction & compression helpers
	// =========================================================================

	private static ReplayLoadResult<ReplayData> validateSinglePayload(byte[] payload, SecondaryScoringRule effective,
			String expectedSha256, String sourceDesc, boolean fromDb, String dbRuleId) {
		if (fromDb) {
			RuleIdVerdict colVerdict = checkRuleIdColumn(dbRuleId, effective);
			if (colVerdict.check() == RuleIdCheck.UNSUPPORTED) {
				return ReplayLoadResult.unsupportedRule(colVerdict.unsupportedRuleId());
			}
			if (colVerdict.check() != RuleIdCheck.OK) {
				Logger.getGlobal().warning("Replay DB row rule_id mismatch at " + sourceDesc
						+ " (expected=" + effective.id() + ", rule_id=" + dbRuleId + ")");
				return ReplayLoadResult.invalid();
			}
		}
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

	private static ReplayLoadResult<ReplayData[]> validateCoursePayload(byte[] payload, SecondaryScoringRule effective,
			String[] expectedHashes, String sourceDesc, boolean fromDb, String dbRuleId) {
		if (fromDb) {
			RuleIdVerdict colVerdict = checkRuleIdColumn(dbRuleId, effective);
			if (colVerdict.check() == RuleIdCheck.UNSUPPORTED) {
				return ReplayLoadResult.unsupportedRule(colVerdict.unsupportedRuleId());
			}
			if (colVerdict.check() != RuleIdCheck.OK) {
				Logger.getGlobal().warning("Course replay DB row rule_id mismatch at " + sourceDesc
						+ " (expected=" + effective.id() + ", rule_id=" + dbRuleId + ")");
				return ReplayLoadResult.invalid();
			}
		}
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
		// 2) Enforce rule ownership across every stage.
		for (ReplayData rd : result) {
			if (!isOwnedByRule(rd, effective)) {
				Logger.getGlobal().warning("コースリプレイに " + effective.id() + " 以外のルールが含まれています : " + sourceDesc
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

	private static boolean isOwnedCourse(ReplayData[] raw, SecondaryScoringRule effective) {
		if (raw == null || raw.length == 0) {
			return false;
		}
		for (ReplayData rd : raw) {
			if (PrimaryScoringSelection.unsupportedReplayRule(rd) != null || !isOwnedByRule(rd, effective)) {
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

	/**
	 * Opens the target SQLite DB, starts an explicit {@code BEGIN IMMEDIATE} transaction (acquiring the
	 * RESERVED write lock), verifies schema on pre-existing files (refusing 0-byte or schema-less files without
	 * modifying them), creates tables on brand-new DBs, and captures the exact {@code preWriteHeader} baseline
	 * inside the lock.
	 */
	private WritableTx openAndBeginImmediate(Path db) throws SQLException, IOException {
		ensureParentDir(db);
		boolean existedBeforeOpen = Files.exists(db);
		if (existedBeforeOpen) {
			if (!Files.isRegularFile(db) || Files.size(db) == 0L) {
				throw new IOException("Existing replay DB is not a valid non-empty regular file: " + db);
			}
		}
		SQLiteConfig cfg = new SQLiteConfig();
		cfg.setBusyTimeout(1_000);
		if (!existedBeforeOpen) {
			cfg.setJournalMode(SQLiteConfig.JournalMode.DELETE);
		}
		cfg.setSynchronous(SQLiteConfig.SynchronousMode.NORMAL);
		Connection conn = null;
		boolean createdNewFile = !existedBeforeOpen;
		boolean inTx = false;
		try {
			conn = cfg.createConnection("jdbc:sqlite:" + db.toAbsolutePath());
			try (Statement st = conn.createStatement()) {
				st.execute("BEGIN IMMEDIATE");
				inTx = true;
			}
			boolean hasEntry = tableExists(conn, "replay_entry");
			boolean hasPreserved = tableExists(conn, "replay_preserved");
			final String preWriteHeader;
			if (existedBeforeOpen) {
				if (!hasEntry || !hasPreserved) {
					throw new SQLException("Existing replay DB missing required schema: " + db);
				}
				preWriteHeader = PlayDataAccessor.readRollbackHeaderStamp(db);
			} else if (hasEntry && hasPreserved) {
				// Another instance created and committed the DB right before our BEGIN IMMEDIATE.
				createdNewFile = false;
				preWriteHeader = PlayDataAccessor.readRollbackHeaderStamp(db);
			} else if (hasEntry || hasPreserved) {
				createdNewFile = false;
				throw new SQLException("Existing replay DB has partial schema: " + db);
			} else {
				preWriteHeader = "absent";
				try (Statement st = conn.createStatement()) {
					st.executeUpdate(CREATE_REPLAY_ENTRY_SQL);
					st.executeUpdate(CREATE_REPLAY_PRESERVED_SQL);
				}
			}
			return new WritableTx(conn, preWriteHeader, createdNewFile);
		} catch (SQLException | RuntimeException e) {
			if (conn != null) {
				if (inTx) {
					rollbackExplicitQuietly(conn, e);
				}
				try {
					conn.close();
				} catch (SQLException suppressed) {
					e.addSuppressed(suppressed);
				}
			}
			if (createdNewFile) {
				cleanupFailedNewDb(db);
			}
			throw e;
		}
	}

	private static void commitAndClose(WritableTx tx) throws SQLException {
		try (Statement st = tx.conn().createStatement()) {
			st.execute("COMMIT");
		}
		tx.conn().close();
	}

	private static void abortTx(WritableTx tx, Path db, Throwable primary) {
		if (tx == null) {
			return;
		}
		rollbackExplicitQuietly(tx.conn(), primary);
		try {
			tx.conn().close();
		} catch (SQLException suppressed) {
			if (primary != null) {
				primary.addSuppressed(suppressed);
			}
		}
		if (tx.createdNewFile()) {
			cleanupFailedNewDb(db);
		}
	}

	private static void rollbackExplicitQuietly(Connection conn, Throwable primary) {
		try (Statement st = conn.createStatement()) {
			st.execute("ROLLBACK");
		} catch (SQLException rb) {
			if (primary != null) {
				primary.addSuppressed(rb);
			}
		}
	}

	private static void cleanupFailedNewDb(Path db) {
		try {
			if (Files.isRegularFile(db) && Files.size(db) == 0L) {
				Files.deleteIfExists(db);
			}
		} catch (IOException ignored) {
			// Best-effort cleanup of failed brand-new DB init.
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
