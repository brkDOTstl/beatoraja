package bms.player.beatoraja.menu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.InputEvent;
import com.badlogic.gdx.scenes.scene2d.InputListener;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.Touchable;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.ui.TextButton;
import com.badlogic.gdx.scenes.scene2d.utils.ClickListener;
import com.badlogic.gdx.scenes.scene2d.utils.Drawable;
import com.badlogic.gdx.utils.Align;

import bms.model.Mode;
import bms.player.beatoraja.pattern.FixedLaneShuffleModifier;
import bms.player.beatoraja.pattern.RandomTrainerConfig;

/**
 * Pure Scene2D custom widgets for the unified in-game settings center with refresh-rate-synced
 * procedural motion and zero idle animation overhead.
 */
final class MenuWidgets {

	@FunctionalInterface
	interface IntBiConsumer {
		void accept(int first, int second);
	}

	private static final float MAX_DT = 0.05f;
	private static final float SETTLE_EPS = 0.002f;
	private static final float KEY_SETTLE_PX = 0.25f;
	private static final float KEY_DRAG_THRESHOLD_PX = 3f;
	private static final float KEY_LIFT_PX = 5f;
	private static final float TOGGLE_SPEED = 20f;
	private static final float HALO_SPEED = 18f;
	private static final float KEY_MOTION_SPEED = 18f;

	private static int activeSliderDrags;
	private static int activeKeyDrags;
	private static final List<ScrollPane> heldScrollPanes = new ArrayList<>();

	private MenuWidgets() {
	}

	static boolean isAnySliderDragging() {
		return activeSliderDrags > 0;
	}

	static void resetSliderDrags() {
		activeSliderDrags = 0;
		if (activeKeyDrags == 0) {
			restoreAllHeldScrollPanes();
		}
	}

	static boolean isAnyKeyDragging() {
		return activeKeyDrags > 0;
	}

	static void resetKeyDrags() {
		activeKeyDrags = 0;
		if (activeSliderDrags == 0) {
			restoreAllHeldScrollPanes();
		}
	}

	private static ScrollPane findEnclosingScrollPane(Actor actor) {
		for (Actor p = actor != null ? actor.getParent() : null; p != null; p = p.getParent()) {
			if (p instanceof ScrollPane sp) {
				return sp;
			}
		}
		return null;
	}

	private static ScrollPane acquireScrollPaneSuppress(Actor actor) {
		final ScrollPane sp = findEnclosingScrollPane(actor);
		if (sp != null) {
			sp.setFlickScroll(false);
			sp.setCancelTouchFocus(false);
			sp.cancel();
			heldScrollPanes.add(sp);
		}
		return sp;
	}

	private static void releaseScrollPaneSuppress(ScrollPane sp) {
		if (sp == null) {
			return;
		}
		heldScrollPanes.remove(sp);
		if (!heldScrollPanes.contains(sp)) {
			sp.setFlickScroll(true);
			sp.setCancelTouchFocus(true);
		}
	}

	private static void restoreAllHeldScrollPanes() {
		for (int i = 0; i < heldScrollPanes.size(); i++) {
			final ScrollPane sp = heldScrollPanes.get(i);
			sp.setFlickScroll(true);
			sp.setCancelTouchFocus(true);
		}
		heldScrollPanes.clear();
	}

	private static float clampDt(float delta) {
		return Float.isFinite(delta) ? Math.min(Math.max(delta, 0f), MAX_DT) : 0f;
	}

	// ---- ToggleSwitch --------------------------------------------------------------------------

	static final class ToggleSwitch extends Table {
		private static final float WIDTH = 38f;
		private static final float HEIGHT = 20f;
		private static final float KNOB_SIZE = 16f;
		private static final float KNOB_PAD = 2f;

		private final MenuTheme theme;
		private boolean checked;
		private boolean disabled;
		private float knobT;

		ToggleSwitch(MenuTheme theme, boolean initial, Consumer<Boolean> onToggle) {
			this.theme = Objects.requireNonNull(theme, "theme");
			this.checked = initial;
			this.knobT = initial ? 1f : 0f;
			setTouchable(Touchable.enabled);
			setSize(WIDTH, HEIGHT);
			addListener(new ClickListener() {
				@Override
				public void clicked(InputEvent event, float x, float y) {
					if (disabled) {
						return;
					}
					checked = !checked;
					if (onToggle != null) {
						onToggle.accept(checked);
					}
				}
			});
		}

		boolean isChecked() {
			return checked;
		}

		void setChecked(boolean checked) {
			this.checked = checked;
		}

		boolean isDisabled() {
			return disabled;
		}

		void setDisabled(boolean disabled) {
			this.disabled = disabled;
		}

		boolean isAnimating() {
			final float target = checked ? 1f : 0f;
			return Math.abs(target - knobT) >= SETTLE_EPS;
		}

		float getKnobPosition() {
			return knobT;
		}

		@Override
		public void act(float delta) {
			super.act(delta);
			final float target = checked ? 1f : 0f;
			final float diff = target - knobT;
			if (Math.abs(diff) < SETTLE_EPS) {
				knobT = target;
				return;
			}
			final float dt = clampDt(delta);
			if (dt > 0f) {
				knobT += diff * (1f - (float) Math.exp(-TOGGLE_SPEED * dt));
				if (Math.abs(target - knobT) < SETTLE_EPS) {
					knobT = target;
				}
			}
		}

		@Override
		public float getPrefWidth() {
			return WIDTH;
		}

		@Override
		public float getPrefHeight() {
			return HEIGHT;
		}

		@Override
		public float getMinWidth() {
			return WIDTH;
		}

		@Override
		public float getMinHeight() {
			return HEIGHT;
		}

		@Override
		public void draw(Batch batch, float parentAlpha) {
			final Color prev = batch.getColor();
			final float prevR = prev.r, prevG = prev.g, prevB = prev.b, prevA = prev.a;
			final float alpha = getColor().a * parentAlpha;
			final float x = getX();
			final float y = getY();
			final float w = getWidth();
			final float h = getHeight();

			final Drawable track = disabled ? theme.pillTrackDisabled
					: (checked ? theme.pillTrackOn : theme.pillTrackOff);
			batch.setColor(1f, 1f, 1f, alpha);
			track.draw(batch, x, y, w, h);

			final float knob = Math.min(KNOB_SIZE, Math.max(8f, h - 2f * KNOB_PAD));
			final float knobY = y + (h - knob) * 0.5f;
			final float minX = x + KNOB_PAD;
			final float maxX = x + w - KNOB_PAD - knob;
			final float knobX = minX + (maxX - minX) * knobT;
			if (disabled) {
				final Color m = theme.cMuted;
				batch.setColor(m.r, m.g, m.b, alpha * 0.72f);
			} else if (theme.mode == MenuTheme.PaletteMode.LIGHT) {
				batch.setColor(1f, 1f, 1f, alpha);
			} else {
				// Dark (Schale Dusk): #94A3B8 when OFF -> #0B1522 when ON
				final float kr = (0x94 + (0x0B - 0x94) * knobT) / 255f;
				final float kg = (0xA3 + (0x15 - 0xA3) * knobT) / 255f;
				final float kb = (0xB8 + (0x22 - 0xB8) * knobT) / 255f;
				batch.setColor(kr, kg, kb, alpha);
			}
			theme.circle.draw(batch, knobX, knobY, knob, knob);

			batch.setColor(prevR, prevG, prevB, prevA);
		}
	}

	// ---- SmoothSlider --------------------------------------------------------------------------

	static final class SmoothSlider extends Table {
		private static final float BUTTON_SIZE = 26f;
		private static final float TRACK_HEIGHT = 4f;
		private static final float KNOB_SIZE = 13f;
		private static final float HALO_SIZE = 21f;
		private static final float EDGE_PAD = 8f;

		private final MenuTheme theme;
		private final float min;
		private final float max;
		private final float step;
		private final TextButton minusButton;
		private final TextButton plusButton;
		private final TrackActor trackActor;
		private final Label valueLabel;
		private final Consumer<Float> onDragCommit;

		private float value;
		private float lastCommittedValue;
		private boolean disabled;
		private boolean warnAccent;

