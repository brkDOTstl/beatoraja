package bms.player.beatoraja;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import bms.player.beatoraja.MainController.IRStatus;
import bms.player.beatoraja.ir.IRAccount;
import bms.player.beatoraja.ir.IRChartData;
import bms.player.beatoraja.ir.IRConnection;
import bms.player.beatoraja.ir.IRConnectionManager;
import bms.player.beatoraja.ir.IRCourseData;
import bms.player.beatoraja.ir.IRFavoriteSync;
import bms.player.beatoraja.ir.IRPlayerData;
import bms.player.beatoraja.ir.IRProcessSupport;
import bms.player.beatoraja.ir.IRResponse;
import bms.player.beatoraja.ir.IRReviewSync;
import bms.player.beatoraja.ir.IRScoreData;
import bms.player.beatoraja.ir.RankingData;
import bms.player.beatoraja.ir.TestIRConnectionBase;
import bms.player.beatoraja.result.CourseResult;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.skin.property.Event;
import bms.player.beatoraja.skin.property.EventFactory;
import bms.player.beatoraja.skin.property.StringProperty;
import bms.player.beatoraja.skin.property.StringPropertyFactory;
import bms.player.beatoraja.song.SongData;
import sun.misc.Unsafe;

/**
 * Headless regression tests for:
 * 1) IRConfig / PlayerConfig persistence when IR plugins are unloaded (explicit empty classpath),
 *    preserving ciphertext, flags, and array order, AES-encrypting pending plaintext credentials,
 *    clamping irsend, and stripping blank/duplicate IR names;
 * 2) Runtime skip of unavailable IRs in IRStartup (zero connection factory calls) and strict
 *    no-secondary-promotion across MainController.findPrimaryIRStatus / getPrimaryIRStatus,
 *    IRReviewSync.forPrimary, IRFavoriteSync.forPrimary, and StringPropertyFactory #1020 / #1021.
 *
 * Uses dummy plugin names only; never touches live IR servers or user config files.
 */
public final class IRPersistenceAndPrimaryPolicyTest {

    private static final String DUMMY_PRIMARY = "DummyPrimaryIR";
    private static final String DUMMY_SECONDARY = "DummySecondaryIR";
    private static final String DUMMY_TERTIARY = "DummyTertiaryIR";

    private IRPersistenceAndPrimaryPolicyTest() {
    }

    public static void main(String[] args) throws Exception {
        String prevExplicit = System.getProperty(IRProcessSupport.PLUGIN_CLASSPATH_EXPLICIT);
        String prevClasspath = System.getProperty(IRProcessSupport.PLUGIN_CLASSPATH);
        System.setProperty(IRProcessSupport.PLUGIN_CLASSPATH_EXPLICIT, "true");
        System.setProperty(IRProcessSupport.PLUGIN_CLASSPATH, "");
        try {
            testUnloadedIRPersistenceRoundTripAndEncryption();
            testBlankDuplicateAndClampValidation();
            testIRStartupSkipsUnavailableAndNeverInstantiates();
            testMainControllerFindAndGetPrimaryIRStatusNoPromotion();
            testReviewAndFavoriteSyncNeverPromoteSecondary();
            testStringProperty1020And1021ReflectActivePrimaryOnly();
            testRankingDataLoadNoSecondaryPromotionAndExceptionRecovery();
            testEventFactoryOpenIrUsesPrimaryOnly();
            System.out.println("IRPersistenceAndPrimaryPolicyTest passed "
                    + "(unloaded persistence/AES round-trip, validation, IRStartup skip, no-secondary-promotion, #1020/#1021, RankingData, open_ir)");
        } finally {
            restoreProperty(IRProcessSupport.PLUGIN_CLASSPATH_EXPLICIT, prevExplicit);
            restoreProperty(IRProcessSupport.PLUGIN_CLASSPATH, prevClasspath);
        }
    }

