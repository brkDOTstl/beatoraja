package bms.player.beatoraja.mod.arena;

import java.util.List;
import java.util.Locale;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.math.Rectangle;

import bms.player.beatoraja.mod.PlaySkinLayoutMetrics;

/**
 * Minimal, self-owned overlay renderer for Arena-only match information that stock skins do not
 * natively display (P1..P4 seat strip, 10s ready/loading barrier, dynamic scoregraph-rect 4P live
 * EX bars, and stage/final standings strip).
 * <p>
 * Strictly zero-cyan Swiss A (Dark) / C (Paper-Ink) polarity with fixed P1..P4 seat identity
 * colors ({@code #77A5FF}, {@code #ADDF61}, {@code #FF8075}, {@code #C099F9}). Never mutates or
 * disposes any skin texture; owns and deterministically disposes its own 1x1 pixel texture and font.
 */
public final class ArenaOverlayRenderer implements AutoCloseable {

	public enum Polarity {
		DARK_A,
		PAPER_C
	}

	private static final Color[] SEAT_COLORS = {
			color(0x77A5FF),
			color(0xADDF61),
			color(0xFF8075),
			color(0xC099F9)
	};

	private static final Color BG_A = colorAlpha(0x09090B, 0.90f);
	private static final Color SURF_A = colorAlpha(0x111114, 0.94f);
	private static final Color FIELD_A = colorAlpha(0x1A1A1E, 0.94f);
	private static final Color FG_A = color(0xFAFAFA);
	private static final Color MUTED_A = color(0xA1A1AA);
	private static final Color LINE_A = color(0x303035);

	private static final Color BG_C = colorAlpha(0xF6F4EF, 0.92f);
	private static final Color SURF_C = colorAlpha(0xFBFAF7, 0.95f);
	private static final Color FIELD_C = colorAlpha(0xEAE8E2, 0.95f);
	private static final Color FG_C = color(0x141413);
	private static final Color MUTED_C = color(0x62615D);
	private static final Color LINE_C = color(0xD2D0CA);

	private static final Color INK_BLACK = color(0x101011);

	private Texture pixel;
	private BitmapFont font;
	private boolean glInitialized;

	private void ensureGlResources() {
		if (glInitialized) {
			return;
		}
		final Pixmap pm = new Pixmap(1, 1, Pixmap.Format.RGBA8888);
		pm.setColor(Color.WHITE);
		pm.fill();
		pixel = new Texture(pm);
		pm.dispose();
		font = new BitmapFont();
		font.getData().markupEnabled = false;
		glInitialized = true;
	}

	/**
	 * Compact top status ribbon drawn on top of the player's own {@code MusicSelectSkin} during
	 * Arena Hub / Lobby / Blind Pick without obstructing the native {@code SkinBar} list.
	 */
	public void renderSelectStrip(
			SpriteBatch batch,
			float width,
			float height,
			ArenaModels.ArenaSessionSnapshot snap,
			Polarity polarity,
			String extraHint) {
		if (batch == null || snap == null || !snap.active() || width <= 0f || height <= 0f) {
			return;
		}
		ensureGlResources();
		final Palette p = palette(polarity);
		final float stripH = Math.max(28f, Math.min(40f, height * 0.055f));
		final float y = height - stripH;
		final boolean wasDrawing = batch.isDrawing();
		final Color prevColor = new Color(batch.getColor());
		if (!wasDrawing) batch.begin();
		try {
			fillRect(batch, 0f, y, width, stripH, p.bg);
			fillRect(batch, 0f, y, width, 1f, p.line);

			final String phaseLabel = switch (snap.phase()) {
				case HUB -> "ARENA / HUB";
				case LOBBY -> "ARENA / ROOM " + snap.roomCode();
				case PICK -> "ARENA / BLIND PICK";
				default -> "ARENA / " + snap.phase().name();
			};
			font.getData().setScale(Math.max(0.85f, Math.min(1.25f, height / 720f)));
			font.setColor(p.fg);
			font.draw(batch, phaseLabel + "  [" + snap.mode().wireName() + "]", 14f, y + stripH * 0.72f);

			float x = Math.min(width * 0.42f, 340f);
			for (ArenaModels.ArenaSeat seat : snap.seats()) {
				final Color sc = seatColor(seat.seatIndex());
				fillRect(batch, x, y + 6f, 26f, stripH - 12f, sc);
				font.setColor(INK_BLACK);
				font.draw(batch, "P" + (seat.seatIndex() + 1), x + 4f, y + stripH * 0.72f);
				font.setColor(p.fg);
				final String st = snap.phase() == ArenaPhase.PICK
						? (seat.pickLocked() ? "LOCK" : "...")
						: (seat.ready() ? "RDY" : "WAIT");
				font.draw(batch, trimName(seat.displayName(), 8) + ":" + st, x + 31f, y + stripH * 0.72f);
				x += Math.max(118f, width * 0.135f);
				if (x > width - 160f) break;
			}
			if (extraHint != null && !extraHint.isBlank()) {
				font.setColor(p.muted);
				font.draw(batch, extraHint, Math.max(14f, width - 250f), y + stripH * 0.72f);
			}
		} finally {
			batch.setColor(prevColor);
			if (!wasDrawing) batch.end();
		}
	}