		SmoothSlider(
				MenuTheme theme,
				float min,
				float max,
				float step,
				float initialValue,
				String initialFormatted,
				float valueWidth,
				String minusName,
				String plusName,
				Runnable onStepMinus,
				Runnable onStepPlus,
				Consumer<Float> onDragCommit) {
			this.theme = Objects.requireNonNull(theme, "theme");
			this.min = Math.min(min, max);
			this.max = Math.max(min, max);
			this.step = step > 0f ? step : 1f;
			this.value = clamp(initialValue);
			this.lastCommittedValue = this.value;
			this.onDragCommit = onDragCommit;

			align(Align.center);

			if (onStepMinus != null) {
				minusButton = new TextButton("-", theme.miniIconBtn);
				if (minusName != null) {
					minusButton.setName(minusName);
				}
				minusButton.addListener(new ClickListener() {
					@Override
					public void clicked(InputEvent event, float x, float y) {
						if (!disabled && !minusButton.isDisabled()) {
							onStepMinus.run();
						}
					}
				});
				add(minusButton).size(BUTTON_SIZE, BUTTON_SIZE).padRight(5f);
			} else {
				minusButton = null;
			}

			trackActor = new TrackActor();
			add(trackActor).growX().minWidth(84f).height(BUTTON_SIZE);

			if (onStepPlus != null) {
				plusButton = new TextButton("+", theme.miniIconBtn);
				if (plusName != null) {
					plusButton.setName(plusName);
				}
				plusButton.addListener(new ClickListener() {
					@Override
					public void clicked(InputEvent event, float x, float y) {
						if (!disabled && !plusButton.isDisabled()) {
							onStepPlus.run();
						}
					}
				});
				add(plusButton).size(BUTTON_SIZE, BUTTON_SIZE).padLeft(5f);
			} else {
				plusButton = null;
			}

			valueLabel = MenuTheme.truncate(initialFormatted != null ? initialFormatted : "", theme.secondary);
			valueLabel.setAlignment(Align.right);
			if (valueWidth > 0f) {
				add(valueLabel).width(valueWidth).padLeft(8f);
			} else {
				add(valueLabel).minWidth(48f).padLeft(8f);
			}
		}

		Actor getTrackActor() {
			return trackActor;
		}

		void setTrackName(String name) {
			trackActor.setName(name);
		}

		float getValue() {
			return value;
		}

		void updateState(
				float value,
				String formattedText,
				boolean disabled,
				boolean warnAccent,
				boolean highlightValue) {
			this.value = clamp(value);
			this.lastCommittedValue = this.value;
			this.disabled = disabled;
			this.warnAccent = warnAccent;
			if (disabled) {
				trackActor.endDrag();
			}
			if (minusButton != null) {
				minusButton.setDisabled(disabled);
			}
			if (plusButton != null) {
				plusButton.setDisabled(disabled);
			}
			valueLabel.setText(formattedText != null ? formattedText : "");
			if (disabled) {
				valueLabel.setStyle(theme.faint);
			} else if (warnAccent) {
				valueLabel.setStyle(theme.hint);
			} else if (highlightValue) {
				valueLabel.setStyle(theme.accent);
			} else {
				valueLabel.setStyle(theme.secondary);
			}
		}

		private float clamp(float v) {
			return Math.max(min, Math.min(max, v));
		}

		private float quantize(float raw) {
			final float clamped = clamp(raw);
			final float steps = Math.round((clamped - min) / step);
			return clamp(min + steps * step);
		}

		private void commitFromLocalX(float localX, float width) {
			if (disabled) {
				return;
			}
			final float usable = Math.max(1f, width - 2f * EDGE_PAD);
			final float ratio = Math.max(0f, Math.min(1f, (localX - EDGE_PAD) / usable));
			final float quantized = quantize(min + ratio * (max - min));
			this.value = quantized;
			final float eps = Math.max(1e-5f, step * 0.25f);
			if (Math.abs(quantized - lastCommittedValue) >= eps) {
				lastCommittedValue = quantized;
				if (onDragCommit != null) {
					onDragCommit.accept(quantized);
				}
			}
		}

		private final class TrackActor extends Actor {
			private boolean dragging;
			private boolean hovered;
			private float haloT;
			private ScrollPane suppressedScrollPane;

			TrackActor() {
				setTouchable(Touchable.enabled);
				addListener(new InputListener() {
					@Override
					public void enter(InputEvent event, float x, float y, int pointer, Actor fromActor) {
						if (pointer == -1) {
							hovered = true;
						}
					}

					@Override
					public void exit(InputEvent event, float x, float y, int pointer, Actor toActor) {
						if (pointer == -1) {
							hovered = false;
						}
					}

					@Override
					public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
						if (disabled) {
							return false;
						}
						beginDrag();
						commitFromLocalX(x, getWidth());
						return true;
					}

					@Override
					public void touchDragged(InputEvent event, float x, float y, int pointer) {
						if (dragging && !disabled) {
							commitFromLocalX(x, getWidth());
						}
					}

					@Override
					public void touchUp(InputEvent event, float x, float y, int pointer, int button) {
						if (dragging && !disabled && x > -10000f) {
							commitFromLocalX(x, getWidth());
						}
						endDrag();
					}
				});
			}

			@Override
			public void act(float delta) {
				super.act(delta);
				final float target = disabled ? 0f : (dragging ? 1f : (hovered ? 0.6f : 0f));
				final float diff = target - haloT;
				if (Math.abs(diff) < SETTLE_EPS) {
					haloT = target;
					return;
				}
				final float dt = clampDt(delta);
				if (dt > 0f) {
					haloT += diff * (1f - (float) Math.exp(-HALO_SPEED * dt));
					if (Math.abs(target - haloT) < SETTLE_EPS) {
						haloT = target;
					}
				}
			}

			private void beginDrag() {
				if (!dragging) {
					dragging = true;
					activeSliderDrags++;
					if (suppressedScrollPane == null) {
						suppressedScrollPane = acquireScrollPaneSuppress(this);
					}
				}
			}

			void endDrag() {
				if (dragging) {
					dragging = false;
					activeSliderDrags = Math.max(0, activeSliderDrags - 1);
				}
				if (suppressedScrollPane != null) {
					final ScrollPane sp = suppressedScrollPane;
					suppressedScrollPane = null;
					releaseScrollPaneSuppress(sp);
				}
			}

			@Override
			protected void setStage(Stage stage) {
				if (stage == null) {
					endDrag();
					hovered = false;
				}
				super.setStage(stage);
			}

