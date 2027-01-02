package bms.player.beatoraja.menu;

import static bms.player.beatoraja.skin.SkinProperty.OPTION_RANDOM_VALUE;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntFunction;
import java.util.function.Supplier;

import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlaySide;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.SkinConfig;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.preview.PreviewGuard;
import bms.player.beatoraja.result.CourseResult;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.skin.Skin;
import bms.player.beatoraja.skin.SkinCatalog;
import bms.player.beatoraja.skin.SkinCustomization;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinObject.SkinOffset;
import bms.player.beatoraja.skin.SkinType;

/**
 * Pure-Java, headless-testable controller for the draggable in-game skin settings sub-panel
 * ({@code ESC -> 皮肤设置}).
 *
 * <p>Uses ONLY native beatoraja skin metadata ({@link SkinCatalog}, {@link SkinHeader}
 * custom options/files/offsets, {@link SkinCustomization}, and {@link SkinConfig.Property}).
 * Never mutates skin files on disk and uses no external skin-editor metadata mapping.
 */
public final class SkinSettingsController {

	public static final String SUBLAYER_ID = "skin-settings";

	public static final int AXIS_X = 0;
	public static final int AXIS_Y = 1;
	public static final int AXIS_W = 2;
	public static final int AXIS_H = 3;
	public static final int AXIS_R = 4;
	public static final int AXIS_A = 5;
	public static final int AXIS_COUNT = 6;
	public static final String[] AXIS_LABELS = { "X", "Y", "W", "H", "R", "A" };

	public static final int OFFSET_MIN = -9999;
	public static final int OFFSET_MAX = 9999;

	public static final float DEFAULT_PANEL_WIDTH = 384f;
	public static final float DEFAULT_PANEL_HEIGHT = 540f;
	public static final float MIN_DRAWER_WIDTH = 320f;
	public static final float MAX_DRAWER_WIDTH = 392f;

	public record ApplyTimingReport(long loadMs, long replaceMs, long persistMs, long totalMs) {
	}

	public record OptionRow(String name, List<String> labels, int selectedIndex, String currentLabel) {
	}

	public record FileRow(String name, List<String> choices, int selectedIndex, String currentChoice) {
	}

	public record NumberRow(String name, int min, int max, int value) {
	}

	private static final class MutableNumber {
		final SkinHeader.CustomNumber definition;
		final int initial;
		int value;

		MutableNumber(SkinHeader.CustomNumber definition, int value) {
			this.definition = definition;
			this.initial = this.value = definition.clamp(value);
		}
	}

	public record OffsetRow(String name, int id, boolean[] enabledAxes, int[] values) {
		public OffsetRow {
			enabledAxes = enabledAxes != null ? Arrays.copyOf(enabledAxes, AXIS_COUNT) : new boolean[AXIS_COUNT];
			values = values != null ? Arrays.copyOf(values, AXIS_COUNT) : new int[AXIS_COUNT];
		}

		public boolean isAxisEnabled(int axis) {
			return axis >= 0 && axis < AXIS_COUNT && enabledAxes[axis];
		}

		public int value(int axis) {
			return axis >= 0 && axis < AXIS_COUNT ? values[axis] : 0;
		}

		@Override
		public boolean[] enabledAxes() {
			return Arrays.copyOf(enabledAxes, AXIS_COUNT);
		}

		@Override
		public int[] values() {
			return Arrays.copyOf(values, AXIS_COUNT);
		}
	}

	enum RowKind { OPTION, FILE, NUMBER, OFFSET }
	record RowRef(RowKind kind, int index) {}
	record AuthorGroup(String name, List<RowRef> rows) {}

	private List<AuthorGroup> authorGroups = List.of();

	List<AuthorGroup> getAuthorGroups() { return authorGroups; }
	String getDisplayedPath() { return activeSkinPath; }

	/** CustomCategory items refer to objects in the header arrays. Match by identity
	 * after hidden/invalid rows have been filtered, never by display text or ordinal. */
	private List<AuthorGroup> collectAuthorGroups(SkinHeader header) {
		if (header.getCustomCategories() == null || header.getCustomCategories().length == 0) return List.of();
		final var byItem = new java.util.IdentityHashMap<SkinHeader.CustomItem, RowRef>();
		final List<RowRef> all = new ArrayList<>();
		for (int i = 0; i < options.size(); i++) {
			final RowRef ref = new RowRef(RowKind.OPTION, i);
			byItem.put(options.get(i).definition, ref);
			all.add(ref);
		}
		for (int i = 0; i < files.size(); i++) {
			final RowRef ref = new RowRef(RowKind.FILE, i);
			byItem.put(files.get(i).definition, ref);
			all.add(ref);
		}
		for (int i = 0; i < numbers.size(); i++) {
			final RowRef ref = new RowRef(RowKind.NUMBER, i);
			byItem.put(numbers.get(i).definition, ref);
			all.add(ref);
		}
		for (int i = 0; i < offsets.size(); i++) {
			final RowRef ref = new RowRef(RowKind.OFFSET, i);
			byItem.put(offsets.get(i).definition, ref);
			all.add(ref);
		}
		final List<AuthorGroup> result = new ArrayList<>();
		final var remaining = new java.util.LinkedHashSet<>(all);
		for (var category : header.getCustomCategories()) {
			if (category == null || category.items == null) continue;
			final var group = new java.util.LinkedHashSet<RowRef>();
			for (var item : category.items) {
				final RowRef ref = byItem.get(item);
				if (ref != null) {
					group.add(ref);
					remaining.remove(ref);
				}
			}
			if (!group.isEmpty()) result.add(new AuthorGroup(category.name, List.copyOf(group)));
		}
		if (result.isEmpty()) return List.of();
		if (!remaining.isEmpty()) result.add(new AuthorGroup(null, List.copyOf(remaining)));
		return List.copyOf(result);
	}

	private static final class MutableOption {
		final SkinHeader.CustomOption definition;
		final String name;
		final List<String> labels;
		final int[] values;
		final int initialIndex;
		int selectedIndex;

		MutableOption(SkinHeader.CustomOption definition, List<String> labels, int[] values, int selectedIndex) {
			this.definition = definition;
			this.name = definition.name;
			this.labels = List.copyOf(labels);
			this.values = values;
			this.initialIndex = selectedIndex;
			this.selectedIndex = selectedIndex;
		}

		boolean hasValidSelection() {
			return selectedIndex >= 0 && selectedIndex < values.length;
		}

		int selectedValue() {
			return values[selectedIndex];
		}

		String currentLabel() {
			return selectedIndex >= 0 && selectedIndex < labels.size() ? labels.get(selectedIndex) : "-";
		}

		OptionRow toRow() {
			return new OptionRow(name, labels, selectedIndex, currentLabel());
		}
	}

	private static final class MutableFile {
		final SkinHeader.CustomFile definition;
		final String name;
		final List<String> choices;
		final int initialIndex;
		int selectedIndex;

		MutableFile(SkinHeader.CustomFile definition, List<String> choices, int selectedIndex) {
			this.definition = definition;
			this.name = definition.name;
			this.choices = List.copyOf(choices);
			this.initialIndex = selectedIndex;
			this.selectedIndex = selectedIndex;
		}

		boolean hasValidSelection() {
			return selectedIndex >= 0 && selectedIndex < choices.size();
		}

		String currentChoice() {
			return hasValidSelection() ? choices.get(selectedIndex) : "-";
		}

		FileRow toRow() {
			return new FileRow(name, choices, selectedIndex, currentChoice());
		}
	}

	private static final class MutableOffset {
		final SkinHeader.CustomOffset definition;
		final boolean[] enabledAxes;
		final int[] originalValues;
		final int[] values;
		final SkinOffset live;
		final float[] originalLive;

		MutableOffset(SkinHeader.CustomOffset definition, int[] initialValues, SkinOffset live) {
			this.definition = definition;
			this.enabledAxes = new boolean[] {
					definition.x, definition.y, definition.w, definition.h, definition.r, definition.a
			};
			this.originalValues = Arrays.copyOf(initialValues, AXIS_COUNT);
			this.values = Arrays.copyOf(initialValues, AXIS_COUNT);
			this.live = live;
			this.originalLive = live != null
					? new float[] { live.x, live.y, live.w, live.h, live.r, live.a }
					: null;
		}

