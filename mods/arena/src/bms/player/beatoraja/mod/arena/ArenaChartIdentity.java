package bms.player.beatoraja.mod.arena;

import java.util.Locale;

import bms.player.beatoraja.song.SongData;

/**
 * Canonical chart identity for Arena candidate matching and online room intersection.
 * <p>
 * Charts are identified strictly by SHA-256 (preferred) or MD5 fallback when SHA-256 is absent.
 * Never merge charts by title, artist, or directory path.
 */
public record ArenaChartIdentity(String sha256, String md5) {

	public ArenaChartIdentity {
		sha256 = normalizeHex(sha256, 64);
		md5 = normalizeHex(md5, 32);
	}

	public static ArenaChartIdentity fromSongData(SongData song) {
		if (song == null) {
			return new ArenaChartIdentity("", "");
		}
		return new ArenaChartIdentity(song.getSha256(), song.getMd5());
	}

	public boolean isValid() {
		return !sha256.isEmpty() || !md5.isEmpty();
	}

	public boolean hasSha256() {
		return !sha256.isEmpty();
	}

	/**
	 * Stable lookup key: {@code sha256:<hex>} when SHA-256 exists, otherwise {@code md5:<hex>}.
	 */
	public String canonicalKey() {
		if (!sha256.isEmpty()) {
			return "sha256:" + sha256;
		}
		if (!md5.isEmpty()) {
			return "md5:" + md5;
		}
		return "";
	}

	/**
	 * Raw hash for online intersection (only SHA-256 crosses the wire).
	 */
	public String wireSha256() {
		return sha256;
	}

	public static String normalizeHex(String raw, int expectedLen) {
		if (raw == null) {
			return "";
		}
		final String trimmed = raw.trim().toLowerCase(Locale.ROOT);
		if (trimmed.length() != expectedLen) {
			return "";
		}
		for (int i = 0; i < trimmed.length(); i++) {
			final char c = trimmed.charAt(i);
			final boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
			if (!hex) {
				return "";
			}
		}
		return trimmed;
	}
}