			@Override
			public void draw(Batch batch, float parentAlpha) {
				final Color prev = batch.getColor();
				final float prevR = prev.r, prevG = prev.g, prevB = prev.b, prevA = prev.a;
				final float alpha = getColor().a * parentAlpha;
				final float x = getX();
				final float y = getY();
				final float w = getWidth();
				final float h = getHeight();
				final float trackX = x + EDGE_PAD;
				final float trackW = Math.max(1f, w - 2f * EDGE_PAD);
				final float trackY = y + (h - TRACK_HEIGHT) * 0.5f;
				final float ratio = max > min ? Math.max(0f, Math.min(1f, (value - min) / (max - min))) : 0f;
				final float knobCx = trackX + trackW * ratio;
				final float cy = y + h * 0.5f;

				batch.setColor(1f, 1f, 1f, disabled ? alpha * 0.55f : alpha);
				theme.sliderTrack.draw(batch, trackX, trackY, trackW, TRACK_HEIGHT);

				final float fillW = trackW * ratio;
				if (fillW > 0.5f) {
					final Drawable fill = warnAccent ? theme.sliderFillWarn : theme.sliderFill;
					fill.draw(batch, trackX, trackY, Math.max(TRACK_HEIGHT, fillW), TRACK_HEIGHT);
				}

				final Color accentCol = warnAccent ? theme.cGold : theme.cAccent;
				if (!disabled && haloT > 0.01f) {
					final float haloSz = KNOB_SIZE + (HALO_SIZE - KNOB_SIZE) * haloT;
					batch.setColor(accentCol.r, accentCol.g, accentCol.b, alpha * (0.28f * haloT));
					theme.circle.draw(batch, knobCx - haloSz * 0.5f, cy - haloSz * 0.5f, haloSz, haloSz);
				}

				if (disabled) {
					final Color m = theme.cMuted;
					batch.setColor(m.r, m.g, m.b, alpha * 0.72f);
					theme.circle.draw(batch, knobCx - KNOB_SIZE * 0.5f, cy - KNOB_SIZE * 0.5f, KNOB_SIZE, KNOB_SIZE);
				} else {
					// Stitch E/F thumb: crisp 2px accent border ring around pure white core
					final float innerSz = KNOB_SIZE - 4f;
					batch.setColor(accentCol.r, accentCol.g, accentCol.b, alpha);
					theme.circle.draw(batch, knobCx - KNOB_SIZE * 0.5f, cy - KNOB_SIZE * 0.5f,
							KNOB_SIZE, KNOB_SIZE);
					batch.setColor(1f, 1f, 1f, alpha);
					theme.circle.draw(batch, knobCx - innerSz * 0.5f, cy - innerSz * 0.5f,
							innerSz, innerSz);
				}

				batch.setColor(prevR, prevG, prevB, prevA);
			}
		}
	}

	// ---- SegmentedBar --------------------------------------------------------------------------

	static final class SegmentedBar<T> extends Table {
		record Option<T>(T value, String label, String actorName) {
		}

		private final MenuTheme theme;
		private final List<Option<T>> options;
		private final List<TextButton> buttons;
		private final boolean skewedActive;
		private T selected;
		private boolean disabled;

		SegmentedBar(
				MenuTheme theme,
				List<Option<T>> options,
				T selected,
				float height,
				Consumer<T> onSelect) {
			this(theme, options, selected, height, onSelect, true);
		}

		SegmentedBar(
				MenuTheme theme,
				List<Option<T>> options,
				T selected,
				float height,
				Consumer<T> onSelect,
				boolean skewedActive) {
			this(theme, options, selected, height, onSelect, skewedActive, true);
		}

		SegmentedBar(
				MenuTheme theme,
				List<Option<T>> options,
				T selected,
				float height,
				Consumer<T> onSelect,
				boolean skewedActive,
				boolean uniformWidth) {
			this.theme = Objects.requireNonNull(theme, "theme");
			this.options = options != null ? List.copyOf(options) : List.of();
			this.buttons = new ArrayList<>(this.options.size());
			this.skewedActive = skewedActive;
			this.selected = selected;

			setBackground(theme.segmentedBg);
			pad(3f);

			final TextButton.TextButtonStyle activeStyle = activeItemStyle();
			final float btnHeight = height > 0f ? height : 28f;
			final float padX = uniformWidth ? (skewedActive ? 10f : 8f) : (skewedActive ? 14f : 10f);
			for (int i = 0; i < this.options.size(); i++) {
				final Option<T> opt = this.options.get(i);
				final boolean active = Objects.equals(opt.value(), selected);
				final TextButton btn = new TextButton(
						opt.label() != null ? opt.label() : "",
						active ? activeStyle : theme.segmentedItem);
				btn.getLabel().setEllipsis(uniformWidth);
				if (uniformWidth) {
					btn.getLabelCell().minWidth(0f);
				}
				btn.pad(0f, padX, 0f, padX);
				btn.setClip(true);
				if (opt.actorName() != null) {
					btn.setName(opt.actorName());
				}
				btn.addListener(new ClickListener() {
					@Override
					public void clicked(InputEvent event, float x, float y) {
						if (disabled || btn.isDisabled()) {
							return;
						}
						setSelected(opt.value());
						if (onSelect != null) {
							onSelect.accept(opt.value());
						}
					}
				});
				buttons.add(btn);
				if (uniformWidth) {
					add(btn).uniformX().growX().minWidth(0f).height(btnHeight)
							.padLeft(i > 0 ? 3f : 0f);
				} else {
					add(btn).height(btnHeight).padLeft(i > 0 ? 3f : 0f);
				}
			}
		}

		private TextButton.TextButtonStyle activeItemStyle() {
			return skewedActive ? theme.segmentedItemActive : theme.primarySmall;
		}

		T getSelected() {
			return selected;
		}

		void setSelected(T value) {
			this.selected = value;
			final TextButton.TextButtonStyle activeStyle = activeItemStyle();
			for (int i = 0; i < options.size(); i++) {
				final boolean active = Objects.equals(options.get(i).value(), value);
				buttons.get(i).setStyle(active ? activeStyle : theme.segmentedItem);
			}
		}

		void setOptionLabel(T value, String label) {
			for (int i = 0; i < options.size(); i++) {
				if (Objects.equals(options.get(i).value(), value)) {
					buttons.get(i).setText(label != null ? label : "");
				}
			}
		}

		void setDisabled(boolean disabled) {
			this.disabled = disabled;
			for (TextButton btn : buttons) {
				btn.setDisabled(disabled);
			}
		}
	}

	// ---- KeyDeckWidget (Toolbox Single-Row Draggable Key Deck + Procedural Motion) -------------

	static final class KeyDeckWidget extends Table {
		private final MenuTheme theme;
		private final Mode mode;
		private final int side;
		private final boolean includeScratch;
		private final boolean legacyLockedMode;
		private final boolean compact;
		private final int laneCount;
		private final int[] colorGroups;
		private final TextButton[] pads;
		private final TextButton flipButton;
		private final KeyDeckCanvas canvas;
		private final IntConsumer onPadClick;
		private final IntBiConsumer onDragReorder;
		private final TextureRegion lockIconRegion;

		// Visual order mapping: visualOrder[visualPos] = logical slot index
		private final int[] visualOrder;
		private final float[] nominalSlotX;
		private final float[] nominalSlotY;
		private final float[] nominalSlotW;
		private final float[] nominalSlotH;
		private final float padNominalW;
		private final float padNominalH;
		private float pianoCanvasW;
		private float pianoCanvasH;
		private float pianoBlackH;
		private boolean canvasLaidOut;

		// Live state
		private int[] currentLanes;
		private int[] currentLocks;
		private boolean groupMode;
		private boolean lockRandomMode;
		private boolean randomOffMode;
		private int selectedSwapSlot = -1;

		// Per original-key-ID procedural motion state (position + morphing dimensions)
		private final float[] animX;
		private final float[] animY;
		private final float[] animW;
		private final float[] animH;
		private final float[] targetX;
		private final float[] targetY;
		private final float[] targetW;
		private final float[] targetH;
		private final float[] lift;
		private final boolean[] initialized;
		private boolean animating;

		// Active pointer drag state
		private int pointerDownSlot = -1;
		private int draggedKeyId = -1;
		private int hoverSlot = -1;
		private float downStageX, downStageY;
		private float dragOffsetX, dragOffsetY;
		private float dragLocalX, dragLocalY;
		private boolean dragThresholdCrossed;
		private boolean suppressedClickByMove;
		private boolean dragGuardHeld;
		private ScrollPane suppressedScrollPane;

		/** New Phase 7F v2 Toolbox single-row draggable key deck constructor. */
		KeyDeckWidget(
				MenuTheme theme,
				Mode mode,
				int side,
				boolean includeScratch,
				boolean compact,
				IntConsumer onPadClick,
				IntBiConsumer onDragReorder,
				Runnable onFlip) {
			this(theme, mode, side, includeScratch, false, compact, onPadClick, onDragReorder, onFlip);
		}

		/** Legacy 7-arg constructor kept compatible with Wave 1 callers until Wave 2 switches over. */
		KeyDeckWidget(
				MenuTheme theme,
				Mode mode,
				int side,
				boolean includeScratch,
				boolean lockedMode,
				boolean compact,
				IntConsumer onPadClick) {
			this(theme, mode, side, includeScratch, lockedMode, compact, onPadClick, null, null);
		}

		private KeyDeckWidget(
				MenuTheme theme,
				Mode mode,
				int side,
				boolean includeScratch,
				boolean legacyLockedMode,
				boolean compact,
				IntConsumer onPadClick,
				IntBiConsumer onDragReorder,
				Runnable onFlip) {
			this.theme = Objects.requireNonNull(theme, "theme");
			this.mode = mode != null ? mode : Mode.BEAT_7K;
			// Visual side (0 = left SC/wheel, 1 = right SC/wheel) supports SP physical P2 as well as DP 2P;
			// logicalSide is clamped to mode.player so expectedKeyCount / keyColorGroups always stay valid in SP.
			this.side = side == 1 ? 1 : 0;
			final int logicalSide = (this.side == 1 && this.mode.player == 2) ? 1 : 0;
			this.includeScratch = includeScratch;
			this.legacyLockedMode = legacyLockedMode;
			this.compact = compact;
			this.onPadClick = onPadClick;
			this.onDragReorder = onDragReorder;
			this.lockIconRegion = theme.iconRegion(MenuTheme.Symbol.LOCK);

			this.laneCount = Math.max(0,
					FixedLaneShuffleModifier.expectedKeyCount(this.mode, logicalSide, this.includeScratch));
			this.colorGroups = RandomTrainerConfig.keyColorGroups(this.mode, logicalSide, this.includeScratch);
			this.pads = new TextButton[laneCount];
			this.currentLanes = identity(laneCount);
			this.currentLocks = unlocked(laneCount);

			this.animX = new float[laneCount];
			this.animY = new float[laneCount];
			this.animW = new float[laneCount];
			this.animH = new float[laneCount];
			this.targetX = new float[laneCount];
			this.targetY = new float[laneCount];
			this.targetW = new float[laneCount];
			this.targetH = new float[laneCount];
			this.lift = new float[laneCount];
			this.initialized = new boolean[laneCount];

			this.visualOrder = buildVisualOrder();
			this.nominalSlotX = new float[laneCount];
			this.nominalSlotY = new float[laneCount];
			this.nominalSlotW = new float[laneCount];
			this.nominalSlotH = new float[laneCount];

			final float[] dims = computeNominalPadDims();
			this.padNominalW = dims[0];
			this.padNominalH = dims[1];
			final float gap = dims[2];

			final BitmapFont padFont = resolvePadFont();
			for (int i = 0; i < laneCount; i++) {
				final int slotIndex = i;
				final TextButton pad = new TextButton(String.valueOf(i + 1), makePadStyle(padFont, i, false, false, false));
				pad.setName((legacyLockedMode ? "RT_LOCK_" : "RT_LANE_") + i);
				pad.getLabel().setAlignment(Align.center);
				pad.getLabel().setEllipsis(false);
				if (is24kMode()) {
					pad.pad(0f);
				}
				attachPadInputListener(pad, slotIndex);
				pads[i] = pad;
			}

			computeNominalSlotCoords(gap);
			this.canvas = new KeyDeckCanvas();
			layoutPadsIntoCanvas(gap);

			if (onFlip != null) {
				final TextButton flip = new TextButton("", theme.tbFlipBtn);
				flip.setName("RT_FLIP");
				flip.clearChildren();
				flip.add(theme.icon(MenuTheme.Symbol.FLIP, theme.cText)).size(compact ? 15f : 18f);
				flip.addListener(new ClickListener() {
					@Override
					public void clicked(InputEvent event, float x, float y) {
						if (!flip.isDisabled() && !randomOffMode) {
							onFlip.run();
						}
					}
				});
				this.flipButton = flip;
			} else {
				this.flipButton = null;
			}

			align(Align.left);
			if (is24kMode()) {
				add(canvas).width(pianoCanvasW).height(pianoCanvasH);
				if (flipButton != null) {
					add(flipButton).width(compact ? 24f : 32f).height(pianoCanvasH)
							.padLeft(compact ? 4f : 6f).center();
				}
			} else {
				add(canvas);
				if (flipButton != null) {
					add(flipButton).width(compact ? 26f : 32f).height(padNominalH)
							.padLeft(compact ? 5f : 6f).center();
				}
			}

			snapAllTargetsFromSlots(true);
		}

		private float[] computeNominalPadDims() {
			if (is24kMode()) {
				// White key nominal width/height/gap; black & wheel geometry derived in computeNominalSlotCoords
				return compact ? new float[] { 23f, 72f, 1f } : new float[] { 30f, 92f, 2f };
			}
			if (mode == Mode.POPN_9K) {
				return compact ? new float[] { 28f, 44f, 3f } : new float[] { 42f, 58f, 5f };
			}
			if (mode == Mode.POPN_5K) {
				return compact ? new float[] { 32f, 46f, 4f } : new float[] { 42f, 58f, 6f };
			}
			// BEAT 5K / 7K / 10K / 14K: Stitch E/F 42x58 tall vertical keycaps with 6px gap
			return compact ? new float[] { 32f, 46f, 4f } : new float[] { 42f, 58f, 6f };
		}

		private BitmapFont resolvePadFont() {
			if (is24kMode()) {
				return theme.small;
			}
			if (compact) {
				return mode == Mode.POPN_9K ? theme.small : theme.body;
			}
			return theme.headline;
		}

		private boolean isBeatMode() {
			return mode == Mode.BEAT_5K || mode == Mode.BEAT_7K
					|| mode == Mode.BEAT_10K || mode == Mode.BEAT_14K;
		}

		private boolean isBeatScratchSlot(int slot) {
			if (!isBeatMode() || !includeScratch) {
				return false;
			}
			final int playableCount = (mode == Mode.BEAT_5K || mode == Mode.BEAT_10K) ? 5 : 7;
			return slot == playableCount && slot < laneCount;
		}

		private float nominalWidthForSlot(int slot) {
			if (isBeatScratchSlot(slot)) {
				return padNominalW + (compact ? 4f : 6f);
			}
			return padNominalW;
		}

		private float extraGapBeforeVis(int vis) {
			if (vis <= 0 || !isBeatMode() || !includeScratch) {
				return 0f;
			}
			final int prevSlot = visualOrder[vis - 1];
			final int curSlot = visualOrder[vis];
			if (isBeatScratchSlot(prevSlot) || isBeatScratchSlot(curSlot)) {
				return compact ? 4f : 6f;
			}
			return 0f;
		}

		private int[] buildVisualOrder() {
			final int[] order = new int[laneCount];
			if (laneCount == 0) {
				return order;
			}
			final boolean isBeat = isBeatMode();
			final int playableCount = (mode == Mode.BEAT_5K || mode == Mode.BEAT_10K) ? 5 : 7;
			if (isBeat && includeScratch && laneCount > playableCount && side == 0) {
				// 1P scratch visually at left; logical slot index stays playableCount
				order[0] = playableCount;
				for (int i = 0; i < playableCount; i++) {
					order[i + 1] = i;
				}
				for (int i = playableCount + 1; i < laneCount; i++) {
					order[i] = i;
				}
				return order;
			}
			if (is24kMode() && includeScratch && laneCount >= 26 && side == 0) {
				// 1P 24K/48K wheel (WU=24, WD=25) visually at left; keys 0..23 follow
				order[0] = 24;
				order[1] = 25;
				for (int i = 0; i < 24; i++) {
					order[i + 2] = i;
				}
				for (int i = 26; i < laneCount; i++) {
					order[i] = i;
				}
				return order;
			}
			for (int i = 0; i < laneCount; i++) {
				order[i] = i;
			}
			return order;
		}

		private boolean isPianoBlackSlot(int slot) {
			return is24kMode() && slot >= 0 && slot < 24 && slot < colorGroups.length && colorGroups[slot] == 1;
		}

		private boolean isPianoWhiteSlot(int slot) {
			return is24kMode() && slot >= 0 && slot < 24 && slot < colorGroups.length && colorGroups[slot] == 0;
		}

		private void layoutPadsIntoCanvas(float gap) {
			canvas.align(Align.left);
			if (laneCount == 0) {
				return;
			}
			if (is24kMode()) {
				// Explicit 2-octave piano layout: white + wheel slots FIRST, black keys AFTER
				// so reverse-order Group.hit() always hits overlaid black keys first.
				for (int slot = 0; slot < laneCount; slot++) {
					if (!isPianoBlackSlot(slot)) {
						if (isPianoWhiteSlot(slot)) {
							pads[slot].pad(pianoBlackH, 0f, 0f, 0f);
						} else {
							pads[slot].pad(0f);
						}
						pads[slot].setBounds(nominalSlotX[slot], nominalSlotY[slot], nominalSlotW[slot], nominalSlotH[slot]);
						canvas.addActor(pads[slot]);
					}
				}
				for (int slot = 0; slot < laneCount; slot++) {
					if (isPianoBlackSlot(slot)) {
						pads[slot].pad(0f);
						pads[slot].setBounds(nominalSlotX[slot], nominalSlotY[slot], nominalSlotW[slot], nominalSlotH[slot]);
						canvas.addActor(pads[slot]);
					}
				}
				return;
			}
			// Single horizontal row for BEAT 5K/7K/10K/14K (with wider SC turntable + extra separation) and POPN 5K/9K
			for (int vis = 0; vis < laneCount; vis++) {
				final int slot = visualOrder[vis];
				final float padW = nominalWidthForSlot(slot);
				final float leftGap = vis > 0 ? (gap + extraGapBeforeVis(vis)) : 0f;
				canvas.add(pads[slot]).minWidth(0f).width(padW).height(padNominalH)
						.padLeft(leftGap);
			}
		}

		private void computeNominalSlotCoords(float gap) {
			if (laneCount == 0) {
				pianoCanvasW = 0f;
				pianoCanvasH = 0f;
				return;
			}
			if (is24kMode()) {
				final float whiteW = compact ? 23f : 30f;
				final float whiteGap = compact ? 1f : 2f;
				final float whiteH = compact ? 72f : 92f;
				final float blackW = compact ? 19f : 20f;
				final float blackH = compact ? 42f : 54f;
				final float wheelW = compact ? 26f : 34f;
				final float wheelH = compact ? 34f : 44f;
				final float wheelVGap = 4f;
				final float wheelHGap = compact ? 4f : 8f;
				this.pianoBlackH = blackH;

				final boolean hasWheel = includeScratch && laneCount >= 26;
				final float pianoKeysW = 14f * whiteW + 13f * whiteGap;
				final float pianoOriginX = (hasWheel && side == 0) ? (wheelW + wheelHGap) : 0f;
				final float wheelX = (side == 0) ? 0f : (pianoKeysW + wheelHGap);
				this.pianoCanvasW = hasWheel ? (pianoKeysW + wheelHGap + wheelW) : pianoKeysW;
				this.pianoCanvasH = whiteH;

				// 2 octaves: 14 white keys (C,D,E,F,G,A,B) + 10 black keys (C#,D#,F#,G#,A#) in 2+3 grouping
				int whiteIdx = 0;
				final int pianoSlots = Math.min(24, laneCount);
				for (int slot = 0; slot < pianoSlots; slot++) {
					final int grp = slot < colorGroups.length ? colorGroups[slot] : 0;
					if (grp == 0) {
						nominalSlotX[slot] = pianoOriginX + whiteIdx * (whiteW + whiteGap);
						nominalSlotY[slot] = 0f;
						nominalSlotW[slot] = whiteW;
						nominalSlotH[slot] = whiteH;
						whiteIdx++;
					} else {
						// Black key centered on seam between previous white key (whiteIdx - 1) and next white key
						final int leftWhite = Math.max(0, whiteIdx - 1);
						final float seamX = pianoOriginX + (leftWhite + 1) * whiteW + leftWhite * whiteGap + whiteGap * 0.5f;
						nominalSlotX[slot] = Math.round(seamX - blackW * 0.5f);
						nominalSlotY[slot] = whiteH - blackH;
						nominalSlotW[slot] = blackW;
						nominalSlotH[slot] = blackH;
					}
				}
				if (hasWheel) {
					// WU (slot 24) on top, WD (slot 25) on bottom
					nominalSlotX[24] = wheelX;
					nominalSlotY[24] = wheelH + wheelVGap;
					nominalSlotW[24] = wheelW;
					nominalSlotH[24] = wheelH;
					nominalSlotX[25] = wheelX;
					nominalSlotY[25] = 0f;
					nominalSlotW[25] = wheelW;
					nominalSlotH[25] = wheelH;
				}
				return;
			}
			float cursorX = 0f;
			for (int vis = 0; vis < laneCount; vis++) {
				final int slot = visualOrder[vis];
				if (vis > 0) {
					cursorX += gap + extraGapBeforeVis(vis);
				}
				final float w = nominalWidthForSlot(slot);
				nominalSlotX[slot] = cursorX;
				nominalSlotY[slot] = 0f;
				nominalSlotW[slot] = w;
				nominalSlotH[slot] = padNominalH;
				cursorX += w;
			}
		}

		private void attachPadInputListener(TextButton pad, int slotIndex) {
			pad.addListener(new InputListener() {
				@Override
				public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
					if (button != 0 || pad.isDisabled() || randomOffMode) {
						return false;
					}
					if (onDragReorder == null) {
						// Legacy click-only mode
						pointerDownSlot = slotIndex;
						downStageX = event.getStageX();
						downStageY = event.getStageY();
						dragThresholdCrossed = false;
						suppressedClickByMove = false;
						return true;
					}
					pointerDownSlot = slotIndex;
					downStageX = event.getStageX();
					downStageY = event.getStageY();
					dragThresholdCrossed = false;
					suppressedClickByMove = false;
					hoverSlot = slotIndex;
					draggedKeyId = slotIndex < currentLanes.length ? currentLanes[slotIndex] : slotIndex;
					if (suppressedScrollPane == null) {
						suppressedScrollPane = acquireScrollPaneSuppress(KeyDeckWidget.this);
					}
					final float sx = slotX(slotIndex);
					final float sy = slotY(slotIndex);
					final com.badlogic.gdx.math.Vector2 local = canvas.stageToLocalCoordinates(
							new com.badlogic.gdx.math.Vector2(event.getStageX(), event.getStageY()));
					dragOffsetX = local.x - sx;
					dragOffsetY = local.y - sy;
					dragLocalX = local.x;
					dragLocalY = local.y;
					return true;
				}

				@Override
				public void touchDragged(InputEvent event, float x, float y, int pointer) {
					if (pointerDownSlot != slotIndex || randomOffMode) {
						return;
					}
					final float dx = event.getStageX() - downStageX;
					final float dy = event.getStageY() - downStageY;
					final boolean beyondThreshold = Math.hypot(dx, dy) > KEY_DRAG_THRESHOLD_PX;
					// Legacy click-only or locked keys never move or accept drag, but moving past
					// the drag threshold suppresses an accidental click/unlock on release.
					if (onDragReorder == null || isSlotLocked(slotIndex)) {
						if (beyondThreshold) {
							suppressedClickByMove = true;
						}
						return;
					}
					if (!dragThresholdCrossed && beyondThreshold) {
						dragThresholdCrossed = true;
						if (!dragGuardHeld) {
							dragGuardHeld = true;
							activeKeyDrags++;
						}
						animating = true;
					}
					if (dragThresholdCrossed && draggedKeyId >= 0 && draggedKeyId < laneCount) {
						final com.badlogic.gdx.math.Vector2 local = canvas.stageToLocalCoordinates(
								new com.badlogic.gdx.math.Vector2(event.getStageX(), event.getStageY()));
						dragLocalX = local.x;
						dragLocalY = local.y;
						lift[draggedKeyId] = KEY_LIFT_PX;
						if (is24kMode()) {
							final int directOver = findPianoSlotUnderPoint(local.x, local.y);
							if (directOver >= 0 && directOver != pointerDownSlot && !isSlotLocked(directOver)) {
								hoverSlot = directOver;
								targetW[draggedKeyId] = slotW(directOver);
								targetH[draggedKeyId] = slotH(directOver);
							} else {
								hoverSlot = (directOver >= 0 && !isSlotLocked(directOver))
										? directOver
										: findNearestUnlockedSlot(local.x, local.y, slotIndex);
								final float dragSquare = compact ? 28f : 36f;
								targetW[draggedKeyId] = dragSquare;
								targetH[draggedKeyId] = dragSquare;
							}
							animX[draggedKeyId] = local.x - animW[draggedKeyId] * 0.5f;
							animY[draggedKeyId] = local.y - animH[draggedKeyId] * 0.5f;
						} else {
							animX[draggedKeyId] = local.x - dragOffsetX;
							animY[draggedKeyId] = local.y - dragOffsetY;
							hoverSlot = findNearestUnlockedSlot(local.x, local.y, slotIndex);
						}
						updatePreviewTargetsForDrag();
					}
				}

				@Override
				public void touchUp(InputEvent event, float x, float y, int pointer, int button) {
					if (pointerDownSlot != slotIndex) {
						return;
					}
					final boolean wasDragging = dragThresholdCrossed;
					final boolean wasSuppressedMove = suppressedClickByMove
							|| Math.hypot(event.getStageX() - downStageX, event.getStageY() - downStageY) > KEY_DRAG_THRESHOLD_PX;
					final int from = pointerDownSlot;
					final int to = hoverSlot;
					final boolean cancelled = event.getStageX() <= -10000f;
					clearDragState();
					if (cancelled || randomOffMode) {
						snapAllTargetsFromSlots(false);
						return;
					}
					if (wasDragging) {
						if (onDragReorder != null && to >= 0 && to < laneCount && to != from) {
							onDragReorder.accept(from, to);
						} else {
							snapAllTargetsFromSlots(false);
						}
					} else if (!wasSuppressedMove) {
						if (onPadClick != null) {
							onPadClick.accept(from);
						}
					}
				}
			});
		}

		/** Hit-tests 24K/48K piano slots in strict Z-order: overlaid black keys FIRST, then white/wheel slots. */
		private int findPianoSlotUnderPoint(float localX, float localY) {
			for (int slot = 0; slot < laneCount; slot++) {
				if (!isPianoBlackSlot(slot)) {
					continue;
				}
				final float sx = slotX(slot);
				final float sy = slotY(slot);
				if (localX >= sx && localX <= sx + slotW(slot) && localY >= sy && localY <= sy + slotH(slot)) {
					return slot;
				}
			}
			for (int slot = 0; slot < laneCount; slot++) {
				if (isPianoBlackSlot(slot)) {
					continue;
				}
				final float sx = slotX(slot);
				final float sy = slotY(slot);
				if (localX >= sx && localX <= sx + slotW(slot) && localY >= sy && localY <= sy + slotH(slot)) {
					return slot;
				}
			}
			return -1;
		}

		private int findNearestUnlockedSlot(float localX, float localY, int fallback) {
			int best = fallback;
			float bestDist = Float.MAX_VALUE;
			for (int slot = 0; slot < laneCount; slot++) {
				if (isSlotLocked(slot)) {
					continue;
				}
				final float cx = slotX(slot) + slotW(slot) * 0.5f;
				final float cy = slotY(slot) + slotH(slot) * 0.5f;
				final float dist = is24kMode()
						? (float) Math.hypot(localX - cx, localY - cy)
						: Math.abs(localX - cx);
				if (dist < bestDist) {
					bestDist = dist;
					best = slot;
				}
			}
			return best;
		}

		private void updatePreviewTargetsForDrag() {
			final int[] preview = previewMoveSkipLocked(currentLanes, currentLocks, visualOrder, pointerDownSlot, hoverSlot);
			for (int slot = 0; slot < preview.length && slot < laneCount; slot++) {
				final int keyId = preview[slot];
				if (keyId >= 0 && keyId < laneCount) {
					targetX[keyId] = slotX(slot);
					targetY[keyId] = slotY(slot);
					if (keyId != draggedKeyId) {
						targetW[keyId] = slotW(slot);
						targetH[keyId] = slotH(slot);
					}
				}
			}
			animating = true;
		}

		private void clearDragState() {
			pointerDownSlot = -1;
			draggedKeyId = -1;
			hoverSlot = -1;
			dragThresholdCrossed = false;
			suppressedClickByMove = false;
			if (dragGuardHeld) {
				dragGuardHeld = false;
				activeKeyDrags = Math.max(0, activeKeyDrags - 1);
			}
			if (suppressedScrollPane != null) {
				final ScrollPane sp = suppressedScrollPane;
				suppressedScrollPane = null;
				releaseScrollPaneSuppress(sp);
			}
		}

		boolean cancelActiveDrag() {
			if (!dragThresholdCrossed && pointerDownSlot < 0) {
				return false;
			}
			final boolean hadDrag = dragThresholdCrossed;
			clearDragState();
			snapAllTargetsFromSlots(false);
			return hadDrag;
		}

		boolean isAnimating() {
			return animating || dragThresholdCrossed;
		}

		public float getKeyVisualX(int keyId) {
			if (keyId < 0 || keyId >= laneCount) {
				return 0f;
			}
			if (!initialized[keyId]) {
				snapAllTargetsFromSlots(true);
			}
			return animX[keyId];
		}

		public float getKeyVisualY(int keyId) {
			if (keyId < 0 || keyId >= laneCount) {
				return 0f;
			}
			if (!initialized[keyId]) {
				snapAllTargetsFromSlots(true);
			}
			return animY[keyId];
		}

		public float getKeyVisualW(int keyId) {
			if (keyId < 0 || keyId >= laneCount) {
				return 0f;
			}
			if (!initialized[keyId]) {
				snapAllTargetsFromSlots(true);
			}
			return animW[keyId];
		}

		public float getKeyVisualH(int keyId) {
			if (keyId < 0 || keyId >= laneCount) {
				return 0f;
			}
			if (!initialized[keyId]) {
				snapAllTargetsFromSlots(true);
			}
			return animH[keyId];
		}

		public float getSlotNominalX(int slot) {
			return slot >= 0 && slot < nominalSlotX.length ? nominalSlotX[slot] : 0f;
		}

		public float getSlotNominalY(int slot) {
			return slot >= 0 && slot < nominalSlotY.length ? nominalSlotY[slot] : 0f;
		}

		public float getSlotNominalW(int slot) {
			return slot >= 0 && slot < nominalSlotW.length ? nominalSlotW[slot] : 0f;
		}

		public float getSlotNominalH(int slot) {
			return slot >= 0 && slot < nominalSlotH.length ? nominalSlotH[slot] : 0f;
		}

		void stepAnimation(float dt) {
			act(dt);
		}

		int getPadCount() {
			return pads.length;
		}

		TextButton getPad(int index) {
			return index >= 0 && index < pads.length ? pads[index] : null;
		}

		TextButton getFlipButton() {
			return flipButton;
		}

		@Override
		protected void setStage(Stage stage) {
			if (stage == null) {
				clearDragState();
			}
			super.setStage(stage);
		}

		@Override
		public void act(float delta) {
			super.act(delta);
			if (laneCount == 0 || (!animating && !dragThresholdCrossed)) {
				return;
			}
			final float dt = clampDt(delta);
			final float factor = dt > 0f ? (1f - (float) Math.exp(-KEY_MOTION_SPEED * dt)) : 0f;
			boolean stillMoving = dragThresholdCrossed;
			for (int k = 0; k < laneCount; k++) {
				if (!initialized[k]) {
					animX[k] = targetX[k];
					animY[k] = targetY[k];
					animW[k] = targetW[k];
					animH[k] = targetH[k];
					lift[k] = 0f;
					initialized[k] = true;
					continue;
				}
				if (dragThresholdCrossed && k == draggedKeyId) {
					lift[k] = KEY_LIFT_PX;
					if (is24kMode()) {
						final float dw = targetW[k] - animW[k];
						final float dh = targetH[k] - animH[k];
						if (Math.abs(dw) <= KEY_SETTLE_PX && Math.abs(dh) <= KEY_SETTLE_PX) {
							animW[k] = targetW[k];
							animH[k] = targetH[k];
						} else if (factor > 0f) {
							animW[k] += dw * factor;
							animH[k] += dh * factor;
							if (Math.abs(targetW[k] - animW[k]) <= KEY_SETTLE_PX) animW[k] = targetW[k];
							if (Math.abs(targetH[k] - animH[k]) <= KEY_SETTLE_PX) animH[k] = targetH[k];
						}
						animX[k] = dragLocalX - animW[k] * 0.5f;
						animY[k] = dragLocalY - animH[k] * 0.5f;
					}
					stillMoving = true;
					continue;
				}
				final float dx = targetX[k] - animX[k];
				final float dy = targetY[k] - animY[k];
				final float dw = targetW[k] - animW[k];
				final float dh = targetH[k] - animH[k];
				final float dl = -lift[k];
				if (Math.abs(dx) <= KEY_SETTLE_PX
						&& Math.abs(dy) <= KEY_SETTLE_PX
						&& Math.abs(dw) <= KEY_SETTLE_PX
						&& Math.abs(dh) <= KEY_SETTLE_PX
						&& Math.abs(dl) <= 0.05f) {
					animX[k] = targetX[k];
					animY[k] = targetY[k];
					animW[k] = targetW[k];
					animH[k] = targetH[k];
					lift[k] = 0f;
				} else {
					if (factor > 0f) {
						animX[k] += dx * factor;
						animY[k] += dy * factor;
						animW[k] += dw * factor;
						animH[k] += dh * factor;
						lift[k] += dl * factor;
					}
					if (Math.abs(targetX[k] - animX[k]) <= KEY_SETTLE_PX
							&& Math.abs(targetY[k] - animY[k]) <= KEY_SETTLE_PX
							&& Math.abs(targetW[k] - animW[k]) <= KEY_SETTLE_PX
							&& Math.abs(targetH[k] - animH[k]) <= KEY_SETTLE_PX
							&& Math.abs(lift[k]) <= 0.05f) {
						animX[k] = targetX[k];
						animY[k] = targetY[k];
						animW[k] = targetW[k];
						animH[k] = targetH[k];
						lift[k] = 0f;
					} else {
						stillMoving = true;
					}
				}
			}
			animating = stillMoving;
		}

		/** Refreshes the Toolbox key deck across Manual, Lock-Random, Group, Group+Lock, and Random-Off modes. */
		void refreshToolbox(
				int[] lanes,
				int[] locks,
				boolean groupMode,
				boolean lockRandomMode,
				boolean randomOffMode,
				int selectedSwapSlot,
				IntFunction<String> laneLabelFn) {
			this.currentLanes = validLanesOrIdentity(lanes, laneCount);
			this.currentLocks = validLocksOrUnlocked(locks, laneCount);
			this.groupMode = groupMode;
			this.lockRandomMode = lockRandomMode;
			this.randomOffMode = randomOffMode;
			this.selectedSwapSlot = selectedSwapSlot;

			if (flipButton != null) {
				flipButton.setDisabled(randomOffMode);
			}

			final BitmapFont padFont = resolvePadFont();
			for (int slot = 0; slot < laneCount; slot++) {
				final int origKeyId = currentLanes[slot];
				final boolean isLocked = isSlotLocked(slot);
				final boolean isSwapSelected = !randomOffMode && !lockRandomMode && slot == selectedSwapSlot;
				final boolean blankGroupFace = groupMode && !isLocked && !randomOffMode;

				final String text = blankGroupFace ? "" : labelFor(laneLabelFn, origKeyId);
				pads[slot].setText(text);
				pads[slot].setDisabled(randomOffMode);
				pads[slot].setStyle(makePadStyle(padFont, origKeyId, isSwapSelected, isLocked, blankGroupFace));
			}

			if (!dragThresholdCrossed) {
				snapAllTargetsFromSlots(false);
			}
		}

		/** Legacy compatibility refresh for Wave 1 callers. */
		void refreshFixed(int[] lanes, int selectedSwapSlot, IntFunction<String> laneLabelFn) {
			refreshToolbox(lanes, null, false, false, false, selectedSwapSlot, laneLabelFn);
		}

		/** Legacy compatibility refresh for Wave 1 callers. */
		void refreshLocked(int[] locks, IntFunction<String> laneLabelFn) {
			final int[] effectiveLocks = validLocksOrUnlocked(locks, laneCount);
			final int[] displayLanes = identity(laneCount);
			for (int i = 0; i < laneCount; i++) {
				if (effectiveLocks[i] >= 0 && effectiveLocks[i] < laneCount) {
					displayLanes[i] = effectiveLocks[i];
				}
			}
			refreshToolbox(displayLanes, effectiveLocks, false, true, false, -1, laneLabelFn);
		}

		private boolean isSlotLocked(int slot) {
			return slot >= 0 && slot < currentLocks.length && currentLocks[slot] >= 0;
		}

		private float slotX(int slot) {
			if (slot < 0 || slot >= laneCount) return 0f;
			return canvasLaidOut && pads[slot].getWidth() > 0.5f ? pads[slot].getX() : nominalSlotX[slot];
		}

		private float slotY(int slot) {
			if (slot < 0 || slot >= laneCount) return 0f;
			return canvasLaidOut && pads[slot].getHeight() > 0.5f ? pads[slot].getY() : nominalSlotY[slot];
		}

		private float slotW(int slot) {
			if (slot < 0 || slot >= laneCount) return padNominalW;
			if (is24kMode()) {
				return nominalSlotW[slot];
			}
			return canvasLaidOut && pads[slot].getWidth() > 0.5f ? pads[slot].getWidth() : nominalSlotW[slot];
		}

		private float slotH(int slot) {
			if (slot < 0 || slot >= laneCount) return padNominalH;
			if (is24kMode()) {
				return nominalSlotH[slot];
			}
			return canvasLaidOut && pads[slot].getHeight() > 0.5f ? pads[slot].getHeight() : nominalSlotH[slot];
		}

		private void snapAllTargetsFromSlots(boolean snapImmediately) {
			boolean anyMoved = false;
			for (int slot = 0; slot < laneCount; slot++) {
				final int keyId = currentLanes[slot];
				if (keyId < 0 || keyId >= laneCount) {
					continue;
				}
				final float tx = slotX(slot);
				final float ty = slotY(slot);
				final float tw = slotW(slot);
				final float th = slotH(slot);
				targetX[keyId] = tx;
				targetY[keyId] = ty;
				targetW[keyId] = tw;
				targetH[keyId] = th;
				if (snapImmediately || !initialized[keyId]) {
					animX[keyId] = tx;
					animY[keyId] = ty;
					animW[keyId] = tw;
					animH[keyId] = th;
					lift[keyId] = 0f;
					initialized[keyId] = true;
				} else if (Math.abs(tx - animX[keyId]) > KEY_SETTLE_PX
						|| Math.abs(ty - animY[keyId]) > KEY_SETTLE_PX
						|| Math.abs(tw - animW[keyId]) > KEY_SETTLE_PX
						|| Math.abs(th - animH[keyId]) > KEY_SETTLE_PX) {
					anyMoved = true;
				}
			}
			if (anyMoved) {
				animating = true;
			}
		}

		private boolean is24kMode() {
			return mode == Mode.KEYBOARD_24K || mode == Mode.KEYBOARD_24K_DOUBLE;
		}

		private TextButton.TextButtonStyle makePadStyle(
				BitmapFont padFont, int origKeyId, boolean swapSelected, boolean locked, boolean blankGroupFace) {
			final int group = (origKeyId >= 0 && origKeyId < colorGroups.length) ? colorGroups[origKeyId] : 0;
			final TextButton.TextButtonStyle s = new TextButton.TextButtonStyle();
			s.font = padFont;

			if (mode == Mode.POPN_5K || mode == Mode.POPN_9K) {
				final int clamped = Math.max(0, Math.min(group, theme.keyPopn.length - 1));
				final Color fill = popnFillColor(clamped);
				final Color ink = (clamped == 3 || clamped == 4) ? Color.WHITE : Color.valueOf("141C27");
				final Color border = swapSelected ? theme.cGold : (locked ? theme.cKeyLockRim : popnRimColor(clamped));
				final Drawable padDraw = theme.keycapDrawable(fill, border, locked || swapSelected);
				s.up = padDraw;
				s.over = padDraw;
				s.down = padDraw;
				s.disabled = padDraw;
				s.fontColor = ink;
				s.disabledFontColor = ink;
				return s;
			}

			if (group == 2) {
				// Scratch / Turntable / Wheel key: unmistakable vinyl disc motif + crisp SC/WU/WD label
				final Drawable padDraw = swapSelected
						? theme.keyScratchSwapPad
						: (locked ? theme.keyScratchLockedPad : theme.keyScratchPad);
				s.font = compact || is24kMode() ? theme.small : theme.body;
				s.up = padDraw;
				s.over = padDraw;
				s.down = padDraw;
				s.disabled = padDraw;
				s.fontColor = Color.WHITE;
				s.disabledFontColor = Color.WHITE;
				return s;
			}

			if (group == 1) {
				// Black key
				final Drawable padDraw = swapSelected
						? theme.keycapDrawable(theme.cKeyBlackFill, theme.cGold, true)
						: (locked ? theme.keyBlackLockedPad : (blankGroupFace ? theme.keyBlankBlack : theme.keyBlackPad));
				s.up = padDraw;
				s.over = padDraw;
				s.down = padDraw;
				s.disabled = padDraw;
				s.fontColor = theme.cKeyBlackInk;
				s.disabledFontColor = theme.cKeyBlackInk;
				return s;
			}

			// White key
			final Drawable padDraw = swapSelected
					? theme.keycapDrawable(theme.cKeyWhiteFill, theme.cGold, true)
					: (locked ? theme.keyWhiteLockedPad : (blankGroupFace ? theme.keyBlankWhite : theme.keyWhitePad));
			s.up = padDraw;
			s.over = padDraw;
			s.down = padDraw;
			s.disabled = padDraw;
			s.fontColor = theme.cKeyWhiteInk;
			s.disabledFontColor = theme.cKeyWhiteInk;
			return s;
		}

		private static Color popnFillColor(int group) {
			return switch (group) {
				case 0 -> Color.valueOf("F2F6FB");
				case 1 -> Color.valueOf("FACC15");
				case 2 -> Color.valueOf("22C55E");
				case 3 -> Color.valueOf("2563EB");
				default -> Color.valueOf("EF4444");
			};
		}

		private static Color popnRimColor(int group) {
			return switch (group) {
				case 0 -> Color.valueOf("B8C7DA");
				case 1 -> Color.valueOf("CA8A04");
				case 2 -> Color.valueOf("15803D");
				case 3 -> Color.valueOf("1D4ED8");
				default -> Color.valueOf("B91C1C");
			};
		}

		/** Visual-order skip-locked move preview so 1P left SC / WU·WD drags match commit pixel-for-pixel. */
		static int[] previewMoveSkipLocked(int[] lanes, int[] locks, int[] visualOrder, int fromSlot, int toSlot) {
			final int n = lanes != null ? lanes.length : 0;
			if (n == 0) return new int[0];
			if (visualOrder == null || visualOrder.length != n) {
				return previewMoveSkipLocked(lanes, locks, fromSlot, toSlot);
			}
			int fromVis = -1;
			int toVis = -1;
			final int[] screenLanes = new int[n];
			final int[] screenLocks = locks != null ? new int[n] : null;
			for (int v = 0; v < n; v++) {
				final int logical = visualOrder[v];
				if (logical < 0 || logical >= n) {
					return previewMoveSkipLocked(lanes, locks, fromSlot, toSlot);
				}
				if (logical == fromSlot) fromVis = v;
				if (logical == toSlot) toVis = v;
				screenLanes[v] = lanes[logical];
				if (screenLocks != null) {
					screenLocks[v] = logical < locks.length ? locks[logical] : -1;
				}
			}
			if (fromVis < 0 || toVis < 0) {
				return lanes.clone();
			}
			final int[] movedScreen = previewMoveSkipLocked(screenLanes, screenLocks, fromVis, toVis);
			final int[] out = new int[n];
			for (int v = 0; v < n; v++) {
				out[visualOrder[v]] = movedScreen[v];
			}
			return out;
		}

		/** Local skip-locked move preview (keeps unlocked keys sliding cleanly around locked slots). */
		static int[] previewMoveSkipLocked(int[] lanes, int[] locks, int fromSlot, int toSlot) {
			final int n = lanes != null ? lanes.length : 0;
			if (n == 0) return new int[0];
			final int[] out = lanes.clone();
			if (fromSlot < 0 || fromSlot >= n || toSlot < 0 || toSlot >= n || fromSlot == toSlot) {
				return out;
			}
			if (locks != null && fromSlot < locks.length && locks[fromSlot] >= 0) {
				return out;
			}
			if (locks != null && toSlot < locks.length && locks[toSlot] >= 0) {
				return out;
			}
			final List<Integer> freeSlots = new ArrayList<>(n);
			final List<Integer> freeKeys = new ArrayList<>(n);
			int fromIdx = -1;
			int toIdx = -1;
			for (int i = 0; i < n; i++) {
				if (locks != null && i < locks.length && locks[i] >= 0) {
					continue;
				}
				if (i == fromSlot) fromIdx = freeSlots.size();
				if (i == toSlot) toIdx = freeSlots.size();
				freeSlots.add(i);
				freeKeys.add(out[i]);
			}
			if (fromIdx < 0 || toIdx < 0) {
				return out;
			}
			final int moved = freeKeys.remove(fromIdx);
			freeKeys.add(toIdx, moved);
			for (int i = 0; i < freeSlots.size(); i++) {
				out[freeSlots.get(i)] = freeKeys.get(i);
			}
			return out;
		}

		private static int[] identity(int n) {
			final int[] arr = new int[n];
			for (int i = 0; i < n; i++) arr[i] = i;
			return arr;
		}

		private static int[] unlocked(int n) {
			final int[] arr = new int[n];
			Arrays.fill(arr, -1);
			return arr;
		}

		private static int[] validLanesOrIdentity(int[] lanes, int n) {
			return FixedLaneShuffleModifier.isValidPermutation(lanes, n) ? lanes.clone() : identity(n);
		}

		private static int[] validLocksOrUnlocked(int[] locks, int n) {
			if (locks != null && locks.length == n) {
				return locks.clone();
			}
			return unlocked(n);
		}

		private static String labelFor(IntFunction<String> fn, int idx) {
			if (fn != null) {
				final String s = fn.apply(idx);
				if (s != null && !s.isEmpty()) {
					return s;
				}
			}
			return String.valueOf(idx + 1);
		}

		/** Container that renders keys at their procedural animated positions with attached lock badges. */
		private final class KeyDeckCanvas extends Table {
			KeyDeckCanvas() {
				// Apply canvas-local transform so drawChildren, drop-slot outlines, shadows,
				// and lock badges align pixel-for-pixel with pads[slot] hitboxes and RT_FLIP.
				setTransform(true);
			}

			@Override
			public float getPrefWidth() {
				return is24kMode() ? pianoCanvasW : super.getPrefWidth();
			}

			@Override
			public float getPrefHeight() {
				return is24kMode() ? pianoCanvasH : super.getPrefHeight();
			}

			@Override
			public void layout() {
				if (is24kMode()) {
					for (int slot = 0; slot < laneCount; slot++) {
						pads[slot].setBounds(nominalSlotX[slot], nominalSlotY[slot], nominalSlotW[slot], nominalSlotH[slot]);
						pads[slot].validate();
					}
				} else {
					super.layout();
				}
				final boolean firstLayout = !canvasLaidOut;
				canvasLaidOut = true;
				if (!dragThresholdCrossed) {
					snapAllTargetsFromSlots(firstLayout || !animating);
					if (firstLayout) {
						animating = false;
					}
				}
			}

			@Override
			protected void drawChildren(Batch batch, float parentAlpha) {
				if (laneCount == 0) {
					return;
				}
				final Color prev = batch.getColor();
				final float prevR = prev.r, prevG = prev.g, prevB = prev.b, prevA = prev.a;
				// Stitch E/F: never dim keys into muddy grey in RAN mode; keep pure crisp white/dark keycaps
				final float effAlpha = parentAlpha;

				if (is24kMode()) {
					// Strict 24K/48K piano Z-order:
					// 1. non-dragged white + WU/WD keys
					for (int slot = 0; slot < laneCount; slot++) {
						if (isPianoBlackSlot(slot) || (dragThresholdCrossed && slot == pointerDownSlot)) {
							continue;
						}
						drawKeyPadAtAnimatedPos(batch, slot, effAlpha, false);
					}
					// 2. drop-slot outline if hoverSlot is white/wheel
					if (dragThresholdCrossed && hoverSlot >= 0 && hoverSlot < laneCount && !isPianoBlackSlot(hoverSlot)) {
						batch.setColor(1f, 1f, 1f, parentAlpha);
						theme.keyDropSlot.draw(batch, slotX(hoverSlot), slotY(hoverSlot), slotW(hoverSlot), slotH(hoverSlot));
					}
					// 3. non-dragged black keys on top of white keys
					for (int slot = 0; slot < laneCount; slot++) {
						if (!isPianoBlackSlot(slot) || (dragThresholdCrossed && slot == pointerDownSlot)) {
							continue;
						}
						drawKeyPadAtAnimatedPos(batch, slot, effAlpha, false);
					}
					// 4. drop-slot outline if hoverSlot is black
					if (dragThresholdCrossed && hoverSlot >= 0 && hoverSlot < laneCount && isPianoBlackSlot(hoverSlot)) {
						batch.setColor(1f, 1f, 1f, parentAlpha);
						theme.keyDropSlot.draw(batch, slotX(hoverSlot), slotY(hoverSlot), slotW(hoverSlot), slotH(hoverSlot));
					}
					// 5. actively dragged key always drawn last on top
					if (dragThresholdCrossed && pointerDownSlot >= 0 && pointerDownSlot < laneCount) {
						drawKeyPadAtAnimatedPos(batch, pointerDownSlot, parentAlpha, true);
					}
					batch.setColor(prevR, prevG, prevB, prevA);
					return;
				}

				// 1. Target drop-slot outline while dragging
				if (dragThresholdCrossed && hoverSlot >= 0 && hoverSlot < laneCount) {
					batch.setColor(1f, 1f, 1f, parentAlpha);
					theme.keyDropSlot.draw(batch, slotX(hoverSlot), slotY(hoverSlot), slotW(hoverSlot), slotH(hoverSlot));
				}

				// 2. Resting and gliding keys
				for (int slot = 0; slot < laneCount; slot++) {
					if (dragThresholdCrossed && slot == pointerDownSlot) {
						continue;
					}
					drawKeyPadAtAnimatedPos(batch, slot, effAlpha, false);
				}

				// 3. Dragged key drawn last on top with subtle drop shadow and accent rim
				if (dragThresholdCrossed && pointerDownSlot >= 0 && pointerDownSlot < laneCount) {
					drawKeyPadAtAnimatedPos(batch, pointerDownSlot, parentAlpha, true);
				}

				batch.setColor(prevR, prevG, prevB, prevA);
			}

			private void drawKeyPadAtAnimatedPos(Batch batch, int slot, float alpha, boolean isDragged) {
				final TextButton pad = pads[slot];
				final int keyId = currentLanes[slot];
				final float origX = pad.getX();
				final float origY = pad.getY();
				final float origW = pad.getWidth();
				final float origH = pad.getHeight();
				final float drawX = (keyId >= 0 && keyId < laneCount && initialized[keyId]) ? animX[keyId] : origX;
				final float drawY = ((keyId >= 0 && keyId < laneCount && initialized[keyId]) ? animY[keyId] : origY)
						+ ((keyId >= 0 && keyId < laneCount) ? lift[keyId] : 0f);
				final float drawW = (is24kMode() && keyId >= 0 && keyId < laneCount && initialized[keyId])
						? animW[keyId] : origW;
				final float drawH = (is24kMode() && keyId >= 0 && keyId < laneCount && initialized[keyId])
						? animH[keyId] : origH;

				if (isDragged) {
					batch.setColor(1f, 1f, 1f, alpha * 0.70f);
					theme.shadow.draw(batch, drawX - 2f, drawY - KEY_LIFT_PX - 1f, drawW + 4f, drawH + 2f);
				}

				final boolean sizeChanged = Math.abs(drawW - origW) > 0.25f || Math.abs(drawH - origH) > 0.25f;
				final float origPadTop = pad.getPadTop();
				final float desiredPadTop = is24kMode()
						? ((drawH > pianoBlackH + 10f) ? pianoBlackH : 0f)
						: origPadTop;
				final boolean padChanged = Math.abs(desiredPadTop - origPadTop) > 0.25f;

				pad.setBounds(drawX, drawY, drawW, drawH);
				if (padChanged) {
					pad.padTop(desiredPadTop);
				}
				if (sizeChanged || padChanged) {
					pad.layout();
				}
				pad.draw(batch, alpha);
				pad.setBounds(origX, origY, origW, origH);
				if (padChanged) {
					pad.padTop(origPadTop);
				}
				if (sizeChanged || padChanged) {
					pad.layout();
				}

				if (isDragged) {
					batch.setColor(1f, 1f, 1f, alpha);
					theme.keyDropSlot.draw(batch, drawX, drawY, drawW, drawH);
				}

				// Attached top-right Symbol.LOCK badge glides directly with the key
				if (isSlotLocked(slot)) {
					final float badgeSz = Math.min(compact ? 10f : 12f, Math.max(7f, drawW - 4f));
					final float bx = drawX + drawW - badgeSz - 2.5f;
					final float by = drawY + drawH - badgeSz - 2.5f;
					final Color c = theme.cKeyLockRim;
					batch.setColor(c.r, c.g, c.b, alpha);
					batch.draw(lockIconRegion, bx, by, badgeSz, badgeSz);
				}
			}
		}
	}
}
