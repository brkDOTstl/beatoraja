package bms.player.beatoraja.launcher;

import bms.player.beatoraja.Config;
import bms.player.beatoraja.IRConfig;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.input.controller.ControllerBackend;
import bms.player.beatoraja.song.SongUpdateTask;
import java.net.URL;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import javafx.event.ActionEvent;
import javafx.fxml.FXMLLoader;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ListView;
import javafx.scene.control.PasswordField;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

/** Real FXML injection and per-mode commits, run on the launcher smoke test's JavaFX thread. */
public final class PlayConfigurationViewTest {
    public static void verify() throws Exception {
        for (Locale locale : new Locale[]{Locale.ROOT, Locale.JAPAN}) {
            var view = new PlayConfigurationView() {
                @Override public void initialize(URL location, ResourceBundle resources) {
                    // This fixture only edits play settings, without loading players or checking versions online.
                }
            };
            var loader = new FXMLLoader(PlayConfigurationView.class.getResource("PlayConfigurationView.fxml"),
                    ResourceBundle.getBundle("resources.UIResources", locale));
            loader.setControllerFactory(type -> {
                if (type == PlayConfigurationView.class) return view;
                try { return type.getDeclaredConstructor().newInstance(); }
                catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
            });
            loader.load();
            if (!(loader.getNamespace().get("discordWebhookController") instanceof DiscordConfigurationView))
                throw new AssertionError("Discord Webhook settings missing from launcher");
            var external = (TabPane) loader.getNamespace().get("externalToolsTabs");
            if (!external.getTabs().stream().map(Tab::getText).toList().equals(List.of("OBS", "Discord", "Stream",
                    ResourceBundle.getBundle("resources.UIResources", locale).getString("SONG_DOWNLOADER"))))
                throw new AssertionError("External tools must be grouped in their own tabs");
            verifyDiscordWebhookSettings(locale);
            verifySongUpdatePanel(loader);
            verifyDownloaderSelection(view, loader, locale);
            verifyReviewSyncSettings(locale);
            var player = new PlayerConfig();
            var field = PlayConfigurationView.class.getDeclaredField("player");
            field.setAccessible(true); field.set(view, player);
            verifyControllerBackendSwitch(view, loader, player);
            verifySecondaryScoring(view, loader, player, locale);
            var option = (CheckBox) loader.getNamespace().get("analogScratchHispeed");
            if (option == null || option.getText().contains("%") || option.getTooltip().getText().isBlank())
                throw new AssertionError("Localized checkbox and tooltip missing: " + locale);
            @SuppressWarnings("unchecked")
            var modes = (ComboBox<Object>) loader.getNamespace().get("playconfig");
            Object[] values = Class.forName(PlayConfigurationView.class.getName() + "$PlayMode").getEnumConstants();
            modes.getItems().setAll(values);
            Object seven = null, fourteen = null;
            for (Object value : values) {
                if (((Enum<?>) value).name().equals("BEAT_7K")) seven = value;
                if (((Enum<?>) value).name().equals("BEAT_14K")) fourteen = value;
            }
            if (seven == null || fourteen == null) throw new AssertionError("Missing play modes");
            modes.setValue(seven);
            modes.fireEvent(new ActionEvent());
            if (option.isSelected()) throw new AssertionError("Default must retain cover controls");
            option.setSelected(true); modes.setValue(fourteen);
            modes.fireEvent(new ActionEvent());
            if (!player.getMode7().getPlayconfig().isAnalogScratchHispeed() || option.isSelected())
                throw new AssertionError("Mode change must save 7K and restore the 14K setting");
            modes.setValue(seven);
            modes.fireEvent(new ActionEvent());
            if (!option.isSelected()) throw new AssertionError("Saved selection was not restored");
            option.setSelected(false); view.updatePlayConfig();
            if (player.getMode7().getPlayconfig().isAnalogScratchHispeed())
                throw new AssertionError("Explicitly selecting existing cover controls must persist");
        }
        System.out.println("PlayConfigurationViewTest passed (real FXML, English/Japanese, mode-specific checkbox save/restore)");
    }

