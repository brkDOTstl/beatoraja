package bms.player.beatoraja.launcher;

import java.lang.reflect.Field;
import java.util.Locale;
import java.util.Map;
import java.util.ResourceBundle;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import bms.player.beatoraja.IRConfig;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.ir.IRProcessSupport;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;

/**
 * Headless JavaFX FXML regression tests for IRConfigurationView persistence:
 * 1) [disabledPrimary, loadedSecondary] preserves disabledPrimary at index 0 without silently
 *    promoting loadedSecondary;
 * 2) Explicit deletion (clearing userid) still removes a loaded IR while preserving unloaded IRs;
 * 3) Empty irname.getItems() handles null selection without null-key irmap pollution and preserves
 *    all unloaded IR entries in exact order;
 * 4) Explicit setPrimary() promotes the selected loaded IR while still preserving unloaded IRs;
 * 5) Switching between multiple loaded IRs preserves unloaded primary and edits/deletes loaded IRs cleanly.
 *
 * Never creates a Stage/window, never spawns IR workers, and never accesses live IR accounts.
 */
public final class IRConfigurationViewTest {

    private static final String DISABLED_PRIMARY = "DummyDisabledPrimaryIR";
    private static final String DISABLED_SECONDARY = "DummyDisabledSecondaryIR";
    private static final String LOADED_SECONDARY = "DummyLoadedSecondaryIR";
    private static final String LOADED_TERTIARY = "DummyLoadedTertiaryIR";

    private IRConfigurationViewTest() {
    }

    public static void main(String[] args) throws Exception {
        String prevExplicit = System.getProperty(IRProcessSupport.PLUGIN_CLASSPATH_EXPLICIT);
        String prevClasspath = System.getProperty(IRProcessSupport.PLUGIN_CLASSPATH);
        System.setProperty(IRProcessSupport.PLUGIN_CLASSPATH_EXPLICIT, "true");
        System.setProperty(IRProcessSupport.PLUGIN_CLASSPATH, "");
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        boolean started = false;
        try {
            Platform.setImplicitExit(false);
            Platform.startup(() -> {
                try {
                    verify();
                } catch (Throwable t) {
                    failure.set(t);
                } finally {
                    done.countDown();
                }
            });
            started = true;
            check(done.await(15, TimeUnit.SECONDS), "JavaFX verification timed out");
            if (failure.get() != null) {
                Throwable t = failure.get();
                if (t instanceof Exception e) throw e;
                if (t instanceof Error err) throw err;
                throw new RuntimeException(t);
            }
        } finally {
            if (started) {
                Platform.exit();
            }
            restoreProperty(IRProcessSupport.PLUGIN_CLASSPATH_EXPLICIT, prevExplicit);
            restoreProperty(IRProcessSupport.PLUGIN_CLASSPATH, prevClasspath);
        }
    }

