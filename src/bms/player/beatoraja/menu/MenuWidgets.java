package bms.player.beatoraja.menu;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.InputEvent;
import com.badlogic.gdx.scenes.scene2d.InputListener;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.Touchable;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.ui.TextButton;
import com.badlogic.gdx.scenes.scene2d.utils.ClickListener;
import com.badlogic.gdx.scenes.scene2d.utils.Drawable;
import com.badlogic.gdx.utils.Align;

import bms.model.Mode;
import bms.player.beatoraja.pattern.FixedLaneShuffleModifier;
import bms.player.beatoraja.pattern.RandomTrainerConfig;

/**
 * Pure Scene2D custom widgets for the unified in-game settings center.
 *
 * <p>All widgets support zero-rebuild in-place state updates and coordinate with a shared slider
 * drag guard ({@link #isAnySliderDragging()}) so active pointer drags are never interrupted by
 * overlay tree rebuilds.
 */
final class MenuWidgets {

	private static int activeSliderDrags;

	private MenuWidgets() {
	}

	static boolean isAnySliderDragging() {
		return activeSliderDrags > 0;
	}

	static void resetSliderDrags() {
		activeSliderDrags = 0;
	}

	// ---- ToggleSwitch --------------------------------------------------------------------------

	static final class ToggleSwitch extends Table {
		private static final float WIDTH = 48f;
		private static final float HEIGHT = 24f;
		private static final float KNOB_SIZE = 18f;
		private static final float KNOB_PAD = 3f;

		private final MenuTheme theme;
		private boolean checked;
		private boolean disabled;

		ToggleSwitch(MenuTheme theme, boolean initial, Consumer<Boolean> onToggle) {
			this.theme = Objects.requireNonNull(theme, "theme");
			this.checked = initial;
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
			final float knobX = checked ? (x + w - KNOB_PAD - knob) : (x + KNOB_PAD);
			if (disabled) {
				batch.setColor(0.68f, 0.74f, 0.82f, alpha * 0.65f);
			} else {
				batch.setColor(0.97f, 0.99f, 1f, alpha);
			}
			theme.circle.draw(batch, knobX, knobY, knob, knob);

			batch.setColor(prevR, prevG, prevB, prevA);
		}
	}

	// ---- SmoothSlider --------------------------------------------------------------------------

	static final class SmoothSlider extends Table {
		private static final float BUTTON_SIZE = 26f;
		private static final float TRACK_HEIGHT = 6f;
		private static final float KNOB_SIZE = 14f;
		private static final float HALO_SIZE = 20f;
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

