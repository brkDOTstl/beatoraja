package bms.player.beatoraja.song;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import bms.player.beatoraja.Config;
import bms.player.beatoraja.GameLauncher;
import bms.player.beatoraja.preview.PreviewGuard;
import bms.player.beatoraja.preview.PreviewSandbox;

/**
 * Exhaustive, deterministic, self-contained Stage 3C ({@code songlib_v2.db}, Track 2 Phase 2B)
 * regression suite covering RFC Rev 2, #leads #222, and D2 #leads #303 invariants:
 * 1) ChartGraphCodec strictly lossless L2 + zlib-6 parity across all valid & malformed edge cases;
 * 2) SongLibV2Importer zero-touch read-only migration, non-empty WAL fail-closed, PreviewGuard & anti-clobber;
 * 3) Single-column external-content FTS5 trigram vs legacy LIKE search parity (incl. surrogate pairs) & live scan sync;
 * 4) Lazy SongInformation graph loading, 600-song batching (>500 chunks), concurrent first-read race, setter override,
 *    closed-accessor & corrupt-BLOB resilience;
 * 5) Multi-location charts, offline root preservation, sibling-root prefix isolation & end-to-end facades;
 * 6) GameLauncher entrypoint factory, same-process false -> true -> false toggle & fail-closed corrupt V2 DB.
 */
public final class Stage3CSongLibV2Test {

	private Stage3CSongLibV2Test() {
	}

	public static void main(String[] args) throws Exception {
		Path root = Files.createTempDirectory("stage3c-songlib-v2-").toAbsolutePath().normalize();
		List<Throwable> failures = new ArrayList<>();
		try {
			runSection(failures, "S1", Stage3CSongLibV2Test::verify1_ChartGraphCodecLosslessParity);
			runSection(failures, "S2", () -> verify2_ImporterZeroTouchWalFailClosedAndAntiClobber(Files.createDirectory(root.resolve("s2"))));
			runSection(failures, "S3", () -> verify3_Fts5SearchParityAndLiveScanSync(Files.createDirectory(root.resolve("s3"))));
			runSection(failures, "S4", () -> verify4_LazyGraphLoadingAndDefensiveGuards(Files.createDirectory(root.resolve("s4"))));
			runSection(failures, "S5", () -> verify5_MultiLocationOfflineSiblingRootsAndFacades(Files.createDirectory(root.resolve("s5"))));
			runSection(failures, "S6", () -> verify6_GameLauncherFactoryToggleAndFailClosed(Files.createDirectory(root.resolve("s6"))));
			runSection(failures, "S7a", () -> verify7a_T441_ImportedZeroStampSameSecondEditAndAdddate(Files.createDirectory(root.resolve("s7a"))));
			runSection(failures, "S7b", () -> verify7b_T441_SameSecondArchiveReplacement(Files.createDirectory(root.resolve("s7b"))));
			runSection(failures, "S7c", () -> verify7c_T441_StaleLazyInfoChartIdReuse(Files.createDirectory(root.resolve("s7c"))));
			runSection(failures, "S7d", () -> verify7d_T441_OverlappingNestedRootsOrderIndependent(Files.createDirectory(root.resolve("s7d"))));
			runSection(failures, "S7e", () -> verify7e_T441_UnreadableArchivePreservedRepairedDeleted(Files.createDirectory(root.resolve("s7e"))));
			runSection(failures, "S7f", () -> verify7f_T441_ImporterTargetGuardsAndReadOnlyCli(Files.createDirectory(root.resolve("s7f"))));
			runSection(failures, "S7g", () -> verify7g_UpstreamSongUpdateTaskAndV2InfoUpdate(Files.createDirectory(root.resolve("s7g"))));
			runSection(failures, "S7h", () -> verify7h_MidUpdateWriteHoldCancelAndSameSecondRebuild(Files.createDirectory(root.resolve("s7h"))));
		} finally {
			deleteTree(root);
		}
		if (!failures.isEmpty()) {
			for (Throwable t : failures) {
				t.printStackTrace(System.err);
			}
			AssertionError err = new AssertionError(failures.size() + " Stage3C section(s) failed: " + failures.get(0).getMessage(), failures.get(0));
			throw err;
		}
		System.out.println("Stage3CSongLibV2Test passed (S1 ChartGraphCodec L2 lossless parity & 5-col [0,2,3,5,6] & -0.0/large-BPM/malformed, "
				+ "S2 SongLibV2Importer zero-touch RO & non-empty WAL fail-closed & PreviewGuard & anti-clobber, "
				+ "S3 FTS5 trigram vs legacy 0-mismatch parity incl. surrogate pairs & live add/same-sec-modify/delete sync, "
				+ "S4 600-song 0-BLOB lazy info & 8-thread race & setter override & closed/corrupt guards, "
				+ "S5 multi-location online-preference & sibling-root isolation & zero-ATTACH CommandBar/ScoringSource/Review/PreviewGuard, "
				+ "S6 GameLauncher false->true->false toggle & fail-closed corrupt V2 DB, "
				+ "S7a-S7f D2 T441 v4 exact repros, "
				+ "S7g upstream SongUpdateTask cancel/write-hold/failure/ENDED & V2 update(SongInformation), "
				+ "S7h 36-folder mid-update PLAY write-hold/lock-release/cancel preservation & same-second updateAll rebuild)");
	}

	// =============================================================================================
	// S1. ChartGraphCodec Strictly Lossless L2 + zlib-6 Parity
	// =============================================================================================
	private static void verify1_ChartGraphCodecLosslessParity() {
		// (a) Realistic 200-second canonical '#'-prefixed 7-col lowercase base-36 distribution
		StringBuilder dist200 = new StringBuilder("#");
		for (int sec = 0; sec < 200; sec++) {
			for (int col = 0; col < 7; col++) {
				int val = (sec * 3 + col * 11) % 350;
				dist200.append(toBase36Pair(val));
			}
		}
		String dist7Canon = dist200.toString();
		String speedInt = "120.0,0.0,128.75,1500.0,133.33333333333334,4500.0,57683712.125,9000.0,140.0,12000.0";
		String lane7k = "120,15,2,95,0,0,110,8,1,88,20,0,102,4,3,99,12,0,105,6,0,64,2,1";
		byte[] blob200 = ChartGraphCodec.encode(dist7Canon, speedInt, lane7k);
		check(ChartGraphCodec.hasMagicHeader(blob200), "S1a magic header present");
		int rawUtf8Len = dist7Canon.length() + speedInt.length() + lane7k.length();
		check(blob200.length < rawUtf8Len / 2,
				"S1a realistic 200s chart achieves >2x compression: blob=" + blob200.length + " raw=" + rawUtf8Len);
		assertCodecParity("S1a canonical 200s 7-col + int64 speed + 7K lane", dist7Canon, speedInt, lane7k);

		// (b) Legacy 5-col lowercase base-36 distribution -> EXPLICITLY maps to [0, 2, 3, 5, 6] (cols 1 and 4 stay 0!)
		String dist5Canon = "0102030405" + "0a0b0c0d0e" + "1z2y3x4w5v";
		ChartGraphCodec.DecodedGraph dec5 = ChartGraphCodec.decode(ChartGraphCodec.encode(dist5Canon, "", ""));
		check(dist5Canon.equals(dec5.distribution()), "S1b 5-col string round-trips verbatim");
		int[][] vals5 = dec5.distributionValues();
		check(vals5.length == 3, "S1b 5-col row count == 3");
		check(vals5[0][0] == 1 && vals5[0][1] == 0 && vals5[0][2] == 2 && vals5[0][3] == 3
				&& vals5[0][4] == 0 && vals5[0][5] == 4 && vals5[0][6] == 5,
				"S1b row 0 maps strictly to [0,2,3,5,6] with cols 1 & 4 == 0: " + Arrays.toString(vals5[0]));
		check(vals5[1][0] == 10 && vals5[1][1] == 0 && vals5[1][2] == 11 && vals5[1][3] == 12
				&& vals5[1][4] == 0 && vals5[1][5] == 13 && vals5[1][6] == 14,
				"S1b row 1 maps strictly to [0,2,3,5,6]: " + Arrays.toString(vals5[1]));
		assertCodecParity("S1b legacy 5-col", dist5Canon, "", "");

		// (c) Uppercase base-36 'A'-'Z' (7-col & 5-col), malformed '0/' negative-bucket (Desout's 49 rows!), odd/bad length, "", null
		String[] edgeDists = {
				"#0A0B0C0D0E0F0G",
				"0A0B0C0D0E",
				"#010/0304050607",
				"010/030405",
				"#010203",
				"01020304",
				"not-a-dist",
				"",
				null
		};
		for (int i = 0; i < edgeDists.length; i++) {
			assertCodecParity("S1c edgeDist[" + i + "]", edgeDists[i], "", "");
		}

		// (d) speedchange: fractional BPM, large BPM (57683712.125), fractional t (123.5), negative zero -0.0,
		//     NaN / Infinity / >2^53 (RAW_DOUBLE), non-canonical "120.00,0.00", odd/malformed "120,bad", "", null
		String negZeroSpeed = "120.0,-0.0,150.0,1000.0";
		ChartGraphCodec.DecodedGraph decNegZero = ChartGraphCodec.decode(ChartGraphCodec.encode("", negZeroSpeed, ""));
		check(negZeroSpeed.equals(decNegZero.speedchange()), "S1d -0.0 string verbatim");
		check(Double.doubleToRawLongBits(decNegZero.speedchangeValues()[0][1]) == Double.doubleToRawLongBits(-0.0d),
				"S1d -0.0 raw IEEE-754 sign bit preserved");

		String[] edgeSpeeds = {
				"120.0,0.0,128.75,123.5,57683712.125,9999.25",
				negZeroSpeed,
				"120.0,0.0,NaN,100.0,Infinity,200.0,-Infinity,300.0",
				"120.0,9007199254740994.0,150.0,-9007199254740994.0",
				"120.00,0.00,150.000,1000.00",
				"120,bad",
				"120.0,0.0,150.0",
				"120.0,-9223372036854775808.0,120.0,9223372036854775807.0",
				"",
				null
		};
		for (int i = 0; i < edgeSpeeds.length; i++) {
			assertCodecParity("S1d edgeSpeed[" + i + "]", "", edgeSpeeds[i], "");
		}

		// (e) lanenotes: 7K/14K triples, negative values, non-canonical/malformed, "", null
		String[] edgeLanes = {
				lane7k,
				"10,20,30,40,50,60,70,80,90,100,110,120,130,140,150,160,170,180,190,200,210,220,230,240,"
						+ "250,260,270,280,290,300,310,320,330,340,350,360,370,380,390,400,410,420,430,440,450,460,470,480",
				"-1,-5,0,12,-3,4",
				"01,02,03",
				"1,2,bad,4,5,6",
				"1,2",
				"",
				null
		};
		for (int i = 0; i < edgeLanes.length; i++) {
			assertCodecParity("S1e edgeLane[" + i + "]", "", "", edgeLanes[i]);
		}

		// (f) Corrupt BLOBs throw IllegalArgumentException cleanly
		byte[] validBlob = ChartGraphCodec.encode(dist7Canon, speedInt, lane7k);
		byte[] wrongMagic = validBlob.clone();
		wrongMagic[0] = 'X';
		byte[] wrongVer = validBlob.clone();
		wrongVer[2] = 99;
		byte[] truncated = Arrays.copyOf(validBlob, Math.max(4, validBlob.length / 2));
		byte[] trailingBytes = Arrays.copyOf(validBlob, validBlob.length + 3);
		trailingBytes[trailingBytes.length - 1] = 0x55;
		byte[][] badBlobs = {null, new byte[0], new byte[]{'C', 'G', 2}, wrongMagic, wrongVer, truncated, trailingBytes};
		for (int i = 0; i < badBlobs.length; i++) {
			boolean threw = false;
			try {
				ChartGraphCodec.decode(badBlobs[i]);
			} catch (IllegalArgumentException expected) {
				threw = true;
			}
			check(threw, "S1f corrupt blob[" + i + "] must throw IllegalArgumentException");
		}
	}

	private static void assertCodecParity(String label, String dist, String speed, String lane) {
		SongInformation ref = new SongInformation();
		ref.setDistribution(dist);
		ref.setSpeedchange(speed);
		ref.setLanenotes(lane);

		byte[] blob = ChartGraphCodec.encode(dist, speed, lane);
		ChartGraphCodec.DecodedGraph dec = ChartGraphCodec.decode(blob);

		check(java.util.Objects.equals(dist, dec.distribution()),
				label + " dist exact string round-trip mismatch: in=" + dist + " dec=" + dec.distribution());
		if (dist != null) {
			check(java.util.Objects.equals(ref.getDistribution(), dec.distribution()),
					label + " dist ref string mismatch: ref=" + ref.getDistribution() + " dec=" + dec.distribution());
		}
		check(Arrays.deepEquals(ref.getDistributionValues(), dec.distributionValues()),
				label + " dist int[][] mismatch");
		check(java.util.Objects.equals(speed, dec.speedchange()),
				label + " speed exact string round-trip mismatch: in=" + speed + " dec=" + dec.speedchange());
		if (speed != null) {
			check(java.util.Objects.equals(ref.getSpeedchange(), dec.speedchange()),
					label + " speed ref string mismatch: ref=" + ref.getSpeedchange() + " dec=" + dec.speedchange());
		}
		assertDoubleMatrixRawBitsEqual(label + " speed double[][]", ref.getSpeedchangeValues(), dec.speedchangeValues());
		check(java.util.Objects.equals(lane, dec.lanenotes()),
				label + " lane exact string round-trip mismatch: in=" + lane + " dec=" + dec.lanenotes());
		if (lane != null) {
			check(java.util.Objects.equals(ref.getLanenotes(), dec.lanenotes()),
					label + " lane ref string mismatch: ref=" + ref.getLanenotes() + " dec=" + dec.lanenotes());
		}
		check(Arrays.deepEquals(ref.getLanenotesValues(), dec.lanenotesValues()),
				label + " lane int[][] mismatch");
	}