	/**
	 * Minimal 4-seat Ready/Loading &amp; 10s barrier bar drawn over the player's own {@code MusicDecideSkin}.
	 */
	public void renderDecideOverlay(
			SpriteBatch batch,
			float width,
			float height,
			ArenaModels.ArenaSessionSnapshot snap,
			long remainingSec,
			Polarity polarity) {
		if (batch == null || snap == null || !snap.active() || width <= 0f || height <= 0f) {
			return;
		}
		ensureGlResources();
		final Palette p = palette(polarity);
		final float barH = Math.max(76f, Math.min(110f, height * 0.14f));
		final float margin = 20f;
		final float panelW = Math.max(200f, width - margin * 2f);
		final float y = margin;

		final boolean wasDrawing = batch.isDrawing();
		if (!wasDrawing) batch.begin();
		try {
			fillRect(batch, margin, y, panelW, barH, p.bg);
			strokeRect(batch, margin, y, panelW, barH, p.line);

			font.getData().setScale(Math.max(0.9f, Math.min(1.3f, height / 720f)));
			font.setColor(p.fg);
			final String header = String.format(Locale.ROOT,
					"ARENA STAGE %02d / %02d   READY IN %02ds   [ENTER: READY / ESC: LEAVE]",
					Math.max(1, snap.stageIndex()), Math.max(1, snap.totalStages()), Math.max(0L, remainingSec));
			font.draw(batch, header, margin + 16f, y + barH - 14f);

			final int count = Math.max(1, snap.seats().size());
			final float colW = (panelW - 32f) / count;
			for (int i = 0; i < snap.seats().size(); i++) {
				final ArenaModels.ArenaSeat seat = snap.seats().get(i);
				final float cx = margin + 16f + i * colW;
				final float cy = y + 14f;
				fillRect(batch, cx, cy, 4f, 34f, seatColor(seat.seatIndex()));
				font.setColor(p.fg);
				font.draw(batch, "P" + (seat.seatIndex() + 1) + " " + trimName(seat.displayName(), 12), cx + 10f, cy + 32f);
				font.setColor(p.muted);
				font.draw(batch, seat.playState().name(), cx + 10f, cy + 14f);
			}
		} finally {
			if (!wasDrawing) batch.end();
		}
	}

