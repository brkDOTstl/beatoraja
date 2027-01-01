package bms.player.beatoraja.mod;

import java.util.function.Consumer;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.InputAdapter;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;

/**
 * Generic, mod-agnostic modal short-text input prompt hosted by {@link ModRuntime}.
 * <p>
 * Consumes all keyboard and pointer input while open so input never penetrates the underlying
 * screen (e.g. {@code MusicSelector}). Pressing {@code ESC} cancels the prompt first without
 * closing the underlying mod session or opening the ESC menu.
 */
public final class ModTextPromptOverlay extends InputAdapter implements AutoCloseable {

	private static final int DEFAULT_MAX_LENGTH = 32;
	private static final int HARD_MAX_LENGTH = 128;

	private final StringBuilder buffer = new StringBuilder();
	private boolean active;
	private String ownerModId = "";
	private String title = "";
	private String hint = "";
	private int maxLength = DEFAULT_MAX_LENGTH;
	private Consumer<String> onConfirm;
	private Runnable onCancel;
	private Runnable visibilityListener;

	private Texture pixel;
	private BitmapFont fallbackFont;

	public void setVisibilityListener(Runnable visibilityListener) {
		this.visibilityListener = visibilityListener;
	}

	public synchronized boolean open(
			String modId,
			String title,
			String hint,
			String initialValue,
			int maxLength,
			Consumer<String> onConfirm,
			Runnable onCancel) {
		if (modId == null || modId.isBlank() || onConfirm == null) {
			return false;
		}
		final Runnable priorCancel = this.active ? this.onCancel : null;
		this.ownerModId = modId.trim();
		this.title = title == null ? "Input" : title.trim();
		this.hint = hint == null ? "" : hint.trim();
		this.maxLength = maxLength <= 0 ? DEFAULT_MAX_LENGTH : Math.min(maxLength, HARD_MAX_LENGTH);
		this.buffer.setLength(0);
		appendSanitized(initialValue);
		this.onConfirm = onConfirm;
		this.onCancel = onCancel;
		this.active = true;
		if (priorCancel != null) {
			try {
				priorCancel.run();
			} catch (Throwable ignored) {
			}
		}
		notifyVisibilityChanged();
		return true;
	}

	public synchronized boolean isActive() {
		return active;
	}

	public synchronized boolean isOwnedBy(String modId) {
		return active && modId != null && modId.equals(ownerModId);
	}

	public synchronized String getOwnerModId() {
		return active ? ownerModId : "";
	}

	public synchronized String getTitle() {
		return active ? title : "";
	}

	public synchronized String getText() {
		return buffer.toString();
	}

	public synchronized boolean typeCharacter(char ch) {
		if (!active) {
			return false;
		}
		if (ch == '\r' || ch == '\n') {
			return submit();
		}
		if (ch == '\b' || ch == 127) {
			return backspace();
		}
		if (ch == 27) { // ESC
			return cancel(null);
		}
		if (ch < 32 || Character.isISOControl(ch)) {
			return true;
		}
		if (buffer.length() < maxLength) {
			buffer.append(ch);
		}
		return true;
	}

	public synchronized boolean backspace() {
		if (!active) {
			return false;
		}
		if (buffer.length() > 0) {
			buffer.setLength(buffer.length() - 1);
		}
		return true;
	}

	public synchronized boolean pasteText(String pasted) {
		if (!active) {
			return false;
		}
		appendSanitized(pasted);
		return true;
	}

	public boolean submit() {
		final Consumer<String> cb;
		final String value;
		synchronized (this) {
			if (!active) {
				return false;
			}
			cb = this.onConfirm;
			value = this.buffer.toString().trim();
			clearLocked();
		}
		notifyVisibilityChanged();
		if (cb != null) {
			try {
				cb.accept(value);
			} catch (Throwable ignored) {
			}
		}
		return true;
	}

	public boolean cancel(String modIdOrNull) {
		final Runnable cb;
		synchronized (this) {
			if (!active) {
				return false;
			}
			if (modIdOrNull != null && !modIdOrNull.isBlank() && !modIdOrNull.equals(ownerModId)) {
				return false;
			}
			cb = this.onCancel;
			clearLocked();
		}
		notifyVisibilityChanged();
		if (cb != null) {
			try {
				cb.run();
			} catch (Throwable ignored) {
			}
		}
		return true;
	}

	// ---- LibGDX InputAdapter (absorbs all input while modal prompt is open) ----

	@Override
	public boolean keyDown(int keycode) {
		if (!isActive()) {
			return false;
		}
		if (keycode == Input.Keys.ESCAPE) {
			cancel(null);
			return true;
		}
		if (keycode == Input.Keys.ENTER || keycode == Input.Keys.NUMPAD_ENTER) {
			submit();
			return true;
		}
		if (keycode == Input.Keys.BACKSPACE) {
			backspace();
			return true;
		}
		if (keycode == Input.Keys.V && Gdx.input != null
				&& (Gdx.input.isKeyPressed(Input.Keys.CONTROL_LEFT) || Gdx.input.isKeyPressed(Input.Keys.CONTROL_RIGHT))
				&& Gdx.app != null && Gdx.app.getClipboard() != null) {
			pasteText(Gdx.app.getClipboard().getContents());
			return true;
		}
		return true;
	}

	@Override
	public boolean keyTyped(char character) {
		if (!isActive()) {
			return false;
		}
		if (character == '\r' || character == '\n' || character == '\b' || character == 127 || character == 27) {
			return true;
		}
		return typeCharacter(character);
	}

