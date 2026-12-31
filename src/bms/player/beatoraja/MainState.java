package bms.player.beatoraja;

import bms.player.beatoraja.SkinConfig.Offset;
import bms.player.beatoraja.skin.*;
import bms.player.beatoraja.skin.SkinObject.SkinOffset;
import bms.player.beatoraja.skin.property.EventFactory.EventType;

import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.utils.IntMap;

import static bms.player.beatoraja.skin.SkinProperty.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;

/**
 * プレイヤー内の各状態の抽象クラス
 *
 * @author exch
 */
public abstract class MainState {
	
	public final MainController main;
	
	public final MainStateType type;

	/**
	 * スキン
	 */
	private Skin skin;

	private Stage stage;
	private boolean lastMenuSkinPersistFailed;
	private long lastMenuSkinLoadMs;
	private long lastMenuSkinReplaceMs;
	private long lastMenuSkinPersistMs;
	
	public final TimerManager timer;
	
	public final PlayerResource resource;

	private final ScoreDataProperty score = new ScoreDataProperty();

	public MainState(MainController main, MainStateType type) {
		this(main, type, main.getTimer(), main.getPlayerResource());
	}

	/**
	 * タイマーと PlayerResource を指定して作る。スキンプレビューのデモ画面が、本体と共有しない
	 * タイマー(Timer=0 から開始)と PlayerResource を使うためのもの。
	 */
	protected MainState(MainController main, MainStateType type, TimerManager timer, PlayerResource resource) {
		this.main = main;
		this.type = type;
		this.timer = timer;
		this.resource = resource;
	}

	public abstract void create();

	public void prepare() {

	}

	public void shutdown() {

	}

	public abstract void render();

	public void input() {

	}

	public void pause() {

	}

	public void resume() {

	}

	public void resize(int width, int height) {
		updateStageViewport(width, height);
	}

	public final void updateStageViewport(int width, int height) {
		if (stage == null || width <= 0 || height <= 0) return;
		var viewport = stage.getViewport();
		if (viewport.getScreenWidth() != width || viewport.getScreenHeight() != height)
			viewport.update(width, height, true);
	}

	public void dispose() {
		Optional.ofNullable(skin).ifPresent(skin -> skin.dispose());
		skin = null;
		Optional.ofNullable(stage).ifPresent(skin -> skin.dispose());
		stage = null;
	}

	/**
	 * 現在開いているパネル(LR2スキンの panel 番号)。0 は通常画面。パネルを持たない画面は常に0
	 */
	public int getPanelState() {
		return 0;
	}

	/**
	 * スキン上のどのクリック対象にも当たらなかったマウスクリック
	 */
	public void mousePressedOutside(int button, int x, int y) {
	}

	public void executeEvent(int id) {
		executeEvent(id, 0, 0);
	}

	public void executeEvent(int id, int arg) {
		executeEvent(id, arg, 0);
	}

	public void executeEvent(int id, int arg1, int arg2) {
		if (SkinPropertyMapper.isCustomEventId(id)) {
			skin.executeCustomEvent(this, id, arg1, arg2);
		}
	}

	public void executeEvent(EventType e) {
		executeEvent(e, 0, 0);
	}

	public void executeEvent(EventType e, int arg) {
		executeEvent(e, arg, 0);
	}

	public void executeEvent(EventType e, int arg1, int arg2) {
		e.event.exec(this, arg1, arg2);
	}
	
	public ScoreDataProperty getScoreDataProperty() {
		return score;
	}

	public final Skin getSkin() {
		return skin;
	}

	public final void setSkin(Skin skin) {
		if (this.skin != null) {
			this.skin.dispose();
		}
		this.skin = skin;
		applySkinOffsets(skin);
	}

	private void applySkinOffsets(Skin skin) {
		if (skin != null) {
			for (IntMap.Entry<Offset> e : skin.getOffset().entries()) {
				SkinOffset offset = resolveOffsetValue(e.key);
				if(offset == null || e.value == null) {
					continue;
				}
				offset.x = e.value.x;
				offset.y = e.value.y;
				offset.w = e.value.w;
				offset.h = e.value.h;
				offset.r = e.value.r;
				offset.a = e.value.a;
			}
		}
	}