    private static void testUnloadedIRPersistenceRoundTripAndEncryption() throws Exception {
        check(IRConnectionManager.getAllAvailableIRConnectionName().length == 0,
                "explicit empty classpath must expose 0 available IR plugins");
        check(!IRConnectionManager.hasIRConnection(DUMMY_PRIMARY)
                        && !IRConnectionManager.hasIRConnection(DUMMY_SECONDARY),
                "dummy plugins must not be reported as available");

        Path root = Files.createTempDirectory("ir-persistence-test-");
        try {
            Path playerDir = Files.createDirectories(root.resolve("player1"));

            IRConfig primary = new IRConfig();
            primary.setIrname(DUMMY_PRIMARY);
            primary.setUserid("primary-user-01");
            primary.setPassword("primary-pass-01");
            primary.setIrsend(IRConfig.IR_SEND_COMPLETE_SONG);
            primary.setImportscore(true);
            primary.setImportrival(false);
            primary.setSyncReviewLevel(true);
            primary.setSyncFavorite(true);

            IRConfig secondary = new IRConfig();
            secondary.setIrname(DUMMY_SECONDARY);
            secondary.setUserid("secondary-user-02");
            secondary.setPassword("secondary-pass-02");
            secondary.setIrsend(IRConfig.IR_SEND_UPDATE_SCORE);
            secondary.setImportscore(false);
            secondary.setImportrival(true);
            secondary.setSyncReviewLevel(true);
            secondary.setSyncFavorite(true);

            // validate() must succeed for unloaded IRs and encrypt plaintext immediately
            check(primary.validate(), "unloaded primary IRConfig.validate() must return true");
            check(secondary.validate(), "unloaded secondary IRConfig.validate() must return true");

            String expectedPriCUser = readField(primary, "cuserid");
            String expectedPriCPass = readField(primary, "cpassword");
            String expectedSecCUser = readField(secondary, "cuserid");
            String expectedSecCPass = readField(secondary, "cpassword");
            check(!expectedPriCUser.isEmpty() && !expectedPriCPass.isEmpty(),
                    "primary plaintext must be AES-encrypted into cuserid/cpassword even when unloaded");
            check(!expectedSecCUser.isEmpty() && !expectedSecCPass.isEmpty(),
                    "secondary plaintext must be AES-encrypted into cuserid/cpassword even when unloaded");
            check(((String) readField(primary, "userid")).isEmpty()
                            && ((String) readField(primary, "password")).isEmpty(),
                    "plaintext userid/password fields must be cleared after validate()");

            PlayerConfig initial = new PlayerConfig();
            initial.setId("player1");
            initial.setIrconfig(new IRConfig[]{primary, secondary});

            check(PlayerConfig.writeWithResult(root.toString(), initial), "initial writeWithResult must succeed");
            Path configFile = playerDir.resolve("config_player.json");
            String savedJson1 = Files.readString(configFile, StandardCharsets.UTF_8);
            check(savedJson1.contains(expectedPriCUser) && savedJson1.contains(expectedPriCPass),
                    "saved JSON must contain primary ciphertext");
            check(savedJson1.contains(expectedSecCUser) && savedJson1.contains(expectedSecCPass),
                    "saved JSON must contain secondary ciphertext");
            check(!savedJson1.contains("primary-user-01") && !savedJson1.contains("primary-pass-01")
                            && !savedJson1.contains("secondary-user-02") && !savedJson1.contains("secondary-pass-02"),
                    "saved JSON must never leak plaintext credentials");

            // Reload -> verify exact preservation -> re-save -> reload again
            PlayerConfig reloaded1 = PlayerConfig.readPlayerConfig(root.toString(), "player1");
            check(reloaded1 != null, "reloaded1 must not be null");
            assertPreservedEntries(reloaded1, expectedPriCUser, expectedPriCPass, expectedSecCUser, expectedSecCPass);

            check(PlayerConfig.writeWithResult(root.toString(), reloaded1), "second writeWithResult must succeed");
            String savedJson2 = Files.readString(configFile, StandardCharsets.UTF_8);
            check(savedJson2.contains(expectedPriCUser) && savedJson2.contains(expectedPriCPass)
                            && savedJson2.contains(expectedSecCUser) && savedJson2.contains(expectedSecCPass),
                    "re-saved JSON must preserve byte-exact ciphertext");

            PlayerConfig reloaded2 = PlayerConfig.readPlayerConfig(root.toString(), "player1");
            check(reloaded2 != null, "reloaded2 must not be null");
            assertPreservedEntries(reloaded2, expectedPriCUser, expectedPriCPass, expectedSecCUser, expectedSecCPass);

            // Simulate raw JSON containing pending plaintext credentials for an unloaded IR
            String rawPlaintextJson = """
                    {
                      "id": "player2",
                      "irconfig": [
                        {
                          "irname": "DummyPrimaryIR",
                          "userid": "pending-plain-user",
                          "password": "pending-plain-pass",
                          "cuserid": "",
                          "cpassword": "",
                          "irsend": 2,
                          "importscore": true,
                          "importrival": false,
                          "syncReviewLevel": true,
                          "syncFavorite": true
                        }
                      ]
                    }
                    """;
            Path player2Dir = Files.createDirectories(root.resolve("player2"));
            Files.writeString(player2Dir.resolve("config_player.json"), rawPlaintextJson, StandardCharsets.UTF_8);
            PlayerConfig pendingLoaded = PlayerConfig.readPlayerConfig(root.toString(), "player2");
            check(pendingLoaded != null && pendingLoaded.getIrconfig().length == 1,
                    "unloaded IR with pending plaintext must be preserved on load");
            IRConfig migrated = pendingLoaded.getIrconfig()[0];
            check(DUMMY_PRIMARY.equals(migrated.getIrname()), "irname preserved");
            check("pending-plain-user".equals(migrated.getUserid())
                            && "pending-plain-pass".equals(migrated.getPassword()),
                    "decrypted credentials must match pending plaintext");
            check(((String) readField(migrated, "userid")).isEmpty()
                            && ((String) readField(migrated, "password")).isEmpty()
                            && !((String) readField(migrated, "cuserid")).isEmpty()
                            && !((String) readField(migrated, "cpassword")).isEmpty(),
                    "readPlayerConfig must AES-encrypt pending plaintext even when plugin is unloaded");
            check(PlayerConfig.writeWithResult(root.toString(), pendingLoaded), "save migrated player2");
            String migratedJson = Files.readString(player2Dir.resolve("config_player.json"), StandardCharsets.UTF_8);
            check(!migratedJson.contains("pending-plain-user") && !migratedJson.contains("pending-plain-pass"),
                    "migrated JSON must not retain plaintext credentials");
        } finally {
            deleteTree(root);
        }
    }