		boolean isEnabled(int axis) {
			return axis >= 0 && axis < AXIS_COUNT && enabledAxes[axis];
		}

		boolean isDirty() {
			return !Arrays.equals(values, originalValues);
		}

		boolean step(int axis, int delta) {
			if (!isEnabled(axis) || delta == 0) {
				return false;
			}
			final int next = (int) Math.max(OFFSET_MIN, Math.min(OFFSET_MAX, (long) values[axis] + delta));
			if (next == values[axis]) {
				return false;
			}
			values[axis] = next;
			applyAxisToLive(axis, next);
			return true;
		}

		void applyAxisToLive(int axis, int value) {
			if (live == null) {
				return;
			}
			switch (axis) {
				case AXIS_X -> live.x = value;
				case AXIS_Y -> live.y = value;
				case AXIS_W -> live.w = value;
				case AXIS_H -> live.h = value;
				case AXIS_R -> live.r = value;
				case AXIS_A -> live.a = value;
				default -> {
				}
			}
		}

		void revertLiveOnly() {
			if (live != null && originalLive != null) {
				live.x = originalLive[AXIS_X];
				live.y = originalLive[AXIS_Y];
				live.w = originalLive[AXIS_W];
				live.h = originalLive[AXIS_H];
				live.r = originalLive[AXIS_R];
				live.a = originalLive[AXIS_A];
			}
		}

		void revertAll() {
			System.arraycopy(originalValues, 0, values, 0, AXIS_COUNT);
			revertLiveOnly();
		}

		SkinConfig.Offset toConfigOffset() {
			final SkinConfig.Offset out = new SkinConfig.Offset();
			out.name = definition.name;
			out.x = values[AXIS_X];
			out.y = values[AXIS_Y];
			out.w = values[AXIS_W];
			out.h = values[AXIS_H];
			out.r = values[AXIS_R];
			out.a = values[AXIS_A];
			return out;
		}

		OffsetRow toRow() {
			return new OffsetRow(definition.name, definition.id, enabledAxes, values);
		}
	}

	private final Supplier<MainState> stateSupplier;
	private final Supplier<PlayerConfig> playerSupplier;
	private final Supplier<Config> configSupplier;
	private final Supplier<List<SkinHeader>> skinChoicesSupplier;
	private final IntFunction<SkinOffset> liveOffsetLookup;

	private MainState boundState;
	private Skin boundSkin;
	private SkinHeader activeHeader;
	private SkinType activeSkinType;
	private PlaySide activePlaySide = PlaySide.P1;
	private String activeSkinPath;
	private SkinConfig.Property baseProperty;

	private List<SkinHeader> availableSkins = List.of();
	private int activeSkinIndex = -1;
	private int selectedSkinIndex = -1;

	private final List<MutableOption> options = new ArrayList<>();
	private final List<MutableFile> files = new ArrayList<>();
	private final List<MutableNumber> numbers = new ArrayList<>();
	private final List<MutableOffset> offsets = new ArrayList<>();

	private String statusMessage = "";
	private boolean statusError;
	private ApplyTimingReport lastApplyTiming;

	private static final float DEFAULT_PANEL_X = 24f;
	private static final float DEFAULT_PANEL_Y = 0f;

	public static float defaultDrawerWidth(float viewportWidth) {
		final float vpW = (Float.isFinite(viewportWidth) && viewportWidth > 0f) ? viewportWidth : 1280f;
		final float ideal = Math.round(vpW * 0.30f);
		final float maxAllowed = Math.max(FloatingPanelLayout.MIN_PANEL_WIDTH, vpW - 16f);
		return Math.min(maxAllowed, Math.max(MIN_DRAWER_WIDTH, Math.min(MAX_DRAWER_WIDTH, ideal)));
	}

	public static float defaultDrawerHeight(float viewportHeight) {
		final float vpH = (Float.isFinite(viewportHeight) && viewportHeight > 0f) ? viewportHeight : 720f;
		return Math.max(FloatingPanelLayout.MIN_PANEL_HEIGHT, vpH);
	}

	public static float defaultDrawerX(float viewportWidth, float panelWidth) {
		final float vpW = (Float.isFinite(viewportWidth) && viewportWidth > 0f) ? viewportWidth : 1280f;
		return Math.max(0f, vpW - panelWidth);
	}

	public boolean isDockedDrawer() {
		loadLayoutFromProfileIfNeeded();
		return !hasUserPosition && !hasUserSize;
	}

	private float panelX = DEFAULT_PANEL_X;
	private float panelY = DEFAULT_PANEL_Y;
	private float panelWidth = DEFAULT_PANEL_WIDTH;
	private float panelHeight = DEFAULT_PANEL_HEIGHT;
	private float panelScale = FloatingPanelLayout.DEFAULT_USER_SCALE;
	private float preferredPanelX = DEFAULT_PANEL_X;
	private float preferredPanelY = DEFAULT_PANEL_Y;
	private float preferredPanelWidth = DEFAULT_PANEL_WIDTH;
	private float preferredPanelHeight = DEFAULT_PANEL_HEIGHT;
	private boolean hasUserPosition;
	private boolean hasUserSize;
	private PlayerConfig loadedLayoutProfile;
	private boolean drawerSession;
	private float preferredDockedWidth;

	void resizeDockedWidth(float width, float viewportWidth, float viewportHeight) {
		if (!isDockedDrawer() || !Float.isFinite(width)) return;
		preferredDockedWidth = Math.max(MIN_DRAWER_WIDTH,
				Math.min(width, Math.min(FloatingPanelLayout.MAX_PANEL_WIDTH, viewportWidth - 16f)));
		applyViewportLayout(viewportWidth, viewportHeight, DEFAULT_PANEL_WIDTH, viewportHeight);
	}

	void cancelDockedWidth(float width, float height) {
		preferredDockedWidth = loadedLayoutProfile == null ? 0f : loadedLayoutProfile.getSkinPanelLayout().getDockedWidth();
		applyViewportLayout(width, height, DEFAULT_PANEL_WIDTH, height);
	}

	void restoreDefaultWidth(float width, float height) {
		if (!isDockedDrawer()) return;
		preferredDockedWidth = 0f;
		applyViewportLayout(width, height, DEFAULT_PANEL_WIDTH, height);
		commitDockedWidth();
	}

	void commitDockedWidth() {
		final PlayerConfig profile = playerSupplier.get();
		if (profile == null || profile != loadedLayoutProfile || !drawerSession || !isDockedDrawer()) return;
		final var prefs = profile.getSkinPanelLayout();
		final float previous = prefs.getDockedWidth();
		if (previous == preferredDockedWidth) return;
		prefs.setDockedWidth(preferredDockedWidth);
		if (!persistProfileLayout(profile)) {
			prefs.setDockedWidth(previous);
			setStatus(MenuI18n.t("common.savePlayerFailed"), true);
		}
	}

	/** The persistent menu owns a fresh right-edge drawer. Old floating window
	 * preferences are left intact for the legacy panel and explicitly detached windows. */
	void beginDrawerSession() {
		drawerSession = true;
		loadedLayoutProfile = playerSupplier.get();
		startDocked();
	}

	void endDrawerSession() {
		drawerSession = false;
		loadedLayoutProfile = null;
	}

	private void startDocked() {
		preferredDockedWidth = loadedLayoutProfile == null ? 0f : loadedLayoutProfile.getSkinPanelLayout().getDockedWidth();
		hasUserPosition = false;
		hasUserSize = false;
		panelScale = FloatingPanelLayout.DEFAULT_USER_SCALE;
	}