    /** Song loading reports inside the window, which stays usable, and unfinished updates go to the game. */
    private static void verifySongUpdatePanel(FXMLLoader loader) {
        var panel = (javafx.scene.layout.HBox) loader.getNamespace().get("songUpdatePanel");
        if (panel == null || panel.isVisible() || panel.isManaged()
                || !(loader.getNamespace().get("songUpdateProgress") instanceof javafx.scene.control.ProgressBar)
                || !(loader.getNamespace().get("songUpdateStatus") instanceof Label)
                || ((javafx.scene.control.Button) loader.getNamespace().get("songUpdateCancel")).getText().contains("%"))
            throw new AssertionError("Song update panel must exist, localized and hidden while idle");
        var diff = new SongUpdateTask("songs", new String[]{"songs"}, SongUpdateTask.DIFFERENTIAL, () -> false);
        var rebuild = new SongUpdateTask(null, new String[]{"songs"}, 1234, () -> false);
        if (PlayConfigurationView.songUpdateText(diff).isBlank()) throw new AssertionError("Progress text");
        if (!List.of(PlayConfigurationView.gameArguments(false, List.of())).equals(List.of("-s"))
                || !List.of(PlayConfigurationView.gameArguments(true, List.of())).equals(List.of("-s", "--song-updated"))
                || !List.of(PlayConfigurationView.gameArguments(false, List.of(diff)))
                        .equals(List.of("-s", "--song-updated", "--continue-song-update=0"))
                || !List.of(PlayConfigurationView.gameArguments(false, List.of(diff, rebuild)))
                        .equals(List.of("-s", "--song-updated", "--continue-song-update=1234")))
            throw new AssertionError("Unfinished song updates must be passed to the game");
    }

    private static void verifySecondaryScoring(PlayConfigurationView view, FXMLLoader loader,
                                               PlayerConfig player, Locale locale) {
        var lr2Mode = (CheckBox) loader.getNamespace().get("lr2Mode");
        var syncScoring = (CheckBox) loader.getNamespace().get("syncScoring");
        var section = (VBox) loader.getNamespace().get("scoringSwitches");
        var tabContent = (VBox) section.getParent();
        var mode = (ComboBox<?>) loader.getNamespace().get("playconfig");
        var bundle = loader.getResources();
        if (lr2Mode == null || syncScoring == null
                || tabContent.getChildren().indexOf(section) >= tabContent.getChildren().indexOf(mode.getParent())
                || !lr2Mode.getText().equals(bundle.getString("SCORING_LR2_MODE"))
                || !syncScoring.getText().equals(bundle.getString("SCORING_SYNC"))
                || loader.getNamespace().get("primaryScoringRule") != null
                || loader.getNamespace().get("secondaryScoringRules") != null)
            throw new AssertionError("Global 2-switch scoring controls missing or legacy controls still present: " + locale);
        view.updateScoringSwitches(player);
        if (lr2Mode.isSelected() || syncScoring.isSelected())
            throw new AssertionError("Both global scoring switches default to off");
        lr2Mode.setSelected(true);
        syncScoring.setSelected(true);
        view.commitScoringSwitches(player);
        if (!player.isLr2Mode() || !player.isSyncScoring()
                || player.getPrimaryScoringRule(bms.model.Mode.BEAT_7K) != bms.player.beatoraja.play.SecondaryScoringRule.LR2
                || player.getPrimaryScoringRule(bms.model.Mode.BEAT_14K) != bms.player.beatoraja.play.SecondaryScoringRule.LR2)
            throw new AssertionError("Global switches must persist and apply across all modes");
        view.updateScoringSwitches(new PlayerConfig());
        if (lr2Mode.isSelected() || syncScoring.isSelected())
            throw new AssertionError("Switching profiles must not inherit previous switches");
        view.updateScoringSwitches(player);
        if (!lr2Mode.isSelected() || !syncScoring.isSelected())
            throw new AssertionError("Restore the player's global scoring switches");
        lr2Mode.setSelected(false);
        syncScoring.setSelected(false);
        view.commitScoringSwitches(player);
        if (player.isLr2Mode() || player.isSyncScoring())
            throw new AssertionError("Unchecking turns off both global scoring switches");
        player.setSecondaryScoringRuleIds(new String[]{"lr2", "pulsus", "raindrop", "bemuse", "angolmois"});
        if (!List.of(player.getSecondaryScoringRuleIds()).equals(List.of("lr2")))
            throw new AssertionError("Legacy IDs of removed rules are dropped from additional scoring");
    }