    private static void assertPreservedEntries(PlayerConfig pc,
            String priCUser, String priCPass, String secCUser, String secCPass) throws Exception {
        IRConfig[] configs = pc.getIrconfig();
        check(configs != null && configs.length == 2,
                "expected 2 preserved unloaded IR entries, got " + (configs == null ? "null" : configs.length));

        IRConfig p = configs[0];
        check(DUMMY_PRIMARY.equals(p.getIrname()), "index 0 must stay primary: " + p.getIrname());
        check("primary-user-01".equals(p.getUserid()) && "primary-pass-01".equals(p.getPassword()),
                "primary decrypted credentials mismatch");
        check(priCUser.equals(readField(p, "cuserid")) && priCPass.equals(readField(p, "cpassword")),
                "primary ciphertext must remain byte-exact");
        check(p.getIrsend() == IRConfig.IR_SEND_COMPLETE_SONG && p.isImportscore() && !p.isImportrival()
                        && p.isSyncReviewLevel() && p.isSyncFavorite(),
                "primary flags mismatch");

        IRConfig s = configs[1];
        check(DUMMY_SECONDARY.equals(s.getIrname()), "index 1 must stay secondary: " + s.getIrname());
        check("secondary-user-02".equals(s.getUserid()) && "secondary-pass-02".equals(s.getPassword()),
                "secondary decrypted credentials mismatch");
        check(secCUser.equals(readField(s, "cuserid")) && secCPass.equals(readField(s, "cpassword")),
                "secondary ciphertext must remain byte-exact");
        check(s.getIrsend() == IRConfig.IR_SEND_UPDATE_SCORE && !s.isImportscore() && s.isImportrival()
                        && s.isSyncReviewLevel() && s.isSyncFavorite(),
                "secondary flags mismatch");
    }

    private static void testBlankDuplicateAndClampValidation() {
        IRConfig nullName = new IRConfig();
        nullName.setIrname(null);
        check(!nullName.validate(), "null irname must fail validate()");

        IRConfig emptyName = new IRConfig();
        emptyName.setIrname("");
        check(!emptyName.validate(), "empty irname must fail validate()");

        IRConfig whitespaceName = new IRConfig();
        whitespaceName.setIrname("   \t  ");
        check(!whitespaceName.validate(), "whitespace-only irname must fail validate()");

        IRConfig lowClamp = makeConfig(DUMMY_PRIMARY, "u1", "p1");
        lowClamp.setIrsend(-42);
        IRConfig dupPrimary = makeConfig(DUMMY_PRIMARY, "u-dup", "p-dup");
        IRConfig highClamp = makeConfig(DUMMY_SECONDARY, "u2", "p2");
        highClamp.setIrsend(999);

        PlayerConfig pc = new PlayerConfig();
        pc.setIrconfig(new IRConfig[]{null, emptyName, whitespaceName, lowClamp, dupPrimary, highClamp});
        pc.validate();

        IRConfig[] cleaned = pc.getIrconfig();
        check(cleaned.length == 2, "blank/null/duplicate IR entries must be removed, got " + cleaned.length);
        check(DUMMY_PRIMARY.equals(cleaned[0].getIrname()) && "u1".equals(cleaned[0].getUserid())
                        && cleaned[0].getIrsend() == IRConfig.IR_SEND_ALWAYS,
                "first primary kept and irsend clamped to min");
        check(DUMMY_SECONDARY.equals(cleaned[1].getIrname()) && "u2".equals(cleaned[1].getUserid())
                        && cleaned[1].getIrsend() == IRConfig.IR_SEND_UPDATE_SCORE,
                "secondary kept and irsend clamped to max");
    }