	private float drawerWidth(float worldWidth) {
		if (!drawerSession || !(worldWidth > 0f) || !Float.isFinite(worldWidth)) {
			return defaultDrawerWidth(worldWidth);
		}
		float pixels = com.badlogic.gdx.Gdx.graphics != null ? com.badlogic.gdx.Gdx.graphics.getBackBufferWidth() : worldWidth;
		if (pixels <= 0f) pixels = worldWidth;
		float ideal = preferredDockedWidth > 0 ? preferredDockedWidth
				: Math.max(346f, Math.min(586f, pixels * .276f)) * worldWidth / pixels;
		return Math.min(Math.max(FloatingPanelLayout.MIN_PANEL_WIDTH, worldWidth - 16f),
				Math.max(MIN_DRAWER_WIDTH, Math.round(ideal)));
	}

	public SkinSettingsController(MainController main) {
		this(
				Objects.requireNonNull(main, "main")::getCurrentState,
				main::getPlayerConfig,
				main::getConfig,
				() -> {
					final MainState current = main.getCurrentState();
					return current != null ? current.menuSkinChoices() : List.of();
				},
				main::getOffset);
	}

	public SkinSettingsController(
			MainController main,
			Supplier<List<SkinHeader>> skinChoicesSupplier,
			IntFunction<SkinOffset> liveOffsetLookup) {
		this(
				Objects.requireNonNull(main, "main")::getCurrentState,
				main::getPlayerConfig,
				main::getConfig,
				skinChoicesSupplier,
				liveOffsetLookup);
	}

	public SkinSettingsController(
			Supplier<MainState> stateSupplier,
			Supplier<PlayerConfig> playerSupplier,
			Supplier<List<SkinHeader>> skinChoicesSupplier,
			IntFunction<SkinOffset> liveOffsetLookup) {
		this(stateSupplier, playerSupplier, null, skinChoicesSupplier, liveOffsetLookup);
	}

	private SkinSettingsController(
			Supplier<MainState> stateSupplier,
			Supplier<PlayerConfig> playerSupplier,
			Supplier<Config> configSupplier,
			Supplier<List<SkinHeader>> skinChoicesSupplier,
			IntFunction<SkinOffset> liveOffsetLookup) {
		this.stateSupplier = Objects.requireNonNull(stateSupplier, "stateSupplier");
		this.playerSupplier = Objects.requireNonNull(playerSupplier, "playerSupplier");
		this.configSupplier = configSupplier;
		this.skinChoicesSupplier = skinChoicesSupplier != null ? skinChoicesSupplier : List::of;
		this.liveOffsetLookup = liveOffsetLookup != null ? liveOffsetLookup : id -> null;
		loadLayoutFromProfileIfNeeded();
	}

	// Only lightweight metadata survives a stage change. A closed Skin owns GL resources.
	private record Slot(SkinType type, PlaySide side) {}
	private record Selection(SkinHeader header, SkinConfig.Property property) {}

	private static final class StageDraft {
		final Selection original;
		final Map<String, SkinConfig.Property> variants = new LinkedHashMap<>();
		Selection preview;
		boolean reloaded;
		boolean restoreFailed;

		StageDraft(Selection original) {
			this.original = this.preview = original;
		}

		void remember(Selection selected) {
			preview = selected;
			if (selected.header().getPath() != null) {
				variants.put(selected.header().getPath().toString(), selected.property());
			}
		}

		SkinConfig.Property find(String path) {
			for (var entry : variants.entrySet()) {
				if (SkinCatalog.samePath(path, entry.getKey())) return entry.getValue();
			}
			return null;
		}
	}

	private PlayerConfig boundProfile;
	private Slot boundSlot;
	private final Map<Slot, StageDraft> drafts = new LinkedHashMap<>();

	private boolean currentBinding() {
		return boundState != null && boundState == stateSupplier.get() && boundProfile == playerSupplier.get()
				&& boundState.getSkin() == boundSkin && activeHeader != null
				&& activeSkinType == boundState.getActiveSkinType()
				&& activePlaySide == Objects.requireNonNullElse(boundState.getActiveSkinPlaySide(), PlaySide.P1);
	}

	private Selection capture() {
		return new Selection(activeHeader, buildDraftProperty());
	}

	private StageDraft startDraft() {
		return drafts.computeIfAbsent(boundSlot, ignored -> new StageDraft(capture()));
	}

	/** Rebind after a stage transition without touching the new state's shared offset objects. */
	public void refresh() {
		final PlayerConfig profile = playerSupplier.get();
		if (profile != boundProfile) {
			drafts.clear();
		} else {
			final StageDraft previous = drafts.get(boundSlot);
			if (previous != null && !previous.restoreFailed && activeHeader != null) {
				previous.remember(capture());
				if (currentBinding()) return;
			}
		}
		refresh(profile == boundProfile);
		final StageDraft draft = drafts.get(boundSlot);
		if (draft != null && currentBinding() && boundState.canSwitchSkinFromMenu()) {
			// A temporarily missing asset must not silently discard earlier work or
			// let a later Save write a selection the player could not review.
			draft.restoreFailed = !preview(draft.preview);
			if (draft.restoreFailed) showRestoreFailure(draft);
			else draft.reloaded = true;
		}
	}

	private void showRestoreFailure(StageDraft draft) {
		setStatus(MenuI18n.tf("skin.live.restoreFailed", skinDisplayName(draft.preview.header())), true);
	}

	private boolean canEditPreview() {
		if (!currentBinding() || !boundState.canSwitchSkinFromMenu()) return false;
		final StageDraft draft = drafts.get(boundSlot);
		if (draft == null || !draft.restoreFailed) return true;
		showRestoreFailure(draft);
		return false;
	}

	private void refresh(boolean revertPendingLiveOffsets) {
		refresh(revertPendingLiveOffsets, null);
	}

	private void refresh(boolean revertPendingLiveOffsets, SkinConfig.Property previewProperty) {
		final MainState nextState = stateSupplier.get();
		final Skin nextSkin = nextState != null ? nextState.getSkin() : null;
		// Only revert unsaved live offsets when still bound to the exact same screen and skin instance;
		// after a committed swap or cross-screen transition, stale snapshots must never overwrite live offsets.
		if (revertPendingLiveOffsets && currentBinding()) {
			revertLiveOffsetsOnly();
		}
		authorGroups = List.of();
		options.clear();
		files.clear();
		numbers.clear();
		offsets.clear();
		if (previewProperty == null) {
			availableSkins = List.of();
			activeSkinIndex = -1;
			selectedSkinIndex = -1;
		}
		boundProfile = playerSupplier.get();
		boundState = nextState;
		boundSkin = nextSkin;
		activeHeader = boundSkin != null ? boundSkin.header : null;
		activeSkinType = boundState != null ? boundState.getActiveSkinType() : null;
		activePlaySide = boundState != null && boundState.getActiveSkinPlaySide() != null
				? boundState.getActiveSkinPlaySide()
				: PlaySide.P1;
		activeSkinPath = resolveActiveSkinPath();
		boundSlot = new Slot(activeSkinType, boundProfile != null && boundProfile.isIndependentPlaySides()
				&& PlaySide.supports(activeSkinType) ? activePlaySide : PlaySide.P1);
		baseProperty = SkinCustomization.resolveJsonFileLabels(activeHeader,
				previewProperty != null ? previewProperty : resolveBaseProperty());
		clearStatus();
		loadLayoutFromProfileIfNeeded();

		if (boundState == null || !boundState.canSwitchSkinFromMenu() || boundSkin == null) {
			setStatus(MenuI18n.t("skin.status.unsupported"), true);
			return;
		}

		// Previewing a single option must not rediscover the entire skin library.
		if (previewProperty == null) {
			populateAvailableSkins();
		} else {
			for (int i = 0; i < availableSkins.size(); i++) {
				if (matchesActiveHeader(availableSkins.get(i))) {
					activeSkinIndex = selectedSkinIndex = i;
					break;
				}
			}
		}
		if (activeHeader != null) {
			populateOptions(activeHeader, baseProperty);
			populateFiles(activeHeader, baseProperty);
			populateNumbers(activeHeader, baseProperty);
			populateOffsets(activeHeader, boundSkin, baseProperty);
			authorGroups = collectAuthorGroups(activeHeader);
		}
	}

