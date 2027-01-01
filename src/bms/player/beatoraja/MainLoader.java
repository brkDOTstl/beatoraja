package bms.player.beatoraja;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ResourceBundle;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.badlogic.gdx.Graphics;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.Scene;
import javafx.scene.layout.VBox;

import bms.player.beatoraja.ir.IRConnection;
import bms.player.beatoraja.ir.IRConnectionManager;
import bms.player.beatoraja.ir.IRResponse;
import bms.player.beatoraja.ir.IRVersionInfo;
import bms.player.beatoraja.launcher.PlayConfigurationView;

/**
 * 起動用クラス（JavaFX 配置 UI 兼容入口，游戏直启逻辑委托给无 JavaFX 依赖的 {@link GameLauncher}）。
 *
 * @author exch
 */
public class MainLoader extends Application {

	static final String VSYNC_FOREGROUND_CAP_PROPERTY = GameLauncher.VSYNC_FOREGROUND_CAP_PROPERTY;
	/** ランチャーで中断した楽曲更新をゲームで続ける引数。後ろに SongUpdateTask の rebuildTime が付く。 / Continues an update the launcher stopped; followed by its rebuildTime. */
	public static final String CONTINUE_SONG_UPDATE = GameLauncher.CONTINUE_SONG_UPDATE;

	private static VersionChecker version;

	private final GameLauncher.SongDatabaseAccessorProvider songDatabaseAccessorProvider = new GameLauncher.SongDatabaseAccessorProvider();

	public static void main(String[] args) {
		if (!GameLauncher.launchFromEntry(args)) {
			launchConfigUi(args);
		}
	}

	static void launchConfigUi(String[] args) {
		Application.launch(MainLoader.class, args);
	}

	public static void play(Path f, BMSPlayerMode auto, boolean forceExit, Config config, PlayerConfig player, boolean songUpdated) {
		GameLauncher.play(f, auto, forceExit, config, player, songUpdated);
	}

	static int effectiveForegroundFps(boolean vsync, int maxFramePerSecond, int refreshHz) {
		return GameLauncher.effectiveForegroundFps(vsync, maxFramePerSecond, refreshHz);
	}

	static void applyRuntimeVsyncForegroundFps(Config config) {
		GameLauncher.applyRuntimeVsyncForegroundFps(config);
	}

	static Lwjgl3ApplicationConfiguration createApplicationConfiguration(Config config) {
		return GameLauncher.createApplicationConfiguration(config);
	}

	static Lwjgl3ApplicationConfiguration createApplicationConfiguration(Config config, int knownRefreshHz) {
		return GameLauncher.createApplicationConfiguration(config, knownRefreshHz);
	}

	static Graphics.DisplayMode selectDisplayMode(Graphics.DisplayMode[] modes, int width, int height) {
		return GameLauncher.selectDisplayMode(modes, width, height);
	}

	public static Graphics.DisplayMode[] getAvailableDisplayMode() {
		return GameLauncher.getAvailableDisplayMode();
	}

	public static Graphics.DisplayMode getDesktopDisplayMode() {
		return GameLauncher.getDesktopDisplayMode();
	}

	public static synchronized DesktopLauncher.ScreenInfo getLauncherScreenInfo() {
		return GameLauncher.getLauncherScreenInfo();
	}

	public static VersionChecker getVersionChecker() {
		if (version == null) {
			version = new CompositeVersionChecker();
		}
		return version;
	}

	public static void setVersionChecker(VersionChecker version) {
		if (version != null) {
			MainLoader.version = version;
		}
	}

	public static Path getBMSPath() {
		return GameLauncher.getBMSPath();
	}

	public static void putIllegalSong(String hash) {
		GameLauncher.putIllegalSong(hash);
	}

	public static String[] getIllegalSongs() {
		return GameLauncher.getIllegalSongs();
	}

	public static int getIllegalSongCount() {
		return GameLauncher.getIllegalSongCount();
	}

	@Override
	public void start(javafx.stage.Stage primaryStage) throws Exception {
		Config config = Config.read();

		try {
			ResourceBundle bundle = ResourceBundle.getBundle("resources.UIResources");
			FXMLLoader loader = new FXMLLoader(
					MainLoader.class.getResource("/bms/player/beatoraja/launcher/PlayConfigurationView.fxml"), bundle);
			VBox stackPane = (VBox) loader.load();
			PlayConfigurationView bmsinfo = (PlayConfigurationView) loader.getController();
			bmsinfo.setBMSInformationLoader(this);
			bmsinfo.setSongDatabaseAccessorResolver(songDatabaseAccessorProvider::get);
			bmsinfo.update(config);
			Scene scene = new Scene(stackPane, stackPane.getPrefWidth(), stackPane.getPrefHeight());
			primaryStage.setScene(scene);
			primaryStage.setTitle(MainController.getDisplayVersion() + " configuration");
			primaryStage.setOnCloseRequest((event) -> {
				if (!bmsinfo.requestExit()) {
					event.consume();
				}
			});
			primaryStage.show();
		} catch (IOException e) {
			Logger.getGlobal().severe(e.getMessage());
			e.printStackTrace();
		}
	}