    private static void testIRStartupSkipsUnavailableAndNeverInstantiates() {
        IRConfig disabledPrimary = makeConfig(DUMMY_PRIMARY, "pri-user", "pri-pass");
        IRConfig enabledSecondary = makeConfig(DUMMY_SECONDARY, "sec-user", "sec-pass");
        IRConfig disabledTertiary = makeConfig(DUMMY_TERTIARY, "ter-user", "ter-pass");

        List<String> created = new CopyOnWriteArrayList<>();
        List<String> loggedInUsers = new CopyOnWriteArrayList<>();
        Set<String> available = Set.of(DUMMY_SECONDARY);

        try (var startup = new IRStartup(
                new IRConfig[]{disabledPrimary, enabledSecondary, disabledTertiary},
                available::contains,
                name -> {
                    created.add(name);
                    if (!DUMMY_SECONDARY.equals(name)) {
                        throw new AssertionError("Unavailable IR must never be instantiated: " + name);
                    }
                    return new TestIRConnectionBase() {
                        @Override
                        public IRResponse<String[]> getIllegalSongs() {
                            return new OkResponse<>(new String[]{"hash-sec"});
                        }

                        @Override
                        public IRResponse<IRPlayerData> login(IRAccount account) {
                            loggedInUsers.add(account.id);
                            return new OkResponse<>(new IRPlayerData(account.id, "SecNick", ""));
                        }
                    };
                })) {
            List<String> collected = new ArrayList<>();
            boolean failed = startup.collectIllegalSongs(hashes -> collected.addAll(List.of(hashes)));
            check(!failed && collected.equals(List.of("hash-sec")),
                    "collectIllegalSongs must query only available IRs: failed=" + failed + " collected=" + collected);
            IRStatus[] statuses = startup.login();
            check(statuses.length == 1, "only enabled secondary should log in, got " + statuses.length);
            check(statuses[0].config == enabledSecondary && "SecNick".equals(statuses[0].player.name),
                    "logged-in status must correspond to enabledSecondary");
            check(created.equals(List.of(DUMMY_SECONDARY)),
                    "connectionFactory must be called strictly once for available IR only: " + created);
            check(loggedInUsers.equals(List.of("sec-user")), "login must run only for enabled secondary");
        }

        // When ALL configured IRs are unavailable: 0 factory calls, no errors, empty statuses
        List<String> zeroCalls = new CopyOnWriteArrayList<>();
        try (var startup = new IRStartup(
                new IRConfig[]{disabledPrimary, enabledSecondary},
                name -> false,
                name -> {
                    zeroCalls.add(name);
                    throw new AssertionError("Must not instantiate any connection when none available");
                })) {
            check(!startup.collectIllegalSongs(h -> {
                throw new AssertionError("No illegal songs expected");
            }), "all-unavailable collectIllegalSongs must not fail");
            check(startup.login().length == 0, "all-unavailable login must return empty array");
            check(zeroCalls.isEmpty(), "0 factory calls when all IRs unavailable");
        }

        // Default 1-arg constructor under explicit empty classpath -> uses IRConnectionManager::hasIRConnection
        try (var defaultStartup = new IRStartup(new IRConfig[]{disabledPrimary, enabledSecondary})) {
            check(!defaultStartup.collectIllegalSongs(h -> {
                throw new AssertionError("No callbacks expected under explicit empty classpath");
            }), "default IRStartup with explicit empty classpath must skip cleanly");
            check(defaultStartup.login().length == 0,
                    "default IRStartup with explicit empty classpath must return 0 statuses");
        }
    }