	@Override
	public boolean keyUp(int keycode) {
		return isActive();
	}

	@Override
	public boolean touchDown(int screenX, int screenY, int pointer, int button) {
		return isActive();
	}

	@Override
	public boolean touchUp(int screenX, int screenY, int pointer, int button) {
		return isActive();
	}

	@Override
	public boolean touchDragged(int screenX, int screenY, int pointer) {
		return isActive();
	}

	@Override
	public boolean scrolled(float amountX, float amountY) {
		return isActive();
	}

	// ---- Minimal zero-cyan Swiss neutral modal renderer ----

	public void render(SpriteBatch batch, BitmapFont hostFont, float viewportW, float viewportH) {
		if (!isActive() || batch == null || viewportW <= 0f || viewportH <= 0f) {
			return;
		}
		final String curTitle;
		final String curHint;
		final String curText;
		synchronized (this) {
			if (!active) {
				return;
			}
			curTitle = this.title;
			curHint = this.hint;
			curText = this.buffer.toString();
		}
		ensureAssets();
		final BitmapFont font = hostFont != null ? hostFont : fallbackFont;
		if (pixel == null || font == null) {
			return;
		}

		final float cardW = Math.min(viewportW - 40f, Math.max(360f, viewportW * 0.36f));
		final float cardH = 148f;
		final float cardX = Math.round((viewportW - cardW) * 0.5f);
		final float cardY = Math.round((viewportH - cardH) * 0.5f);
		final float fieldX = cardX + 18f;
		final float fieldY = cardY + 52f;
		final float fieldW = cardW - 36f;
		final float fieldH = 34f;

		final boolean wasDrawing = batch.isDrawing();
		final Color prevBatchColor = new Color(batch.getColor());
		final Color prevFontColor = new Color(font.getColor());
		if (!wasDrawing) {
			batch.begin();
		}
		try {
			// Scrim
			batch.setColor(0.05f, 0.06f, 0.07f, 0.62f);
			batch.draw(pixel, 0f, 0f, viewportW, viewportH);

			// Card surface + 1px border + warm coral top accent (zero cyan)
			batch.setColor(0.09f, 0.10f, 0.12f, 0.96f);
			batch.draw(pixel, cardX, cardY, cardW, cardH);
			batch.setColor(0.88f, 0.36f, 0.24f, 1.0f);
			batch.draw(pixel, cardX, cardY + cardH - 3f, cardW, 3f);

			// Input field box
			batch.setColor(0.05f, 0.06f, 0.08f, 1.0f);
			batch.draw(pixel, fieldX, fieldY, fieldW, fieldH);
			batch.setColor(0.32f, 0.35f, 0.40f, 1.0f);
			batch.draw(pixel, fieldX, fieldY, fieldW, 1f);
			batch.draw(pixel, fieldX, fieldY + fieldH - 1f, fieldW, 1f);
			batch.draw(pixel, fieldX, fieldY, 1f, fieldH);
			batch.draw(pixel, fieldX + fieldW - 1f, fieldY, 1f, fieldH);

			batch.setColor(Color.WHITE);
			font.setColor(0.95f, 0.95f, 0.93f, 1.0f);
			font.draw(batch, curTitle, cardX + 18f, cardY + cardH - 18f);

			if (curText.isEmpty() && !curHint.isEmpty()) {
				font.setColor(0.55f, 0.57f, 0.60f, 1.0f);
				font.draw(batch, curHint, fieldX + 10f, fieldY + fieldH - 10f);
			} else {
				final boolean caretOn = ((System.nanoTime() / 450_000_000L) & 1L) == 0L;
				font.setColor(0.98f, 0.98f, 0.96f, 1.0f);
				font.draw(batch, curText + (caretOn ? "_" : ""), fieldX + 10f, fieldY + fieldH - 10f);
			}

			font.setColor(0.68f, 0.70f, 0.73f, 1.0f);
			font.draw(batch, "ENTER Confirm   |   ESC Cancel", cardX + 18f, cardY + 28f);
		} finally {
			font.setColor(prevFontColor);
			batch.setColor(prevBatchColor);
			if (!wasDrawing) {
				batch.end();
			}
		}
	}

	@Override
	public void close() {
		cancel(null);
		if (pixel != null) {
			pixel.dispose();
			pixel = null;
		}
		if (fallbackFont != null) {
			fallbackFont.dispose();
			fallbackFont = null;
		}
	}

	private void appendSanitized(String raw) {
		if (raw == null || raw.isEmpty()) {
			return;
		}
		for (int i = 0; i < raw.length() && buffer.length() < maxLength; i++) {
			final char c = raw.charAt(i);
			if (c >= 32 && !Character.isISOControl(c)) {
				buffer.append(c);
			}
		}
	}

	private void clearLocked() {
		this.active = false;
		this.ownerModId = "";
		this.title = "";
		this.hint = "";
		this.buffer.setLength(0);
		this.onConfirm = null;
		this.onCancel = null;
	}

	private void notifyVisibilityChanged() {
		final Runnable l = this.visibilityListener;
		if (l != null) {
			try {
				l.run();
			} catch (Throwable ignored) {
			}
		}
	}

	private void ensureAssets() {
		if (pixel == null) {
			final Pixmap pm = new Pixmap(1, 1, Pixmap.Format.RGBA8888);
			pm.setColor(Color.WHITE);
			pm.fill();
			pixel = new Texture(pm);
			pm.dispose();
		}
		if (fallbackFont == null) {
			fallbackFont = new BitmapFont();
		}
	}
}