	/**
	 * Live 4-seat Arena EX &amp; delta bars rendered strictly inside {@link PlaySkinLayoutMetrics}'s
	 * dynamically discovered non-lane scoregraph or safe margin rectangle (never overlapping lanes/gauge).
	 */
	public void renderPlayHudOverlay(
			SpriteBatch batch,
			float viewportW,
			float viewportH,
			PlaySkinLayoutMetrics layout,
			ArenaModels.ArenaSessionSnapshot snap,
			Polarity polarity) {
		if (batch == null || layout == null || snap == null || !snap.active()) {
			return;
		}
		final PlaySkinLayoutMetrics.OverlayPlacement placement = layout.overlayPlacement();
		if (!placement.available() || placement.skinWidth() <= 0f || placement.skinHeight() <= 0f) {
			return;
		}
		ensureGlResources();
		final Palette p = palette(polarity);
		final float sx = viewportW / placement.skinWidth();
		final float sy = viewportH / placement.skinHeight();
		final Rectangle r = placement.skinRect();
		final float rx = r.x * sx;
		final float ry = r.y * sy;
		final float rw = r.width * sx;
		final float rh = r.height * sy;
		if (rw < 80f || rh < 100f) {
			return;
		}

		final List<ArenaModels.ArenaSeat> seats = snap.seats();
		if (seats.isEmpty()) {
			return;
		}
		final ArenaModels.ArenaSeat localSeat = snap.findSeat(snap.localSeatIndex());
		final int localIdx = localSeat != null ? localSeat.seatIndex() : seats.get(0).seatIndex();
		final int localEx = (localSeat != null && localSeat.live() != null) ? localSeat.live().exScore() : 0;
		int maxJudged = 0;
		for (ArenaModels.ArenaSeat s : seats) {
			if (s.live() != null) {
				maxJudged = Math.max(maxJudged, s.live().judgedNotes());
			}
		}
		final int maxExRef = Math.max(2, maxJudged * 2);

		final boolean wasDrawing = batch.isDrawing();
		if (!wasDrawing) batch.begin();
		try {
			fillRect(batch, rx, ry, rw, rh, p.bg);
			fillRect(batch, rx + 4f, ry + 4f, rw - 8f, rh - 8f, p.surf);
			strokeRect(batch, rx, ry, rw, rh, p.line);

			final float scale = Math.max(0.75f, Math.min(1.15f, rw / 260f));
			font.getData().setScale(scale);
			font.setColor(p.fg);
			font.draw(batch, String.format(Locale.ROOT, "ARENA  %02d/%02d",
					Math.max(1, snap.stageIndex()), Math.max(1, snap.totalStages())), rx + 10f, ry + rh - 10f);

			final int cols = seats.size();
			final float pad = 10f;
			final float gap = 6f;
			final float colW = Math.max(16f, (rw - pad * 2f - gap * (cols - 1)) / cols);
			final float barBottom = ry + 44f;
			final float barMaxH = Math.max(40f, rh - 108f);

			for (int i = 0; i < cols; i++) {
				final ArenaModels.ArenaSeat seat = seats.get(i);
				final ArenaModels.ArenaLiveTelemetry live = seat.live();
				final int ex = live != null ? live.exScore() : 0;
				final float frac = maxJudged > 0 ? Math.max(0f, Math.min(1f, (float) ex / (float) maxExRef)) : 0f;
				final float cx = rx + pad + i * (colW + gap);

				fillRect(batch, cx, barBottom, colW, barMaxH, p.field);
				final float barH = barMaxH * frac;
				if (barH > 0.5f) {
					fillRect(batch, cx, barBottom, colW, barH, seatColor(seat.seatIndex()));
					fillRect(batch, cx, barBottom + barH - 2f, colW, 2f, p.fg);
				}

				font.setColor(p.fg);
				final String exText = maxJudged > 0 ? String.valueOf(ex) : "-";
				font.draw(batch, exText, cx + 2f, barBottom + barMaxH + 22f);
				font.draw(batch, "P" + (seat.seatIndex() + 1), cx + 2f, barBottom - 8f);
				font.setColor(p.muted);
				final String diffText = (seat.seatIndex() == localIdx)
						? "±0"
						: (ex >= localEx ? "+" + (ex - localEx) : String.valueOf(ex - localEx));
				font.draw(batch, diffText, cx + 2f, barBottom - 24f);
			}
		} finally {
			if (!wasDrawing) batch.end();
		}
	}