    /** Runs on the JavaFX application thread without creating a Stage. */
    @SuppressWarnings("unchecked")
    public static void verify() throws Exception {
        FXMLLoader loader = new FXMLLoader(
                IRConfigurationView.class.getResource("IRConfigurationView.fxml"),
                ResourceBundle.getBundle("resources.UIResources", Locale.ROOT));
        loader.load();
        IRConfigurationView view = loader.getController();
        Map<String, Object> ns = loader.getNamespace();

        Button primaryButton = (Button) ns.get("primarybutton");
        ComboBox<String> irName = (ComboBox<String>) ns.get("irname");
        TextField irUserId = (TextField) ns.get("iruserid");
        PasswordField irPassword = (PasswordField) ns.get("irpassword");
        ComboBox<Integer> irSend = (ComboBox<Integer>) ns.get("irsend");
        CheckBox importRival = (CheckBox) ns.get("importrival");
        CheckBox importScore = (CheckBox) ns.get("importscore");
        CheckBox syncReviewLevel = (CheckBox) ns.get("syncReviewLevel");
        CheckBox syncFavorite = (CheckBox) ns.get("syncFavorite");

        // Case 1: [disabledPrimary, loadedSecondary] with only loadedSecondary installed
        // -> disabledPrimary stays anchored at index 0, loadedSecondary is NOT promoted
        {
            IRConfig disabledPrimary = makeIR(DISABLED_PRIMARY, "pri-user", "pri-pass",
                    IRConfig.IR_SEND_COMPLETE_SONG, true, false, true, true);
            IRConfig loadedSecondary = makeIR(LOADED_SECONDARY, "sec-user", "sec-pass",
                    IRConfig.IR_SEND_UPDATE_SCORE, false, true, false, false);
            String expectedPriCUser = readStringField(disabledPrimary, "cuserid");
            String expectedPriCPass = readStringField(disabledPrimary, "cpassword");

            PlayerConfig player = new PlayerConfig();
            player.setIrconfig(new IRConfig[]{disabledPrimary, loadedSecondary});

            irName.getItems().setAll(LOADED_SECONDARY);
            view.update(player);

            check(LOADED_SECONDARY.equals(irName.getValue()),
                    "UI should select first loaded IR for display when primary is unloaded");
            check(primaryButton.isVisible(),
                    "Set Primary button must be visible when displayed loaded IR is not primary");
            check(syncReviewLevel.isDisabled() && syncFavorite.isDisabled(),
                    "Primary-only sync checkboxes must be disabled when displayed IR is secondary");
            check("sec-user".equals(irUserId.getText()) && "sec-pass".equals(irPassword.getText()),
                    "Displayed fields must reflect loadedSecondary");
            check(Integer.valueOf(IRConfig.IR_SEND_UPDATE_SCORE).equals(irSend.getValue()),
                    "Displayed irsend must reflect loadedSecondary");

            // Edit secondary setting and commit WITHOUT calling setPrimary()
            importScore.setSelected(true);
            view.commit();

            IRConfig[] committed = player.getIrconfig();
            check(committed.length == 2, "both disabledPrimary and loadedSecondary must remain: " + committed.length);
            check(DISABLED_PRIMARY.equals(committed[0].getIrname()),
                    "disabledPrimary must stay at index 0 without promoting secondary: " + committed[0].getIrname());
            check(expectedPriCUser.equals(readStringField(committed[0], "cuserid"))
                            && expectedPriCPass.equals(readStringField(committed[0], "cpassword")),
                    "disabledPrimary ciphertext must remain untouched");
            check(committed[0].getIrsend() == IRConfig.IR_SEND_COMPLETE_SONG
                            && committed[0].isImportscore() && !committed[0].isImportrival()
                            && committed[0].isSyncReviewLevel() && committed[0].isSyncFavorite(),
                    "disabledPrimary flags must remain untouched");
            check(LOADED_SECONDARY.equals(committed[1].getIrname()) && committed[1].isImportscore(),
                    "loadedSecondary edits must commit at index 1");
        }

        // Case 2: Explicit deletion of loaded IR (clearing userid -> "") removes loaded IR
        // while preserving unloaded primary intact
        {
            IRConfig disabledPrimary = makeIR(DISABLED_PRIMARY, "pri-user", "pri-pass",
                    IRConfig.IR_SEND_ALWAYS, true, true, true, true);
            IRConfig loadedSecondary = makeIR(LOADED_SECONDARY, "sec-user", "sec-pass",
                    IRConfig.IR_SEND_ALWAYS, false, true, false, false);

            PlayerConfig player = new PlayerConfig();
            player.setIrconfig(new IRConfig[]{disabledPrimary, loadedSecondary});

            irName.getItems().setAll(LOADED_SECONDARY);
            view.update(player);
            irUserId.setText("");
            view.commit();

            IRConfig[] committed = player.getIrconfig();
            check(committed.length == 1 && DISABLED_PRIMARY.equals(committed[0].getIrname()),
                    "Clearing userid on loadedSecondary must delete it while keeping disabledPrimary");
            check("pri-user".equals(committed[0].getUserid()) && "pri-pass".equals(committed[0].getPassword()),
                    "disabledPrimary credentials must remain intact after deleting loadedSecondary");
        }

        // Case 3: Empty irname.getItems() (0 plugins loaded) with [disabledPrimary, disabledSecondary]
        // -> zero null-key pollution in irmap and both unloaded entries preserved in exact order
        {
            IRConfig disabledPrimary = makeIR(DISABLED_PRIMARY, "p1", "pw1",
                    IRConfig.IR_SEND_COMPLETE_SONG, true, false, true, false);
            IRConfig disabledSecondary = makeIR(DISABLED_SECONDARY, "p2", "pw2",
                    IRConfig.IR_SEND_UPDATE_SCORE, false, true, false, true);

            PlayerConfig player = new PlayerConfig();
            player.setIrconfig(new IRConfig[]{disabledPrimary, disabledSecondary});

            irName.getItems().clear();
            view.update(player);

            check(irName.getValue() == null, "empty loaded list must select null");
            check(!primaryButton.isVisible(), "Set Primary must be hidden when no IR is selected");
            check(syncReviewLevel.isDisabled() && syncFavorite.isDisabled(),
                    "Primary sync checkboxes must be disabled when no IR is selected");
            check("".equals(irUserId.getText()) && "".equals(irPassword.getText()),
                    "Text fields must clear when no IR is selected");

            Map<String, IRConfig> irmap = readIrMap(view);
            check(!irmap.containsKey(null) && !irmap.containsKey(""),
                    "irmap must never be polluted with null or blank keys: " + irmap.keySet());

            view.commit();
            IRConfig[] committed = player.getIrconfig();
            check(committed.length == 2
                            && DISABLED_PRIMARY.equals(committed[0].getIrname())
                            && DISABLED_SECONDARY.equals(committed[1].getIrname()),
                    "commit() with 0 loaded plugins must preserve both unloaded IRs in exact order");
            check("p1".equals(committed[0].getUserid()) && "p2".equals(committed[1].getUserid()),
                    "unloaded credentials must survive commit() with 0 loaded plugins");
        }

        // Case 4: Explicit setPrimary() promotes selected loaded IR to index 0 while preserving unloaded IR at index 1
        {
            IRConfig disabledPrimary = makeIR(DISABLED_PRIMARY, "pri-user", "pri-pass",
                    IRConfig.IR_SEND_COMPLETE_SONG, true, false, true, true);
            IRConfig loadedSecondary = makeIR(LOADED_SECONDARY, "sec-user", "sec-pass",
                    IRConfig.IR_SEND_ALWAYS, false, true, false, false);

            PlayerConfig player = new PlayerConfig();
            player.setIrconfig(new IRConfig[]{disabledPrimary, loadedSecondary});

            irName.getItems().setAll(LOADED_SECONDARY);
            view.update(player);
            view.setPrimary();

            check(!primaryButton.isVisible(), "Set Primary button must hide after explicit promotion");
            check(!syncReviewLevel.isDisabled() && !syncFavorite.isDisabled(),
                    "Primary sync checkboxes must enable after explicit setPrimary()");
            syncReviewLevel.setSelected(true);
            syncFavorite.setSelected(true);
            view.commit();

            IRConfig[] committed = player.getIrconfig();
            check(committed.length == 2, "both entries must remain after explicit setPrimary()");
            check(LOADED_SECONDARY.equals(committed[0].getIrname())
                            && committed[0].isSyncReviewLevel() && committed[0].isSyncFavorite(),
                    "explicit setPrimary() must move loadedSecondary to index 0 with updated primary sync flags");
            check(DISABLED_PRIMARY.equals(committed[1].getIrname())
                            && "pri-user".equals(committed[1].getUserid()),
                    "former disabledPrimary must still be preserved at index 1");
        }

        // Case 5: Multiple loaded IRs alongside unloaded primary -> switching between loaded IRs,
        // deleting one and editing the other keeps unloaded primary at index 0
        {
            IRConfig disabledPrimary = makeIR(DISABLED_PRIMARY, "pri-u", "pri-p",
                    IRConfig.IR_SEND_ALWAYS, true, true, true, true);
            IRConfig loadedSec = makeIR(LOADED_SECONDARY, "sec-u", "sec-p",
                    IRConfig.IR_SEND_ALWAYS, false, true, false, false);
            IRConfig loadedTer = makeIR(LOADED_TERTIARY, "ter-u", "ter-p",
                    IRConfig.IR_SEND_ALWAYS, false, false, false, false);

            PlayerConfig player = new PlayerConfig();
            player.setIrconfig(new IRConfig[]{disabledPrimary, loadedSec, loadedTer});

            irName.getItems().setAll(LOADED_SECONDARY, LOADED_TERTIARY);
            view.update(player);
            // Delete loadedSec by clearing userid, then switch to loadedTer and update importRival
            irUserId.setText("");
            irName.setValue(LOADED_TERTIARY);
            view.updateIRConnection();
            importRival.setSelected(true);
            view.commit();

            IRConfig[] committed = player.getIrconfig();
            check(committed.length == 2
                            && DISABLED_PRIMARY.equals(committed[0].getIrname())
                            && LOADED_TERTIARY.equals(committed[1].getIrname())
                            && committed[1].isImportrival(),
                    "switching loaded IRs must delete cleared loadedSec, save loadedTer edits, and keep disabledPrimary at 0");
        }

        System.out.println("IRConfigurationViewTest passed "
                + "(preserve unloaded primary, explicit loaded deletion, empty loaded list, explicit setPrimary, multi-IR switch)");
    }

    private static IRConfig makeIR(String name, String userid, String password, int irsend,
            boolean importScore, boolean importRival, boolean syncReview, boolean syncFavorite) {
        IRConfig cfg = new IRConfig();
        cfg.setIrname(name);
        cfg.setUserid(userid);
        cfg.setPassword(password);
        cfg.setIrsend(irsend);
        cfg.setImportscore(importScore);
        cfg.setImportrival(importRival);
        cfg.setSyncReviewLevel(syncReview);
        cfg.setSyncFavorite(syncFavorite);
        check(cfg.validate(), "fixture IRConfig must validate: " + name);
        return cfg;
    }

    private static String readStringField(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return (String) f.get(target);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, IRConfig> readIrMap(IRConfigurationView view) throws Exception {
        Field f = IRConfigurationView.class.getDeclaredField("irmap");
        f.setAccessible(true);
        return (Map<String, IRConfig>) f.get(view);
    }

    private static void restoreProperty(String key, String previous) {
        if (previous == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previous);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