    private static void testMainControllerFindAndGetPrimaryIRStatusNoPromotion() throws Exception {
        IRConfig primary = makeConfig(DUMMY_PRIMARY, "p-u", "p-p");
        IRConfig secondary = makeConfig(DUMMY_SECONDARY, "s-u", "s-p");
        IRConfig primarySameNameDifferentInstance = makeConfig(DUMMY_PRIMARY, "p-u", "p-p");

        IRStatus priStatus = new IRStatus(primary, new TestIRConnectionBase() {},
                new IRPlayerData("p-id", "PriPlayer", ""));
        IRStatus secStatus = new IRStatus(secondary, new TestIRConnectionBase() {},
                new IRPlayerData("s-id", "SecPlayer", ""));
        IRStatus priCloneStatus = new IRStatus(primarySameNameDifferentInstance, new TestIRConnectionBase() {},
                new IRPlayerData("p-id2", "PriClone", ""));

        IRConfig[] configured = new IRConfig[]{primary, secondary};

        // Disabled/unloaded primary + logged-in secondary -> MUST return null (never promote secondary!)
        check(MainController.findPrimaryIRStatus(configured, new IRStatus[]{secStatus}) == null,
                "findPrimaryIRStatus must return null when primary is disabled even if secondary is logged in");
        // Active primary present in reversed order -> MUST locate primary
        check(MainController.findPrimaryIRStatus(configured, new IRStatus[]{secStatus, priStatus}) == priStatus,
                "findPrimaryIRStatus must find active primary regardless of loggedIn order");
        // Active primary matched by irname
        check(MainController.findPrimaryIRStatus(configured, new IRStatus[]{secStatus, priCloneStatus}) == priCloneStatus,
                "findPrimaryIRStatus must match active primary by non-empty irname");
        // Null/empty boundary safety
        check(MainController.findPrimaryIRStatus(null, new IRStatus[]{secStatus}) == null, "null configured");
        check(MainController.findPrimaryIRStatus(new IRConfig[0], new IRStatus[]{secStatus}) == null, "empty configured");
        check(MainController.findPrimaryIRStatus(new IRConfig[]{null, secondary}, new IRStatus[]{secStatus}) == null,
                "null configured[0]");
        check(MainController.findPrimaryIRStatus(configured, null) == null, "null loggedIn");
        check(MainController.findPrimaryIRStatus(configured, new IRStatus[0]) == null, "empty loggedIn");
        check(MainController.findPrimaryIRStatus(configured, new IRStatus[]{null, secStatus}) == null,
                "null element in loggedIn");

        // Instance method MainController.getPrimaryIRStatus()
        PlayerConfig pc = new PlayerConfig();
        pc.setIrconfig(configured);
        MainController main = allocate(MainController.class);
        setField(main, MainController.class, "player", pc);
        setField(main, MainController.class, "ir", new IRStatus[]{secStatus});
        check(main.getPrimaryIRStatus() == null,
                "MainController.getPrimaryIRStatus() must return null when only secondary is logged in");

        setField(main, MainController.class, "ir", new IRStatus[]{secStatus, priStatus});
        check(main.getPrimaryIRStatus() == priStatus,
                "MainController.getPrimaryIRStatus() must return primary when primary is logged in");
    }

    private static void testReviewAndFavoriteSyncNeverPromoteSecondary() {
        IRConfig primary = makeConfig(DUMMY_PRIMARY, "p-u", "p-p");
        primary.setSyncReviewLevel(true);
        primary.setSyncFavorite(true);

        IRConfig secondary = makeConfig(DUMMY_SECONDARY, "s-u", "s-p");
        secondary.setSyncReviewLevel(true);
        secondary.setSyncFavorite(true);

        IRStatus priStatus = new IRStatus(primary, new TestIRConnectionBase() {},
                new IRPlayerData("p-id", "PriPlayer", ""));
        IRStatus secStatus = new IRStatus(secondary, new TestIRConnectionBase() {},
                new IRPlayerData("s-id", "SecPlayer", ""));

        IRConfig[] configured = new IRConfig[]{primary, secondary};

        // Primary disabled/unloaded, secondary logged in with both sync flags enabled -> MUST return null!
        check(IRReviewSync.forPrimary(configured, new IRStatus[]{secStatus}) == null,
                "IRReviewSync.forPrimary must return null when irconfig[0] is disabled");
        check(IRFavoriteSync.forPrimary(configured, new IRStatus[]{secStatus}, null) == null,
                "IRFavoriteSync.forPrimary must return null when irconfig[0] is disabled");

        // Primary logged in (even at index 1 of loggedIn[]) -> returns active sync bound to primary
        try (IRReviewSync reviewSync = IRReviewSync.forPrimary(configured, new IRStatus[]{secStatus, priStatus});
                IRFavoriteSync favoriteSync = IRFavoriteSync.forPrimary(configured, new IRStatus[]{secStatus, priStatus}, null)) {
            check(reviewSync != null, "IRReviewSync.forPrimary must activate when irconfig[0] is logged in");
            check(favoriteSync != null, "IRFavoriteSync.forPrimary must activate when irconfig[0] is logged in");
        }
    }