	/** Prepare with the new skin visible to properties, but keep the old skin alive until success. */
	protected final boolean tryReplaceSkin(Skin candidate) {
		Skin previous = skin;
		var offsets = new IntMap<float[]>();
		try {
			for (var entry : previous.getOffset().entries()) snapshotOffset(offsets, entry.key);
			for (var entry : candidate.getOffset().entries()) snapshotOffset(offsets, entry.key);
			for (var entry : offsets.entries()) {
				if (!candidate.getOffset().containsKey(entry.key))
					restoreOffset(main.getOffset(entry.key), new float[6]);
			}
			skin = candidate;
			applySkinOffsets(candidate);
			candidate.prepare(this);
		} catch (RuntimeException | LinkageError failure) {
			skin = previous;
			for (var entry : offsets.entries()) restoreOffset(main.getOffset(entry.key), entry.value);
			disposePreviewSkin(candidate);
			java.util.logging.Logger.getGlobal().log(java.util.logging.Level.WARNING, "Practice skin preview preparation failed", failure);
			return false;
		}
		disposePreviewSkin(previous);
		return true;
	}

	private void snapshotOffset(IntMap<float[]> snapshot, int id) {
		var offset = main.getOffset(id);
		if (offset != null && !snapshot.containsKey(id))
			snapshot.put(id, new float[]{offset.x, offset.y, offset.w, offset.h, offset.r, offset.a});
	}

	private static void restoreOffset(SkinOffset offset, float[] values) {
		offset.x = values[0]; offset.y = values[1]; offset.w = values[2];
		offset.h = values[3]; offset.r = values[4]; offset.a = values[5];
	}

	private static void disposePreviewSkin(Skin skin) {
		try {
			skin.dispose();
		} catch (RuntimeException | LinkageError failure) {
			java.util.logging.Logger.getGlobal().log(java.util.logging.Level.WARNING, "Practice skin preview disposal failed", failure);
		}
	}

	public final void loadSkin(SkinType skinType) {
		setSkin(SkinLoader.load(this, skinType));
	}

	// ---- In-game menu skin switching (ESC -> 皮肤设置) ------------------------------------------------

	/** Skin type of this screen that the in-game menu may switch, or {@code null} if not supported. */
	public SkinType getActiveSkinType() {
		return null;
	}

	/** Play side whose skin config {@link #getActiveSkinType()} uses. */
	public PlaySide getActiveSkinPlaySide() {
		return PlaySide.P1;
	}

	/** Whether the in-game menu may switch/reconfigure this screen's skin right now. */
	public boolean canSwitchSkinFromMenu() {
		return getActiveSkinType() != null && getSkin() != null && !getSkin().isTextInputActive();
	}

	/** Installed skins compatible with {@link #getActiveSkinType()} (native {@link SkinCatalog}). */
	public List<SkinHeader> menuSkinChoices() {
		if (!canSwitchSkinFromMenu() || resource == null || resource.getConfig() == null) {
			return List.of();
		}
		return SkinCatalog.discover(resource.getConfig(), java.nio.file.Path.of(resource.getConfig().getSkinpath()),
				getActiveSkinType());
	}

	/**
	 * Live skin replacement requested by the in-game menu on a non-play screen.
	 *
	 * @param target {@code null} to reload the current skin with {@code draft}; otherwise the skin to switch to
	 *               (its own saved settings are used, {@code draft} is ignored)
	 * @param draft  options/files/offsets for the current skin (only when {@code target} is {@code null})
	 * @return {@code true} if the new skin is active; on failure the previous skin and offsets are kept
	 */
	public boolean applyInGameMenuSkinChange(SkinHeader target, SkinConfig.Property draft) {
		final boolean replaced = applyInGameMenuSkinChange(target, draft,
				(type, candidate) -> SkinLoader.loadLiveReload(this, type, candidate));
		if (replaced) {
			SkinLoader.ageLiveReloadCaches();
		}
		return replaced;
	}

	public boolean wasLastMenuSkinPersistFailed() {
		return lastMenuSkinPersistFailed;
	}

	public long getLastMenuSkinLoadMs() {
		return lastMenuSkinLoadMs;
	}

	public long getLastMenuSkinReplaceMs() {
		return lastMenuSkinReplaceMs;
	}

	public long getLastMenuSkinPersistMs() {
		return lastMenuSkinPersistMs;
	}

	protected final void setLastMenuSkinPersistFailed(boolean failed) {
		this.lastMenuSkinPersistFailed = failed;
	}