	/** A failed reload leaves both the displayed skin and the last successful draft intact. */
	private boolean preview(Selection change) {
		if (!currentBinding() || !boundState.canSwitchSkinFromMenu()) {
			setStatus(MenuI18n.t("skin.status.cannotApply"), true);
			return false;
		}
		final boolean same = matchesActiveHeader(change.header());
		if (!boundState.previewInGameMenuSkinChange(same ? null : change.header(), change.property().candidateFor(null))) {
			setStatus(MenuI18n.t(same ? "skin.status.applyFailed" : "skin.status.switchFailed"), true);
			return false;
		}
		refresh(false, change.property());
		return true;
	}

	private boolean changePreview(Selection change, StageDraft draft) {
		if (!preview(change)) return false;
		draft.reloaded = true;
		draft.remember(capture());
		drafts.put(boundSlot, draft);
		return true;
	}

	private StageDraft candidateDraft() {
		final StageDraft draft = drafts.get(boundSlot);
		return draft != null ? draft : new StageDraft(capture());
	}

	boolean previewSkin(int index) {
		if (!canEditPreview() || index < 0 || index >= availableSkins.size()) return false;
		final SkinHeader target = availableSkins.get(index);
		if (matchesActiveHeader(target)) return true;
		if (target.getPath() == null) return false;
		final StageDraft draft = candidateDraft();
		draft.remember(capture());
		final String path = target.getPath().toString();
		SkinConfig.Property property = draft.find(path);
		if (property == null) property = savedProperty(path);
		return changePreview(new Selection(target, property), draft);
	}

	boolean previewOption(int row, int index) {
		if (!canEditPreview() || row < 0 || row >= options.size()) return false;
		final MutableOption item = options.get(row);
		if (index == item.selectedIndex) return true;
		final StageDraft draft = candidateDraft();
		if (!selectOption(row, index)) return false;
		final Selection candidate = capture();
		item.selectedIndex = item.initialIndex;
		return changePreview(candidate, draft);
	}

	boolean previewFile(int row, int index) {
		if (!canEditPreview() || row < 0 || row >= files.size()) return false;
		final MutableFile item = files.get(row);
		if (index == item.selectedIndex) return true;
		final StageDraft draft = candidateDraft();
		if (!selectFile(row, index)) return false;
		final Selection candidate = capture();
		item.selectedIndex = item.initialIndex;
		return changePreview(candidate, draft);
	}

	boolean previewNumber(int row, int value) {
		if (!canEditPreview() || row < 0 || row >= numbers.size()) return false;
		final MutableNumber item = numbers.get(row);
		final int clamped = item.definition.clamp(value);
		if (clamped == item.value) return true;
		final StageDraft draft = candidateDraft();
		item.value = clamped;
		final Selection candidate = capture();
		item.value = item.initial;
		return changePreview(candidate, draft);
	}

	private static final java.util.regex.Pattern PERCENT_RANGE = java.util.regex.Pattern.compile(
			"[(（]\\s*0\\s*(?:[~～–-]\\s*100\\b|:\\s*[^0-9,()]+,\\s*100\\s*:)");

	boolean percentAxis(int row, int axis) {
		return axis == AXIS_A && row >= 0 && row < offsets.size()
				&& offsets.get(row).definition.name != null
				&& PERCENT_RANGE.matcher(offsets.get(row).definition.name).find();
	}

	private static final java.util.regex.Pattern CUSTOM_ONLY = java.util.regex.Pattern.compile(
			"(?i)\\s+custom\\s*[(（][^()]*\\bcustom\\s+only\\b");

	/** Only honor an explicit 'Custom only' hint with a matching choice from this skin. */
	String requiredCustomChoice(int row) {
		if (row < 0 || row >= offsets.size()) return null;
		String label = offsets.get(row).definition.name;
		if (label == null) return null;
		var marker = CUSTOM_ONLY.matcher(label);
		if (!marker.find()) return null;
		final String target = label.substring(0, marker.start()).trim();
		MutableOption result = null;
		for (var option : options) {
			if (option.name != null && (target.equals(option.name) || target.endsWith(" " + option.name))
					&& option.labels.stream().anyMatch(s -> s.startsWith("Custom"))
					&& (result == null || option.name.length() > result.name.length())) {
				result = option;
			}
		}
		return result == null || result.currentLabel().startsWith("Custom") ? null : result.name;
	}

	boolean reloadForOffset(int row, int axis) {
		return boundSkin != null && row >= 0 && row < offsets.size()
				&& boundSkin.readsOffsetAtLoad(offsets.get(row).definition.id, axis);
	}

	boolean previewOffset(int row, int axis, int value) {
		if (!canEditPreview() || row < 0 || row >= offsets.size() || !offsets.get(row).isEnabled(axis)) return false;
		final MutableOffset offset = offsets.get(row);
		if (requiredCustomChoice(row) != null) return false;
		if (percentAxis(row, axis)) value = Math.max(0, Math.min(100, value));
		if (offset.values[axis] == value) return true;
		if (reloadForOffset(row, axis)) {
			final StageDraft draft = candidateDraft();
			final int previous = offset.values[axis];
			offset.values[axis] = Math.max(OFFSET_MIN, Math.min(OFFSET_MAX, value));
			final Selection candidate = capture();
			offset.values[axis] = previous;
			return changePreview(candidate, draft);
		}
		final StageDraft draft = startDraft();
		final boolean changed = stepOffset(row, axis, value - offset.values[axis]);
		if (!draft.reloaded && !hasUnsavedOffsetEdits()) drafts.remove(boundSlot);
		return changed;
	}

	/** Reset this screen only. Other screens remain pending until save or discard. */
	boolean resetPreview() {
		final StageDraft draft = drafts.get(boundSlot);
		if (draft != null && draft.reloaded && !draft.restoreFailed) {
			if (!preview(draft.original)) return false;
		} else if (currentBinding()) {
			restoreRows();
		}
		drafts.remove(boundSlot);
		setStatus(MenuI18n.t("skin.status.reverted"), false);
		return true;
	}

	boolean isPersistent() {
		return boundState != null && boundState.main != null && boundState.main.isPersistentSkinDrawerActive();
	}

	boolean savePreviews() {
		if (!currentBinding() || !boundState.canSwitchSkinFromMenu()) {
			setStatus(MenuI18n.t("skin.status.cannotApply"), true);
			return false;
		}
		if (!hasPendingChanges()) return true;
		final List<MainState.PendingSkinStageCommit> others = new ArrayList<>();
		for (var entry : drafts.entrySet()) {
			if (entry.getValue().restoreFailed) {
				showRestoreFailure(entry.getValue());
				return false;
			}
			final Slot slot = entry.getKey();
			if (slot.equals(boundSlot)) continue;
			final Selection selection = entry.getValue().preview;
			if (selection.header().getPath() == null) {
				setStatus(MenuI18n.t("skin.live.saveFailed"), true);
				return false;
			}
			others.add(new MainState.PendingSkinStageCommit(slot.type(), slot.side(),
					selection.header().getPath().toString(), selection.property()));
		}
		final boolean here = drafts.containsKey(boundSlot) || hasUnsavedOffsetEdits();
		final SkinConfig.Property property = here ? buildDraftProperty() : null;
		boolean committed;
		try {
			committed = boundState.commitInGameMenuSkinPreview(here ? activeHeader : null, property, others);
		} catch (RuntimeException failure) {
			if (!boundState.wasLastMenuSkinPersistFailed()) throw failure;
			java.util.logging.Logger.getGlobal().log(java.util.logging.Level.WARNING, "Skin save failed", failure);
			committed = false;
		}
		if (!committed) {
			setStatus(MenuI18n.t("skin.live.saveFailed"), true);
			return false;
		}
		drafts.clear();
		// A subsequent close must not restore a pre-save offset snapshot.
		if (here) {
			// Saving intentionally skips reload. Keep the loaded skin's own offset table in sync
			// so opening the drawer again sees the committed numbers, not the last load.
			if (boundSkin.getOffset() != null) {
				for (MutableOffset row : offsets) {
					if (row.isDirty()) boundSkin.getOffset().put(row.definition.id, row.toConfigOffset());
				}
			}
			refresh(false, property);
		}
		clearStatus();
		return true;
	}