    private static void testStringProperty1020And1021ReflectActivePrimaryOnly() throws Exception {
        StringProperty propIrName = StringPropertyFactory.getStringProperty(1020);
        StringProperty propIrUser = StringPropertyFactory.getStringProperty(1021);
        check(propIrName != null && propIrUser != null, "#1020 and #1021 properties must exist");
        check(propIrName == StringPropertyFactory.getStringProperty("irname"), "#1020 alias irname");
        check(propIrUser == StringPropertyFactory.getStringProperty("irUserName"), "#1021 alias irUserName");

        IRConfig primary = makeConfig(DUMMY_PRIMARY, "p-u", "p-p");
        IRConfig secondary = makeConfig(DUMMY_SECONDARY, "s-u", "s-p");
        IRStatus priStatus = new IRStatus(primary, new TestIRConnectionBase() {},
                new IRPlayerData("p-id", "PriNick", ""));
        IRStatus secStatus = new IRStatus(secondary, new TestIRConnectionBase() {},
                new IRPlayerData("s-id", "SecNick", ""));

        PlayerConfig pc = new PlayerConfig();
        pc.setIrconfig(new IRConfig[]{primary, secondary});

        MainController main = allocate(MainController.class);
        setField(main, MainController.class, "player", pc);

        MainState state = new MainState(main, MainState.MainStateType.MUSICSELECT, null, null) {
            @Override public void create() {}
            @Override public void render() {}
        };

        // Case 1: Primary disabled/unloaded, secondary logged in -> BOTH #1020 and #1021 return ""
        setField(main, MainController.class, "ir", new IRStatus[]{secStatus});
        check("".equals(propIrName.get(state)),
                "#1020 must return empty string when primary is disabled, got: " + propIrName.get(state));
        check("".equals(propIrUser.get(state)),
                "#1021 must return empty string when primary is disabled, got: " + propIrUser.get(state));

        // Case 2: No IR logged in -> BOTH return ""
        setField(main, MainController.class, "ir", new IRStatus[0]);
        check("".equals(propIrName.get(state)), "#1020 must return empty string when no IR logged in");
        check("".equals(propIrUser.get(state)), "#1021 must return empty string when no IR logged in");

        // Case 3: Active primary logged in (regardless of order in ir[]) -> reports primary IR & username
        setField(main, MainController.class, "ir", new IRStatus[]{secStatus, priStatus});
        check(DUMMY_PRIMARY.equals(propIrName.get(state)),
                "#1020 must return active primary IR name, got: " + propIrName.get(state));
        check("PriNick".equals(propIrUser.get(state)),
                "#1021 must return active primary username, got: " + propIrUser.get(state));

        // Case 4: state.main == null -> null-safe empty string
        MainState nullMainState = new MainState(null, MainState.MainStateType.MUSICSELECT, null, null) {
            @Override public void create() {}
            @Override public void render() {}
        };
        check("".equals(propIrName.get(nullMainState)), "#1020 null-main safety");
        check("".equals(propIrUser.get(nullMainState)), "#1021 null-main safety");
    }

