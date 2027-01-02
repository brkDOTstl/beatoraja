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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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

	/**
	 * Pending unsaved skin edit for another stage ({@link SkinType} + {@link PlaySide}) to be merged
	 * and persisted atomically alongside the active stage in a single
	 * {@link #commitInGameMenuSkinPreview(SkinHeader, SkinConfig.Property, List)} call.
	 */
	public record PendingSkinStageCommit(
			SkinType skinType,
			PlaySide playSide,
			String skinPath,
			SkinConfig.Property properties) {
		public PendingSkinStageCommit {
			Objects.requireNonNull(skinType, "skinType");
			playSide = playSide != null ? playSide : PlaySide.P1;
			properties = deepCopyMenuSkinProperty(properties);
		}
	}

	private record StageKey(SkinType type, PlaySide side) {
	}

	private record SkinConfigSnapshot(
			SkinType type,
			PlaySide side,
			SkinConfig originalConfig,
			String originalPath,
			SkinConfig.Property originalPropsCopy) {
	}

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

	/**
	 * Path of the skin currently displayed on this screen (prefers live {@code getSkin().header.getPath()}
	 * so in-memory unsaved preview switches are reflected accurately before falling back to saved/default).
	 */
	public String getCurrentDisplayedMenuSkinPath() {
		if (getSkin() != null && getSkin().header != null && getSkin().header.getPath() != null) {
			return getSkin().header.getPath().toString();
		}
		final SkinType type = getActiveSkinType();
		if (type == null) {
			return null;
		}
		final PlaySide side = getActiveSkinPlaySide() != null ? getActiveSkinPlaySide() : PlaySide.P1;
		final SkinConfig configured = (resource != null && resource.getPlayerConfig() != null)
				? resource.getPlayerConfig().getSkinConfig(type, side)
				: null;
		return currentMenuSkinPath(configured, type);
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
	 * In-memory live skin preview requested by the skin edit drawer without mutating
	 * {@link PlayerConfig} or writing {@code config_player.json}.
	 *
	 * <ul>
	 *   <li>{@code target == null}: hot-reloads the currently displayed skin (including an unsaved
	 *       preview skin) using {@code draft}.</li>
	 *   <li>{@code target != null && draft == null}: switches preview to {@code target} using its
	 *       saved/historical properties.</li>
	 *   <li>{@code target != null && draft != null}: switches preview to {@code target} using explicit
	 *       {@code draft} (supports atomic Reset across skin switches).</li>
	 * </ul>
	 */
	public boolean previewInGameMenuSkinChange(SkinHeader target, SkinConfig.Property draft) {
		final boolean replaced = previewInGameMenuSkinChange(target, draft,
				(type, candidate) -> SkinLoader.loadLiveReload(this, type, candidate));
		if (replaced) {
			SkinLoader.ageLiveReloadCaches();
		}
		return replaced;
	}

	/** Test seam of {@link #previewInGameMenuSkinChange(SkinHeader, SkinConfig.Property)} with an injected loader. */
	protected boolean previewInGameMenuSkinChange(SkinHeader target, SkinConfig.Property draft,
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
		if (target != null && (!SkinCatalog.supports(target, type) || target.getPath() == null)) {
			return false;
		}
		final String displayedPath = getCurrentDisplayedMenuSkinPath();
		final String path = target == null ? displayedPath : target.getPath().toString();
		if (path == null || path.isBlank()) {
			return false;
		}
		final boolean switchingFromDisplayed = displayedPath == null || !SkinCatalog.samePath(path, displayedPath);
		final SkinConfig.Property properties = resolvePreviewMenuSkinProperties(profile, side, configured, path, draft);
		final SkinConfig candidateConfig = new SkinConfig(path);
		candidateConfig.setProperties(properties);
		Skin loaded;
		final long loadStartNs = System.nanoTime();
		try {
			loaded = loader.apply(type, candidateConfig);
		} catch (RuntimeException | LinkageError failure) {
			lastMenuSkinLoadMs = Math.max(0L, (System.nanoTime() - loadStartNs) / 1_000_000L);
			java.util.logging.Logger.getGlobal().log(java.util.logging.Level.WARNING, "In-game menu skin preview load failed: " + path, failure);
			return false;
		}
		lastMenuSkinLoadMs = Math.max(0L, (System.nanoTime() - loadStartNs) / 1_000_000L);
		if (loaded == null || !acceptsMenuSkin(loaded) || (switchingFromDisplayed && !SkinCatalog.supports(loaded.header, type))) {
			if (loaded != null) disposeMenuCandidate(loaded);
			java.util.logging.Logger.getGlobal().warning("In-game menu skin preview could not load: " + path);
			return false;
		}
		final long replaceStartNs = System.nanoTime();
		final boolean replaced = tryReplaceSkin(loaded);
		lastMenuSkinReplaceMs = Math.max(0L, (System.nanoTime() - replaceStartNs) / 1_000_000L);
		return replaced;
	}

	/**
	 * Persists the currently active previewed skin &amp; properties to {@link PlayerConfig} and disk
	 * without redundantly reloading the live skin.
	 */
	public boolean commitInGameMenuSkinPreview(SkinHeader activeHeader, SkinConfig.Property committedProps) {
		return commitInGameMenuSkinPreview(activeHeader, committedProps, List.of());
	}

	/**
	 * Atomically merges and persists both the active stage preview (when {@code activeHeader != null}
	 * or {@code committedProps != null}) and any pending edits from other stages ({@code otherStageCommits})
	 * into {@link PlayerConfig} with a single disk write and zero redundant skin reload.
	 *
	 * <p>Calling {@code commitInGameMenuSkinPreview(null, null, others)} commits ONLY {@code others}
	 * without touching or overwriting the active stage's untouched config.
	 *
	 * <p>If disk persistence fails, all modified {@link SkinConfig} entries and skin histories in
	 * {@link PlayerConfig} are rolled back atomically in memory while keeping the live preview skin
	 * rendered on screen so the user can retry.
	 */
	public boolean commitInGameMenuSkinPreview(
			SkinHeader activeHeader,
			SkinConfig.Property committedProps,
			List<PendingSkinStageCommit> otherStageCommits) {
		setLastMenuSkinPersistFailed(false);
		setLastMenuSkinTimingMs(0L, 0L, 0L);
		if (resource == null || resource.getPlayerConfig() == null) {
			return false;
		}
		final PlayerConfig profile = resource.getPlayerConfig();
		final boolean commitActive = activeHeader != null || committedProps != null;
		final SkinType activeType = commitActive ? getActiveSkinType() : null;
		final PlaySide activeSide = getActiveSkinPlaySide() != null ? getActiveSkinPlaySide() : PlaySide.P1;
		String activePath = null;
		if (commitActive) {
			if (activeType == null) {
				return false;
			}
			if (activeHeader != null && (!SkinCatalog.supports(activeHeader, activeType) || activeHeader.getPath() == null)) {
				return false;
			}
			activePath = activeHeader != null ? activeHeader.getPath().toString() : getCurrentDisplayedMenuSkinPath();
			if (activePath == null || activePath.isBlank()) {
				return false;
			}
		}

		final Map<StageKey, PendingSkinStageCommit> validatedOthers = new LinkedHashMap<>();
		if (otherStageCommits != null) {
			for (PendingSkinStageCommit entry : otherStageCommits) {
				if (entry == null || entry.skinPath() == null || entry.skinPath().isBlank()) {
					return false;
				}
				final StageKey key = new StageKey(entry.skinType(), entry.playSide());
				if (commitActive && key.type() == activeType && key.side() == activeSide) {
					continue;
				}
				validatedOthers.put(key, entry);
			}
		}
		if (!commitActive && validatedOthers.isEmpty()) {
			return false;
		}

		// Snapshot all touched (SkinType, PlaySide) SkinConfigs and PlaySide histories before mutating PlayerConfig.
		final Map<StageKey, SkinConfigSnapshot> configSnapshots = new LinkedHashMap<>();
		final Map<PlaySide, SkinConfig[]> historySnapshots = new LinkedHashMap<>();
		for (PendingSkinStageCommit entry : validatedOthers.values()) {
			snapshotStageForCommit(profile, entry.skinType(), entry.playSide(), configSnapshots, historySnapshots);
		}
		if (commitActive) {
			snapshotStageForCommit(profile, activeType, activeSide, configSnapshots, historySnapshots);
		}

		// Apply pending commits in memory (zero skin reload).
		for (PendingSkinStageCommit entry : validatedOthers.values()) {
			final SkinConfig configured = profile.getSkinConfig(entry.skinType(), entry.playSide());
			final String currentPath = configured != null && configured.getPath() != null && !configured.getPath().isBlank()
					? configured.getPath() : null;
			final boolean switching = currentPath == null || !SkinCatalog.samePath(entry.skinPath(), currentPath);
			final SkinConfig.Property saved = configured != null ? configured.getProperties() : null;
			storeMenuSkinSelection(profile, entry.skinType(), entry.playSide(), configured, entry.skinPath(),
					switching, saved, deepCopyMenuSkinProperty(entry.properties()));
		}

		boolean activeSwitching = false;
		SkinConfig.Property storedActiveProps = null;
		if (commitActive) {
			final SkinConfig configured = profile.getSkinConfig(activeType, activeSide);
			final String currentPath = configured != null && configured.getPath() != null && !configured.getPath().isBlank()
					? configured.getPath() : null;
			activeSwitching = currentPath == null || !SkinCatalog.samePath(activePath, currentPath);
			final SkinConfig.Property saved = configured != null ? configured.getProperties() : null;
			final SkinConfig.Property propsToStore = committedProps != null
					? deepCopyMenuSkinProperty(committedProps)
					: resolvePreviewMenuSkinProperties(profile, activeSide, configured, activePath, null);
			storedActiveProps = storeMenuSkinSelection(profile, activeType, activeSide, configured, activePath,
					activeSwitching, saved, propsToStore);
		}

		// Single atomic disk persist; on failure roll back ALL in-memory PlayerConfig mutations.
		final boolean persisted;
		final long persistStartNs = System.nanoTime();
		try {
			persisted = persistMenuSkinProfile(profile);
		} catch (RuntimeException | Error failure) {
			lastMenuSkinPersistMs = Math.max(0L, (System.nanoTime() - persistStartNs) / 1_000_000L);
			restoreMenuSkinCommitSnapshot(profile, configSnapshots, historySnapshots);
			setLastMenuSkinPersistFailed(true);
			throw failure;
		}
		lastMenuSkinPersistMs = Math.max(0L, (System.nanoTime() - persistStartNs) / 1_000_000L);
		if (!persisted) {
			restoreMenuSkinCommitSnapshot(profile, configSnapshots, historySnapshots);
			setLastMenuSkinPersistFailed(true);
			return false;
		}
		setLastMenuSkinPersistFailed(false);
		if (commitActive) {
			onMenuSkinPreviewCommitted(activeType, activeSide, activeSwitching, storedActiveProps);
		}
		return true;
	}

	/**
	 * Persistence seam for {@link #commitInGameMenuSkinPreview(SkinHeader, SkinConfig.Property, List)}.
	 * Subclasses (e.g. {@code BMSPlayer} isolation policy) or tests may override.
	 */
	protected boolean persistMenuSkinProfile(PlayerConfig profile) {
		if (resource == null || resource.getConfig() == null
				|| bms.player.beatoraja.preview.PreviewGuard.blocks("player config write")) {
			return true;
		}
		return PlayerConfig.writeWithResult(resource.getConfig().getPlayerpath(), profile);
	}

	/**
	 * Post-commit hook invoked only after {@link #persistMenuSkinProfile(PlayerConfig)} succeeds
	 * and the active stage was committed.
	 */
	protected void onMenuSkinPreviewCommitted(
			SkinType type, PlaySide side, boolean switching, SkinConfig.Property storedProps) {
	}

	private static void snapshotStageForCommit(
			PlayerConfig profile,
			SkinType type,
			PlaySide side,
			Map<StageKey, SkinConfigSnapshot> configSnapshots,
			Map<PlaySide, SkinConfig[]> historySnapshots) {
		final StageKey key = new StageKey(type, side);
		if (!configSnapshots.containsKey(key)) {
			final SkinConfig orig = profile.getSkinConfig(type, side);
			final String origPath = orig != null ? orig.getPath() : null;
			final SkinConfig.Property origProps = (orig != null && orig.getProperties() != null)
					? deepCopyMenuSkinProperty(orig.getProperties()) : null;
			configSnapshots.put(key, new SkinConfigSnapshot(type, side, orig, origPath, origProps));
		}
		if (!historySnapshots.containsKey(side)) {
			final SkinConfig[] hist = profile.getSkinHistory(side);
			historySnapshots.put(side, hist != null ? hist.clone() : null);
		}
	}

	private static void restoreMenuSkinCommitSnapshot(
			PlayerConfig profile,
			Map<StageKey, SkinConfigSnapshot> configSnapshots,
			Map<PlaySide, SkinConfig[]> historySnapshots) {
		for (SkinConfigSnapshot snap : configSnapshots.values()) {
			final SkinConfig orig = snap.originalConfig();
			if (orig != null) {
				orig.setPath(snap.originalPath());
				if (snap.originalPropsCopy() != null) {
					if (orig.getProperties() != null) {
						copyPropertyInto(orig.getProperties(), snap.originalPropsCopy());
					} else {
						orig.setProperties(deepCopyMenuSkinProperty(snap.originalPropsCopy()));
					}
				} else {
					orig.setProperties(null);
				}
			}
			profile.setSkinConfig(snap.type(), snap.side(), orig);
		}
		for (Map.Entry<PlaySide, SkinConfig[]> entry : historySnapshots.entrySet()) {
			profile.setSkinHistory(entry.getKey(), entry.getValue());
		}
	}

	protected static SkinConfig.Property resolvePreviewMenuSkinProperties(
			PlayerConfig profile, PlaySide side, SkinConfig configured, String path, SkinConfig.Property draft) {
		if (draft != null) {
			return deepCopyMenuSkinProperty(draft);
		}
		if (configured != null && configured.getPath() != null && SkinCatalog.samePath(path, configured.getPath())
				&& configured.getProperties() != null) {
			return deepCopyMenuSkinProperty(configured.getProperties().candidateFor(null));
		}
		final SkinConfig.Property settings = historicalMenuSkinProperties(profile, side, path);
		return deepCopyMenuSkinProperty(settings.candidateFor(settings.getPendingSelection()));
	}

	protected static SkinConfig.Property deepCopyMenuSkinProperty(SkinConfig.Property source) {
		final SkinConfig.Property copy = new SkinConfig.Property();
		if (source == null) {
			return copy;
		}
		final SkinConfig.Option[] srcOpts = source.getOption();
		if (srcOpts != null) {
			final SkinConfig.Option[] opts = new SkinConfig.Option[srcOpts.length];
			for (int i = 0; i < srcOpts.length; i++) {
				if (srcOpts[i] != null) {
					final SkinConfig.Option o = new SkinConfig.Option();
					o.name = srcOpts[i].name;
					o.value = srcOpts[i].value;
					opts[i] = o;
				}
			}
			copy.setOption(opts);
		}
		final SkinConfig.FilePath[] srcFiles = source.getFile();
		if (srcFiles != null) {
			final SkinConfig.FilePath[] files = new SkinConfig.FilePath[srcFiles.length];
			for (int i = 0; i < srcFiles.length; i++) {
				if (srcFiles[i] != null) {
					final SkinConfig.FilePath f = new SkinConfig.FilePath();
					f.name = srcFiles[i].name;
					f.path = srcFiles[i].path;
					files[i] = f;
				}
			}
			copy.setFile(files);
		}
		final SkinConfig.Offset[] srcOffsets = source.getOffset();
		if (srcOffsets != null) {
			final SkinConfig.Offset[] offsets = new SkinConfig.Offset[srcOffsets.length];
			for (int i = 0; i < srcOffsets.length; i++) {
				if (srcOffsets[i] != null) {
					final SkinConfig.Offset off = new SkinConfig.Offset();
					off.name = srcOffsets[i].name;
					off.x = srcOffsets[i].x;
					off.y = srcOffsets[i].y;
					off.w = srcOffsets[i].w;
					off.h = srcOffsets[i].h;
					off.r = srcOffsets[i].r;
					off.a = srcOffsets[i].a;
					offsets[i] = off;
				}
			}
			copy.setOffset(offsets);
		}
		final SkinConfig.NumberValue[] srcNums = source.getNumber();
		if (srcNums != null) {
			final SkinConfig.NumberValue[] nums = new SkinConfig.NumberValue[srcNums.length];
			for (int i = 0; i < srcNums.length; i++) {
				if (srcNums[i] != null) {
					final SkinConfig.NumberValue n = new SkinConfig.NumberValue();
					n.name = srcNums[i].name;
					n.value = srcNums[i].value;
					nums[i] = n;
				}
			}
			copy.setNumber(nums);
		}
		copy.setNotesOffsetCenter(source.getNotesOffsetCenter());
		copy.setNoteAdjustment(source.hasLegacyNoteAdjustment() ? source.getNoteAdjustment() : null);
		final SkinConfig.Selection pending = source.getPendingSelection();
		if (pending != null) {
			final SkinConfig.Option[] pOpts = pending.options();
			final SkinConfig.Option[] cOpts = pOpts != null ? new SkinConfig.Option[pOpts.length] : new SkinConfig.Option[0];
			if (pOpts != null) {
				for (int i = 0; i < pOpts.length; i++) {
					if (pOpts[i] != null) {
						final SkinConfig.Option o = new SkinConfig.Option();
						o.name = pOpts[i].name;
						o.value = pOpts[i].value;
						cOpts[i] = o;
					}
				}
			}
			final SkinConfig.FilePath[] pFiles = pending.files();
			final SkinConfig.FilePath[] cFiles = pFiles != null ? new SkinConfig.FilePath[pFiles.length] : new SkinConfig.FilePath[0];
			if (pFiles != null) {
				for (int i = 0; i < pFiles.length; i++) {
					if (pFiles[i] != null) {
						final SkinConfig.FilePath f = new SkinConfig.FilePath();
						f.name = pFiles[i].name;
						f.path = pFiles[i].path;
						cFiles[i] = f;
					}
				}
			}
			copy.setPendingSelection(new SkinConfig.Selection(cOpts, cFiles));
		}
		return copy;
	}

	private static void copyPropertyInto(SkinConfig.Property target, SkinConfig.Property snapshot) {
		final SkinConfig.Property fresh = deepCopyMenuSkinProperty(snapshot);
		target.setOption(fresh.getOption());
		target.setFile(fresh.getFile());
		target.setOffset(fresh.getOffset());
		target.setNumber(fresh.getNumber());
		target.setNotesOffsetCenter(fresh.getNotesOffsetCenter());
		target.setNoteAdjustment(fresh.hasLegacyNoteAdjustment() ? fresh.getNoteAdjustment() : null);
		target.setPendingSelection(fresh.getPendingSelection());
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