	protected final void setLastMenuSkinTimingMs(long loadMs, long replaceMs, long persistMs) {
		this.lastMenuSkinLoadMs = Math.max(0L, loadMs);
		this.lastMenuSkinReplaceMs = Math.max(0L, replaceMs);
		this.lastMenuSkinPersistMs = Math.max(0L, persistMs);
	}

	/** Test seam of {@link #applyInGameMenuSkinChange(SkinHeader, SkinConfig.Property)} with an injected loader. */
	protected boolean applyInGameMenuSkinChange(SkinHeader target, SkinConfig.Property draft,
			BiFunction<SkinType, SkinConfig, Skin> loader) {
		setLastMenuSkinPersistFailed(false);
		setLastMenuSkinTimingMs(0L, 0L, 0L);
		if (loader == null || !canSwitchSkinFromMenu() || resource == null || resource.getPlayerConfig() == null) {
			return false;
		}
		final SkinType type = getActiveSkinType();
		final PlaySide side = getActiveSkinPlaySide() != null ? getActiveSkinPlaySide() : PlaySide.P1;
		final PlayerConfig profile = resource.getPlayerConfig();
		final SkinConfig configured = profile.getSkinConfig(type, side);
		final String currentPath = currentMenuSkinPath(configured, type);
		if (target != null && (!SkinCatalog.supports(target, type) || target.getPath() == null)) {
			return false;
		}
		final String path = target == null ? currentPath : target.getPath().toString();
		if (path == null) {
			return false;
		}
		final boolean switching = currentPath == null || !SkinCatalog.samePath(path, currentPath);
		final SkinConfig.Property saved = configured != null ? configured.getProperties() : null;
		final SkinConfig.Property properties = menuCandidateProperties(profile, side, path, switching, saved, draft);
		final SkinConfig candidateConfig = new SkinConfig(path);
		candidateConfig.setProperties(properties);
		Skin loaded;
		final long loadStartNs = System.nanoTime();
		try {
			loaded = loader.apply(type, candidateConfig);
		} catch (RuntimeException | LinkageError failure) {
			lastMenuSkinLoadMs = Math.max(0L, (System.nanoTime() - loadStartNs) / 1_000_000L);
			java.util.logging.Logger.getGlobal().log(java.util.logging.Level.WARNING, "In-game menu skin load failed: " + path, failure);
			return false;
		}
		lastMenuSkinLoadMs = Math.max(0L, (System.nanoTime() - loadStartNs) / 1_000_000L);
		if (loaded == null || !acceptsMenuSkin(loaded) || (switching && !SkinCatalog.supports(loaded.header, type))) {
			if (loaded != null) disposeMenuCandidate(loaded);
			java.util.logging.Logger.getGlobal().warning("In-game menu skin could not load: " + path);
			return false;
		}
		final long replaceStartNs = System.nanoTime();
		final boolean replaced = tryReplaceSkin(loaded);
		lastMenuSkinReplaceMs = Math.max(0L, (System.nanoTime() - replaceStartNs) / 1_000_000L);
		if (!replaced) {
			return false;
		}
		storeMenuSkinSelection(profile, type, side, configured, path, switching, saved, properties);
		if (resource.getConfig() != null && !bms.player.beatoraja.preview.PreviewGuard.blocks("player config write")) {
			final long persistStartNs = System.nanoTime();
			final boolean persisted = PlayerConfig.writeWithResult(resource.getConfig().getPlayerpath(), profile);
			lastMenuSkinPersistMs = Math.max(0L, (System.nanoTime() - persistStartNs) / 1_000_000L);
			setLastMenuSkinPersistFailed(!persisted);
		}
		return true;
	}

	/** Whether {@code candidate} is the right skin class for this screen (e.g. {@code MusicSelectSkin}). */
	protected boolean acceptsMenuSkin(Skin candidate) {
		return candidate != null;
	}

	/** Path of the skin currently configured (or the loaded/default skin when the profile has none). */
	protected final String currentMenuSkinPath(SkinConfig configured, SkinType type) {
		if (configured != null && configured.getPath() != null && !configured.getPath().isBlank()) {
			return configured.getPath();
		}
		if (getSkin() != null && getSkin().header != null && getSkin().header.getPath() != null) {
			return getSkin().header.getPath().toString();
		}
		SkinConfig.Default fallback = SkinConfig.Default.get(type);
		return fallback != null ? fallback.path : null;
	}