    private static void testRankingDataLoadNoSecondaryPromotionAndExceptionRecovery() throws Exception {
        IRConfig primary = makeConfig(DUMMY_PRIMARY, "p-u", "p-p");
        IRConfig secondary = makeConfig(DUMMY_SECONDARY, "s-u", "s-p");

        AtomicInteger secondaryPlayCalls = new AtomicInteger();
        AtomicInteger secondaryCourseCalls = new AtomicInteger();
        IRStatus secStatus = new IRStatus(secondary, new TestIRConnectionBase() {
            @Override
            public IRResponse<IRScoreData[]> getPlayData(IRPlayerData player, IRChartData chart) {
                secondaryPlayCalls.incrementAndGet();
                throw new AssertionError("RankingData.load must never query secondary IR getPlayData");
            }

            @Override
            public IRResponse<IRScoreData[]> getCoursePlayData(IRPlayerData player, IRCourseData course) {
                secondaryCourseCalls.incrementAndGet();
                throw new AssertionError("RankingData.load must never query secondary IR getCoursePlayData");
            }
        }, new IRPlayerData("s-id", "SecPlayer", ""));

        PlayerConfig pc = new PlayerConfig();
        pc.setIrconfig(new IRConfig[]{primary, secondary});

        MainController main = allocate(MainController.class);
        setField(main, MainController.class, "player", pc);
        setField(main, MainController.class, "ir", new IRStatus[]{secStatus});

        MainState state = new MainState(main, MainState.MainStateType.MUSICSELECT, null, null) {
            @Override public void create() {}
            @Override public void render() {}
        };

        SongData song = new SongData();
        song.setSha256("a".repeat(64));
        CourseData course = new CourseData();
        course.setName("DummyCourse");
        course.setSong(new SongData[]{song});

        // 1) Primary disabled, secondary logged in -> synchronous immediate FAIL (never ACCESS, 0 threads, 0 secondary calls)
        RankingData songRanking = new RankingData();
        songRanking.load(state, song, null);
        check(songRanking.getState() == RankingData.FAIL,
                "RankingData.load(song) must immediately set FAIL when primary is absent, got " + songRanking.getState());
        check(songRanking.getLastUpdateTime() > 0, "RankingData.load(song) must record lastUpdateTime on FAIL");

        RankingData courseRanking = new RankingData();
        courseRanking.load(state, course, null);
        check(courseRanking.getState() == RankingData.FAIL,
                "RankingData.load(course) must immediately set FAIL when primary is absent, got " + courseRanking.getState());
        check(courseRanking.getLastUpdateTime() > 0, "RankingData.load(course) must record lastUpdateTime on FAIL");
        check(secondaryPlayCalls.get() == 0 && secondaryCourseCalls.get() == 0,
                "secondary IR must receive 0 ranking queries when primary is disabled");

        // 2) Active primary whose getPlayData throws RuntimeException -> transitions cleanly to FAIL (never wedged in ACCESS)
        AtomicInteger primaryThrowCalls = new AtomicInteger();
        IRStatus throwingPrimary = new IRStatus(primary, new TestIRConnectionBase() {
            @Override
            public IRResponse<IRScoreData[]> getPlayData(IRPlayerData player, IRChartData chart) {
                primaryThrowCalls.incrementAndGet();
                throw new RuntimeException("injected primary ranking failure");
            }
        }, new IRPlayerData("p-id", "PriPlayer", ""));
        setField(main, MainController.class, "ir", new IRStatus[]{secStatus, throwingPrimary});

        RankingData throwRanking = new RankingData();
        throwRanking.load(state, song, null);
        awaitRankingNotAccessing(throwRanking, "throwing primary must not wedge state in ACCESS");
        check(throwRanking.getState() == RankingData.FAIL,
                "throwing primary must transition RankingData to FAIL, got " + throwRanking.getState());
        check(throwRanking.getLastUpdateTime() > 0, "throwing primary must update lastUpdateTime");
        check(primaryThrowCalls.get() == 1 && secondaryPlayCalls.get() == 0,
                "only primary getPlayData should be invoked once");

        // 3) Active primary returning null response -> transitions cleanly to FAIL
        IRStatus nullRespPrimary = new IRStatus(primary, new TestIRConnectionBase() {
            @Override
            public IRResponse<IRScoreData[]> getPlayData(IRPlayerData player, IRChartData chart) {
                return null;
            }
        }, new IRPlayerData("p-id", "PriPlayer", ""));
        setField(main, MainController.class, "ir", new IRStatus[]{nullRespPrimary});

        RankingData nullRespRanking = new RankingData();
        nullRespRanking.load(state, song, null);
        awaitRankingNotAccessing(nullRespRanking, "null-response primary must not wedge state in ACCESS");
        check(nullRespRanking.getState() == RankingData.FAIL,
                "null-response primary must transition RankingData to FAIL, got " + nullRespRanking.getState());
    }

    private static void awaitRankingNotAccessing(RankingData ranking, String message) throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (ranking.getState() == RankingData.ACCESS && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        check(ranking.getState() != RankingData.ACCESS, message);
    }