	boolean discardPreviews() {
		if (!resetPreview()) return false;
		drafts.clear();
		return true;
	}

	public void cancel() {
		discardPreviews();
	}

	private void restoreRows() {
		for (MutableOffset offset : offsets) {
			offset.revertAll();
		}
		for (MutableOption option : options) {
			option.selectedIndex = option.initialIndex;
		}
		for (MutableFile file : files) {
			file.selectedIndex = file.initialIndex;
		}
		for (MutableNumber number : numbers) {
			number.value = number.initial;
		}
		selectedSkinIndex = activeSkinIndex;
	}

	/**
	 * Applies either a switch to a different skin or updated custom options/files/offsets for the current skin.
	 * On failure, keeps the previous skin and restores clean live offsets.
	 */
	public boolean applyLive() {
		if (boundState == null || !boundState.canSwitchSkinFromMenu()) {
			setStatus(MenuI18n.t("skin.status.cannotApply"), true);
			return false;
		}

		final boolean switching = isSwitchingToDifferentSkin();
		final SkinHeader target = switching && selectedSkinIndex >= 0 && selectedSkinIndex < availableSkins.size()
				? availableSkins.get(selectedSkinIndex)
				: null;
		final SkinConfig.Property draft = switching ? null : buildDraftProperty();

		// Ensure tryReplaceSkin snapshots clean pre-edit offsets so any failure rolls back atomically.
		revertLiveOffsetsOnly();

		final long applyStartNs = System.nanoTime();
		final boolean applied = boundState.applyInGameMenuSkinChange(target, draft);
		final long loadMs = Math.max(0L, boundState.getLastMenuSkinLoadMs());
		final long replaceMs = Math.max(0L, boundState.getLastMenuSkinReplaceMs());
		final long persistMs = Math.max(0L, boundState.getLastMenuSkinPersistMs());
		final long totalMs = Math.max(
				Math.max(0L, (System.nanoTime() - applyStartNs) / 1_000_000L),
				loadMs + replaceMs + persistMs);
		lastApplyTiming = new ApplyTimingReport(loadMs, replaceMs, persistMs, totalMs);
		if (applied) {
			final boolean persistFailed = boundState.wasLastMenuSkinPersistFailed();
			final String appliedName = target != null ? skinDisplayName(target) : getActiveSkinName();
			// Discard old skin offset snapshots BEFORE re-binding so the newly applied skin's
			// live offsets (including newly applied values or cleared offsets) are never overwritten.
			offsets.clear();
			refresh(false);
			if (persistFailed) {
				setStatus(switching
						? MenuI18n.tf("skin.status.switchedSaveFailed", appliedName)
						: MenuI18n.t("skin.status.appliedSaveFailed"), true);
				return false;
			}
			setStatus(switching
					? MenuI18n.tf("skin.status.switched", appliedName)
					: MenuI18n.tf("skin.status.applied", appliedName), false);
			return true;
		}
		// Keep previous skin and clean original offsets; reset draft offset values to match restored live offsets.
		for (MutableOffset offset : offsets) {
			offset.revertAll();
		}
		setStatus(MenuI18n.t(switching ? "skin.status.switchFailed" : "skin.status.applyFailed"), true);
		return false;
	}

	public boolean hasUnsavedOffsetEdits() {
		for (MutableOffset offset : offsets) {
			if (offset.isDirty()) {
				return true;
			}
		}
		return false;
	}

	public boolean hasPendingChanges() {
		if (!drafts.isEmpty() || isSwitchingToDifferentSkin() || hasUnsavedOffsetEdits()) {
			return true;
		}
		for (MutableOption option : options) {
			if (option.selectedIndex != option.initialIndex) {
				return true;
			}
		}
		for (MutableNumber number : numbers) {
			if (number.value != number.initial) {
				return true;
			}
		}
		for (MutableFile file : files) {
			if (file.selectedIndex != file.initialIndex) {
				return true;
			}
		}
		return false;
	}

	// ---- Status & Screen Metadata --------------------------------------------------------------

	public String getStatusMessage() {
		return statusMessage;
	}

	public boolean isStatusError() {
		return statusError;
	}

	public ApplyTimingReport getLastApplyTiming() {
		return lastApplyTiming;
	}

	String drawerContext() {
		String side = (activePlaySide == null ? PlaySide.P1 : activePlaySide).label();
		if (boundState instanceof BMSPlayer && activeSkinType != null && activeSkinType.getMode() != null) {
			return MenuI18n.t("skin.screen.play") + "    /    "
					+ InGameMenuOverlay.modeLabel(activeSkinType.getMode()) + " · " + side;
		}
		return getScreenLabel() + "    /    " + side;
	}

	public String getScreenLabel() {
		if (boundState instanceof BMSPlayer) {
			return activeSkinType != null
					? MenuI18n.tf("skin.screen.playType", activeSkinType.getName())
					: MenuI18n.t("skin.screen.play");
		}
		if (boundState instanceof MusicSelector) {
			return MenuI18n.t("skin.screen.select");
		}
		if (boundState instanceof MusicResult) {
			return MenuI18n.t("skin.screen.result");
		}
		if (boundState instanceof CourseResult) {
			return MenuI18n.t("skin.screen.courseResult");
		}
		return activeSkinType != null ? activeSkinType.getName() : MenuI18n.t("skin.screen.default");
	}

	public String getSideLabel() {
		return activePlaySide != null ? activePlaySide.name() : PlaySide.P1.name();
	}

	public String getActiveSkinName() {
		if (activeHeader != null) {
			return skinDisplayName(activeHeader);
		}
		if (activeSkinPath != null && !activeSkinPath.isEmpty()) {
			return Path.of(activeSkinPath).getFileName().toString();
		}
		return MenuI18n.t("skin.currentFallback");
	}

	String drawerSkinName() {
		final String name = getSelectedSkinName();
		final SkinHeader shown = selectedSkinIndex >= 0 && selectedSkinIndex < availableSkins.size()
				? availableSkins.get(selectedSkinIndex) : activeHeader;
		if (shown != null && shown.getPath() != null && ("beatoraja default".equalsIgnoreCase(name)
				|| "beatoraja default (lua)".equalsIgnoreCase(name))) {
			return "Default / " + shown.getPath().getFileName();
		}
		return name;
	}

	public String getSelectedSkinName() {
		if (selectedSkinIndex >= 0 && selectedSkinIndex < availableSkins.size()) {
			return skinDisplayName(availableSkins.get(selectedSkinIndex));
		}
		return getActiveSkinName();
	}

	public boolean isSwitchingToDifferentSkin() {
		if (selectedSkinIndex < 0 || selectedSkinIndex >= availableSkins.size()) {
			return false;
		}
		if (selectedSkinIndex == activeSkinIndex) {
			return false;
		}
		final SkinHeader selected = availableSkins.get(selectedSkinIndex);
		if (selected == activeHeader) {
			return false;
		}
		if (selected.getPath() != null && activeSkinPath != null) {
			return !SkinCatalog.samePath(selected.getPath().toString(), activeSkinPath);
		}
		return true;
	}

	public List<SkinHeader> getAvailableSkins() {
		return availableSkins;
	}

	public List<String> getAvailableSkinNames() {
		if (availableSkins.isEmpty()) {
			return List.of();
		}
		final List<String> names = new ArrayList<>(availableSkins.size());
		for (SkinHeader header : availableSkins) {
			names.add(skinDisplayName(header));
		}
		return List.copyOf(names);
	}

	public int getSelectedSkinIndex() {
		return selectedSkinIndex;
	}

	public boolean stepSkin(int direction) {
		if (availableSkins.size() <= 1 || direction == 0) {
			if (availableSkins.size() <= 1) {
				setStatus(MenuI18n.t("skin.status.noOtherSkins"), false);
			}
			return false;
		}
		final int base = selectedSkinIndex < 0 ? 0 : selectedSkinIndex;
		final int next = Math.floorMod(base + (direction > 0 ? 1 : -1), availableSkins.size());
		return selectSkin(next);
	}