	/** Properties to load: the target's saved settings when switching, otherwise {@code draft} (or the saved ones). */
	protected static SkinConfig.Property menuCandidateProperties(PlayerConfig profile, PlaySide side, String path,
			boolean switching, SkinConfig.Property saved, SkinConfig.Property draft) {
		if (switching) {
			SkinConfig.Property settings = historicalMenuSkinProperties(profile, side, path);
			return settings.candidateFor(settings.getPendingSelection());
		}
		if (draft != null) {
			return draft;
		}
		return saved != null ? saved.candidateFor(null) : new SkinConfig.Property();
	}

	/**
	 * Records the applied skin in the profile: a switch (or a profile without config) stores a new {@link SkinConfig}
	 * and history entry; an in-place reconfiguration updates the existing properties object (identity kept).
	 *
	 * @return the properties now stored for the skin
	 */
	protected static SkinConfig.Property storeMenuSkinSelection(PlayerConfig profile, SkinType type, PlaySide side,
			SkinConfig configured, String path, boolean switching, SkinConfig.Property saved, SkinConfig.Property properties) {
		if (switching || saved == null) {
			SkinConfig selected = new SkinConfig(path);
			selected.setProperties(properties.candidateFor(null));
			rememberMenuSkins(profile, side, configured, selected);
			profile.setSkinConfig(type, side, selected);
			return selected.getProperties();
		}
		saved.setOption(properties.getOption());
		saved.setFile(properties.getFile());
		saved.setOffset(properties.getOffset());
		saved.setNumber(properties.getNumber());
		saved.setPendingSelection(null);
		return saved;
	}

	protected static SkinConfig.Property historicalMenuSkinProperties(PlayerConfig profile, PlaySide side, String path) {
		SkinConfig[] history = profile.getSkinHistory(side);
		if (history != null) {
			for (SkinConfig skin : history) {
				if (skin != null && skin.getProperties() != null && SkinCatalog.samePath(skin.getPath(), path)) {
					return skin.getProperties();
				}
			}
		}
		return new SkinConfig.Property();
	}

	private static void rememberMenuSkins(PlayerConfig profile, PlaySide side, SkinConfig previous, SkinConfig selected) {
		List<SkinConfig> history = new ArrayList<>();
		history.add(selected);
		if (previous != null && previous.getPath() != null && !SkinCatalog.samePath(previous.getPath(), selected.getPath())) {
			history.add(previous);
		}
		SkinConfig[] old = profile.getSkinHistory(side);
		if (old != null) {
			for (SkinConfig item : old) {
				if (item != null && item.getPath() != null && !SkinCatalog.samePath(item.getPath(), selected.getPath())
						&& (previous == null || previous.getPath() == null || !SkinCatalog.samePath(item.getPath(), previous.getPath()))) {
					history.add(item);
				}
			}
		}
		profile.setSkinHistory(side, history.toArray(SkinConfig[]::new));
	}

	protected static void disposeMenuCandidate(Skin skin) {
		if (skin == null) {
			return;
		}
		try {
			skin.dispose();
		} catch (RuntimeException | LinkageError failure) {
			java.util.logging.Logger.getGlobal().log(java.util.logging.Level.WARNING, "In-game menu skin disposal failed", failure);
		}
	}

	public int getJudgeCount(int judge, boolean fast) {
		ScoreData sd = getScoreDataProperty().getScoreData();
		return sd != null ? sd.getJudgeCount(judge, fast) : 0;
	}

	public final SkinOffset getOffsetValue(int id) {
		return resolveOffsetValue(id);
	}

	/** Allows nested skin rendering to read offsets without modifying the active screen. */
	protected SkinOffset resolveOffsetValue(int id) {
		return main.getOffset(id);
	}

	public final Stage getStage() {
		return stage;
	}

	public final void setStage(Stage stage) {
		this.stage = stage;
	}

	public String getSound(SystemSoundManager.SoundType sound) {
		return main.getSoundManager().getSound(sound);
	}
	
	public void play(SystemSoundManager.SoundType sound) {
		play(sound, false);
	}
	
	public void play(SystemSoundManager.SoundType sound, boolean loop) {
		main.getSoundManager().play(sound, loop);
	}
	
	public void stop(SystemSoundManager.SoundType sound) {
		main.getSoundManager().stop(sound);
	}
	
	public enum MainStateType {
		MUSICSELECT,
		DECIDE,
		PLAY,
		RESULT,
		COURSERESULT,
		CONFIG,
		SKINCONFIG;
	}
}