	@Override
	public void stop() throws Exception {
		try {
			songDatabaseAccessorProvider.close();
		} finally {
			super.stop();
		}
	}

	public interface VersionChecker {
		public String getMessage();
		public String getDownloadURL();
	}

	private static class CompositeVersionChecker implements VersionChecker {

		private String dlurl;
		private String message;

		public String getMessage() {
			if(message == null) {
				getInformation();
			}
			return message;
		}

		public String getDownloadURL() {
			if(message == null) {
				getInformation();
			}
			return dlurl;
		}

		private void getInformation() {
			VersionChecker github = new GithubVersionChecker();
			message = github.getMessage();
			dlurl = github.getDownloadURL();

			IRVersionInfo irVersion = getIRVersionInfo();
			if(irVersion != null) {
				message = getIRVersionMessage(irVersion);
				dlurl = irVersion.downloadURL;
			}
		}

		private IRVersionInfo getIRVersionInfo() {
			Config config = Config.read();
			PlayerConfig player = PlayerConfig.readPlayerConfig(config.getPlayerpath(), config.getPlayername());
			for(IRConfig irconfig : player.getIrconfig()) {
				if(irconfig == null || irconfig.getIrname() == null || irconfig.getIrname().length() == 0) {
					continue;
				}
				IRConnection ir = IRConnectionManager.getIRConnection(irconfig.getIrname());
				if(ir == null) {
					continue;
				}
				try {
					IRResponse<IRVersionInfo> response = ir.getVersionInfo(MainController.getVersion());
					if(response.isSucceeded() && response.getData() != null) {
						return response.getData();
					}
					if(response.getMessage() != null && response.getMessage().length() > 0
							&& !"Not supported".equals(response.getMessage())) {
						Logger.getGlobal().warning("IR version取得失敗 - " + irconfig.getIrname() + " : "
								+ response.getMessage());
					}
				} finally {
					IRConnectionManager.close(ir);
				}
			}
			return null;
		}

		private String getIRVersionMessage(IRVersionInfo version) {
			if(version.message != null && version.message.length() > 0) {
				return version.message;
			}
			if(version.version != null && version.version.length() > 0
					&& !MainController.getVersion().contains(version.version)) {
				return String.format("最新版[%s]を利用可能です。", version.version);
			}
			return "最新版を利用中です";
		}
	}

	private static class GithubVersionChecker implements VersionChecker {
		private static final Pattern RELEASE_NAME = Pattern.compile("\\\"name\\\"\\s*:\\s*\\\"((?:\\\\\\\\.|[^\\\"\\\\\\\\])*)\\\"");

		private String dlurl;
		private String message;

		public String getMessage() {
			if(message == null) {
				getInformation();
			}
			return message;
		}

		public String getDownloadURL() {
			if(message == null) {
				getInformation();
			}
			return dlurl;
		}

		private void getInformation() {
			try {
				URL url = new URL("https://api.github.com/repos/exch-bms2/beatoraja/releases/latest");
				URLConnection connection = url.openConnection();
				connection.setConnectTimeout(5000);
				connection.setReadTimeout(5000);
				connection.setRequestProperty("Accept", "application/vnd.github+json");
				connection.setRequestProperty("User-Agent", "beatoraja-version-checker");
				final String name = getReleaseName(connection);
				if (MainController.getVersion().contains(name)) {
					message = "最新版を利用中です";
				} else {
					message = String.format("最新版[%s]を利用可能です。", name);
					dlurl = "https://mocha-repository.info/download/beatoraja" + name + ".zip";
				}
			} catch (Exception | LinkageError e) {
				Logger.getGlobal().warning("最新版URL取得時例外:" + e.getMessage());
				message = "バージョン情報を取得できませんでした";
			}
		}

		private String getReleaseName(URLConnection connection) throws IOException {
			StringBuilder response = new StringBuilder();
			try (Reader reader = new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
				char[] buffer = new char[4096];
				for (int length; (length = reader.read(buffer)) >= 0;) {
					response.append(buffer, 0, length);
				}
			}

			Matcher matcher = RELEASE_NAME.matcher(response);
			if (!matcher.find()) {
				throw new IOException("GitHub release response does not contain a name");
			}
			return matcher.group(1).replace("\\\\\"", "\"").replace("\\\\\\\\", "\\");
		}
	}

}