	public boolean selectSkin(int index) {
		return selectSkinIndex(index);
	}

	public boolean selectSkinIndex(int index) {
		if (index < 0 || index >= availableSkins.size()) {
			return false;
		}
		selectedSkinIndex = index;
		if (isSwitchingToDifferentSkin()) {
			setStatus(MenuI18n.tf("skin.status.pendingSwitch", getSelectedSkinName()), false);
		} else {
			setStatus(MenuI18n.tf("skin.status.currentSkin", getActiveSkinName()), false);
		}
		return true;
	}

	// ---- Native Skin Options / Files / Offsets -------------------------------------------------

	public List<OptionRow> getOptionRows() {
		final List<OptionRow> rows = new ArrayList<>(options.size());
		for (MutableOption opt : options) {
			rows.add(opt.toRow());
		}
		return rows;
	}

	public boolean stepOption(int rowIndex, int delta) {
		if (rowIndex < 0 || rowIndex >= options.size() || delta == 0) {
			return false;
		}
		final MutableOption opt = options.get(rowIndex);
		if (opt.labels.isEmpty()) {
			return false;
		}
		final int next = opt.selectedIndex < 0
				? (delta > 0 ? 0 : opt.labels.size() - 1)
				: Math.floorMod(opt.selectedIndex + (delta > 0 ? 1 : -1), opt.labels.size());
		return selectOption(rowIndex, next);
	}

	public boolean selectOption(int rowIndex, int optionIndex) {
		if (rowIndex < 0 || rowIndex >= options.size()) {
			return false;
		}
		final MutableOption opt = options.get(rowIndex);
		if (optionIndex < 0 || optionIndex >= opt.labels.size()) {
			return false;
		}
		opt.selectedIndex = optionIndex;
		setStatus(MenuI18n.tf("skin.status.optionChanged", opt.name, opt.currentLabel()), false);
		return true;
	}

	public List<FileRow> getFileRows() {
		final List<FileRow> rows = new ArrayList<>(files.size());
		for (MutableFile file : files) {
			rows.add(file.toRow());
		}
		return rows;
	}

	public boolean stepFile(int rowIndex, int delta) {
		if (rowIndex < 0 || rowIndex >= files.size() || delta == 0) {
			return false;
		}
		final MutableFile file = files.get(rowIndex);
		if (file.choices.isEmpty()) {
			return false;
		}
		final int next = file.selectedIndex < 0
				? (delta > 0 ? 0 : file.choices.size() - 1)
				: Math.floorMod(file.selectedIndex + (delta > 0 ? 1 : -1), file.choices.size());
		return selectFile(rowIndex, next);
	}

	public boolean selectFile(int rowIndex, int choiceIndex) {
		if (rowIndex < 0 || rowIndex >= files.size()) {
			return false;
		}
		final MutableFile file = files.get(rowIndex);
		if (choiceIndex < 0 || choiceIndex >= file.choices.size()) {
			return false;
		}
		file.selectedIndex = choiceIndex;
		setStatus(MenuI18n.tf("skin.status.optionChanged", file.name, file.currentChoice()), false);
		return true;
	}

	public List<NumberRow> getNumberRows() {
		final List<NumberRow> rows = new ArrayList<>(numbers.size());
		for (MutableNumber number : numbers) {
			final SkinHeader.CustomNumber def = number.definition;
			rows.add(new NumberRow(def.name, def.min, def.max, number.value));
		}
		return rows;
	}

	public List<OffsetRow> getOffsetRows() {
		final List<OffsetRow> rows = new ArrayList<>(offsets.size());
		for (MutableOffset offset : offsets) {
			rows.add(offset.toRow());
		}
		return rows;
	}

	/**
	 * Adjusts one enabled axis ({@code 0..5 = X/Y/W/H/R/A}) of an offset row and updates the live
	 * {@link SkinOffset} immediately for instant visual feedback.
	 */
	public boolean stepOffset(int rowIndex, int axisIndex, int delta) {
		if (rowIndex < 0 || rowIndex >= offsets.size() || axisIndex < 0 || axisIndex >= AXIS_COUNT || delta == 0) {
			return false;
		}
		final MutableOffset offset = offsets.get(rowIndex);
		if (!offset.step(axisIndex, delta)) {
			return false;
		}
		setStatus(MenuI18n.tf("skin.status.offsetPreview",
				offset.definition.name, AXIS_LABELS[axisIndex], offset.values[axisIndex]), false);
		return true;
	}

	// ---- Floating Draggable Panel Geometry -----------------------------------------------------

	public float getPanelX() {
		return panelX;
	}

	public float getPanelY() {
		return panelY;
	}

	public float getPanelWidth() {
		return panelWidth;
	}

	public float getPanelHeight() {
		return panelHeight;
	}

	public float getPanelScale() {
		loadLayoutFromProfileIfNeeded();
		return panelScale;
	}

	public boolean hasUserPosition() {
		loadLayoutFromProfileIfNeeded();
		return hasUserPosition;
	}

	public boolean hasUserSize() {
		loadLayoutFromProfileIfNeeded();
		return hasUserSize;
	}

	public void setPanelScale(float scale) {
		loadLayoutFromProfileIfNeeded();
		panelScale = FloatingPanelLayout.clampUserScale(scale);
	}

	public void setPanelSize(float width, float height) {
		if (Float.isFinite(width) && width > 0f) {
			panelWidth = width;
		}
		if (Float.isFinite(height) && height > 0f) {
			panelHeight = height;
		}
	}

	public void setPanelPosition(float x, float y, float viewportWidth, float viewportHeight) {
		loadLayoutFromProfileIfNeeded();
		if (Float.isFinite(x)) {
			panelX = x;
		}
		if (Float.isFinite(y)) {
			panelY = y;
		}
		clampToViewport(viewportWidth, viewportHeight);
		preferredPanelX = panelX;
		preferredPanelY = panelY;
		hasUserPosition = true;
	}

	public void setUserPanelBounds(float x, float y, float width, float height,
			float viewportWidth, float viewportHeight) {
		loadLayoutFromProfileIfNeeded();
		panelWidth = FloatingPanelLayout.clampWidth(width, viewportWidth);
		panelHeight = FloatingPanelLayout.clampHeight(height, viewportHeight);
		panelX = FloatingPanelLayout.clampX(x, panelWidth, viewportWidth);
		panelY = FloatingPanelLayout.clampY(y, panelHeight, viewportHeight);
		preferredPanelX = panelX;
		preferredPanelY = panelY;
		preferredPanelWidth = panelWidth;
		preferredPanelHeight = panelHeight;
		hasUserPosition = true;
		hasUserSize = true;
	}

	/**
	 * Applies persisted or default right-edge drawer geometry clamped to the current viewport
	 * WITHOUT overwriting stored preferred coordinates across temporary window shrinks
	 * ({@code 3840 -> 640 -> 3840}).
	 */
	public void applyViewportLayout(float viewportWidth, float viewportHeight,
			float defaultWidth, float defaultHeight) {
		loadLayoutFromProfileIfNeeded();
		if (!hasUserPosition && !hasUserSize) {
			panelWidth = drawerWidth(viewportWidth);
			panelHeight = defaultDrawerHeight(viewportHeight);
			panelX = defaultDrawerX(viewportWidth, panelWidth);
			panelY = 0f;
			clampToViewport(viewportWidth, viewportHeight);
			return;
		}
		final float targetW = hasUserSize ? preferredPanelWidth : defaultDrawerWidth(viewportWidth);
		final float targetH = hasUserSize ? preferredPanelHeight : defaultHeight;
		panelWidth = FloatingPanelLayout.clampWidth(targetW, viewportWidth);
		panelHeight = FloatingPanelLayout.clampHeight(targetH, viewportHeight);
		panelX = hasUserPosition ? preferredPanelX : defaultDrawerX(viewportWidth, panelWidth);
		panelY = hasUserPosition ? preferredPanelY : DEFAULT_PANEL_Y;
		clampToViewport(viewportWidth, viewportHeight);
	}