	/**
	 * Compact 4-seat Stage Result / Final Standings panel drawn over the player's own {@code MusicResultSkin}.
	 */
	public void renderResultOverlay(
			SpriteBatch batch,
			float width,
			float height,
			ArenaModels.ArenaSessionSnapshot snap,
			String singleSongIrStatus,
			long remainingSec,
			Polarity polarity) {
		if (batch == null || snap == null || !snap.active() || width <= 0f || height <= 0f) {
			return;
		}
		ensureGlResources();
		final Palette p = palette(polarity);
		final boolean isFinal = snap.phase() == ArenaPhase.FINAL;
		final float panelW = Math.min(width - 40f, Math.max(460f, width * 0.56f));
		final float panelH = Math.min(height - 40f, isFinal ? 330f : 290f);
		final float x = width - panelW - 20f;
		final float y = Math.max(20f, (height - panelH) * 0.5f);

		final boolean wasDrawing = batch.isDrawing();
		if (!wasDrawing) batch.begin();
		try {
			fillRect(batch, x, y, panelW, panelH, p.bg);
			strokeRect(batch, x, y, panelW, panelH, p.line);

			final float scale = Math.max(0.85f, Math.min(1.2f, height / 720f));
			font.getData().setScale(scale);
			font.setColor(p.fg);
			final String title = isFinal
					? "ARENA FINAL STANDINGS  [ENTER: REMATCH / ESC: LEAVE]"
					: String.format(Locale.ROOT, "ARENA STAGE %02d/%02d RESULT  (%02ds)  [ENTER: NEXT / ESC: LEAVE]",
							Math.max(1, snap.stageIndex()), Math.max(1, snap.totalStages()), Math.max(0L, remainingSec));
			font.draw(batch, title, x + 16f, y + panelH - 16f);
			fillRect(batch, x + 16f, y + panelH - 38f, panelW - 32f, 1f, p.line);

			float rowY = y + panelH - 60f;
			final float rowStep = 44f;
			if (!isFinal && snap.latestStageResult() != null) {
				final ArenaMatchRules.StageSettlement st = snap.latestStageResult();
				final List<ArenaMatchRules.SeatStageOutcome> sorted = st.bySeat().stream()
						.sorted((a, b) -> Integer.compare(a.rank(), b.rank()))
						.toList();
				for (ArenaMatchRules.SeatStageOutcome o : sorted) {
					final ArenaModels.ArenaSeat seatObj = snap.findSeat(o.seatIndex());
					final String name = seatObj != null ? seatObj.displayName() : ("P" + (o.seatIndex() + 1));
					fillRect(batch, x + 16f, rowY - 18f, 4f, 26f, seatColor(o.seatIndex()));
					font.setColor(p.fg);
					final String rankStr = (o.forfeited() || o.disconnected()) ? "--" : String.format(Locale.ROOT, "#%d", o.rank());
					final String statusTag = o.disconnected() ? " [DC]" : (o.forfeited() ? " [QUIT]" : "");
					final String line = String.format(Locale.ROOT, "%s  P%d %-12s  EX:%5d  BP:%3d  +%d pts%s",
							rankStr, o.seatIndex() + 1, trimName(name, 12), o.exScore(), o.bp(), o.points(), statusTag);
					font.draw(batch, line, x + 28f, rowY);
					rowY -= rowStep;
				}
			} else {
				for (ArenaMatchRules.StandingRow row : snap.standings()) {
					final ArenaModels.ArenaSeat seatObj = snap.findSeat(row.seatIndex());
					final String name = seatObj != null ? seatObj.displayName() : ("P" + (row.seatIndex() + 1));
					fillRect(batch, x + 16f, rowY - 18f, 4f, 26f, seatColor(row.seatIndex()));
					font.setColor(p.fg);
					final String line = String.format(Locale.ROOT, "#%d  P%d %-12s  PTS:%2d  EX:%6d  BP:%4d",
							row.rank(), row.seatIndex() + 1, trimName(name, 12),
							row.totalPoints(), row.totalEx(), row.totalBp());
					font.draw(batch, line, x + 28f, rowY);
					rowY -= rowStep;
				}
			}

			fillRect(batch, x + 16f, y + 38f, panelW - 32f, 1f, p.line);
			font.setColor(p.muted);
			final String footer = isFinal
					? "Tiebreak: Points -> Total EX -> Lowest BP"
					: "Single-Song IR: " + (singleSongIrStatus == null || singleSongIrStatus.isBlank() ? "N/A" : singleSongIrStatus);
			font.draw(batch, footer, x + 16f, y + 24f);
		} finally {
			if (!wasDrawing) batch.end();
		}
	}

	@Override
	public void close() {
		if (pixel != null) {
			pixel.dispose();
			pixel = null;
		}
		if (font != null) {
			font.dispose();
			font = null;
		}
		glInitialized = false;
	}

	private record Palette(Color bg, Color surf, Color field, Color fg, Color muted, Color line) {
	}

	private static Palette palette(Polarity polarity) {
		return polarity == Polarity.PAPER_C
				? new Palette(BG_C, SURF_C, FIELD_C, FG_C, MUTED_C, LINE_C)
				: new Palette(BG_A, SURF_A, FIELD_A, FG_A, MUTED_A, LINE_A);
	}

	private static Color seatColor(int seatIndex) {
		return SEAT_COLORS[Math.floorMod(seatIndex, SEAT_COLORS.length)];
	}

	private void fillRect(SpriteBatch batch, float x, float y, float w, float h, Color c) {
		batch.setColor(c);
		batch.draw(pixel, x, y, w, h);
		batch.setColor(Color.WHITE);
	}

	private void strokeRect(SpriteBatch batch, float x, float y, float w, float h, Color c) {
		fillRect(batch, x, y, w, 1f, c);
		fillRect(batch, x, y + h - 1f, w, 1f, c);
		fillRect(batch, x, y, 1f, h, c);
		fillRect(batch, x + w - 1f, y, 1f, h, c);
	}

	private static String trimName(String name, int maxLen) {
		if (name == null) return "";
		return name.length() <= maxLen ? name : name.substring(0, maxLen);
	}

	private static Color color(int rgb) {
		return new Color(((rgb >> 16) & 0xFF) / 255f, ((rgb >> 8) & 0xFF) / 255f, (rgb & 0xFF) / 255f, 1f);
	}

	private static Color colorAlpha(int rgb, float a) {
		return new Color(((rgb >> 16) & 0xFF) / 255f, ((rgb >> 8) & 0xFF) / 255f, (rgb & 0xFF) / 255f, a);
	}
}