	// =============================================================================================
	// S2. SongLibV2Importer Zero-Touch Read-Only Migration + Non-Empty WAL Fail-Closed + Anti-Clobber
	// =============================================================================================
	private static void verify2_ImporterZeroTouchWalFailClosedAndAntiClobber(Path dir) throws Exception {
		Path legacyDir = Files.createDirectory(dir.resolve("legacy"));
		Path targetDir = Files.createDirectory(dir.resolve("target"));
		Path offlineRoot = dir.resolve("root_offline_missing"); // intentionally does NOT exist on disk
		Path onlineRoot = Files.createDirectory(dir.resolve("root_online"));
		Path onlineSub = Files.createDirectory(onlineRoot.resolve("pack_1"));
		String[] bmsRoots = {offlineRoot.toString(), onlineRoot.toString()};

		Path legacySongDb = legacyDir.resolve("songdata.db");
		Path legacyInfoDb = legacyDir.resolve("songinfo.db");

		String shaDup = hex64(2001);
		String shaOnly = hex64(2002);
		String shaNoInfo = hex64(2003);
		String shaOrphan = hex64(2099);

		// Create legacy songdata.db via SQLiteSongDatabaseAccessor so schema matches production 100%, then populate
		SQLiteSongDatabaseAccessor legacyAcc = new SQLiteSongDatabaseAccessor(legacySongDb.toString(), bmsRoots);
		legacyAcc.close();
		SongInformationAccessor legacyInfoAcc = new SongInformationAccessor(legacyInfoDb.toString());
		legacyInfoAcc.close();

		try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + legacySongDb)) {
			try (Statement st = c.createStatement()) {
				st.execute("PRAGMA journal_mode=DELETE");
			}
			try (PreparedStatement pf = c.prepareStatement(
					"INSERT INTO folder (title, subtitle, command, path, banner, parent, type, date, adddate, max) "
							+ "VALUES (?, '', '', ?, '', ?, 0, 1000, 1000, 0)")) {
				pf.setString(1, "Offline Pack");
				pf.setString(2, offlineRoot.resolve("pack_off").toString() + java.io.File.separator);
				pf.setString(3, "e2977170");
				pf.executeUpdate();
				pf.setString(1, "Online Pack");
				pf.setString(2, onlineSub.toString() + java.io.File.separator);
				pf.setString(3, "e2977170");
				pf.executeUpdate();
			}
			try (PreparedStatement ps = c.prepareStatement(
					"INSERT INTO song (md5, sha256, title, subtitle, genre, artist, subartist, tag, path, folder, "
							+ "stagefile, banner, backbmp, preview, parent, level, difficulty, maxbpm, minbpm, length, "
							+ "mode, judge, feature, content, date, favorite, adddate, notes, charthash) "
							+ "VALUES (?, ?, ?, ?, ?, ?, ?, '', ?, ?, '', '', '', '', ?, 12, 3, 180, 120, 120000, "
							+ "7, 2, 0, 0, ?, 0, ?, 1500, ?)")) {
				// Duplicate sha256 #1: in OFFLINE root with LATER adddate=5000
				ps.setString(1, hex32(2001).toUpperCase(Locale.ROOT)); // non-canonical uppercase md5
				ps.setString(2, shaDup);
				ps.setString(3, "Dup Chart [Special %_\"']");
				ps.setString(4, "[ANOTHER]");
				ps.setString(5, "TECHNO");
				ps.setString(6, "Artist A");
				ps.setString(7, "obj.X");
				ps.setString(8, offlineRoot.resolve("pack_off").resolve("dup.bms").toString());
				ps.setString(9, "fold_off");
				ps.setString(10, "e2977170");
				ps.setInt(11, 2000);
				ps.setInt(12, 5000);
				ps.setString(13, ""); // empty charthash
				ps.executeUpdate();

				// Duplicate sha256 #2: in ONLINE root with EARLIER adddate=3000 -> chart.first_added_epoch MUST be 3000!
				ps.setString(1, hex32(2001));
				ps.setString(2, shaDup);
				ps.setString(3, "Dup Chart [Special %_\"']");
				ps.setString(4, "[ANOTHER]");
				ps.setString(5, "TECHNO");
				ps.setString(6, "Artist A");
				ps.setString(7, "obj.X");
				ps.setString(8, onlineSub.resolve("dup.bms").toString());
				ps.setString(9, "fold_on");
				ps.setString(10, "e2977170");
				ps.setInt(11, 2001);
				ps.setInt(12, 3000);
				ps.setString(13, hex64(9001).toUpperCase(Locale.ROOT));
				ps.executeUpdate();

				// Second chart with info (malformed '0/' dist + large BPM)
				ps.setString(1, "");
				ps.setString(2, shaOnly);
				ps.setString(3, "Edge Info Song");
				ps.setString(4, "");
				ps.setString(5, "TRANCE");
				ps.setString(6, "Artist B");
				ps.setString(7, "");
				ps.setString(8, onlineSub.resolve("edge.bms").toString());
				ps.setString(9, "fold_on");
				ps.setString(10, "e2977170");
				ps.setInt(11, 2002);
				ps.setInt(12, 4000);
				ps.setString(13, hex64(9002));
				ps.executeUpdate();

				// Third chart with NO songinfo row
				ps.setString(1, hex32(2003));
				ps.setString(2, shaNoInfo);
				ps.setString(3, "NoInfo Chart");
				ps.setString(4, "");
				ps.setString(5, "HOUSE");
				ps.setString(6, "Artist C");
				ps.setString(7, "");
				ps.setString(8, onlineSub.resolve("noinfo.bms").toString());
				ps.setString(9, "fold_on");
				ps.setString(10, "e2977170");
				ps.setInt(11, 2003);
				ps.setInt(12, 4100);
				ps.setString(13, "");
				ps.executeUpdate();
			}
			try (PreparedStatement pr = c.prepareStatement(
					"INSERT INTO song_resource (path, version, checkdate, sound_events, sound_missing_events, bga_refs, bga_missing, files) "
							+ "VALUES (?, 1, 123456, 100, 3, 2, 1, '{\"missing\":[\"a.wav\"]}')")) {
				pr.setString(1, onlineSub.resolve("edge.bms").toString());
				pr.executeUpdate();
			}
		}

		try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + legacyInfoDb)) {
			try (Statement st = c.createStatement()) {
				st.execute("PRAGMA journal_mode=DELETE");
			}
			try (PreparedStatement pi = c.prepareStatement(
					"INSERT INTO information (sha256, n, ln, s, ls, total, density, peakdensity, enddensity, "
							+ "distribution, speedchange, lanenotes, mainbpm) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
				// shaDup: legacy 5-col distribution
				pi.setString(1, shaDup);
				pi.setInt(2, 1000); pi.setInt(3, 100); pi.setInt(4, 50); pi.setInt(5, 10);
				pi.setDouble(6, 400.0); pi.setDouble(7, 10.5); pi.setDouble(8, 22.0); pi.setDouble(9, 15.0);
				pi.setString(10, "0102030405" + "0a0b0c0d0e");
				pi.setString(11, "120.0,0.0,180.0,3000.0");
				pi.setString(12, "10,1,0,20,2,0,30,3,0,40,4,0,50,5,0,60,6,0,70,7,0,80,8,0");
				pi.setDouble(13, 180.0);
				pi.executeUpdate();

				// shaOnly: malformed '0/' distribution + huge float32-breaking BPM
				pi.setString(1, shaOnly);
				pi.setInt(2, 500); pi.setInt(3, 0); pi.setInt(4, 25); pi.setInt(5, 0);
				pi.setDouble(6, 300.0); pi.setDouble(7, 8.0); pi.setDouble(8, 16.0); pi.setDouble(9, 11.0);
				pi.setString(10, "#010/0304050607");
				pi.setString(11, "57683712.125,0.0,120.0,-0.0");
				pi.setString(12, "1,0,0,2,0,0,3,0,0,4,0,0,5,0,0,6,0,0,7,0,0,8,0,0");
				pi.setDouble(13, 57683712.125);
				pi.executeUpdate();

				// shaOrphan: absent from songdata.db -> MUST be pruned during import!
				pi.setString(1, shaOrphan);
				pi.setInt(2, 10); pi.setInt(3, 0); pi.setInt(4, 0); pi.setInt(5, 0);
				pi.setDouble(6, 100.0); pi.setDouble(7, 1.0); pi.setDouble(8, 2.0); pi.setDouble(9, 1.0);
				pi.setString(10, ""); pi.setString(11, ""); pi.setString(12, "");
				pi.setDouble(13, 120.0);
				pi.executeUpdate();
			}
		}

		// Delete any leftover -wal/-shm before taking baseline snapshot
		Files.deleteIfExists(Path.of(legacySongDb + "-wal"));
		Files.deleteIfExists(Path.of(legacySongDb + "-shm"));
		Files.deleteIfExists(Path.of(legacyInfoDb + "-wal"));
		Files.deleteIfExists(Path.of(legacyInfoDb + "-shm"));

		String songDbDigestBefore = sha256Hex(Files.readAllBytes(legacySongDb));
		String infoDbDigestBefore = sha256Hex(Files.readAllBytes(legacyInfoDb));
		List<String> legacyFilesBefore = listFileNames(legacyDir);
		Path targetV2 = targetDir.resolve("songlib_v2.db");

		// 2a. PreviewGuard blocks import completely, creates ZERO files
		SongLibV2Importer.ImportReport pgReport = PreviewGuard.call(new PreviewSandbox(),
				() -> SongLibV2Importer.importFromLegacy(legacySongDb, legacyInfoDb, targetV2, bmsRoots, false));
		check(!pgReport.success() && pgReport.blockedByPreview(), "S2a PreviewGuard blocks import: " + pgReport);
		check(!Files.exists(targetV2) && listFileNames(targetDir).isEmpty(), "S2a PreviewGuard creates ZERO files");

		// 2b. Non-empty WAL fail-closed (both songdata.db-wal AND songinfo.db-wal!)
		verify2b_NonEmptyWalFailClosed(dir.resolve("wal_song"), legacySongDb, legacyInfoDb, bmsRoots, true);
		verify2b_NonEmptyWalFailClosed(dir.resolve("wal_info"), legacySongDb, legacyInfoDb, bmsRoots, false);

		// 2c. Normal read-only import: exact counts, zero sidecars, byte-for-byte source preservation, offline availability & min adddate
		SongLibV2Importer.ImportReport rep = SongLibV2Importer.importFromLegacy(legacySongDb, legacyInfoDb, targetV2, bmsRoots, false);
		check(rep.success() && !rep.blockedByPreview(), "S2c normal import succeeds: " + rep);
		check(rep.chartsImported() == 3 && rep.locationsImported() == 4 && rep.infoRowsMerged() == 2
				&& rep.infoOrphansPruned() == 1 && rep.foldersImported() == 2 && rep.resourceIssuesImported() == 1,
				"S2c exact import counts: " + rep);
		check(listFileNames(legacyDir).equals(legacyFilesBefore),
				"S2c ZERO -wal/-shm sidecars created next to legacy DBs: " + listFileNames(legacyDir));
		check(sha256Hex(Files.readAllBytes(legacySongDb)).equals(songDbDigestBefore), "S2c legacy songdata.db SHA-256 unchanged");
		check(sha256Hex(Files.readAllBytes(legacyInfoDb)).equals(infoDbDigestBefore), "S2c legacy songinfo.db SHA-256 unchanged");
		checkNoTmpFiles(targetDir);

		// Verify DB contents directly: offline root flag, availability=1 vs 0, min first_added_epoch=3000, lossless graph
		check("1".equals(querySingleString(targetV2,
				"SELECT offline FROM library_root WHERE abs_path = '" + sqlEsc(offlineRoot.toAbsolutePath().normalize().toString()) + "'")),
				"S2c offline root has library_root.offline = 1");
		check("0".equals(querySingleString(targetV2,
				"SELECT offline FROM library_root WHERE abs_path = '" + sqlEsc(onlineRoot.toAbsolutePath().normalize().toString()) + "'")),
				"S2c online root has library_root.offline = 0");
		check("1".equals(querySingleString(targetV2,
				"SELECT availability FROM chart_location WHERE path LIKE '%pack_off%'")),
				"S2c offline location has availability = 1");
		check("0".equals(querySingleString(targetV2,
				"SELECT availability FROM chart_location WHERE path LIKE '%pack_1%dup.bms'")),
				"S2c online location has availability = 0");
		check("3000".equals(querySingleString(targetV2,
				"SELECT first_added_epoch FROM chart WHERE lower(hex(sha256)) = '" + shaDup + "'")),
				"S2c chart.first_added_epoch picked min(5000, 3000) == 3000 across duplicates");

		// Verify imported SongInformation lossless parity on shaDup (5-col) and shaOnly ('0/' & huge BPM)
		try (SongLibV2DatabaseAccessor v2 = new SongLibV2DatabaseAccessor(targetV2.toString(), bmsRoots)) {
			SongLibV2InformationAccessor v2Info = v2.createInformationAccessor();
			try {
				SongInformation infDup = v2Info.getInformation(shaDup);
				check(infDup != null && "01020304050a0b0c0d0e".equals(infDup.getDistribution()), "S2c shaDup 5-col dist verbatim");
				check(infDup.getDistributionValues()[0][1] == 0 && infDup.getDistributionValues()[0][2] == 2
						&& infDup.getDistributionValues()[0][4] == 0 && infDup.getDistributionValues()[0][6] == 5,
						"S2c shaDup 5-col array [0,2,3,5,6]");
				SongInformation infEdge = v2Info.getInformation(shaOnly);
				check(infEdge != null && "#010/0304050607".equals(infEdge.getDistribution()), "S2c shaOnly malformed dist verbatim");
				check(Double.doubleToRawLongBits(infEdge.getSpeedchangeValues()[0][0]) == Double.doubleToRawLongBits(57683712.125),
						"S2c shaOnly huge BPM exact raw bits");
				check(Double.doubleToRawLongBits(infEdge.getSpeedchangeValues()[1][1]) == Double.doubleToRawLongBits(-0.0d),
						"S2c shaOnly -0.0 exact raw bits");
				check(v2Info.getInformation(shaNoInfo) == null, "S2c chart without songinfo returns null");
				check(v2Info.getInformation(shaOrphan) == null, "S2c orphan songinfo row pruned");
			} finally {
				v2Info.close();
			}
		}

		// 2d. Anti-clobber (overwrite=false), overwrite=true, and corrupt/0-byte/missing-table source preserves existing target!
		String v2DigestBefore = sha256Hex(Files.readAllBytes(targetV2));
		SongLibV2Importer.ImportReport noClobber = SongLibV2Importer.importFromLegacy(legacySongDb, legacyInfoDb, targetV2, bmsRoots, false);
		check(!noClobber.success() && !noClobber.blockedByPreview(), "S2d overwrite=false refuses clobber");
		check(sha256Hex(Files.readAllBytes(targetV2)).equals(v2DigestBefore), "S2d existing target byte-identical");
		checkNoTmpFiles(targetDir);

		SongLibV2Importer.ImportReport overwritten = SongLibV2Importer.importFromLegacy(legacySongDb, legacyInfoDb, targetV2, bmsRoots, true);
		check(overwritten.success() && overwritten.chartsImported() == 3, "S2d overwrite=true succeeds");
		checkNoTmpFiles(targetDir);

		String v2DigestAfterOverwrite = sha256Hex(Files.readAllBytes(targetV2));
		Path zeroSrc = dir.resolve("zero_src.db");
		Files.write(zeroSrc, new byte[0]);
		Path garbageSrc = dir.resolve("garbage_src.db");
		Files.writeString(garbageSrc, "NOT-A-SQLITE-DB-AT-ALL", StandardCharsets.UTF_8);
		Path missingTableSrc = dir.resolve("missing_table.db");
		try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + missingTableSrc);
				Statement st = c.createStatement()) {
			st.execute("CREATE TABLE other(x INT)");
		}
		for (Path badSrc : List.of(zeroSrc, garbageSrc, missingTableSrc)) {
			SongLibV2Importer.ImportReport badRep = SongLibV2Importer.importFromLegacy(badSrc, null, targetV2, bmsRoots, true);
			check(!badRep.success(), "S2d bad source fails closed: " + badSrc.getFileName());
			check(sha256Hex(Files.readAllBytes(targetV2)).equals(v2DigestAfterOverwrite),
					"S2d failed overwrite preserved existing target byte-for-byte");
			checkNoTmpFiles(targetDir);
		}
	}

	private static void verify2b_NonEmptyWalFailClosed(Path dir, Path srcSong, Path srcInfo, String[] bmsRoots,
			boolean dirtySongDb) throws Exception {
		Files.createDirectories(dir);
		Path copySong = dir.resolve("songdata.db");
		Path copyInfo = dir.resolve("songinfo.db");
		Path targetV2 = dir.resolve("out_should_not_exist.db");
		Files.copy(srcSong, copySong);
		Files.copy(srcInfo, copyInfo);

		Path dirtyDb = dirtySongDb ? copySong : copyInfo;
		Path walPath = Path.of(dirtyDb + "-wal");
		try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dirtyDb);
				Statement st = c.createStatement()) {
			st.execute("PRAGMA journal_mode=WAL");
			st.execute("PRAGMA wal_autocheckpoint=0");
			if (dirtySongDb) {
				st.executeUpdate("UPDATE song SET title = title || ' (wal)'");
			} else {
				st.executeUpdate("UPDATE information SET n = n + 1");
			}
			check(Files.exists(walPath) && Files.size(walPath) > 0, "S2b precondition: non-empty -wal created");
			String dbDigest = sha256Hex(Files.readAllBytes(dirtyDb));
			String walDigest = sha256Hex(Files.readAllBytes(walPath));

			SongLibV2Importer.ImportReport rep = SongLibV2Importer.importFromLegacy(copySong, copyInfo, targetV2, bmsRoots, false);
			check(!rep.success() && !rep.blockedByPreview(), "S2b non-empty WAL import MUST fail closed: " + rep);
			String msgLower = rep.message() == null ? "" : rep.message().toLowerCase(Locale.ROOT);
			check(msgLower.contains("wal") || msgLower.contains("close"),
					"S2b failure message mentions WAL / closing legacy version: " + rep.message());
			check(!Files.exists(targetV2), "S2b failed WAL import creates ZERO target file");
			checkNoTmpFiles(dir);
			check(sha256Hex(Files.readAllBytes(dirtyDb)).equals(dbDigest), "S2b source DB byte-identical (not checkpointed)");
			check(sha256Hex(Files.readAllBytes(walPath)).equals(walDigest), "S2b source -wal byte-identical (not checkpointed)");

			// Clean checkpoint before closing so Windows deletes temp dir cleanly
			st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
			st.execute("PRAGMA journal_mode=DELETE");
		}
	}

	// =============================================================================================
	// S3. Single-Column External-Content FTS5 trigram Search Parity + Live Scan Sync
	// =============================================================================================
	private static void verify3_Fts5SearchParityAndLiveScanSync(Path dir) throws Exception {
		Path bmsRoot = Files.createDirectory(dir.resolve("bmsroot"));
		Path pack = Files.createDirectory(bmsRoot.resolve("pack"));
		Path legacyDb = dir.resolve("legacy_songdata.db");
		Path v2Db = dir.resolve("songlib_v2.db");
		String[] roots = {bmsRoot.toString()};

		// Rich corpus exercising cross-column boundaries, quotes, LIKE wildcards, CJK, fullwidth, Greek, and surrogate pairs
		SongData[] corpus = {
				makeSongData(hex64(3001), "Alpha", "Beta", "TRANCE", "the Artist", "sub", pack.resolve("s1.bms").toString()),
				makeSongData(hex64(3002), "100% Pure", "a_b [ANOTHER]", "HARDCORE", "DJ \"Quote\" 'Single'", "", pack.resolve("s2.bms").toString()),
				makeSongData(hex64(3003), "千本桜", "[発狂]", "和風", "黒うさP", "", pack.resolve("s3.bms").toString()),
				makeSongData(hex64(3004), "Song ／Ａ１８", "[Ω] Final", "ARTCORE", "Composer", "", pack.resolve("s4.bms").toString()),
				makeSongData(hex64(3005), "Beat 🎵🎶 Mix", "Drop 🎵🎶🎹 Live", "ELECTRO", "EmojiDJ", "", pack.resolve("s5.bms").toString()),
				makeSongData(hex64(3006), "the quick brown", "fox", "JAZZ", "Plain", "", pack.resolve("s6.bms").toString())
		};

		SQLiteSongDatabaseAccessor legacy = new SQLiteSongDatabaseAccessor(legacyDb.toString(), roots);
		try {
			legacy.setSongDatas(corpus);
		} finally {
			legacy.close();
		}
		SongLibV2Importer.ImportReport imp = SongLibV2Importer.importFromLegacy(legacyDb, null, v2Db, roots, false);
		check(imp.success() && imp.chartsImported() == corpus.length, "S3 import corpus into V2: " + imp);

		String[] queries = {
				"a b",
				"Alpha ",
				"the ",
				"\"Quote\"",
				"'Single'",
				"100%",
				"a_b",
				"%",
				"_",
				"千本桜",
				"発狂",
				"／Ａ１８",
				"／ａ１８",
				"[Ω] ",
				"[ω] ",
				"🎵🎶",       // 2 supplementary code points (UTF-16 length == 4, codePointCount == 2 -> MUST use LIKE!)
				"🎵🎶🎹",     // 3 supplementary code points (codePointCount == 3 -> FTS5 trigram!)
				"",
				"a",
				"ab",
				"  ",
				"*",
				"foo-bar"
		};

		SQLiteSongDatabaseAccessor legacyRead = new SQLiteSongDatabaseAccessor(legacyDb.toString(), roots);
		try (SongLibV2DatabaseAccessor v2 = new SongLibV2DatabaseAccessor(v2Db.toString(), roots)) {
			for (String q : queries) {
				Set<String> expectedShas = shaSet(legacyRead.getSongDatasByText(q));
				v2.resetQueryCounters();
				Set<String> actualShas = shaSet(v2.getSongDatasByText(q));
				check(expectedShas.equals(actualShas),
						"S3 search parity mismatch for query <" + q + ">: expected=" + expectedShas + " actual=" + actualShas);

				if ("🎵🎶".equals(q)) {
					check(actualShas.contains(hex64(3005)), "S3 2-emoji surrogate query MUST match s5");
					check(v2.likeFallbackQueryCount() == 1 && v2.ftsQueryCount() == 0,
							"S3 2-emoji surrogate (codePointCount==2) MUST take LIKE fallback, not FTS5: fts="
									+ v2.ftsQueryCount() + " like=" + v2.likeFallbackQueryCount());
				} else if ("🎵🎶🎹".equals(q)) {
					check(actualShas.contains(hex64(3005)), "S3 3-emoji surrogate query MUST match s5");
					check(v2.ftsQueryCount() == 1 && v2.likeFallbackQueryCount() == 0,
							"S3 3-emoji surrogate (codePointCount==3) MUST take FTS5 path: fts="
									+ v2.ftsQueryCount() + " like=" + v2.likeFallbackQueryCount());
				} else if ("千本桜".equals(q) || "Alpha ".equals(q)) {
					check(v2.ftsQueryCount() == 1, "S3 >=3 codepoint query <" + q + "> uses FTS5");
				} else if ("ab".equals(q) || "a".equals(q)) {
					check(v2.likeFallbackQueryCount() == 1, "S3 <3 codepoint query <" + q + "> uses LIKE fallback");
				}
			}

			// Live scan add / same-second modify / delete FTS5 sync
			Path liveRoot = Files.createDirectory(dir.resolve("live_root"));
			Path liveFolder = Files.createDirectory(liveRoot.resolve("live_pack"));
			Path bmsFile = liveFolder.resolve("dynamic.bms");
			String[] liveRoots = {liveRoot.toString()};
			Path liveV2Db = dir.resolve("live_v2.db");

			try (SongLibV2DatabaseAccessor liveV2 = new SongLibV2DatabaseAccessor(liveV2Db.toString(), liveRoots)) {
				SongLibV2InformationAccessor liveInfo = liveV2.createInformationAccessor();
				try {
					// 1) Add real .bms
					Files.writeString(bmsFile, buildBms("UniqueAlphaTitle", "ArtistLive", 150.0, 2), StandardCharsets.UTF_8);
					liveV2.updateSongDatas(null, liveRoots, false, liveInfo);
					SongData[] found1 = liveV2.getSongDatasByText("UniqueAlphaTitle");
					check(found1.length == 1, "S3 live add found in FTS5");
					String sha1 = found1[0].getSha256();
					SongInformation info1 = liveInfo.getInformation(sha1);
					check(info1 != null && info1.validate() && !info1.isGraphLoaded() && info1.getN() > 0 && info1.getMainbpm() == 150.0,
							"S3 live add populated scalars + lazy graph");

					// 2) Modify #TITLE within the SAME wall-clock second (changing file size/content) -> old 0, new 1!
					Files.writeString(bmsFile, buildBms("ModifiedOmegaTitleExtended", "ArtistLive", 175.0, 4), StandardCharsets.UTF_8);
					liveV2.updateSongDatas(null, liveRoots, false, liveInfo);
					check(liveV2.getSongDatasByText("UniqueAlphaTitle").length == 0,
							"S3 same-second modify removed old title from FTS5");
					SongData[] found2 = liveV2.getSongDatasByText("ModifiedOmegaTitleExtended");
					check(found2.length == 1, "S3 same-second modify indexed new title in FTS5 immediately");
					String sha2 = found2[0].getSha256();
					check(!sha1.equals(sha2), "S3 modified chart has new sha256");

					// 3) Delete .bms -> 0 FTS5 matches and chart/chart_graph pruned!
					Files.delete(bmsFile);
					liveV2.updateSongDatas(null, liveRoots, false, liveInfo);
					check(liveV2.getSongDatasByText("ModifiedOmegaTitleExtended").length == 0,
							"S3 live delete removed title from FTS5");
					check("0".equals(querySingleString(liveV2Db, "SELECT COUNT(*) FROM chart")),
							"S3 live delete pruned chart row");
					check("0".equals(querySingleString(liveV2Db, "SELECT COUNT(*) FROM chart_graph")),
							"S3 live delete pruned chart_graph row");
				} finally {
					liveInfo.close();
				}
			}
		} finally {
			legacyRead.close();
		}
	}

	// =============================================================================================
	// S4. Lazy SongInformation Graph Loading & Defensive Guards
	// =============================================================================================
	private static void verify4_LazyGraphLoadingAndDefensiveGuards(Path dir) throws Exception {
		Path bmsRoot = Files.createDirectory(dir.resolve("bmsroot"));
		Path pack = Files.createDirectory(bmsRoot.resolve("pack"));
		String[] roots = {bmsRoot.toString()};
		Path legacySongDb = dir.resolve("songdata.db");
		Path legacyInfoDb = dir.resolve("songinfo.db");
		Path v2Db = dir.resolve("songlib_v2.db");

		// Seed 600 songs with info + 5 songs without info (>500 chunk boundary!)
		SQLiteSongDatabaseAccessor ldb = new SQLiteSongDatabaseAccessor(legacySongDb.toString(), roots);
		ldb.close();
		SongInformationAccessor linfo = new SongInformationAccessor(legacyInfoDb.toString());
		linfo.close();

		SongData[] allSongs = new SongData[605];
		try (Connection sc = DriverManager.getConnection("jdbc:sqlite:" + legacySongDb);
				Connection ic = DriverManager.getConnection("jdbc:sqlite:" + legacyInfoDb)) {
			sc.setAutoCommit(false);
			ic.setAutoCommit(false);
			try (PreparedStatement ps = sc.prepareStatement(
					"INSERT INTO song (md5, sha256, title, subtitle, genre, artist, subartist, tag, path, folder, "
							+ "stagefile, banner, backbmp, preview, parent, level, difficulty, maxbpm, minbpm, length, "
							+ "mode, judge, feature, content, date, favorite, adddate, notes, charthash) "
							+ "VALUES (?, ?, ?, '', 'G', 'A', '', '', ?, 'f1', '', '', '', '', 'p1', 10, 3, 150, 150, 100000, "
							+ "7, 2, 0, 0, 1000, 0, 1000, 1000, '')");
					PreparedStatement pi = ic.prepareStatement(
							"INSERT INTO information (sha256, n, ln, s, ls, total, density, peakdensity, enddensity, "
									+ "distribution, speedchange, lanenotes, mainbpm) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
				for (int i = 0; i < 605; i++) {
					String sha = hex64(40000 + i);
					String md5 = hex32(40000 + i);
					String path = pack.resolve("s_" + i + ".bms").toString();
					allSongs[i] = makeSongData(sha, "Song " + i, "", "G", "A", "", path);
					ps.setString(1, md5);
					ps.setString(2, sha);
					ps.setString(3, "Song " + i);
					ps.setString(4, path);
					ps.addBatch();

					if (i < 600) {
						pi.setString(1, sha);
						pi.setInt(2, 1000 + i);
						pi.setInt(3, 50 + (i % 10));
						pi.setInt(4, 20 + (i % 5));
						pi.setInt(5, i % 3);
						pi.setDouble(6, 300.0 + i);
						pi.setDouble(7, 10.0 + i * 0.01);
						pi.setDouble(8, 20.0 + i * 0.01);
						pi.setDouble(9, 15.0 + i * 0.01);
						pi.setString(10, "#01020304050607" + "02030405060708");
						pi.setString(11, (120.0 + i) + ",0.0," + (140.0 + i) + ",2000.0");
						pi.setString(12, "10,1,0,20,2,0,30,3,0,40,4,0,50,5,0,60,6,0,70,7,0,80,8,0");
						pi.setDouble(13, 120.0 + i);
						pi.addBatch();
					}
				}
				ps.executeBatch();
				pi.executeBatch();
			}
			sc.commit();
			ic.commit();
		}

		SongLibV2Importer.ImportReport imp = SongLibV2Importer.importFromLegacy(legacySongDb, legacyInfoDb, v2Db, roots, false);
		check(imp.success() && imp.chartsImported() == 605 && imp.infoRowsMerged() == 600, "S4 import 605 songs: " + imp);

		SongInformation unloadedForCloseTest;
		try (SongLibV2DatabaseAccessor v2 = new SongLibV2DatabaseAccessor(v2Db.toString(), roots)) {
			SongLibV2InformationAccessor v2Info = v2.createInformationAccessor();
			try {
				// 4a. Batch-load 600 songs (>500 chunk boundary) -> 2 scalar batches, 0 graph BLOB reads!
				SongData[] batch600 = Arrays.copyOf(allSongs, 600);
				v2.resetQueryCounters();
				v2Info.getInformation(batch600);
				check(v2.scalarInfoBatchCount() == 2,
						"S4 600-song batch executes 2 SQL chunks (500+100): actual=" + v2.scalarInfoBatchCount());
				check(v2.graphBlobLoadCount() == 0, "S4 600-song batch reads ZERO chart_graph BLOBs");

				for (int i = 0; i < 600; i++) {
					SongInformation inf = batch600[i].getInformation();
					check(inf != null, "S4 info populated for song " + i);
					check(inf.validate(), "S4 validate() == true");
					check(!inf.isGraphLoaded(), "S4 validate() does NOT load graph");
					check(inf.getN() == 1000 + i && inf.getLn() == 50 + (i % 10) && inf.getS() == 20 + (i % 5)
							&& inf.getLs() == (i % 3) && inf.getTotal() == 300.0 + i
							&& inf.getDensity() == 10.0 + i * 0.01 && inf.getPeakdensity() == 20.0 + i * 0.01
							&& inf.getEnddensity() == 15.0 + i * 0.01 && inf.getMainbpm() == 120.0 + i,
							"S4 all 9 scalar getters exact for song " + i);
				}
				check(v2.graphBlobLoadCount() == 0, "S4 all 9 scalar getters + validate across 600 songs kept graphBlobLoadCount == 0");

				// Charts with has_info == 0 stay null
				SongData[] noInfoBatch = Arrays.copyOfRange(allSongs, 600, 605);
				v2Info.getInformation(noInfoBatch);
				for (int i = 0; i < noInfoBatch.length; i++) {
					check(noInfoBatch[i].getInformation() == null, "S4 has_info=0 chart has null SongInformation");
				}

				// 4b. Concurrent first-read race: 8 threads behind CyclicBarrier -> graphBlobLoadCount increments by EXACTLY 1!
				SongInformation raceInfo = batch600[0].getInformation();
				long loadsBeforeRace = v2.graphBlobLoadCount();
				int threads = 8;
				CyclicBarrier barrier = new CyclicBarrier(threads);
				int[][][] distResults = new int[threads][][];
				double[][][] speedResults = new double[threads][][];
				int[][][] laneResults = new int[threads][][];
				AtomicReference<Throwable> raceErr = new AtomicReference<>();
				Thread[] workers = new Thread[threads];
				for (int t = 0; t < threads; t++) {
					final int idx = t;
					workers[t] = new Thread(() -> {
						try {
							barrier.await(5, TimeUnit.SECONDS);
							if (idx % 3 == 0) {
								distResults[idx] = raceInfo.getDistributionValues();
								speedResults[idx] = raceInfo.getSpeedchangeValues();
								laneResults[idx] = raceInfo.getLanenotesValues();
							} else if (idx % 3 == 1) {
								speedResults[idx] = raceInfo.getSpeedchangeValues();
								laneResults[idx] = raceInfo.getLanenotesValues();
								distResults[idx] = raceInfo.getDistributionValues();
							} else {
								laneResults[idx] = raceInfo.getLanenotesValues();
								distResults[idx] = raceInfo.getDistributionValues();
								speedResults[idx] = raceInfo.getSpeedchangeValues();
							}
						} catch (Throwable ex) {
							raceErr.compareAndSet(null, ex);
						}
					}, "s4-graph-race-" + idx);
					workers[t].start();
				}
				for (Thread w : workers) {
					w.join(5000);
					check(!w.isAlive(), "S4 race worker finished cleanly");
				}
				check(raceErr.get() == null, "S4 concurrent graph race threw no error: " + raceErr.get());
				check(v2.graphBlobLoadCount() == loadsBeforeRace + 1,
						"S4 8-thread concurrent read invoked graphLoader EXACTLY ONCE: delta=" + (v2.graphBlobLoadCount() - loadsBeforeRace));
				check(raceInfo.isGraphLoaded(), "S4 raceInfo.isGraphLoaded() == true");
				for (int t = 1; t < threads; t++) {
					check(Arrays.deepEquals(distResults[0], distResults[t]), "S4 all threads see identical dist");
					assertDoubleMatrixRawBitsEqual("S4 all threads see identical speed", speedResults[0], speedResults[t]);
					check(Arrays.deepEquals(laneResults[0], laneResults[t]), "S4 all threads see identical lane");
				}

				// 4c. Setter override on fresh unloaded SongInformation
				SongInformation overrideInfo = batch600[1].getInformation();
				check(!overrideInfo.isGraphLoaded(), "S4c starts unloaded");
				overrideInfo.setDistribution("#01020304050607");
				check("#01020304050607".equals(overrideInfo.getDistribution()), "S4c custom distribution applied");
				check(overrideInfo.getDistributionValues().length == 1, "S4c custom distribution values length == 1");
				double[][] dbSpeed = overrideInfo.getSpeedchangeValues();
				check(dbSpeed.length == 2 && dbSpeed[0][0] == 121.0 && dbSpeed[1][0] == 141.0,
						"S4c DB speedchange preserved alongside custom distribution");
				check("#01020304050607".equals(overrideInfo.getDistribution()),
						"S4c custom distribution NOT clobbered by reading speedchange");

				// Hold an unloaded SongInformation to test after closing accessor
				unloadedForCloseTest = batch600[2].getInformation();
				check(!unloadedForCloseTest.isGraphLoaded(), "S4d held SongInformation is still unloaded");
			} finally {
				v2Info.close();
			}
		}

		// 4d. Closed accessor access: NO uncaught exception, safe empty arrays, all 9 scalars STILL exact!
		check(unloadedForCloseTest.getDistributionValues().length == 0, "S4d closed accessor dist returns empty");
		check(unloadedForCloseTest.getSpeedchangeValues().length == 0, "S4d closed accessor speed returns empty");
		check(unloadedForCloseTest.getLanenotesValues().length == 0, "S4d closed accessor lane returns empty");
		check(unloadedForCloseTest.getN() == 1002 && unloadedForCloseTest.getLn() == 52
				&& unloadedForCloseTest.getS() == 22 && unloadedForCloseTest.getLs() == 2
				&& unloadedForCloseTest.getTotal() == 302.0 && unloadedForCloseTest.getMainbpm() == 122.0,
				"S4d closed accessor keeps all 9 scalar fields intact");

		// 4e. Corrupt chart_graph BLOB -> scalars exact, graph getters return safe empty without crashing!
		String corruptSha = hex64(40003);
		try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + v2Db);
				PreparedStatement ps = c.prepareStatement(
						"UPDATE chart_graph SET graph_blob = ? WHERE chart_id = (SELECT chart_id FROM chart WHERE lower(hex(sha256)) = ?)")) {
			ps.setBytes(1, new byte[]{0x01, 0x02, 0x03, 0x04, 0x05});
			ps.setString(2, corruptSha);
			check(ps.executeUpdate() == 1, "S4e corrupted 1 chart_graph BLOB row");
		}
		try (SongLibV2DatabaseAccessor v2 = new SongLibV2DatabaseAccessor(v2Db.toString(), roots)) {
			SongLibV2InformationAccessor v2Info = v2.createInformationAccessor();
			try {
				SongInformation infCorrupt = v2Info.getInformation(corruptSha);
				check(infCorrupt != null && infCorrupt.getN() == 1003 && infCorrupt.getMainbpm() == 123.0,
						"S4e corrupt BLOB scalars still exact");
				check(infCorrupt.getDistributionValues().length == 0, "S4e corrupt BLOB dist returns safe empty array");
				check(infCorrupt.getSpeedchangeValues().length == 0, "S4e corrupt BLOB speed returns safe empty array");
				check(infCorrupt.getLanenotesValues().length == 0, "S4e corrupt BLOB lane returns safe empty array");
				check(infCorrupt.getN() == 1003 && infCorrupt.getTotal() == 303.0 && infCorrupt.getMainbpm() == 123.0,
						"S4e all scalars remain intact after corrupt BLOB fallback");
			} finally {
				v2Info.close();
			}
		}
	}

	// =============================================================================================
	// S5. Multi-Location Charts, Offline Root Preservation, Sibling-Root Prefix Isolation & Facades
	// =============================================================================================
	private static void verify5_MultiLocationOfflineSiblingRootsAndFacades(Path dir) throws Exception {
		Path rootA = Files.createDirectory(dir.resolve("Songs"));
		Path rootB = Files.createDirectory(dir.resolve("Songs2")); // sibling prefix of rootA!
		Path subA = Files.createDirectory(rootA.resolve("pack_A"));
		Path subB = Files.createDirectory(rootB.resolve("pack_100%_B")); // contains '_' and '%' literally!

		String sharedBms = buildBms("Shared MultiLoc Song", "ArtistShared", 160.0, 3);
		String uniqueABms = buildBms("RootA Collision Name Song", "ArtistA", 140.0, 2);
		String uniqueBBms = buildBms("RootB Collision Name Song", "ArtistB", 180.0, 4);

		// Same sha256 in BOTH rootA and rootB
		Files.writeString(subA.resolve("shared.bms"), sharedBms, StandardCharsets.UTF_8);
		Files.writeString(subB.resolve("shared.bms"), sharedBms, StandardCharsets.UTF_8);
		// Exact same filename "chart.bms" in rootA and rootB with DIFFERENT sha256!
		Files.writeString(subA.resolve("chart.bms"), uniqueABms, StandardCharsets.UTF_8);
		Files.writeString(subB.resolve("chart.bms"), uniqueBBms, StandardCharsets.UTF_8);

		String[] roots = {rootA.toString(), rootB.toString()};
		Path v2Db = dir.resolve("songlib_v2.db");
		Path reviewDb = dir.resolve("songreview.db");
		Path scoreDb = dir.resolve("score.db");
		Path scoreLogDb = dir.resolve("scorelog.db");
		Path fakeSongInfoPath = dir.resolve("must_never_be_created_songinfo.db");

		try (SongLibV2DatabaseAccessor v2 = new SongLibV2DatabaseAccessor(v2Db.toString(), roots, reviewDb.toString())) {
			SongLibV2InformationAccessor v2Info = v2.createInformationAccessor();
			try {
				v2.updateSongDatas(null, roots, false, v2Info);
				SongData[] sharedHits = v2.getSongDatasByText("Shared MultiLoc Song");
				check(sharedHits.length == 1, "S5 deduplicated shared chart returns 1 hit");
				String sharedSha = sharedHits[0].getSha256();
				SongData[] aHits = v2.getSongDatasByText("RootA Collision Name Song");
				SongData[] bHits = v2.getSongDatasByText("RootB Collision Name Song");
				check(aHits.length == 1 && bHits.length == 1 && !aHits[0].getSha256().equals(bHits[0].getSha256()),
						"S5 same filename chart.bms across roots produces 2 distinct charts");
				String shaA = aHits[0].getSha256();
				String shaB = bHits[0].getSha256();
				check("4".equals(querySingleString(v2Db, "SELECT COUNT(*) FROM chart_location")),
						"S5 4 total chart_location rows (2 for shared + 1 A + 1 B)");

				// Move rootA away to simulate offline drive -> rescan!
				Path rootAParked = dir.resolve("Songs_OFFLINE_PARKED");
				Files.move(rootA, rootAParked);
				try {
					v2.updateSongDatas(null, roots, false, v2Info);

					// rootA locations preserved (availability=1), rootB ("Songs2") NOT wrongly marked offline (availability=0)!
					check("2".equals(querySingleString(v2Db, "SELECT COUNT(*) FROM chart_location WHERE availability = 1")),
							"S5 rootA offline locations preserved (availability=1, NOT pruned)");
					check("2".equals(querySingleString(v2Db, "SELECT COUNT(*) FROM chart_location WHERE availability = 0")),
							"S5 sibling rootB (Songs2 with _ & %) stays online (availability=0, NOT matched by Songs prefix)");

					// getSongDatasByText, getAllSongDatas, getSongDatas(hashes) ALL prefer rootB's ONLINE copy!
					String expectedOnlineSharedPath = subB.resolve("shared.bms").toAbsolutePath().normalize().toString();
					SongData[] byText = v2.getSongDatasByText("Shared MultiLoc Song");
					check(byText.length == 1 && samePath(byText[0].getPath(), expectedOnlineSharedPath),
							"S5 getSongDatasByText prefers online copy: " + (byText.length > 0 ? byText[0].getPath() : "empty"));
					SongData[] byHash = v2.getSongDatas(new String[]{sharedSha});
					check(byHash.length >= 1 && samePath(byHash[0].getPath(), expectedOnlineSharedPath),
							"S5 getSongDatas(hashes) prefers online copy first: len=" + byHash.length
									+ " first=" + (byHash.length > 0 ? byHash[0].getPath() : "empty"));
					SongData sharedFromAll = Arrays.stream(v2.getAllSongDatas())
							.filter(s -> sharedSha.equals(s.getSha256())).findFirst().orElse(null);
					check(sharedFromAll != null && samePath(sharedFromAll.getPath(), expectedOnlineSharedPath),
							"S5 getAllSongDatas prefers online copy");

					// Deleting online copy of shared chart (file + deleteOnlineLocation) keeps chart + chart_graph + chart_fts + offline copy!
					Files.delete(subB.resolve("shared.bms"));
					check(v2.deleteOnlineLocation(expectedOnlineSharedPath), "S5 deleteOnlineLocation removes rootB shared copy");
					check("1".equals(querySingleString(v2Db,
							"SELECT COUNT(*) FROM chart WHERE lower(hex(sha256)) = '" + sharedSha + "'")),
							"S5 chart preserved while offline location survives");
					check("1".equals(querySingleString(v2Db,
							"SELECT COUNT(*) FROM chart_graph WHERE chart_id = (SELECT chart_id FROM chart WHERE lower(hex(sha256)) = '" + sharedSha + "')")),
							"S5 chart_graph preserved while offline location survives");
					check(v2.getSongDatasByText("Shared MultiLoc Song").length == 1,
							"S5 chart_fts preserved while offline location survives");

					// Deleting the ONLY location of shaB prunes chart + chart_graph + chart_fts
					Files.delete(subB.resolve("chart.bms"));
					v2.updateSongDatas(null, roots, false, v2Info);
					check("0".equals(querySingleString(v2Db,
							"SELECT COUNT(*) FROM chart WHERE lower(hex(sha256)) = '" + shaB + "'")),
							"S5 removing last location prunes chart");
					check(v2.getSongDatasByText("RootB Collision Name Song").length == 0,
							"S5 removing last location prunes chart_fts");
					// Offline shaA is STILL untouched!
					check(v2.getSongDatas(new String[]{shaA}).length == 1, "S5 offline shaA untouched by online rootB scan");

					// FolderLampFingerprint & quick stamp non-blank
					String fp = v2.getFolderLampFingerprint();
					String qs = v2.getFolderLampQuickStamp();
					check(fp != null && !fp.isBlank() && qs != null && !qs.isBlank(),
							"S5 FolderLampFingerprint & QuickStamp valid");

					// CommandBar-style SQL getSongDatas(sql, score, scorelog, info) & getSongDatasForScoring
					// MUST query in-DB VIEW information & NEVER create or attach songinfo.db!
					seedMinimalScoreDbs(scoreDb, scoreLogDb, sharedSha, 4);
					SongData[] cmdRes = v2.getSongDatas("score.clear >= 4 AND mainbpm >= 150",
							scoreDb.toString(), scoreLogDb.toString(), fakeSongInfoPath.toString());
					check(cmdRes.length == 1 && sharedSha.equals(cmdRes[0].getSha256()),
							"S5 CommandBar SQL join against score + in-DB VIEW information works: len=" + cmdRes.length);
					check(!Files.exists(fakeSongInfoPath),
							"S5 CommandBar SQL NEVER creates or attaches songinfo.db");

					SongDatabaseAccessor.ScoringSource src1 = new SongDatabaseAccessor.ScoringSource(
							"beatoraja", scoreDb.toString(), scoreLogDb.toString());
					SongData[] multiSrcRes = v2.getSongDatasForScoring("score.clear >= 4 AND mainbpm >= 150",
							List.of(src1), Map.of(sharedSha, "beatoraja"), fakeSongInfoPath.toString(), 0);
					check(multiSrcRes.length == 1 && sharedSha.equals(multiSrcRes[0].getSha256()),
							"S5 multi-source getSongDatasForScoring works: len=" + multiSrcRes.length);
					check(!Files.exists(fakeSongInfoPath), "S5 getSongDatasForScoring NEVER creates songinfo.db");

					// SongReview (setSongReviewLevel / setSongReviews)
					SongData targetForReview = v2.getSongDatas(new String[]{sharedSha})[0];
					check(v2.setSongReviewLevel(targetForReview, 12.5), "S5 setSongReviewLevel succeeds");
					SongReview rev = v2.getSongReview(sharedSha);
					check(rev != null && rev.getLevelreview() == 12.5, "S5 getSongReview round-trips level=12.5");
					targetForReview.setSongReview(rev);
					v2.setSongReviews(new SongData[]{targetForReview});

					// PreviewGuard blocks write/update/delete paths cleanly!
					long revBeforePreview = v2.getSongMetadataRevision();
					PreviewGuard.run(new PreviewSandbox(), () -> {
						check(!v2.setSongReviewLevel(targetForReview, 99.0), "S5 PreviewGuard blocks setSongReviewLevel");
						check(!v2.deleteOnlineLocation(subA.resolve("shared.bms").toString()), "S5 PreviewGuard blocks deleteOnlineLocation");
						v2.setSongDatas(new SongData[]{makeSongData(hex64(5999), "Blocked", "", "G", "A", "", subB.resolve("blocked.bms").toString())});
						v2.updateSongDatas(null, roots, false, v2Info);
						check(!v2Info.startUpdate(), "S5 PreviewGuard blocks v2Info.startUpdate()");
					});
					check(v2.getSongDatas(new String[]{hex64(5999)}).length == 0, "S5 PreviewGuard blocked setSongDatas");
					check(v2.getSongReview(sharedSha).getLevelreview() == 12.5, "S5 PreviewGuard left review unchanged");
					check(v2.getSongMetadataRevision() == revBeforePreview, "S5 PreviewGuard left metadata revision unchanged");
				} finally {
					Files.move(rootAParked, rootA);
				}
			} finally {
				v2Info.close();
			}
		}
	}

	// =============================================================================================
	// S6. GameLauncher Entrypoint Factory, Same-Process Toggle & Fail-Closed Corrupt V2 DB
	// =============================================================================================
	private static void verify6_GameLauncherFactoryToggleAndFailClosed(Path dir) throws Exception {
		Path bmsRoot = Files.createDirectory(dir.resolve("bmsroot"));
		Path legacySongDb = dir.resolve("songdata.db");
		Path legacyInfoDb = dir.resolve("songinfo.db");
		Path v2Db = dir.resolve("songlib_v2.db");
		Path zeroV2Db = dir.resolve("zero_v2.db");
		Path corruptV2Db = dir.resolve("corrupt_v2.db");
		Path schemaLessV2Db = dir.resolve("schemaless_v2.db");
		Path playersDir = Files.createDirectory(dir.resolve("players"));
		Files.createDirectories(playersDir.resolve("p1"));
		String[] roots = {bmsRoot.toString()};

		// Create valid songlib_v2.db
		try (SongLibV2DatabaseAccessor init = new SongLibV2DatabaseAccessor(v2Db.toString(), roots)) {
			check(SongLibV2DatabaseAccessor.isValidExistingDb(v2Db), "S6 newly created songlib_v2.db is valid");
		}
		// Create 0-byte, corrupt, and schema-less SQLite files
		Files.write(zeroV2Db, new byte[0]);
		Files.writeString(corruptV2Db, "CORRUPT-V2-BYTES-MUST-NEVER-BE-MODIFIED", StandardCharsets.UTF_8);
		try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + schemaLessV2Db);
				Statement st = c.createStatement()) {
			st.execute("CREATE TABLE unrelated(a INT)");
			st.execute("INSERT INTO unrelated VALUES (7)");
		}
		String zeroDigest = sha256Hex(Files.readAllBytes(zeroV2Db));
		String corruptDigest = sha256Hex(Files.readAllBytes(corruptV2Db));
		String schemaLessDigest = sha256Hex(Files.readAllBytes(schemaLessV2Db));

		// Direct SongLibV2DatabaseAccessor constructor MUST fail closed (IllegalStateException) without modifying any bad file!
		for (Path bad : List.of(zeroV2Db, corruptV2Db, schemaLessV2Db)) {
			check(!SongLibV2DatabaseAccessor.isValidExistingDb(bad), "S6 isValidExistingDb==false for " + bad.getFileName());
			boolean threw = false;
			try (SongLibV2DatabaseAccessor ignored = new SongLibV2DatabaseAccessor(bad.toString(), roots)) {
				// should not reach
			} catch (IllegalStateException expected) {
				threw = true;
			}
			check(threw, "S6 SongLibV2DatabaseAccessor ctor throws IllegalStateException on " + bad.getFileName());
		}
		check(sha256Hex(Files.readAllBytes(zeroV2Db)).equals(zeroDigest), "S6 zeroV2Db byte-for-byte unchanged after ctor");
		check(sha256Hex(Files.readAllBytes(corruptV2Db)).equals(corruptDigest), "S6 corruptV2Db byte-for-byte unchanged after ctor");
		check(sha256Hex(Files.readAllBytes(schemaLessV2Db)).equals(schemaLessDigest), "S6 schemaLessV2Db byte-for-byte unchanged after ctor");

		// Test GameLauncher.SongDatabaseAccessorProvider + openSongInformationAccessor toggle: false -> true -> false -> corrupt
		Config cfg = new Config();
		cfg.setPlayerpath(playersDir.toString());
		cfg.setPlayername("p1");
		cfg.setBmsroot(roots);
		cfg.setSongpath(legacySongDb.toString());
		cfg.setSonginfopath(legacyInfoDb.toString());
		cfg.setSonglibv2path(v2Db.toString());
		cfg.setUseSongInfo(true);

		Class<?> providerClass = Class.forName("bms.player.beatoraja.GameLauncher$SongDatabaseAccessorProvider");
		Constructor<?> ctor = providerClass.getDeclaredConstructor();
		ctor.setAccessible(true);
		Method getMethod = providerClass.getDeclaredMethod("get", Config.class);
		getMethod.setAccessible(true);
		Method closeMethod = providerClass.getDeclaredMethod("close");
		closeMethod.setAccessible(true);

		Object provider = ctor.newInstance();
		try {
			// Step 1: useSongLibV2 = false -> legacy SQLiteSongDatabaseAccessor + legacy SongInformationAccessor
			cfg.setUseSongLibV2(false);
			SongDatabaseAccessor db1 = (SongDatabaseAccessor) getMethod.invoke(provider, cfg);
			check(db1 instanceof SQLiteSongDatabaseAccessor, "S6 step1 useSongLibV2=false returns legacy SQLiteSongDatabaseAccessor");
			SongInformationAccessor info1 = GameLauncher.openSongInformationAccessor(cfg, db1);
			check(info1 != null && !(info1 instanceof SongLibV2InformationAccessor),
					"S6 step1 returns legacy SongInformationAccessor");
			info1.close();

			// Remove legacy songinfo.db so we can prove step 2 NEVER opens or creates songinfo.db!
			Files.deleteIfExists(legacyInfoDb);
			Files.deleteIfExists(Path.of(legacyInfoDb + "-wal"));
			Files.deleteIfExists(Path.of(legacyInfoDb + "-shm"));
			check(!Files.exists(legacyInfoDb), "S6 step2 precondition: legacy songinfo.db removed");

			// Step 2: toggle useSongLibV2 = true -> closes legacy, opens SongLibV2DatabaseAccessor + SongLibV2InformationAccessor, ZERO songinfo.db!
			cfg.setUseSongLibV2(true);
			SongDatabaseAccessor db2 = (SongDatabaseAccessor) getMethod.invoke(provider, cfg);
			check(db2 instanceof SongLibV2DatabaseAccessor, "S6 step2 useSongLibV2=true returns SongLibV2DatabaseAccessor");
			SongInformationAccessor info2 = GameLauncher.openSongInformationAccessor(cfg, db2);
			check(info2 instanceof SongLibV2InformationAccessor, "S6 step2 returns SongLibV2InformationAccessor");
			check(!Files.exists(legacyInfoDb), "S6 step2 NEVER opens or creates songinfo.db");
			info2.close();

			// Step 3: toggle back useSongLibV2 = false -> closes V2, returns legacy SQLiteSongDatabaseAccessor
			cfg.setUseSongLibV2(false);
			SongDatabaseAccessor db3 = (SongDatabaseAccessor) getMethod.invoke(provider, cfg);
			check(db3 instanceof SQLiteSongDatabaseAccessor, "S6 step3 toggle back to false returns legacy SQLiteSongDatabaseAccessor");

			// Step 4: point useSongLibV2 = true at 0-byte, corrupt, and schema-less V2 DB -> safe fallback & files untouched!
			cfg.setUseSongLibV2(true);
			for (Path bad : List.of(zeroV2Db, corruptV2Db, schemaLessV2Db)) {
				cfg.setSonglibv2path(bad.toString());
				SongDatabaseAccessor dbFallback = (SongDatabaseAccessor) getMethod.invoke(provider, cfg);
				check(dbFallback instanceof SQLiteSongDatabaseAccessor,
						"S6 step4 bad V2 DB falls back safely to legacy: " + bad.getFileName());
			}
		} finally {
			closeMethod.invoke(provider);
		}
		check(sha256Hex(Files.readAllBytes(zeroV2Db)).equals(zeroDigest), "S6 provider preserved zeroV2Db byte-for-byte");
		check(sha256Hex(Files.readAllBytes(corruptV2Db)).equals(corruptDigest), "S6 provider preserved corruptV2Db byte-for-byte");
		check(sha256Hex(Files.readAllBytes(schemaLessV2Db)).equals(schemaLessDigest), "S6 provider preserved schemaLessV2Db byte-for-byte");
	}

	// =============================================================================================
	// S7a-S7f. D2 T441 v4 Exact Repro Regression Tests
	// =============================================================================================

	/**
	 * S7a: Imported legacy zero-stamp row (file_size=0, mtime_ns=0) must NOT skip via 1-second date fallback
	 * on same-second edit, must backfill real (file_size, mtime_ns), and must preserve historical adddate.
	 */
	private static void verify7a_T441_ImportedZeroStampSameSecondEditAndAdddate(Path dir) throws Exception {
		Path bmsRoot = Files.createDirectory(dir.resolve("bmsroot"));
		Path pack = Files.createDirectory(bmsRoot.resolve("pack"));
		Path bmsFile = pack.resolve("chart.bms");
		Files.writeString(bmsFile, buildBms("AlphaBefore", "Artist7a", 150.0, 2), StandardCharsets.UTF_8);
		Files.setLastModifiedTime(bmsFile, FileTime.from(Instant.ofEpochSecond(1736000000L, 100_000_000L)));

		String[] roots = {bmsRoot.toString()};
		Path legacyDb = dir.resolve("legacy_songdata.db");
		Path v2Db = dir.resolve("songlib_v2.db");

		SQLiteSongDatabaseAccessor legacy = new SQLiteSongDatabaseAccessor(legacyDb.toString(), roots);
		try {
			legacy.updateSongDatas(null, roots, false, null);
			SongData[] legacyHits = legacy.getSongDatasByText("AlphaBefore");
			check(legacyHits.length == 1 && legacyHits[0].getAdddate() > 0, "S7a legacy scanned AlphaBefore with adddate > 0");
		} finally {
			legacy.close();
		}
		// Stamp a distinct historical adddate so preservation across first-scan backfill is unmistakable
		long historicalAdddate = 1600000123L;
		try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + legacyDb);
				Statement st = c.createStatement()) {
			st.execute("PRAGMA journal_mode=DELETE");
		}
		try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + legacyDb);
				Statement st = c.createStatement()) {
			st.executeUpdate("UPDATE song SET adddate = " + historicalAdddate);
		}
		Files.deleteIfExists(Path.of(legacyDb + "-wal"));
		Files.deleteIfExists(Path.of(legacyDb + "-shm"));

		SongLibV2Importer.ImportReport imp = SongLibV2Importer.importFromLegacy(legacyDb, null, v2Db, roots, false);
		check(imp.success() && imp.chartsImported() == 1 && imp.locationsImported() == 1, "S7a import succeeded: " + imp);
		String importedStamp = querySingleString(v2Db, "SELECT file_size || '|' || mtime_ns || '|' || date || '|' || adddate FROM chart_location");
		check(("0|0|1736000000|" + historicalAdddate).equals(importedStamp),
				"S7a imported zero-stamp row & adddate exact: actual=" + importedStamp);

		// Edit in-place within the EXACT SAME second (1736000000.800s) with extra notes
		Files.writeString(bmsFile, buildBms("BetaAfterWithExtraNotes", "Artist7a", 160.0, 6), StandardCharsets.UTF_8);
		Files.setLastModifiedTime(bmsFile, FileTime.from(Instant.ofEpochSecond(1736000000L, 800_000_000L)));

		try (SongLibV2DatabaseAccessor v2 = new SongLibV2DatabaseAccessor(v2Db.toString(), roots)) {
			SongLibV2InformationAccessor v2Info = v2.createInformationAccessor();
			try {
				v2.updateSongDatas(null, roots, false, v2Info);
				check(v2.getSongDatasByText("BetaAfterWithExtraNotes").length == 1, "S7a same-second edit detected on incremental scan");
				check(v2.getSongDatasByText("AlphaBefore").length == 0, "S7a old title removed from FTS5");

				long backfilledSize = Long.parseLong(querySingleString(v2Db, "SELECT file_size FROM chart_location"));
				long backfilledMtimeNs = Long.parseLong(querySingleString(v2Db, "SELECT mtime_ns FROM chart_location"));
				long preservedAdddate = Long.parseLong(querySingleString(v2Db, "SELECT adddate FROM chart_location"));
				check(backfilledSize == Files.size(bmsFile) && backfilledSize > 0, "S7a real file_size backfilled: " + backfilledSize);
				check(backfilledMtimeNs > 0, "S7a real mtime_ns backfilled: " + backfilledMtimeNs);
				check(preservedAdddate == historicalAdddate,
						"S7a original historical adddate preserved: expected=" + historicalAdddate + " actual=" + preservedAdddate);

				// Second immediate incremental scan with NO file change skips cleanly without dropping/mutating row
				v2.updateSongDatas(null, roots, false, v2Info);
				check(v2.getSongDatasByText("BetaAfterWithExtraNotes").length == 1, "S7a repeat no-op scan keeps BetaAfterWithExtraNotes");
				check(Long.parseLong(querySingleString(v2Db, "SELECT adddate FROM chart_location")) == historicalAdddate,
						"S7a repeat no-op scan preserves adddate");
			} finally {
				v2Info.close();
			}
		}
	}

	/**
	 * S7b: Multi-song .bmsz AND single-song .zip same-second archive replacements must be detected incrementally.
	 */
	private static void verify7b_T441_SameSecondArchiveReplacement(Path dir) throws Exception {
		Path bmsRoot = Files.createDirectory(dir.resolve("bmsroot"));
		Path packArchive = bmsRoot.resolve("collection.bmsz");
		Path singleZip = bmsRoot.resolve("single.zip");

		writeZipArchive(packArchive, Map.of("inside/song.bms", buildBms("PackBefore", "PackArtist", 140.0, 2)));
		writeZipArchive(singleZip, Map.of("single.bms", buildBms("ZipBefore", "ZipArtist", 145.0, 2)));
		FileTime t1 = FileTime.from(Instant.ofEpochSecond(1736000000L, 110_000_000L));
		Files.setLastModifiedTime(packArchive, t1);
		Files.setLastModifiedTime(singleZip, t1);

		String[] roots = {bmsRoot.toString()};
		Path v2Db = dir.resolve("songlib_v2.db");

		try (SongLibV2DatabaseAccessor v2 = new SongLibV2DatabaseAccessor(
				v2Db.toString(), roots, null, true, Config.SongArchiveExtractMode.NO_TEMPORARY_FILES)) {
			SongLibV2InformationAccessor v2Info = v2.createInformationAccessor();
			try {
				v2.updateSongDatas(null, roots, false, v2Info);
				check(v2.getSongDatasByText("PackBefore").length == 1, "S7b initial .bmsz indexed");
				check(v2.getSongDatasByText("ZipBefore").length == 1, "S7b initial .zip indexed");
				check("2".equals(querySingleString(v2Db, "SELECT COUNT(*) FROM chart_location WHERE file_size > 0 AND mtime_ns > 0")),
						"S7b both archive chart_locations persisted non-zero (file_size, mtime_ns)");

				// Replace BOTH archives in-place within the EXACT SAME wall-clock second (1736000000.890s)
				writeZipArchive(packArchive, Map.of("inside/song.bms", buildBms("PackAfterWithExtraNotes", "PackArtist", 160.0, 7)));
				writeZipArchive(singleZip, Map.of("single.bms", buildBms("ZipAfterWithExtraNotes", "ZipArtist", 170.0, 8)));
				FileTime t2 = FileTime.from(Instant.ofEpochSecond(1736000000L, 890_000_000L));
				Files.setLastModifiedTime(packArchive, t2);
				Files.setLastModifiedTime(singleZip, t2);

				v2.updateSongDatas(null, roots, false, v2Info);
				check(v2.getSongDatasByText("PackAfterWithExtraNotes").length == 1
						&& v2.getSongDatasByText("PackBefore").length == 0,
						"S7b same-second .bmsz replacement detected incrementally");
				check(v2.getSongDatasByText("ZipAfterWithExtraNotes").length == 1
						&& v2.getSongDatasByText("ZipBefore").length == 0,
						"S7b same-second .zip replacement detected incrementally");
			} finally {
				v2Info.close();
			}
		}
	}

	/**
	 * S7c: Stale unloaded SongInformation must bind logical sha256 so deleting chart A (chart_id=1)
	 * and scanning chart B (reusing chart_id=1) NEVER returns chart B's graph for infoA.
	 */
	private static void verify7c_T441_StaleLazyInfoChartIdReuse(Path dir) throws Exception {
		Path bmsRoot = Files.createDirectory(dir.resolve("bmsroot"));
		Path pack = Files.createDirectory(bmsRoot.resolve("pack"));
		Path fileA = pack.resolve("a.bms");
		Path fileB = pack.resolve("b.bms");
		String[] roots = {bmsRoot.toString()};
		Path v2Db = dir.resolve("songlib_v2.db");

		Files.writeString(fileA, buildBms("ChartA", "ArtistA", 120.0, 4), StandardCharsets.UTF_8);

		try (SongLibV2DatabaseAccessor v2 = new SongLibV2DatabaseAccessor(v2Db.toString(), roots)) {
			SongLibV2InformationAccessor v2Info = v2.createInformationAccessor();
			try {
				v2.updateSongDatas(null, roots, false, v2Info);
				SongData[] hitsA = v2.getSongDatasByText("ChartA");
				check(hitsA.length == 1, "S7c ChartA indexed");
				String shaA = hitsA[0].getSha256();
				check("1".equals(querySingleString(v2Db, "SELECT chart_id FROM chart WHERE lower(hex(sha256)) = '" + shaA + "'")),
						"S7c ChartA assigned chart_id == 1");

				v2.resetQueryCounters();
				SongInformation infoA = v2Info.getInformation(shaA);
				check(infoA != null && infoA.getN() == 4 && !infoA.isGraphLoaded(), "S7c infoA scalars loaded, graph unloaded");
				check(v2.graphBlobLoadCount() == 0, "S7c graphBlobLoadCount == 0 before lazy access");

				// Delete ChartA -> chart table empty -> chart_id=1 freed
				Files.delete(fileA);
				v2.updateSongDatas(null, roots, false, v2Info);
				check("0".equals(querySingleString(v2Db, "SELECT COUNT(*) FROM chart")), "S7c ChartA deleted (chart count == 0)");

				// Write ChartB with distinct note count & longer distribution -> SQLite reuses chart_id=1
				Files.writeString(fileB, buildBms("ChartB", "ArtistB", 180.0, 12), StandardCharsets.UTF_8);
				v2.updateSongDatas(null, roots, false, v2Info);
				SongData[] hitsB = v2.getSongDatasByText("ChartB");
				check(hitsB.length == 1, "S7c ChartB indexed");
				String shaB = hitsB[0].getSha256();
				check(!shaA.equals(shaB), "S7c ChartB has distinct sha256");
				check("1".equals(querySingleString(v2Db, "SELECT chart_id FROM chart WHERE lower(hex(sha256)) = '" + shaB + "'")),
						"S7c SQLite reused chart_id == 1 for ChartB");

				SongInformation infoB = v2Info.getInformation(shaB);
				check(infoB != null && infoB.getN() == 12, "S7c infoB has N == 12");
				String distB = infoB.getDistribution();
				check(distB != null && !distB.isEmpty() && infoB.getDistributionValues().length > 0,
						"S7c infoB returns exact non-empty distribution");

				// NOW trigger lazy load on stale infoA -> MUST return empty, NEVER ChartB's curve!
				check("".equals(infoA.getDistribution()) && infoA.getDistributionValues().length == 0,
						"S7c stale infoA distribution degrades cleanly to empty (NOT ChartB's!): " + infoA.getDistribution());
				check("".equals(infoA.getSpeedchange()) && infoA.getSpeedchangeValues().length == 0,
						"S7c stale infoA speedchange degrades cleanly to empty");
				check("".equals(infoA.getLanenotes()) && infoA.getLanenotesValues().length == 0,
						"S7c stale infoA lanenotes degrades cleanly to empty");
			} finally {
				v2Info.close();
			}
		}
	}

	/**
	 * S7d: Overlapping / nested roots ([Songs/Kid, Songs] AND [Songs, Songs/Kid]) must behave identically
	 * with deepest-root ownership and offline child preservation.
	 */
	private static void verify7d_T441_OverlappingNestedRootsOrderIndependent(Path dir) throws Exception {
		verify7d_SingleOrder(Files.createDirectory(dir.resolve("order_kid_first")), true);
		verify7d_SingleOrder(Files.createDirectory(dir.resolve("order_parent_first")), false);
	}

	private static void verify7d_SingleOrder(Path dir, boolean kidFirst) throws Exception {
		Path songs = Files.createDirectory(dir.resolve("Songs"));
		Path parentSongDir = Files.createDirectory(songs.resolve("ParentSong"));
		Path kid = Files.createDirectory(songs.resolve("Kid"));
		Path kidFolder = Files.createDirectory(kid.resolve("Folder"));

		Path pBms = parentSongDir.resolve("p.bms");
		Path aBms = kidFolder.resolve("a.bms");
		Files.writeString(pBms, buildBms("ParentRootSong", "ArtistP", 130.0, 2), StandardCharsets.UTF_8);
		Files.writeString(aBms, buildBms("KidRootSong", "ArtistK", 155.0, 3), StandardCharsets.UTF_8);

		String[] roots = kidFirst
				? new String[]{kid.toString(), songs.toString()}
				: new String[]{songs.toString(), kid.toString()};
		Path v2Db = dir.resolve("songlib_v2.db");
		String label = kidFirst ? "S7d[kid,parent]" : "S7d[parent,kid]";

		try (SongLibV2DatabaseAccessor v2 = new SongLibV2DatabaseAccessor(v2Db.toString(), roots)) {
			SongLibV2InformationAccessor v2Info = v2.createInformationAccessor();
			try {
				v2.updateSongDatas(null, roots, false, v2Info);
				check(v2.getSongDatasByText("ParentRootSong").length == 1, label + " initial ParentRootSong present");
				check(v2.getSongDatasByText("KidRootSong").length == 1, label + " initial KidRootSong present");

				String kidRootId = querySingleString(v2Db,
						"SELECT root_id FROM library_root WHERE lower(abs_path) = '"
								+ sqlEsc(kid.toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT)) + "'");
				String aLocRootId = querySingleString(v2Db,
						"SELECT root_id FROM chart_location WHERE lower(path) LIKE '%a.bms'");
				check(kidRootId != null && kidRootId.equals(aLocRootId),
						label + " a.bms owned by deepest root Songs/Kid: kidRootId=" + kidRootId + " aLocRootId=" + aLocRootId);

				// Move Songs/Kid completely outside Songs -> Kid offline, Songs stays online
				Path kidParked = dir.resolve("Kid_OFFLINE");
				Files.move(kid, kidParked);
				try {
					v2.updateSongDatas(null, roots, false, v2Info);

					check("1".equals(querySingleString(v2Db,
							"SELECT offline FROM library_root WHERE lower(abs_path) = '"
									+ sqlEsc(kid.toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT)) + "'")),
							label + " Songs/Kid marked offline=1");
					check("0".equals(querySingleString(v2Db,
							"SELECT offline FROM library_root WHERE lower(abs_path) = '"
									+ sqlEsc(songs.toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT)) + "'")),
							label + " Songs remains online (offline=0)");
					check("1".equals(querySingleString(v2Db,
							"SELECT availability FROM chart_location WHERE lower(path) LIKE '%a.bms'")),
							label + " offline Kid a.bms survives with availability=1");
					String pAvail = querySingleString(v2Db,
							"SELECT availability FROM chart_location WHERE lower(path) LIKE '%p.bms'");
					check("0".equals(pAvail),
							label + " online Parent p.bms stays availability=0 (actual=" + pAvail
									+ ", allLocs=" + querySingleString(v2Db, "SELECT group_concat(path || ':r=' || root_id || ':a=' || availability, '; ') FROM chart_location") + ")");
					check(v2.getSongDatasByText("KidRootSong").length == 1, label + " KidRootSong chart survives");
					check(Integer.parseInt(querySingleString(v2Db,
							"SELECT COUNT(*) FROM folder_entry WHERE lower(path) LIKE '%kid%'")) >= 1,
							label + " Songs/Kid folder_entry survives");

					// Deleting p.bms while Kid is offline removes p.bms cleanly while STILL preserving a.bms!
					Files.delete(pBms);
					v2.updateSongDatas(null, roots, false, v2Info);
					check(v2.getSongDatasByText("ParentRootSong").length == 0, label + " deleted p.bms removed cleanly");
					check("1".equals(querySingleString(v2Db,
							"SELECT availability FROM chart_location WHERE lower(path) LIKE '%a.bms'")),
							label + " offline a.bms STILL preserved after deleting p.bms");
					check(v2.getSongDatasByText("KidRootSong").length == 1, label + " KidRootSong STILL intact");
				} finally {
					Files.move(kidParked, kid);
				}
			} finally {
				v2Info.close();
			}
		}
	}

	/**
	 * S7e: Temporarily unreadable/corrupt archive on disk must be preserved (NOT wiped) under BOTH
	 * updateAll=false (incremental) AND updateAll=true ("Rebuild BMS Database") while healthy siblings
	 * still rebuild cleanly, repaired archive refreshes cleanly, and truly deleted archive is pruned.
	 */
	private static void verify7e_T441_UnreadableArchivePreservedRepairedDeleted(Path dir) throws Exception {
		verify7e_ArchiveLifecycleMode(Files.createDirectory(dir.resolve("incremental")), false);
		verify7e_ArchiveLifecycleMode(Files.createDirectory(dir.resolve("rebuild_all")), true);
	}

	private static void verify7e_ArchiveLifecycleMode(Path dir, boolean updateAll) throws Exception {
		String label = updateAll ? "S7e[updateAll=true]" : "S7e[updateAll=false]";
		Path bmsRoot = Files.createDirectory(dir.resolve("bmsroot"));
		Path packsDir = Files.createDirectory(bmsRoot.resolve("packs"));
		Path healthyDir = Files.createDirectory(bmsRoot.resolve("healthy"));
		Path archive = packsDir.resolve("collection.bmsz");
		Path healthySibling = healthyDir.resolve("sibling.bms");

		writeZipArchive(archive, Map.of("inside/song.bms", buildBms("IntactPack", "ArtistPack", 140.0, 3)));
		Files.setLastModifiedTime(archive, FileTime.from(Instant.ofEpochSecond(1736000000L, 100_000_000L)));
		Files.writeString(healthySibling, buildBms("HealthyBefore", "ArtistHealthy", 130.0, 2), StandardCharsets.UTF_8);
		Files.setLastModifiedTime(healthySibling, FileTime.from(Instant.ofEpochSecond(1736000000L, 100_000_000L)));

		String[] roots = {bmsRoot.toString()};
		Path v2Db = dir.resolve("songlib_v2.db");

		try (SongLibV2DatabaseAccessor v2 = new SongLibV2DatabaseAccessor(
				v2Db.toString(), roots, null, true, Config.SongArchiveExtractMode.NO_TEMPORARY_FILES)) {
			SongLibV2InformationAccessor v2Info = v2.createInformationAccessor();
			try {
				// 1) Initial valid scan -> IntactPack + HealthyBefore both indexed, collection.bmsz! & ancestor packs\ exist
				v2.updateSongDatas(null, roots, false, v2Info);
				check(v2.getSongDatasByText("IntactPack").length == 1, label + " initial IntactPack indexed");
				check(v2.getSongDatasByText("HealthyBefore").length == 1, label + " initial HealthyBefore indexed");
				check("2".equals(querySingleString(v2Db, "SELECT COUNT(*) FROM chart_location")), label + " initial chart_location == 2");
				check("2".equals(querySingleString(v2Db, "SELECT COUNT(*) FROM chart")), label + " initial chart == 2");
				check(Integer.parseInt(querySingleString(v2Db,
						"SELECT COUNT(*) FROM folder_entry WHERE lower(path) LIKE '%collection.bmsz!%'")) >= 1,
						label + " initial collection.bmsz! folder_entry exists");
				check(Integer.parseInt(querySingleString(v2Db,
						"SELECT COUNT(*) FROM folder_entry WHERE lower(path) LIKE '%packs\\' OR lower(path) LIKE '%packs/'")) >= 1,
						label + " initial ancestor packs\\ folder_entry exists");

				// 2) Corrupt collection.bmsz in-place AND update healthy/sibling.bms -> scan with updateAll
				Files.writeString(archive, "CORRUPT-TRUNCATED-NON-ZIP-GARBAGE", StandardCharsets.UTF_8);
				Files.writeString(healthySibling, buildBms("HealthyUpdated", "ArtistHealthy", 150.0, 5), StandardCharsets.UTF_8);
				Files.setLastModifiedTime(healthySibling, FileTime.from(Instant.ofEpochSecond(1736000000L, 500_000_000L)));
				v2.updateSongDatas(null, roots, updateAll, v2Info);

				check("1".equals(querySingleString(v2Db,
						"SELECT COUNT(*) FROM chart_location WHERE lower(path) LIKE '%collection.bmsz!%'")),
						label + " corrupt archive preserved collection.bmsz! chart_location == 1");
				check("2".equals(querySingleString(v2Db, "SELECT COUNT(*) FROM chart")),
						label + " corrupt archive + updated sibling chart count == 2");
				check(v2.getSongDatasByText("IntactPack").length == 1, label + " IntactPack still searchable");
				check(Integer.parseInt(querySingleString(v2Db,
						"SELECT COUNT(*) FROM folder_entry WHERE lower(path) LIKE '%collection.bmsz!%'")) >= 1,
						label + " corrupt archive preserved collection.bmsz! folder_entry");
				check(Integer.parseInt(querySingleString(v2Db,
						"SELECT COUNT(*) FROM folder_entry WHERE lower(path) LIKE '%packs\\' OR lower(path) LIKE '%packs/'")) >= 1,
						label + " corrupt archive preserved ancestor packs\\ folder_entry");
				check(v2.getSongDatasByText("HealthyUpdated").length == 1
						&& v2.getSongDatasByText("HealthyBefore").length == 0,
						label + " healthy sibling rebuilt cleanly to HealthyUpdated");

				// 3) Repair collection.bmsz with valid updated archive -> refreshes to RepairedPack!
				writeZipArchive(archive, Map.of("inside/song.bms", buildBms("RepairedPack", "ArtistPack", 165.0, 7)));
				Files.setLastModifiedTime(archive, FileTime.from(Instant.ofEpochSecond(1736000000L, 900_000_000L)));
				v2.updateSongDatas(null, roots, updateAll, v2Info);
				check(v2.getSongDatasByText("RepairedPack").length == 1
						&& v2.getSongDatasByText("IntactPack").length == 0,
						label + " repaired archive refreshed cleanly to RepairedPack");
				check(v2.getSongDatasByText("HealthyUpdated").length == 1, label + " HealthyUpdated preserved after repair");

				// 4) Delete collection.bmsz from disk -> archive rows pruned while HealthyUpdated stays 1!
				Files.delete(archive);
				v2.updateSongDatas(null, roots, updateAll, v2Info);
				check("0".equals(querySingleString(v2Db,
						"SELECT COUNT(*) FROM chart_location WHERE lower(path) LIKE '%collection.bmsz!%'")),
						label + " deleted archive pruned collection.bmsz! chart_location == 0");
				check(v2.getSongDatasByText("RepairedPack").length == 0, label + " deleted archive pruned RepairedPack");
				check("0".equals(querySingleString(v2Db,
						"SELECT COUNT(*) FROM folder_entry WHERE lower(path) LIKE '%collection.bmsz!%'")),
						label + " deleted archive pruned collection.bmsz! folder_entry == 0");
				check(v2.getSongDatasByText("HealthyUpdated").length == 1, label + " HealthyUpdated stays 1 after archive deletion");
				check("1".equals(querySingleString(v2Db, "SELECT COUNT(*) FROM chart_location")),
						label + " only HealthyUpdated chart_location remains");
			} finally {
				v2Info.close();
			}
		}
	}

	/**
	 * S7f: Importer pre-flight target guards (directory, source/sidecar alias, active target -wal)
	 * and explicit read-only CLI entry point (SongLibV2Importer.runCli).
	 */
	private static void verify7f_T441_ImporterTargetGuardsAndReadOnlyCli(Path dir) throws Exception {
		Path bmsRoot = Files.createDirectory(dir.resolve("bmsroot"));
		Path pack = Files.createDirectory(bmsRoot.resolve("pack"));
		Files.writeString(pack.resolve("cli_song.bms"), buildBms("CliImportSong", "CliArtist", 150.0, 3), StandardCharsets.UTF_8);
		String[] roots = {bmsRoot.toString()};

		Path legacyDir = Files.createDirectory(dir.resolve("legacy"));
		Path legacySongDb = legacyDir.resolve("songdata.db");
		Path legacyInfoDb = legacyDir.resolve("songinfo.db");

		SQLiteSongDatabaseAccessor ldb = new SQLiteSongDatabaseAccessor(legacySongDb.toString(), roots);
		SongInformationAccessor linfo = new SongInformationAccessor(legacyInfoDb.toString());
		try {
			ldb.updateSongDatas(null, roots, false, linfo);
		} finally {
			linfo.close();
			ldb.close();
		}
		for (Path p : List.of(legacySongDb, legacyInfoDb)) {
			try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + p);
					Statement st = c.createStatement()) {
				st.execute("PRAGMA journal_mode=DELETE");
			}
			Files.deleteIfExists(Path.of(p + "-wal"));
			Files.deleteIfExists(Path.of(p + "-shm"));
		}

		String songDigest = sha256Hex(Files.readAllBytes(legacySongDb));
		String infoDigest = sha256Hex(Files.readAllBytes(legacyInfoDb));

		// 1) Reject target == existing directory
		Path existingDir = Files.createDirectory(dir.resolve("target_is_dir"));
		check(!SongLibV2Importer.importFromLegacy(legacySongDb, legacyInfoDb, existingDir, roots, true).success(),
				"S7f rejects target == directory");

		// 2) Reject target aliasing legacySongDataDb (exact + Windows case-variant), legacySongInfoDb, and sidecar -wal
		check(!SongLibV2Importer.importFromLegacy(legacySongDb, legacyInfoDb, legacySongDb, roots, true).success(),
				"S7f rejects target == legacySongDataDb even with overwrite=true");
		if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
			Path upperAlias = legacyDir.resolve("SONGDATA.DB");
			check(!SongLibV2Importer.importFromLegacy(legacySongDb, legacyInfoDb, upperAlias, roots, true).success(),
					"S7f rejects Windows case-variant alias SONGDATA.DB");
		}
		check(!SongLibV2Importer.importFromLegacy(legacySongDb, legacyInfoDb, legacyInfoDb, roots, true).success(),
				"S7f rejects target == legacySongInfoDb even with overwrite=true");
		Path sidecarAlias = Path.of(legacySongDb + "-wal");
		check(!SongLibV2Importer.importFromLegacy(legacySongDb, legacyInfoDb, sidecarAlias, roots, true).success(),
				"S7f rejects target == legacySongDataDb-wal sidecar alias");

		// 3) Reject target having an active non-empty -wal file (BOTH overwrite=false AND overwrite=true!)
		Path activeWalTarget = dir.resolve("active_wal_target.db");
		try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + activeWalTarget);
				Statement st = c.createStatement()) {
			st.execute("PRAGMA journal_mode=WAL");
			st.execute("PRAGMA wal_autocheckpoint=0");
			st.execute("CREATE TABLE t(x INT)");
			st.execute("INSERT INTO t VALUES (1)");
			Path targetWal = Path.of(activeWalTarget + "-wal");
			check(Files.exists(targetWal) && Files.size(targetWal) > 0, "S7f precondition: active target -wal non-empty");

			check(!SongLibV2Importer.importFromLegacy(legacySongDb, legacyInfoDb, activeWalTarget, roots, false).success(),
					"S7f rejects active target -wal (overwrite=false)");
			check(!SongLibV2Importer.importFromLegacy(legacySongDb, legacyInfoDb, activeWalTarget, roots, true).success(),
					"S7f rejects active target -wal (overwrite=true)");

			st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
			st.execute("PRAGMA journal_mode=DELETE");
		}

		// Sources byte-for-byte unchanged across all rejected calls
		check(sha256Hex(Files.readAllBytes(legacySongDb)).equals(songDigest), "S7f legacySongDb byte-identical after rejected calls");
		check(sha256Hex(Files.readAllBytes(legacyInfoDb)).equals(infoDigest), "S7f legacyInfoDb byte-identical after rejected calls");

		// 4) Explicit read-only CLI (SongLibV2Importer.runCli)
		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		PrintStream psOut = new PrintStream(outBuf, true, StandardCharsets.UTF_8);
		PrintStream psErr = new PrintStream(errBuf, true, StandardCharsets.UTF_8);

		// --help -> 0 with usage text
		check(SongLibV2Importer.runCli(new String[]{"--help"}, psOut, psErr) == 0, "S7f CLI --help returns 0");
		check(outBuf.toString(StandardCharsets.UTF_8).toLowerCase(Locale.ROOT).contains("usage"),
				"S7f CLI --help prints usage text");

		// missing --output or unknown flag -> 2
		check(SongLibV2Importer.runCli(new String[]{"--songdata", legacySongDb.toString()}, psOut, psErr) == 2,
				"S7f CLI missing --output returns 2");
		check(SongLibV2Importer.runCli(new String[]{"--bogus"}, psOut, psErr) == 2,
				"S7f CLI unknown flag returns 2");

		// failure (target aliases source) -> 1
		check(SongLibV2Importer.runCli(new String[]{
				"--songdata", legacySongDb.toString(),
				"--output", legacySongDb.toString(),
				"--overwrite"}, psOut, psErr) == 1,
				"S7f CLI target-alias failure returns 1");

		// valid import -> 0, creates valid songlib_v2.db, leaves sources byte-for-byte untouched
		Path cliOut = dir.resolve("cli_out_v2.db");
		check(SongLibV2Importer.runCli(new String[]{
				"--songdata", legacySongDb.toString(),
				"--songinfo", legacyInfoDb.toString(),
				"--output", cliOut.toString(),
				"--root", bmsRoot.toString()}, psOut, psErr) == 0,
				"S7f CLI valid import returns 0");
		check(SongLibV2DatabaseAccessor.isValidExistingDb(cliOut), "S7f CLI produced valid songlib_v2.db");
		try (SongLibV2DatabaseAccessor v2 = new SongLibV2DatabaseAccessor(cliOut.toString(), roots)) {
			check(v2.getSongDatasByText("CliImportSong").length == 1, "S7f CLI imported CliImportSong cleanly");
		}
		// Repeat without --overwrite -> 1; repeat with --overwrite -> 0
		check(SongLibV2Importer.runCli(new String[]{
				"--songdata", legacySongDb.toString(),
				"--songinfo", legacyInfoDb.toString(),
				"--output", cliOut.toString(),
				"--root", bmsRoot.toString()}, psOut, psErr) == 1,
				"S7f CLI anti-clobber without --overwrite returns 1");
		check(SongLibV2Importer.runCli(new String[]{
				"--songdata", legacySongDb.toString(),
				"--songinfo", legacyInfoDb.toString(),
				"--output", cliOut.toString(),
				"--root", bmsRoot.toString(),
				"--overwrite"}, psOut, psErr) == 0,
				"S7f CLI with --overwrite returns 0");
		check(sha256Hex(Files.readAllBytes(legacySongDb)).equals(songDigest), "S7f CLI left legacySongDb byte-identical");
		check(sha256Hex(Files.readAllBytes(legacyInfoDb)).equals(infoDigest), "S7f CLI left legacyInfoDb byte-identical");
		checkNoTmpFiles(dir);
	}

	// =============================================================================================
	// S7g. Upstream SongUpdateTask (cancel / PLAY write-hold / failure / ENDED) & V2 update(SongInformation)
	// =============================================================================================
	private static void verify7g_UpstreamSongUpdateTaskAndV2InfoUpdate(Path dir) throws Exception {
		Path bmsRoot = Files.createDirectory(dir.resolve("songs"));
		Path songDir = Files.createDirectory(bmsRoot.resolve("track1"));
		Files.writeString(songDir.resolve("chart.bms"), buildBms("TaskTestChart", "TaskArtist", 145, 24), StandardCharsets.UTF_8);
		String[] roots = { bmsRoot.toString() };
		Path v2Path = dir.resolve("songlib_v2.db");
		Path legacyInfoPath = dir.resolve("songinfo.db");

		try (SongLibV2DatabaseAccessor v2 = new SongLibV2DatabaseAccessor(v2Path.toString(), roots);
				SongLibV2InformationAccessor v2Info = v2.createInformationAccessor()) {
			// 1. Failure (empty bmsroot) returns false and transitions task to ENDED.
			SongUpdateTask emptyTask = new SongUpdateTask(null, new String[0], SongUpdateTask.DIFFERENTIAL, () -> false);
			check(!v2.updateSongDatas(emptyTask, v2Info), "S7g empty roots must return false");
			check(emptyTask.progress().phase() == SongUpdateTask.Phase.ENDED, "S7g empty roots task must end in ENDED");

			// 2. Pre-cancelled task returns false, writes 0 rows, and transitions to ENDED.
			SongUpdateTask cancelledTask = new SongUpdateTask(null, roots, SongUpdateTask.DIFFERENTIAL, () -> false);
			cancelledTask.cancel();
			check(!v2.updateSongDatas(cancelledTask, v2Info), "S7g cancelled task must return false");
			check(cancelledTask.progress().phase() == SongUpdateTask.Phase.ENDED, "S7g cancelled task must end in ENDED");
			check(v2.getAllSongDatas().length == 0, "S7g cancelled task must write 0 charts");

			// 3. PLAY write-hold pauses in WAITING with 0 DB writes, and cancelling while waiting returns false + 0 writes.
			AtomicBoolean held = new AtomicBoolean(true);
			SongUpdateTask heldCancelTask = new SongUpdateTask(null, roots, SongUpdateTask.DIFFERENTIAL, held::get);
			AtomicReference<Boolean> heldCancelResult = new AtomicReference<>();
			Thread t1 = new Thread(() -> heldCancelResult.set(v2.updateSongDatas(heldCancelTask, v2Info)));
			t1.start();
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (heldCancelTask.progress().phase() != SongUpdateTask.Phase.WAITING && System.nanoTime() < deadline) {
				Thread.sleep(15);
			}
			check(heldCancelTask.progress().phase() == SongUpdateTask.Phase.WAITING,
					"S7g held task must enter WAITING (got " + heldCancelTask.progress().phase() + ")");
			check(v2.getAllSongDatas().length == 0, "S7g held task must NOT write to DB while PLAY holds writes");
			heldCancelTask.cancel();
			t1.join(5000);
			check(!t1.isAlive(), "S7g cancelled-while-waiting thread must terminate promptly");
			check(Boolean.FALSE.equals(heldCancelResult.get()), "S7g cancel-while-waiting must return false");
			check(heldCancelTask.progress().phase() == SongUpdateTask.Phase.ENDED, "S7g cancel-while-waiting must end in ENDED");
			check(v2.getAllSongDatas().length == 0, "S7g cancel-while-waiting must leave 0 charts written");

			// 4. PLAY write-hold pauses in WAITING, then completes cleanly returning true once released.
			held.set(true);
			SongUpdateTask heldRunTask = new SongUpdateTask(null, roots, SongUpdateTask.DIFFERENTIAL, held::get);
			AtomicReference<Boolean> heldRunResult = new AtomicReference<>();
			Thread t2 = new Thread(() -> heldRunResult.set(v2.updateSongDatas(heldRunTask, v2Info)));
			t2.start();
			deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (heldRunTask.progress().phase() != SongUpdateTask.Phase.WAITING && System.nanoTime() < deadline) {
				Thread.sleep(15);
			}
			check(heldRunTask.progress().phase() == SongUpdateTask.Phase.WAITING,
					"S7g held run task must enter WAITING");
			check(v2.getAllSongDatas().length == 0, "S7g held run task must not write before release");
			held.set(false);
			t2.join(5000);
			check(!t2.isAlive(), "S7g released task thread must terminate");
			check(Boolean.TRUE.equals(heldRunResult.get()), "S7g released task must return true");
			check(heldRunTask.progress().phase() == SongUpdateTask.Phase.ENDED, "S7g released task must end in ENDED");
			check(heldRunTask.progress().total() == 1 && heldRunTask.progress().processed() == 1,
					"S7g released task progress total/processed == 1");
			SongData[] loaded = v2.getSongDatasByText("TaskTestChart");
			check(loaded.length == 1, "S7g released task must persist TaskTestChart");

			// 5. SongLibV2InformationAccessor.update(SongInformation) writes directly to songlib_v2.db (never touches songinfo.db).
			String syntheticSha = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789";
			SongInformation customInfo = new SongInformation();
			customInfo.setSha256(syntheticSha);
			customInfo.setN(123);
			customInfo.setLn(4);
			customInfo.setS(5);
			customInfo.setLs(1);
			customInfo.setTotal(321.5);
			customInfo.setDensity(11.25);
			customInfo.setPeakdensity(22.5);
			customInfo.setEnddensity(9.5);
			customInfo.setMainbpm(175.0);
			customInfo.setDistribution("#0000010");
			customInfo.setSpeedchange("175.0,0");
			customInfo.setLanenotes("10,10,10,10,10,10,10,10");
			check(v2Info.startUpdate(), "S7g v2Info.startUpdate must succeed");
			v2Info.update(customInfo);
			v2Info.endUpdate();
			SongInformation readBack = v2Info.getInformation(syntheticSha);
			check(readBack != null && readBack.getN() == 123 && readBack.getMainbpm() == 175.0,
					"S7g v2Info.update(SongInformation) must persist scalar fields in songlib_v2.db");
			check("#0000010".equals(readBack.getDistribution()),
					"S7g v2Info.update(SongInformation) must persist chart_graph blob");
			check(!Files.exists(legacyInfoPath), "S7g v2Info.update(SongInformation) must never create songinfo.db");

			// 6. countUncheckedResourceSongs & checkUncheckedResources(limit, held).
			check(v2.countUncheckedResourceSongs() == 0, "S7g freshly scanned chart is already resource-checked");
			check(v2.checkUncheckedResources(10, () -> false) == 0, "S7g checkUncheckedResources(limit, held) returns 0 when none unchecked");
		}
		// 7. Closed accessor returns false and ends task in ENDED.
		try (SongLibV2DatabaseAccessor closedV2 = new SongLibV2DatabaseAccessor(v2Path.toString(), roots)) {
			closedV2.close();
			SongUpdateTask closedTask = new SongUpdateTask(null, roots, SongUpdateTask.DIFFERENTIAL, () -> false);
			check(!closedV2.updateSongDatas(closedTask, null), "S7g closed V2 accessor must return false");
			check(closedTask.progress().phase() == SongUpdateTask.Phase.ENDED, "S7g closed V2 task must end in ENDED");
		}
	}

	// =============================================================================================
	// S7h. D2 #leads #391/#393: 36-Folder Mid-Update PLAY Write-Hold, Lock Release, Cancel & Same-Second Rebuild
	// =============================================================================================
	private static void verify7h_MidUpdateWriteHoldCancelAndSameSecondRebuild(Path dir) throws Exception {
		// 1. 36-folder mid-update pause -> lock release -> resume (both incremental and rebuild)
		verify7h_MidUpdatePauseAndResume(Files.createDirectory(dir.resolve("pause_inc")), false);
		verify7h_MidUpdatePauseAndResume(Files.createDirectory(dir.resolve("pause_rebuild")), true);

		// 2. 36-folder pre-seeded DB: mid-update hold + cancel preserves ALL 36 existing charts (both incremental and rebuild)
		verify7h_MidUpdateCancelPreservesExisting(Files.createDirectory(dir.resolve("cancel_inc")), false);
		verify7h_MidUpdateCancelPreservesExisting(Files.createDirectory(dir.resolve("cancel_rebuild")), true);

		// 3. Same-second consecutive updateAll=true rebuilds (same instance & reopened instance)
		verify7h_SameSecondConsecutiveRebuild(Files.createDirectory(dir.resolve("same_sec_rebuild")));
	}

	private static void verify7h_MidUpdatePauseAndResume(Path dir, boolean updateAll) throws Exception {
		String label = updateAll ? "S7h-resume[updateAll=true]" : "S7h-resume[updateAll=false]";
		final int folderCount = 36;
		Path bmsRoot = Files.createDirectory(dir.resolve("songs"));
		for (int i = 1; i <= folderCount; i++) {
			Path f = Files.createDirectory(bmsRoot.resolve(String.format("track_%02d", i)));
			Files.writeString(f.resolve("chart.bms"),
					buildBms(String.format("MidHoldChart_%02d", i), "ArtistHold", 140 + i, 12 + i),
					StandardCharsets.UTF_8);
		}
		String[] roots = { bmsRoot.toString() };
		Path v2Path = dir.resolve("songlib_v2.db");

		try (SongLibV2DatabaseAccessor v2 = new SongLibV2DatabaseAccessor(v2Path.toString(), roots);
				SongLibV2InformationAccessor v2Info = v2.createInformationAccessor()) {
			AtomicBoolean holdActive = new AtomicBoolean(false);
			AtomicBoolean autoTrip = new AtomicBoolean(true);
			AtomicInteger writeHeldChecks = new AtomicInteger();
			AtomicReference<SongUpdateTask> taskRef = new AtomicReference<>();

			SongUpdateTask task = new SongUpdateTask(null, roots,
					updateAll ? SongUpdateTask.newRebuildTime() : SongUpdateTask.DIFFERENTIAL,
					() -> {
						writeHeldChecks.incrementAndGet();
						SongUpdateTask cur = taskRef.get();
						if (autoTrip.get() && cur != null && cur.progress().processed() >= 1) {
							holdActive.set(true);
						}
						return holdActive.get();
					});
			taskRef.set(task);

			AtomicReference<Boolean> result = new AtomicReference<>();
			Thread worker = new Thread(() -> result.set(v2.updateSongDatas(task, v2Info)), "v2-midhold-resume");
			worker.start();

			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (task.progress().phase() != SongUpdateTask.Phase.WAITING && System.nanoTime() < deadline) {
				Thread.sleep(5);
			}
			check(task.progress().phase() == SongUpdateTask.Phase.WAITING,
					label + " must pause in WAITING mid-update (got " + task.progress().phase()
							+ ", processed=" + task.progress().processed() + ")");
			check(writeHeldChecks.get() > 1, label + " must check writeHeld repeatedly (got " + writeHeldChecks.get() + ")");

			int pausedProcessed = task.progress().processed();
			int pausedDbCount = v2.getAllSongDatas().length;
			check(pausedProcessed >= 1 && pausedProcessed < folderCount,
					label + " must pause well before all 36 folders (processed=" + pausedProcessed + ")");
			check(pausedDbCount >= 1 && pausedDbCount < folderCount,
					label + " DB count must freeze mid-update (dbCount=" + pausedDbCount + ")");

			// Verify SQLite write lock is fully released while parked in WAITING.
			assertImmediateWriteLockAvailable(v2Path, label + " while WAITING");

			// Stay held for 300ms and prove zero additional folders commit while held.
			Thread.sleep(300);
			check(task.progress().phase() == SongUpdateTask.Phase.WAITING, label + " must stay in WAITING while held");
			check(task.progress().processed() == pausedProcessed,
					label + " processed must stay frozen while held: expected=" + pausedProcessed
							+ " actual=" + task.progress().processed());
			check(v2.getAllSongDatas().length == pausedDbCount,
					label + " DB count must stay frozen while held: expected=" + pausedDbCount
							+ " actual=" + v2.getAllSongDatas().length);

			// Release hold and verify clean completion to 36/36.
			autoTrip.set(false);
			holdActive.set(false);
			worker.join(15_000);
			check(!worker.isAlive(), label + " worker must terminate after release");
			check(Boolean.TRUE.equals(result.get()), label + " must return true after resuming");
			check(task.progress().phase() == SongUpdateTask.Phase.ENDED, label + " must end in ENDED");
			check(task.progress().total() == folderCount && task.progress().processed() == folderCount,
					label + " progress must reach 36/36 (got " + task.progress().processed() + "/" + task.progress().total() + ")");
			check(v2.getAllSongDatas().length == folderCount,
					label + " must persist all 36 charts (got " + v2.getAllSongDatas().length + ")");
		}
	}

	private static void verify7h_MidUpdateCancelPreservesExisting(Path dir, boolean updateAll) throws Exception {
		String label = updateAll ? "S7h-cancel[updateAll=true]" : "S7h-cancel[updateAll=false]";
		final int folderCount = 36;
		Path bmsRoot = Files.createDirectory(dir.resolve("songs"));
		List<Path> chartFiles = new ArrayList<>(folderCount);
		FileTime t1 = FileTime.from(Instant.ofEpochSecond(1736001000L, 100_000_000L));
		for (int i = 1; i <= folderCount; i++) {
			Path f = Files.createDirectory(bmsRoot.resolve(String.format("track_%02d", i)));
			Path chart = f.resolve("chart.bms");
			Files.writeString(chart, buildBms(String.format("BeforeCancel_%02d", i), "ArtistBefore", 130 + i, 10),
					StandardCharsets.UTF_8);
			Files.setLastModifiedTime(chart, t1);
			chartFiles.add(chart);
		}
		String[] roots = { bmsRoot.toString() };
		Path v2Path = dir.resolve("songlib_v2.db");

		try (SongLibV2DatabaseAccessor v2 = new SongLibV2DatabaseAccessor(v2Path.toString(), roots);
				SongLibV2InformationAccessor v2Info = v2.createInformationAccessor()) {
			check(v2.updateSongDatas(new SongUpdateTask(null, roots, SongUpdateTask.DIFFERENTIAL, () -> false), v2Info),
					label + " initial seed scan must succeed");
			check(v2.getAllSongDatas().length == folderCount, label + " initial seed must have 36 charts");

			// Modify all 36 charts on disk with distinct titles and newer mtime.
			FileTime t2 = FileTime.from(Instant.ofEpochSecond(1736001005L, 500_000_000L));
			for (int i = 0; i < folderCount; i++) {
				Files.writeString(chartFiles.get(i),
						buildBms(String.format("AfterCancel_%02d", i + 1), "ArtistAfter", 160 + i, 18),
						StandardCharsets.UTF_8);
				Files.setLastModifiedTime(chartFiles.get(i), t2);
			}

			AtomicBoolean holdActive = new AtomicBoolean(false);
			AtomicReference<SongUpdateTask> taskRef = new AtomicReference<>();
			SongUpdateTask task = new SongUpdateTask(null, roots,
					updateAll ? SongUpdateTask.newRebuildTime() : SongUpdateTask.DIFFERENTIAL,
					() -> {
						SongUpdateTask cur = taskRef.get();
						if (cur != null && cur.progress().processed() >= 1) {
							holdActive.set(true);
						}
						return holdActive.get();
					});
			taskRef.set(task);

			AtomicReference<Boolean> result = new AtomicReference<>();
			Thread worker = new Thread(() -> result.set(v2.updateSongDatas(task, v2Info)), "v2-midhold-cancel");
			worker.start();

			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (task.progress().phase() != SongUpdateTask.Phase.WAITING && System.nanoTime() < deadline) {
				Thread.sleep(5);
			}
			check(task.progress().phase() == SongUpdateTask.Phase.WAITING,
					label + " must pause in WAITING before cancel (got " + task.progress().phase() + ")");
			int pausedProcessed = task.progress().processed();
			check(pausedProcessed >= 1 && pausedProcessed < folderCount,
					label + " must pause before 36 (processed=" + pausedProcessed + ")");
			assertImmediateWriteLockAvailable(v2Path, label + " before cancel");

			task.cancel();
			worker.join(10_000);
			check(!worker.isAlive(), label + " cancelled worker must exit promptly");
			check(Boolean.FALSE.equals(result.get()), label + " cancelled update must return false");
			check(task.progress().phase() == SongUpdateTask.Phase.ENDED, label + " cancelled task must end in ENDED");

			SongData[] allAfterCancel = v2.getAllSongDatas();
			check(allAfterCancel.length == folderCount,
					label + " cancelling mid-update must preserve ALL 36 charts (got " + allAfterCancel.length + ")");
			int afterTitles = 0;
			int beforeTitles = 0;
			for (SongData sd : allAfterCancel) {
				if (sd.getTitle().startsWith("AfterCancel_")) afterTitles++;
				else if (sd.getTitle().startsWith("BeforeCancel_")) beforeTitles++;
			}
			check(afterTitles >= 1 && beforeTitles >= 1 && afterTitles + beforeTitles == folderCount,
					label + " must retain committed updates + untouched pre-existing charts (after=" + afterTitles
							+ ", before=" + beforeTitles + ")");
		}
	}

	private static void verify7h_SameSecondConsecutiveRebuild(Path dir) throws Exception {
		Path bmsRoot = Files.createDirectory(dir.resolve("songs"));
		Path keepDir = Files.createDirectory(bmsRoot.resolve("keep_song"));
		Path dropDir = Files.createDirectory(bmsRoot.resolve("drop_song"));
		Files.writeString(keepDir.resolve("keep.bms"), buildBms("KeepSameSec", "ArtistKeep", 150, 12), StandardCharsets.UTF_8);
		Files.writeString(dropDir.resolve("drop.bms"), buildBms("DropSameSec", "ArtistDrop", 155, 14), StandardCharsets.UTF_8);
		String[] roots = { bmsRoot.toString() };
		Path v2Path = dir.resolve("songlib_v2.db");

		long epoch1;
		long epoch2;
		try (SongLibV2DatabaseAccessor v2 = new SongLibV2DatabaseAccessor(v2Path.toString(), roots);
				SongLibV2InformationAccessor v2Info = v2.createInformationAccessor()) {
			check(v2.updateSongDatas(new SongUpdateTask(null, roots, SongUpdateTask.newRebuildTime(), () -> false), v2Info),
					"S7h-sameSec first rebuild must succeed");
			check(v2.getAllSongDatas().length == 2, "S7h-sameSec initial rebuild must have 2 charts");
			epoch1 = Long.parseLong(querySingleString(v2Path, "SELECT COALESCE(MAX(last_seen_epoch), 0) FROM chart_location"));

			// Delete drop_song and immediately run a second updateAll=true within the same wall-clock second.
			deleteTree(dropDir);
			check(v2.updateSongDatas(new SongUpdateTask(null, roots, SongUpdateTask.newRebuildTime(), () -> false), v2Info),
					"S7h-sameSec second same-second rebuild must succeed");
			epoch2 = Long.parseLong(querySingleString(v2Path, "SELECT COALESCE(MAX(last_seen_epoch), 0) FROM chart_location"));
			check(epoch2 > epoch1, "S7h-sameSec scanEpoch must strictly increase: epoch1=" + epoch1 + " epoch2=" + epoch2);
			check(v2.getAllSongDatas().length == 1, "S7h-sameSec deleted chart must be removed on same-second rebuild");
			check(v2.getSongDatasByText("KeepSameSec").length == 1 && v2.getSongDatasByText("DropSameSec").length == 0,
					"S7h-sameSec KeepSameSec preserved and DropSameSec pruned");
			check("0".equals(querySingleString(v2Path, "SELECT COUNT(*) FROM folder_entry WHERE lower(path) LIKE '%drop_song%'")),
					"S7h-sameSec deleted folder_entry pruned");

			// Seed another chart, then close and REOPEN accessor in the same second and rebuild after deleting it.
			Path dropDir2 = Files.createDirectory(bmsRoot.resolve("drop_song_2"));
			Files.writeString(dropDir2.resolve("drop2.bms"), buildBms("DropSameSec2", "ArtistDrop2", 160, 16), StandardCharsets.UTF_8);
			check(v2.updateSongDatas(new SongUpdateTask(null, roots, SongUpdateTask.newRebuildTime(), () -> false), v2Info),
					"S7h-sameSec third rebuild seeding drop_song_2 must succeed");
			check(v2.getAllSongDatas().length == 2, "S7h-sameSec must have 2 charts before reopen");
			deleteTree(dropDir2);
		}

		long epochBeforeReopen = Long.parseLong(querySingleString(v2Path, "SELECT COALESCE(MAX(last_seen_epoch), 0) FROM chart_location"));
		try (SongLibV2DatabaseAccessor v2Reopened = new SongLibV2DatabaseAccessor(v2Path.toString(), roots);
				SongLibV2InformationAccessor v2InfoReopened = v2Reopened.createInformationAccessor()) {
			check(v2Reopened.updateSongDatas(new SongUpdateTask(null, roots, SongUpdateTask.newRebuildTime(), () -> false), v2InfoReopened),
					"S7h-sameSec reopened same-second rebuild must succeed");
			long epochAfterReopen = Long.parseLong(querySingleString(v2Path, "SELECT COALESCE(MAX(last_seen_epoch), 0) FROM chart_location"));
			check(epochAfterReopen > epochBeforeReopen,
					"S7h-sameSec reopened accessor scanEpoch must strictly exceed DB max: before="
							+ epochBeforeReopen + " after=" + epochAfterReopen);
			check(v2Reopened.getAllSongDatas().length == 1, "S7h-sameSec reopened rebuild must prune DropSameSec2");
			check(v2Reopened.getSongDatasByText("DropSameSec2").length == 0, "S7h-sameSec DropSameSec2 removed");
		}
	}

	private static void assertImmediateWriteLockAvailable(Path dbPath, String label) throws Exception {
		try (Connection probe = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
				Statement st = probe.createStatement()) {
			st.execute("PRAGMA busy_timeout=100");
			st.execute("BEGIN IMMEDIATE");
			st.execute("ROLLBACK");
		} catch (Exception e) {
			throw new AssertionError(label + ": SQLite write lock was STILL held by song update: " + e.getMessage(), e);
		}
	}

	private static void writeZipArchive(Path archivePath, Map<String, String> entries) throws IOException {
		try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(archivePath))) {
			for (Map.Entry<String, String> e : entries.entrySet()) {
				zos.putNextEntry(new ZipEntry(e.getKey()));
				zos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
				zos.closeEntry();
			}
		}
	}

	// =============================================================================================
	// Helpers
	// =============================================================================================
	private static String buildBms(String title, String artist, double bpm, int noteCount) {
		StringBuilder sb = new StringBuilder();
		sb.append("#PLAYER 1\n");
		sb.append("#GENRE TEST\n");
		sb.append("#TITLE ").append(title).append("\n");
		sb.append("#ARTIST ").append(artist).append("\n");
		sb.append("#BPM ").append(bpm).append("\n");
		sb.append("#PLAYLEVEL 10\n");
		sb.append("#RANK 2\n");
		sb.append("#TOTAL 300\n");
		sb.append("#WAV01 key.wav\n");
		final int[] keyChannels = {11, 12, 13, 14, 15, 18, 19};
		for (int i = 1; i <= noteCount; i++) {
			sb.append(String.format("#%03d%02d:01\n", i, keyChannels[(i - 1) % keyChannels.length]));
		}
		return sb.toString();
	}

	private static SongData makeSongData(String sha256, String title, String subtitle, String genre,
			String artist, String subartist, String path) {
		SongData sd = new SongData();
		sd.setSha256(sha256);
		sd.setMd5(sha256.substring(0, 32));
		sd.setTitle(title);
		sd.setSubtitle(subtitle);
		sd.setGenre(genre);
		sd.setArtist(artist);
		sd.setSubartist(subartist);
		sd.setPath(path);
		sd.setFolder("f0");
		sd.setParent("p0");
		sd.setMode(7);
		sd.setLevel(10);
		sd.setDifficulty(3);
		sd.setMinbpm(120);
		sd.setMaxbpm(180);
		sd.setLength(120000);
		sd.setNotes(1000);
		sd.setJudge(2);
		sd.setDate(1000);
		sd.setAdddate(1000);
		return sd;
	}

	private static void seedMinimalScoreDbs(Path scoreDb, Path scoreLogDb, String sha256, int clear) throws Exception {
		try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + scoreDb);
				Statement st = c.createStatement()) {
			st.execute("""
					CREATE TABLE IF NOT EXISTS score (
					    sha256 TEXT NOT NULL, mode INTEGER NOT NULL DEFAULT 0, clear INTEGER DEFAULT 0,
					    epg INTEGER DEFAULT 0, lpg INTEGER DEFAULT 0, egr INTEGER DEFAULT 0, lgr INTEGER DEFAULT 0,
					    egd INTEGER DEFAULT 0, lgd INTEGER DEFAULT 0, ebd INTEGER DEFAULT 0, lbd INTEGER DEFAULT 0,
					    epr INTEGER DEFAULT 0, lpr INTEGER DEFAULT 0, ems INTEGER DEFAULT 0, lms INTEGER DEFAULT 0,
					    notes INTEGER DEFAULT 0, combo INTEGER DEFAULT 0, minbp INTEGER DEFAULT 0,
					    avgjudge INTEGER DEFAULT 0, playcount INTEGER DEFAULT 1, clearcount INTEGER DEFAULT 1,
					    trophy TEXT DEFAULT '', ghost TEXT DEFAULT '', option INTEGER DEFAULT 0, seed INTEGER DEFAULT 0,
					    random INTEGER DEFAULT 0, date INTEGER DEFAULT 0, state INTEGER DEFAULT 0,
					    scorehash TEXT DEFAULT '', PRIMARY KEY (sha256, mode)
					)""");
			try (PreparedStatement ps = c.prepareStatement(
					"INSERT OR REPLACE INTO score (sha256, mode, clear, playcount, clearcount) VALUES (?, 0, ?, 1, 1)")) {
				ps.setString(1, sha256);
				ps.setInt(2, clear);
				ps.executeUpdate();
			}
		}
		try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + scoreLogDb);
				Statement st = c.createStatement()) {
			st.execute("""
					CREATE TABLE IF NOT EXISTS scorelog (
					    sha256 TEXT NOT NULL, mode INTEGER NOT NULL DEFAULT 0, clear INTEGER DEFAULT 0,
					    oldclear INTEGER DEFAULT 0, score INTEGER DEFAULT 0, oldscore INTEGER DEFAULT 0,
					    combo INTEGER DEFAULT 0, oldcombo INTEGER DEFAULT 0, minbp INTEGER DEFAULT 0,
					    oldminbp INTEGER DEFAULT 0, date INTEGER DEFAULT 0
					)""");
		}
	}

	private static String toBase36Pair(int v) {
		final char[] digits = "0123456789abcdefghijklmnopqrstuvwxyz".toCharArray();
		return "" + digits[v / 36] + digits[v % 36];
	}

	private static Set<String> shaSet(SongData[] songs) {
		Set<String> set = new HashSet<>();
		if (songs != null) {
			for (SongData s : songs) {
				if (s != null && s.getSha256() != null) {
					set.add(s.getSha256());
				}
			}
		}
		return set;
	}

	private static void assertDoubleMatrixRawBitsEqual(String label, double[][] a, double[][] b) {
		check((a == null) == (b == null), label + " nullity mismatch");
		if (a == null) return;
		check(a.length == b.length, label + " length mismatch: " + a.length + " vs " + b.length);
		for (int i = 0; i < a.length; i++) {
			check(a[i].length == b[i].length, label + " row " + i + " length mismatch");
			for (int j = 0; j < a[i].length; j++) {
				check(Double.doubleToRawLongBits(a[i][j]) == Double.doubleToRawLongBits(b[i][j]),
						label + " raw bits mismatch at [" + i + "][" + j + "]: " + a[i][j] + " vs " + b[i][j]);
			}
		}
	}

	private static boolean samePath(String a, String b) {
		if (a == null || b == null) return false;
		return Path.of(a).toAbsolutePath().normalize().equals(Path.of(b).toAbsolutePath().normalize());
	}

	private static String querySingleString(Path dbPath, String sql) throws Exception {
		try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
				Statement stmt = conn.createStatement();
				ResultSet rs = stmt.executeQuery(sql)) {
			return rs.next() ? rs.getString(1) : null;
		}
	}

	private static List<String> listFileNames(Path dir) throws IOException {
		try (var s = Files.list(dir)) {
			return s.map(p -> p.getFileName().toString()).sorted().toList();
		}
	}

	private static void checkNoTmpFiles(Path dir) throws IOException {
		try (var s = Files.list(dir)) {
			List<String> tmps = s.map(p -> p.getFileName().toString())
					.filter(n -> n.endsWith(".tmp") || n.contains(".songlib-v2-import-")).toList();
			check(tmps.isEmpty(), "Zero .tmp files allowed in " + dir + ": " + tmps);
		}
	}

	private static String sqlEsc(String s) {
		return s.replace("'", "''");
	}

	private static String hex64(int n) {
		return String.format("%064x", n);
	}

	private static String hex32(int n) {
		return String.format("%032x", n);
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

	@FunctionalInterface
	private interface ThrowingRunnable {
		void run() throws Exception;
	}

	private static void runSection(List<Throwable> failures, String name, ThrowingRunnable r) {
		try {
			r.run();
			System.out.println("Stage3C " + name + " PASSED");
		} catch (Throwable t) {
			System.err.println("Stage3C " + name + " FAILED: " + t);
			failures.add(t);
		}
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