	public void commitPanelLayout() {
		loadLayoutFromProfileIfNeeded();
		final PlayerConfig profile = playerSupplier.get();
		if (profile == null) {
			return;
		}
		final FloatingPanelLayout.FloatingPanelPrefs prefs = profile.getSkinPanelLayout();
		prefs.setX(preferredPanelX);
		prefs.setY(preferredPanelY);
		prefs.setWidth(preferredPanelWidth);
		prefs.setHeight(preferredPanelHeight);
		prefs.setScale(panelScale);
		prefs.setHasPosition(hasUserPosition);
		prefs.setHasSize(hasUserSize);
		prefs.validate();
		persistProfileLayout(profile);
	}

	public void resetPanelLayout(float viewportWidth, float viewportHeight) {
		preferredDockedWidth = 0f;
		final float drawerW = defaultDrawerWidth(viewportWidth);
		final float drawerH = defaultDrawerHeight(viewportHeight);
		final float drawerX = defaultDrawerX(viewportWidth, drawerW);
		panelX = drawerX;
		panelY = 0f;
		panelWidth = drawerW;
		panelHeight = drawerH;
		panelScale = FloatingPanelLayout.DEFAULT_USER_SCALE;
		preferredPanelX = drawerX;
		preferredPanelY = 0f;
		preferredPanelWidth = drawerW;
		preferredPanelHeight = drawerH;
		hasUserPosition = false;
		hasUserSize = false;
		applyViewportLayout(viewportWidth, viewportHeight, drawerW, drawerH);
		final PlayerConfig profile = playerSupplier.get();
		if (profile != null) {
			loadedLayoutProfile = profile;
			profile.getSkinPanelLayout().reset();
			persistProfileLayout(profile);
		}
		setStatus(MenuI18n.t("floating.status.layoutReset"), false);
	}

	public void clampToViewport(float viewportWidth, float viewportHeight) {
		if (Float.isFinite(viewportWidth) && viewportWidth > 0f) {
			final float maxX = Math.max(0f, viewportWidth - panelWidth);
			panelX = Math.max(0f, Math.min(maxX, panelX));
		}
		if (Float.isFinite(viewportHeight) && viewportHeight > 0f) {
			final float maxY = Math.max(0f, viewportHeight - panelHeight);
			panelY = Math.max(0f, Math.min(maxY, panelY));
		}
	}

	public void dragBy(float dx, float dy, float viewportWidth, float viewportHeight) {
		if (Float.isFinite(dx)) {
			panelX += dx;
		}
		if (Float.isFinite(dy)) {
			panelY += dy;
		}
		clampToViewport(viewportWidth, viewportHeight);
		preferredPanelX = panelX;
		preferredPanelY = panelY;
		hasUserPosition = true;
	}

	void adjustPositionWithoutUserPin(float dx, float dy, float viewportWidth, float viewportHeight) {
		if (Float.isFinite(dx)) {
			panelX += dx;
		}
		if (Float.isFinite(dy)) {
			panelY += dy;
		}
		clampToViewport(viewportWidth, viewportHeight);
		if (hasUserPosition) {
			preferredPanelX = panelX;
			preferredPanelY = panelY;
		}
	}

	private void loadLayoutFromProfileIfNeeded() {
		final PlayerConfig profile = playerSupplier.get();
		if (profile == null || profile == loadedLayoutProfile) {
			return;
		}
		loadedLayoutProfile = profile;
		if (drawerSession) {
			startDocked();
			return;
		}
		final FloatingPanelLayout.FloatingPanelPrefs prefs = profile.getSkinPanelLayout();
		prefs.validate();
		panelScale = prefs.getScale();
		hasUserPosition = prefs.isHasPosition();
		hasUserSize = prefs.isHasSize();
		preferredPanelX = hasUserPosition ? prefs.getX() : DEFAULT_PANEL_X;
		preferredPanelY = hasUserPosition ? prefs.getY() : DEFAULT_PANEL_Y;
		preferredPanelWidth = hasUserSize ? prefs.getWidth() : DEFAULT_PANEL_WIDTH;
		preferredPanelHeight = hasUserSize ? prefs.getHeight() : DEFAULT_PANEL_HEIGHT;
		panelX = preferredPanelX;
		panelY = preferredPanelY;
		panelWidth = preferredPanelWidth;
		panelHeight = preferredPanelHeight;
	}

	private boolean persistProfileLayout(PlayerConfig profile) {
		if (profile == null || PreviewGuard.blocks("player config write")) {
			return false;
		}
		Config cfg = configSupplier != null ? configSupplier.get() : null;
		if (cfg == null && boundState != null && boundState.resource != null) {
			cfg = boundState.resource.getConfig();
		}
		return cfg != null && cfg.getPlayerpath() != null
				&& PlayerConfig.writeWithResult(cfg.getPlayerpath(), profile);
	}

	// ---- Internal Helpers ----------------------------------------------------------------------

	private void revertLiveOffsetsOnly() {
		for (MutableOffset offset : offsets) {
			offset.revertLiveOnly();
		}
	}

	private String resolveActiveSkinPath() {
		if (activeHeader != null && activeHeader.getPath() != null) {
			return activeHeader.getPath().toString();
		}
		final PlayerConfig profile = playerSupplier.get();
		if (profile != null && activeSkinType != null) {
			final SkinConfig configured = profile.getSkinConfig(activeSkinType, activePlaySide);
			if (configured != null && configured.getPath() != null && !configured.getPath().isEmpty()) {
				return configured.getPath();
			}
			final SkinConfig.Default def = SkinConfig.Default.get(activeSkinType);
			if (def != null) {
				return def.path;
			}
		}
		return null;
	}

	private SkinConfig.Property savedProperty(String path) {
		if (boundProfile != null) {
			final SkinConfig configured = boundProfile.getSkinConfig(activeSkinType, activePlaySide);
			if (configured != null && configured.getProperties() != null && SkinCatalog.samePath(configured.getPath(), path)) {
				return configured.getProperties();
			}
			final SkinConfig[] history = boundProfile.getSkinHistory(activePlaySide);
			if (history == null) return new SkinConfig.Property();
			for (SkinConfig entry : history) {
				if (entry != null && entry.getProperties() != null && SkinCatalog.samePath(entry.getPath(), path)) {
					final SkinConfig.Property historyProperty = entry.getProperties();
					return historyProperty.candidateFor(historyProperty.getPendingSelection());
				}
			}
		}
		return new SkinConfig.Property();
	}

	private SkinConfig.Property resolveBaseProperty() {
		final PlayerConfig profile = playerSupplier.get();
		if (profile != null && activeSkinType != null) {
			final SkinConfig configured = profile.getSkinConfig(activeSkinType, activePlaySide);
			if (configured != null && configured.getProperties() != null) {
				return configured.getProperties();
			}
		}
		return new SkinConfig.Property();
	}

	private void populateAvailableSkins() {
		final List<SkinHeader> discovered = skinChoicesSupplier.get();
		final List<SkinHeader> list = new ArrayList<>();
		int foundActive = -1;
		if (discovered != null) {
			for (SkinHeader header : discovered) {
				if (header == null) {
					continue;
				}
				if (foundActive < 0 && matchesActiveHeader(header)) {
					foundActive = list.size();
				}
				list.add(header);
			}
		}
		if (foundActive < 0 && activeHeader != null) {
			list.add(0, activeHeader);
			foundActive = 0;
		}
		availableSkins = List.copyOf(list);
		activeSkinIndex = foundActive >= 0 ? foundActive : (availableSkins.isEmpty() ? -1 : 0);
		selectedSkinIndex = activeSkinIndex;
	}

	private boolean matchesActiveHeader(SkinHeader candidate) {
		if (candidate == activeHeader) {
			return true;
		}
		if (activeSkinPath != null && candidate.getPath() != null) {
			return SkinCatalog.samePath(activeSkinPath, candidate.getPath().toString());
		}
		return false;
	}