			TrackActor() {
				setTouchable(Touchable.enabled);
				addListener(new InputListener() {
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

			private void beginDrag() {
				if (!dragging) {
					dragging = true;
					activeSliderDrags++;
				}
			}

			void endDrag() {
				if (dragging) {
					dragging = false;
					activeSliderDrags = Math.max(0, activeSliderDrags - 1);
				}
			}

			@Override
			protected void setStage(Stage stage) {
				if (stage == null) {
					endDrag();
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

				if (!disabled) {
					final Color glow = warnAccent ? MenuTheme.GOLD : MenuTheme.MINT;
					batch.setColor(glow.r, glow.g, glow.b, alpha * (dragging ? 0.36f : 0.20f));
					theme.circle.draw(batch, knobCx - HALO_SIZE * 0.5f, cy - HALO_SIZE * 0.5f, HALO_SIZE, HALO_SIZE);
					batch.setColor(0.97f, 0.99f, 1f, alpha);
				} else {
					batch.setColor(0.60f, 0.68f, 0.78f, alpha * 0.70f);
				}
				theme.circle.draw(batch, knobCx - KNOB_SIZE * 0.5f, cy - KNOB_SIZE * 0.5f, KNOB_SIZE, KNOB_SIZE);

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
		private T selected;
		private boolean disabled;

		SegmentedBar(
				MenuTheme theme,
				List<Option<T>> options,
				T selected,
				float height,
				Consumer<T> onSelect) {
			this.theme = Objects.requireNonNull(theme, "theme");
			this.options = options != null ? List.copyOf(options) : List.of();
			this.buttons = new ArrayList<>(this.options.size());
			this.selected = selected;

			setBackground(theme.segmentedBg);
			pad(3f);

			final float btnHeight = height > 0f ? height : 28f;
			for (int i = 0; i < this.options.size(); i++) {
				final Option<T> opt = this.options.get(i);
				final boolean active = Objects.equals(opt.value(), selected);
				final TextButton btn = new TextButton(
						opt.label() != null ? opt.label() : "",
						active ? theme.segmentedItemActive : theme.segmentedItem);
				btn.getLabel().setEllipsis(true);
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
				add(btn).uniformX().growX().minWidth(0f).height(btnHeight)
						.padLeft(i > 0 ? 3f : 0f);
			}
		}

		T getSelected() {
			return selected;
		}

		void setSelected(T value) {
			this.selected = value;
			for (int i = 0; i < options.size(); i++) {
				final boolean active = Objects.equals(options.get(i).value(), value);
				buttons.get(i).setStyle(active ? theme.segmentedItemActive : theme.segmentedItem);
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

	// ---- KeyDeckWidget -------------------------------------------------------------------------

	static final class KeyDeckWidget extends Table {
		private final MenuTheme theme;
		private final Mode mode;
		private final int side;
		private final boolean includeScratch;
		private final boolean lockedMode;
		private final boolean compact;
		private final int[] colorGroups;
		private final TextButton[] pads;

		KeyDeckWidget(
				MenuTheme theme,
				Mode mode,
				int side,
				boolean includeScratch,
				boolean lockedMode,
				boolean compact,
				IntConsumer onPadClick) {
			this.theme = Objects.requireNonNull(theme, "theme");
			this.mode = mode != null ? mode : Mode.BEAT_7K;
			this.side = side == 1 && this.mode.player == 2 ? 1 : 0;
			this.includeScratch = includeScratch;
			this.lockedMode = lockedMode;
			this.compact = compact;

			final int laneCount = Math.max(0,
					FixedLaneShuffleModifier.expectedKeyCount(this.mode, this.side, this.includeScratch));
			this.colorGroups = RandomTrainerConfig.keyColorGroups(this.mode, this.side, this.includeScratch);
			this.pads = new TextButton[laneCount];

			for (int i = 0; i < laneCount; i++) {
				final int slotIndex = i;
				final TextButton pad = new TextButton(String.valueOf(i + 1), styleForPad(i, false, false));
				pad.setName((lockedMode ? "RT_LOCK_" : "RT_LANE_") + i);
				pad.getLabel().setAlignment(Align.center);
				pad.getLabel().setEllipsis(false);
				pad.addListener(new ClickListener() {
					@Override
					public void clicked(InputEvent event, float x, float y) {
						if (!pad.isDisabled() && onPadClick != null) {
							onPadClick.accept(slotIndex);
						}
					}
				});
				pads[i] = pad;
			}

			buildDeckLayout();
		}

		int getPadCount() {
			return pads.length;
		}

		TextButton getPad(int index) {
			return index >= 0 && index < pads.length ? pads[index] : null;
		}

		void refreshFixed(int[] lanes, int selectedSwapSlot, IntFunction<String> laneLabelFn) {
			final boolean singleLine = compact && is24kMode();
			for (int i = 0; i < pads.length; i++) {
				final String slotLabel = labelFor(laneLabelFn, i);
				final int mappedIdx = (lanes != null && i < lanes.length) ? lanes[i] : i;
				if (mappedIdx == i) {
					pads[i].setText(slotLabel);
				} else {
					final String mappedLabel = labelFor(laneLabelFn, mappedIdx);
					pads[i].setText(singleLine ? (slotLabel + "→" + mappedLabel) : (slotLabel + "\n→" + mappedLabel));
				}
				pads[i].setStyle(styleForPad(i, i == selectedSwapSlot, false));
			}
		}

		void refreshLocked(int[] locks, IntFunction<String> laneLabelFn) {
			final boolean singleLine = compact && is24kMode();
			for (int i = 0; i < pads.length; i++) {
				final String self = labelFor(laneLabelFn, i);
				final int target = (locks != null && i < locks.length) ? locks[i] : -1;
				final boolean isLocked = target >= 0;
				if (isLocked) {
					final String targetLabel = labelFor(laneLabelFn, target);
					pads[i].setText(singleLine ? (self + "→" + targetLabel) : (self + "\n→" + targetLabel));
				} else {
					pads[i].setText(singleLine ? (self + ":自") : (self + "\n自由"));
				}
				pads[i].setStyle(styleForPad(i, false, isLocked));
			}
		}

		private void buildDeckLayout() {
			align(Align.center);
			if (pads.length == 0) {
				return;
			}
			switch (mode) {
				case BEAT_5K, BEAT_7K, BEAT_10K, BEAT_14K -> buildBeatDeck();
				case POPN_5K, POPN_9K -> buildPopnDeck();
				default -> buildKeyboardGridDeck();
			}
		}

		private void buildBeatDeck() {
			final int playableCount = (mode == Mode.BEAT_5K || mode == Mode.BEAT_10K) ? 5 : 7;
			final int scratchIdx = (includeScratch && pads.length > playableCount) ? playableCount : -1;

			final float keyW = compact ? 46f : 62f;
			final float gap = compact ? 4f : 6f;
			final float upperH = compact ? 38f : 46f;
			final float lowerH = compact ? 44f : 54f;
			final float discSize = compact ? 56f : 76f;
			final float halfIndent = (keyW + gap) * 0.5f;

			final Table keysTable = new Table();
			keysTable.align(Align.center);

			// Upper row: black/blue keys (indices 1, 3, 5 for 7K/14K; 1, 3 for 5K/10K)
			final Table upperRow = new Table();
			upperRow.padLeft(halfIndent).padRight(halfIndent);
			int upperCol = 0;
			for (int idx = 1; idx < playableCount && idx < pads.length; idx += 2) {
				upperRow.add(pads[idx]).minWidth(0f).width(keyW).height(upperH)
						.padLeft(upperCol > 0 ? gap : 0f);
				upperCol++;
			}

			// Lower row: white keys (indices 0, 2, 4, 6 for 7K/14K; 0, 2, 4 for 5K/10K)
			final Table lowerRow = new Table();
			int lowerCol = 0;
			for (int idx = 0; idx < playableCount && idx < pads.length; idx += 2) {
				lowerRow.add(pads[idx]).minWidth(0f).width(keyW).height(lowerH)
						.padLeft(lowerCol > 0 ? gap : 0f);
				lowerCol++;
			}

			keysTable.add(upperRow).padBottom(gap).row();
			keysTable.add(lowerRow);

			if (scratchIdx >= 0 && side == 0) {
				add(pads[scratchIdx]).minWidth(0f).size(discSize, discSize).center().padRight(gap + 6f);
			}
			add(keysTable).center();
			if (scratchIdx >= 0 && side == 1) {
				add(pads[scratchIdx]).minWidth(0f).size(discSize, discSize).center().padLeft(gap + 6f);
			}
		}

		private void buildPopnDeck() {
			final float keyW = compact ? 44f : 56f;
			final float gap = compact ? 4f : 6f;
			final float upperH = compact ? 38f : 44f;
			final float lowerH = compact ? 42f : 48f;
			final float halfIndent = (keyW + gap) * 0.5f;

			final Table upperRow = new Table();
			upperRow.padLeft(halfIndent).padRight(halfIndent);
			int upperCol = 0;
			for (int idx = 1; idx < pads.length; idx += 2) {
				upperRow.add(pads[idx]).minWidth(0f).width(keyW).height(upperH)
						.padLeft(upperCol > 0 ? gap : 0f);
				upperCol++;
			}

			final Table lowerRow = new Table();
			int lowerCol = 0;
			for (int idx = 0; idx < pads.length; idx += 2) {
				lowerRow.add(pads[idx]).minWidth(0f).width(keyW).height(lowerH)
						.padLeft(lowerCol > 0 ? gap : 0f);
				lowerCol++;
			}

			add(upperRow).padBottom(gap).row();
			add(lowerRow);
		}

		private void buildKeyboardGridDeck() {
			final int perRow = compact ? 6 : 12;
			final float padH = compact ? 32f : 40f;
			final float gap = compact ? 3f : 4f;
			for (int i = 0; i < pads.length; i++) {
				add(pads[i]).growX().uniformX().minWidth(0f).height(padH)
						.padRight((i % perRow) == perRow - 1 ? 0f : gap)
						.padBottom(gap);
				if ((i + 1) % perRow == 0 && i + 1 < pads.length) {
					row();
				}
			}
		}

		private boolean is24kMode() {
			return mode == Mode.KEYBOARD_24K || mode == Mode.KEYBOARD_24K_DOUBLE;
		}

		private TextButton.TextButtonStyle styleForPad(int idx, boolean selected, boolean locked) {
			final int group = (idx >= 0 && idx < colorGroups.length) ? colorGroups[idx] : 0;
			if (mode == Mode.POPN_5K || mode == Mode.POPN_9K) {
				if (selected) {
					return theme.keySelected;
				}
				if (locked) {
					return theme.keyLocked;
				}
				final int clamped = Math.max(0, Math.min(group, theme.keyPopn.length - 1));
				return theme.keyPopn[clamped];
			}
			if (group == 2) {
				if (selected) return theme.keyScratchSelected;
				if (locked) return theme.keyScratchLocked;
				return theme.keyScratch;
			}
			if (group == 1) {
				if (selected) return theme.keyBlueSelected;
				if (locked) return theme.keyBlueLocked;
				return theme.keyBlue;
			}
			if (selected) return theme.keyWhiteSelected;
			if (locked) return theme.keyWhiteLocked;
			return theme.keyWhite;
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
	}
}