    private static void testEventFactoryOpenIrUsesPrimaryOnly() throws Exception {
        Event openIr = EventFactory.getEvent(210);
        check(openIr != null, "EventFactory.open_ir(210) must exist");

        IRConfig primary = makeConfig(DUMMY_PRIMARY, "p-u", "p-p");
        IRConfig secondary = makeConfig(DUMMY_SECONDARY, "s-u", "s-p");

        AtomicInteger secondarySongUrlCalls = new AtomicInteger();
        AtomicInteger secondaryCourseUrlCalls = new AtomicInteger();
        IRStatus secStatus = new IRStatus(secondary, new TestIRConnectionBase() {
            @Override
            public String getSongURL(IRChartData chart) {
                secondarySongUrlCalls.incrementAndGet();
                throw new AssertionError("open_ir(210) must never call secondary getSongURL");
            }

            @Override
            public String getCourseURL(IRCourseData course) {
                secondaryCourseUrlCalls.incrementAndGet();
                throw new AssertionError("open_ir(210) must never call secondary getCourseURL");
            }
        }, new IRPlayerData("s-id", "SecPlayer", ""));

        AtomicInteger primarySongUrlCalls = new AtomicInteger();
        AtomicInteger primaryCourseUrlCalls = new AtomicInteger();
        IRStatus priStatus = new IRStatus(primary, new TestIRConnectionBase() {
            @Override
            public String getSongURL(IRChartData chart) {
                primarySongUrlCalls.incrementAndGet();
                return null; // null keeps DesktopActions.openUri uninvoked (headless safe)
            }

            @Override
            public String getCourseURL(IRCourseData course) {
                primaryCourseUrlCalls.incrementAndGet();
                return null;
            }
        }, new IRPlayerData("p-id", "PriPlayer", ""));

        PlayerConfig pc = new PlayerConfig();
        pc.setIrconfig(new IRConfig[]{primary, secondary});

        MainController main = allocate(MainController.class);
        setField(main, MainController.class, "player", pc);

        SongData song = new SongData();
        song.setSha256("b".repeat(64));
        CourseData course = new CourseData();
        course.setName("DummyCourse");
        course.setSong(new SongData[]{song});

        PlayerResource resource = allocate(PlayerResource.class);
        setField(resource, PlayerResource.class, "songdata", song);
        setField(resource, PlayerResource.class, "coursedata", course);

        MusicResult musicResult = allocate(MusicResult.class);
        setField(musicResult, MainState.class, "main", main);
        setField(musicResult, MainState.class, "resource", resource);

        CourseResult courseResult = allocate(CourseResult.class);
        setField(courseResult, MainState.class, "main", main);
        setField(courseResult, MainState.class, "resource", resource);

        // 1) Primary disabled, secondary logged in -> 0 secondary calls on both MusicResult & CourseResult
        setField(main, MainController.class, "ir", new IRStatus[]{secStatus});
        openIr.exec(musicResult);
        openIr.exec(courseResult);
        check(secondarySongUrlCalls.get() == 0 && secondaryCourseUrlCalls.get() == 0,
                "open_ir(210) must not call secondary getSongURL/getCourseURL when primary is disabled");

        // 2) Active primary present alongside secondary -> calls primary strictly, 0 secondary calls
        setField(main, MainController.class, "ir", new IRStatus[]{secStatus, priStatus});
        openIr.exec(musicResult);
        openIr.exec(courseResult);
        check(primarySongUrlCalls.get() == 1 && primaryCourseUrlCalls.get() == 1,
                "open_ir(210) must invoke active primary URL lookup once each: song="
                        + primarySongUrlCalls.get() + " course=" + primaryCourseUrlCalls.get());
        check(secondarySongUrlCalls.get() == 0 && secondaryCourseUrlCalls.get() == 0,
                "open_ir(210) must never invoke secondary when primary is active");

        // 3) state.main == null -> null-safe no-op
        MainState nullMain = new MainState(null, MainState.MainStateType.MUSICSELECT, null, null) {
            @Override public void create() {}
            @Override public void render() {}
        };
        openIr.exec(nullMain);
    }

    private static IRConfig makeConfig(String irname, String userid, String password) {
        IRConfig config = new IRConfig();
        config.setIrname(irname);
        config.setUserid(userid);
        config.setPassword(password);
        return config;
    }

    @SuppressWarnings("unchecked")
    private static <T> T readField(Object target, String fieldName) throws Exception {
        Field f = target.getClass().getDeclaredField(fieldName);
        f.setAccessible(true);
        return (T) f.get(target);
    }

    private static void setField(Object target, Class<?> owner, String fieldName, Object value) throws Exception {
        Field f = owner.getDeclaredField(fieldName);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static void restoreProperty(String key, String previous) {
        if (previous == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previous);
        }
    }

    private static void deleteTree(Path root) throws IOException {
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T allocate(Class<T> type) throws Exception {
        Field theUnsafe = Unsafe.class.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        return (T) ((Unsafe) theUnsafe.get(null)).allocateInstance(type);
    }

    private record OkResponse<T>(T getData) implements IRResponse<T> {
        @Override public boolean isSucceeded() { return true; }
        @Override public String getMessage() { return ""; }
    }
}