	private void populateOptions(SkinHeader header, SkinConfig.Property property) {
		final Map<String, Integer> stored = new LinkedHashMap<>();
		if (property != null && property.getOption() != null) {
			for (SkinConfig.Option opt : property.getOption()) {
				if (opt != null && opt.name != null) {
					stored.put(opt.name, opt.value);
				}
			}
		}
		for (SkinHeader.CustomOption co : header.getCustomOptions()) {
			if (co == null || co.option == null || co.contents == null) {
				continue;
			}
			final int length = Math.min(co.option.length, co.contents.length);
			if (length == 0) {
				continue;
			}
			final List<String> labels = new ArrayList<>(length + 1);
			final int[] values = new int[length + 1];
			final int current = stored.containsKey(co.name)
					? stored.get(co.name)
					: (co.getSelectedOption() != OPTION_RANDOM_VALUE ? co.getSelectedOption() : co.getDefaultOption());
			int selected = -1;
			for (int i = 0; i < length; i++) {
				labels.add(co.contents[i] != null ? co.contents[i] : String.valueOf(co.option[i]));
				values[i] = co.option[i];
				if (current == co.option[i]) {
					selected = i;
				}
			}
			labels.add("Random");
			values[length] = OPTION_RANDOM_VALUE;
			if (current == OPTION_RANDOM_VALUE) {
				selected = length;
			}
			options.add(new MutableOption(co, labels, values, selected));
		}
	}

	private void populateFiles(SkinHeader header, SkinConfig.Property property) {
		final Map<String, String> stored = new LinkedHashMap<>();
		if (property != null && property.getFile() != null) {
			for (SkinConfig.FilePath fp : property.getFile()) {
				if (fp != null && fp.name != null && fp.path != null) {
					stored.put(fp.name, fp.path);
				}
			}
		}
		for (SkinHeader.CustomFile cf : header.getCustomFiles()) {
			if (cf == null || cf.name == null) {
				continue;
			}
			final List<String> choices = new ArrayList<>(SkinCustomization.fileChoices(cf));
			if (choices.isEmpty()) {
				continue;
			}
			final String current = stored.containsKey(cf.name)
					? stored.get(cf.name)
					: (cf.getSelectedFilename() != null && !cf.getSelectedFilename().isEmpty()
							? cf.getSelectedFilename()
							: SkinCustomization.defaultFile(cf, choices));
			choices.add(SkinCustomization.RANDOM_FILE);
			final int selected = current != null ? choices.indexOf(current) : -1;
			files.add(new MutableFile(cf, choices, selected));
		}
	}

	private void populateNumbers(SkinHeader header, SkinConfig.Property property) {
		final Map<String, Integer> stored = new LinkedHashMap<>();
		for (SkinConfig.NumberValue entry : property.getNumber()) {
			if (entry != null && entry.name != null) {
				stored.put(entry.name, entry.value);
			}
		}
		for (SkinHeader.CustomNumber def : header.getCustomNumbers()) {
			if (def != null && def.name != null) {
				numbers.add(new MutableNumber(def, stored.getOrDefault(def.name, def.getValue())));
			}
		}
	}

	private void populateOffsets(SkinHeader header, Skin skin, SkinConfig.Property property) {
		final Map<String, SkinConfig.Offset> storedByName = new LinkedHashMap<>();
		if (property != null && property.getOffset() != null) {
			for (SkinConfig.Offset off : property.getOffset()) {
				if (off != null && off.name != null) {
					storedByName.put(off.name, off);
				}
			}
		}
		for (SkinHeader.CustomOffset co : header.getCustomOffsets()) {
			if (co == null || co.name == null) {
				continue;
			}
			if (!co.x && !co.y && !co.w && !co.h && !co.r && !co.a) {
				continue;
			}
			SkinConfig.Offset source = skin != null && skin.getOffset() != null ? skin.getOffset().get(co.id) : null;
			if (source == null) {
				source = storedByName.get(co.name);
			}
			if (source == null) {
				source = co.getOffset();
			}
			final int[] initial = source != null
					? new int[] { source.x, source.y, source.w, source.h, source.r, source.a }
					: new int[AXIS_COUNT];
			final SkinOffset live = liveOffsetLookup.apply(co.id);
			offsets.add(new MutableOffset(co, initial, live));
		}
	}

	private SkinConfig.Property buildDraftProperty() {
		final SkinConfig.Property draft = baseProperty != null
				? baseProperty.candidateFor(null)
				: new SkinConfig.Property();

		// Merge custom options
		final Map<String, SkinConfig.Option> optMap = new LinkedHashMap<>();
		if (draft.getOption() != null) {
			for (SkinConfig.Option opt : draft.getOption()) {
				if (opt != null && opt.name != null) {
					final SkinConfig.Option copy = new SkinConfig.Option();
					copy.name = opt.name;
					copy.value = opt.value;
					optMap.put(opt.name, copy);
				}
			}
		}
		for (MutableOption opt : options) {
			if (!opt.hasValidSelection()) {
				continue;
			}
			final SkinConfig.Option entry = new SkinConfig.Option();
			entry.name = opt.name;
			entry.value = opt.selectedValue();
			optMap.put(opt.name, entry);
		}
		draft.setOption(optMap.values().toArray(SkinConfig.Option[]::new));

		// Merge custom files
		final Map<String, SkinConfig.FilePath> fileMap = new LinkedHashMap<>();
		if (draft.getFile() != null) {
			for (SkinConfig.FilePath fp : draft.getFile()) {
				if (fp != null && fp.name != null && fp.path != null) {
					final SkinConfig.FilePath copy = new SkinConfig.FilePath();
					copy.name = fp.name;
					copy.path = fp.path;
					fileMap.put(fp.name, copy);
				}
			}
		}
		for (MutableFile file : files) {
			if (!file.hasValidSelection()) {
				continue;
			}
			final SkinConfig.FilePath entry = new SkinConfig.FilePath();
			entry.name = file.name;
			entry.path = file.currentChoice();
			fileMap.put(file.name, entry);
		}
		draft.setFile(fileMap.values().toArray(SkinConfig.FilePath[]::new));

		final Map<String, SkinConfig.NumberValue> numberMap = new LinkedHashMap<>();
		for (SkinConfig.NumberValue number : draft.getNumber()) {
			if (number != null && number.name != null) {
				final SkinConfig.NumberValue entry = new SkinConfig.NumberValue();
				entry.name = number.name;
				entry.value = number.value;
				numberMap.put(entry.name, entry);
			}
		}
		for (MutableNumber number : numbers) {
			final SkinConfig.NumberValue entry = new SkinConfig.NumberValue();
			entry.name = number.definition.name;
			entry.value = number.value;
			numberMap.put(entry.name, entry);
		}
		draft.setNumber(numberMap.values().toArray(SkinConfig.NumberValue[]::new));

		// Merge custom offsets (all 6 axes)
		final Map<String, SkinConfig.Offset> offsetMap = new LinkedHashMap<>();
		if (draft.getOffset() != null) {
			for (SkinConfig.Offset off : draft.getOffset()) {
				if (off != null && off.name != null) {
					final SkinConfig.Offset copy = new SkinConfig.Offset();
					copy.name = off.name;
					copy.x = off.x;
					copy.y = off.y;
					copy.w = off.w;
					copy.h = off.h;
					copy.r = off.r;
					copy.a = off.a;
					offsetMap.put(off.name, copy);
				}
			}
		}
		for (MutableOffset offset : offsets) {
			offsetMap.put(offset.definition.name, offset.toConfigOffset());
		}
		draft.setOffset(offsetMap.values().toArray(SkinConfig.Offset[]::new));
		draft.setPendingSelection(null);
		return draft;
	}

	private static String skinDisplayName(SkinHeader header) {
		if (header == null) {
			return MenuI18n.t("skin.currentFallback");
		}
		if (header.getName() != null && !header.getName().isBlank()) {
			return header.getName();
		}
		return header.getPath() != null ? header.getPath().getFileName().toString() : MenuI18n.t("skin.currentFallback");
	}

	private void setStatus(String message, boolean error) {
		this.statusMessage = message != null ? message : "";
		this.statusError = error;
	}

	private void clearStatus() {
		this.statusMessage = "";
		this.statusError = false;
	}
}
