package bms.player.beatoraja.song;

import java.nio.file.Path;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.logging.Filter;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import bms.model.BMSDecoder;
import bms.model.BMSModel;
import bms.model.BMSONDecoder;
import bms.model.ChartDecoder;
import bms.model.ChartSource;

/**
 * Shared quiet chart-decoder helpers for background library scans (resource backfill and
 * selection-screen folder-lamp/scoring-mode previews).
 * <p>
 * Suppresses both {@link ChartDecoder#printLog(String)} DecodeLog dumps and inline
 * {@code Logger.getGlobal().warning(...)} calls strictly on the decoding thread while leaving
 * {@code SEVERE} errors, real gameplay decoding ({@code PlayerResource.loadBMSModel}), and all
 * other threads ({@code AudioDiagnostics}, {@code MainController}, etc.) untouched.
 */
public final class QuietChartDecoders {

	private static final Object WARNING_FILTER_LOCK = new Object();
	// Only populated on threads actively executing quiet chart decodes; unrelated threads
	// never create a ThreadLocalMap entry.
	private static final ThreadLocal<Boolean> SUPPRESS_WARNINGS = new ThreadLocal<>();

	private QuietChartDecoders() {
	}

	private static final class DecoderWarningFilter implements Filter {
		private final Filter delegate;

		DecoderWarningFilter(Filter delegate) {
			this.delegate = delegate;
		}

		@Override
		public boolean isLoggable(LogRecord record) {
			if (record != null
					&& Boolean.TRUE.equals(SUPPRESS_WARNINGS.get())
					&& record.getLevel() != null
					&& record.getLevel().intValue() <= Level.WARNING.intValue()) {
				return false;
			}
			return delegate == null || delegate.isLoggable(record);
		}
	}

	private static final class QuietBMSDecoder extends BMSDecoder {
		QuietBMSDecoder(int lntype) {
			super(lntype);
		}

		@Override
		protected void printLog(String path) {
			// Background chart scans suppress per-chart DecodeLog dumps.
		}
	}

	private static final class QuietBMSONDecoder extends BMSONDecoder {
		QuietBMSONDecoder(int lntype) {
			super(lntype);
		}

		@Override
		protected void printLog(String path) {
			// Background chart scans suppress per-chart DecodeLog dumps.
		}
	}

	public static BMSDecoder newBmsDecoder(int lntype) {
		return new QuietBMSDecoder(lntype);
	}

	public static BMSONDecoder newBmsonDecoder(int lntype) {
		return new QuietBMSONDecoder(lntype);
	}

	/**
	 * Matches {@link ChartDecoder#getDecoder(Path)} extension dispatch, returning a quiet
	 * decoder whose {@code printLog(String)} is suppressed.
	 */
	public static ChartDecoder getDecoder(Path path) {
		return path != null ? getDecoder(path.toString()) : null;
	}

	/**
	 * Matches {@link ChartDecoder#getDecoder(ChartSource)} extension dispatch, returning a quiet
	 * decoder whose {@code printLog(String)} is suppressed.
	 */
	public static ChartDecoder getDecoder(ChartSource source) {
		return source != null ? getDecoder(source.location()) : null;
	}

	/**
	 * Matches {@link ChartDecoder#getDecoder(String)} extension dispatch (case-insensitive
	 * {@code .bms}, {@code .bme}, {@code .bml}, {@code .pms}, {@code .bmson}).
	 */
	public static ChartDecoder getDecoder(String location) {
		if (location == null) {
			return null;
		}
		final String lower = location.toLowerCase(Locale.ROOT);
		if (lower.endsWith(".bms") || lower.endsWith(".bme") || lower.endsWith(".bml") || lower.endsWith(".pms")) {
			return newBmsDecoder(BMSModel.LNTYPE_LONGNOTE);
		}
		if (lower.endsWith(".bmson")) {
			return newBmsonDecoder(BMSModel.LNTYPE_LONGNOTE);
		}
		return null;
	}

	/**
	 * Executes {@code action} with {@code Logger.getGlobal()} records at {@code <= WARNING}
	 * suppressed strictly on the current thread. Reentrant and always restores prior state.
	 */
	public static <T> T decodeQuietly(Supplier<T> action) {
		ensureWarningFilterInstalled();
		final Boolean previous = SUPPRESS_WARNINGS.get();
		SUPPRESS_WARNINGS.set(Boolean.TRUE);
		try {
			return action.get();
		} finally {
			if (previous == null) {
				SUPPRESS_WARNINGS.remove();
			} else {
				SUPPRESS_WARNINGS.set(previous);
			}
		}
	}

	static void ensureWarningFilterInstalled() {
		final Logger global = Logger.getGlobal();
		if (global.getFilter() instanceof DecoderWarningFilter) {
			return;
		}
		synchronized (WARNING_FILTER_LOCK) {
			final Filter current = global.getFilter();
			if (!(current instanceof DecoderWarningFilter)) {
				global.setFilter(new DecoderWarningFilter(current));
			}
		}
	}
}