    private static void verifyControllerBackendSwitch(PlayConfigurationView view, FXMLLoader loader,
                                                      PlayerConfig player) throws Exception {
        var config = new Config();
        var field = PlayConfigurationView.class.getDeclaredField("config");
        field.setAccessible(true);
        field.set(view, config);
        var input = (InputConfigurationView) loader.getNamespace().get("inputController");
        input.update(player);
        var original = player.getMode7().getController();
        @SuppressWarnings("unchecked")
        var backend = (ComboBox<ControllerBackend>) loader.getNamespace().get("controllerBackend");
        backend.getItems().setAll(ControllerBackend.values());
        backend.setValue(ControllerBackend.SDL_ASYNC);
        backend.fireEvent(new ActionEvent());
        var sdl = player.getMode7().getController();
        if (config.getControllerBackend() != ControllerBackend.SDL_ASYNC || sdl == original)
            throw new AssertionError("Selecting SDL_ASYNC must switch the active binding bank");
        backend.setValue(ControllerBackend.SDL);
        backend.fireEvent(new ActionEvent());
        if (player.getMode7().getController() != sdl)
            throw new AssertionError("SDL and SDL_ASYNC must share their binding bank");
        backend.setValue(ControllerBackend.JINPUT);
        backend.fireEvent(new ActionEvent());
        if (player.getMode7().getController() != original)
            throw new AssertionError("Switching back must restore the original binding bank");
    }

    private static void verifyReviewSyncSettings(Locale locale) throws Exception {
        var loader = new FXMLLoader(IRConfigurationView.class.getResource("IRConfigurationView.fxml"),
                ResourceBundle.getBundle("resources.UIResources", locale));
        loader.load();
        IRConfigurationView view = loader.getController();
        var sync = (CheckBox) loader.getNamespace().get("syncReviewLevel");
        @SuppressWarnings("unchecked")
        var names = (ComboBox<String>) loader.getNamespace().get("irname");
        names.getItems().setAll("review-test-primary", "review-test-secondary");
        var player = new PlayerConfig();
        var primary = reviewAccount("review-test-primary");
        var secondary = reviewAccount("review-test-secondary");
        player.setIrconfig(new IRConfig[]{primary, secondary});
        view.update(player);
        if (sync.isSelected() || sync.isDisable() || sync.getText().contains("%"))
            throw new AssertionError("Primary review sync must be localized and opt-in");
        sync.setSelected(true);
        names.setValue(secondary.getIrname());
        view.updateIRConnection();
        if (!sync.isDisable() || sync.isSelected())
            throw new AssertionError("Review sync cannot be enabled on a secondary connection");
        view.commit();
        if (!player.getIrconfig()[0].isSyncReviewLevel() || player.getIrconfig()[1].isSyncReviewLevel())
            throw new AssertionError("Review sync is stored on the selected Primary connection");

        var other = new PlayerConfig();
        other.setIrconfig(new IRConfig[]{reviewAccount(secondary.getIrname())});
        view.update(other);
        names.setValue(primary.getIrname());
        view.updateIRConnection();
        if (sync.isSelected()) throw new AssertionError("Review opt-in cannot carry over from another player");
    }

    private static IRConfig reviewAccount(String name) {
        var config = new IRConfig();
        config.setIrname(name);
        config.setUserid("fixture");
        return config;
    }

    /** The downloader choice keeps a configured but missing downloader visible instead of silently dropping it. */
    private static void verifyDownloaderSelection(PlayConfigurationView view, FXMLLoader loader, Locale locale) {
        @SuppressWarnings("unchecked")
        var downloader = (ComboBox<String>) loader.getNamespace().get("downloader");
        if (downloader == null || ResourceBundle.getBundle("resources.UIResources", locale).getString("SONG_DOWNLOADER").isBlank())
            throw new AssertionError("Downloader selection missing: " + locale);
        var config = new Config();
        config.setDownloader("missing-downloader");
        view.updateDownloaders(config);
        if (!downloader.getItems().get(0).isEmpty() || !"missing-downloader".equals(downloader.getValue())
                || !downloader.getConverter().toString("missing-downloader").contains("not found")
                || !downloader.getConverter().toString("").equals("-"))
            throw new AssertionError("Downloader selection did not keep the configured id: " + locale);
        var open = (javafx.scene.control.Button) loader.getNamespace().get("openDownloader");
        if (open == null || open.getText().isBlank() || open.getText().contains("%"))
            throw new AssertionError("Localized downloader open button missing: " + locale);
        // Tab content is attached to the scene graph lazily, so compare with each tab's own content.
        var external = (TabPane) loader.getNamespace().get("externalToolsTabs");
        var tab = external.getTabs().get(external.getTabs().size() - 1);
        if (downloader.getParent() != tab.getContent() || open.getParent() != tab.getContent())
            throw new AssertionError("Downloader settings belong to the external tools tab: " + locale);
        if (!open.isDisable()) throw new AssertionError("A missing downloader has no screen to open: " + locale);
        config.setDownloader("");
        view.updateDownloaders(config);
        if (!"".equals(downloader.getValue())) throw new AssertionError("Empty downloader must select none: " + locale);
        if (!open.isDisable()) throw new AssertionError("No downloader selected, nothing to open: " + locale);
    }

    private static void verifyDiscordWebhookSettings(Locale locale) throws Exception {
        var loader = new FXMLLoader(DiscordConfigurationView.class.getResource("DiscordConfigurationView.fxml"),
                ResourceBundle.getBundle("resources.UIResources", locale));
        loader.load();
        DiscordConfigurationView view = loader.getController();
        var config = new Config();
        view.update(config);
        var fields = loader.getNamespace();
        var richPresence = (CheckBox) fields.get("richPresence");
        richPresence.setSelected(!config.isUseDiscordRPC());
        boolean expectedRichPresence = richPresence.isSelected();
        var mode = (ComboBox<?>) fields.get("mode");
        var url = (PasswordField) fields.get("url");
        var destinations = (ListView<?>) fields.get("destinations");
        if (mode.getSelectionModel().getSelectedIndex() != 0 || mode.getItems().size() != 3)
            throw new AssertionError("Discord Webhook is opt-in and has three post formats");
        mode.getSelectionModel().select(2);
        ((TextField) fields.get("name")).setText("リザルト");
        url.setText("https://discord.com/api/webhooks/123/token");
        url.fireEvent(new ActionEvent());
        url.setText("https://discord.com/api/webhooks/456/token");
        view.commit(config);
        config.validate();
        view.update(config);
        if (mode.getSelectionModel().getSelectedIndex() != 2 || destinations.getItems().size() != 2
                || !config.getWebhookName().equals("リザルト") || !url.getText().isEmpty()
                || config.isUseDiscordRPC() != expectedRichPresence || richPresence.isSelected() != expectedRichPresence)
            throw new AssertionError("Discord Webhook settings did not round-trip: " + locale);
    }
}
