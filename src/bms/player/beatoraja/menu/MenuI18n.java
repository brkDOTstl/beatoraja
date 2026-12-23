package bms.player.beatoraja.menu;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.IllegalFormatException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Lightweight, zero-disk-I/O-after-startup localization helper for the native in-game ESC menu
 * and its controllers ({@code AUTO / ZH / JA / EN}).
 *
 * <p>Bundles {@code resources/InGameMenu.properties} (EN fallback),
 * {@code resources/InGameMenu_zh.properties} (ZH), and
 * {@code resources/InGameMenu_ja.properties} (JA) are loaded once statically as UTF-8 into
 * immutable maps for O(1) lookup with zero per-call disk access.
 */
public final class MenuI18n {

	public enum LanguagePref {
		AUTO,
		ZH,
		JA,
		EN;

		public static LanguagePref fromConfig(String value) {
			if (value != null) {
				final String trimmed = value.trim();
				if ("ZH".equalsIgnoreCase(trimmed)) {
					return ZH;
				}
				if ("JA".equalsIgnoreCase(trimmed)) {
					return JA;
				}
				if ("EN".equalsIgnoreCase(trimmed)) {
					return EN;
				}
			}
			return AUTO;
		}
	}

	public enum UiLanguage {
		ZH("zh"),
		JA("ja"),
		EN("en");

		private final String tag;

		UiLanguage(String tag) {
			this.tag = tag;
		}

		public String tag() {
			return tag;
		}
	}

	private static final Logger LOGGER = Logger.getLogger(MenuI18n.class.getName());
	private static final String BUNDLE_EN = "resources/InGameMenu.properties";
	private static final String BUNDLE_ZH = "resources/InGameMenu_zh.properties";
	private static final String BUNDLE_JA = "resources/InGameMenu_ja.properties";

	private static final Map<String, String> EN_MAP = loadBundle(BUNDLE_EN);
	private static final Map<String, String> ZH_MAP = loadBundle(BUNDLE_ZH);
	private static final Map<String, String> JA_MAP = loadBundle(BUNDLE_JA);

	private static volatile UiLanguage active = resolve("AUTO", Locale.getDefault());

	private MenuI18n() {
	}

	public static UiLanguage resolve(String pref, Locale systemLocale) {
		final LanguagePref parsed = LanguagePref.fromConfig(pref);
		if (parsed == LanguagePref.ZH) {
			return UiLanguage.ZH;
		}
		if (parsed == LanguagePref.JA) {
			return UiLanguage.JA;
		}
		if (parsed == LanguagePref.EN) {
			return UiLanguage.EN;
		}
		if (systemLocale != null) {
			final String lang = systemLocale.getLanguage();
			if ("zh".equalsIgnoreCase(lang)) {
				return UiLanguage.ZH;
			}
			if ("ja".equalsIgnoreCase(lang)) {
				return UiLanguage.JA;
			}
		}
		return UiLanguage.EN;
	}

	public static void syncActive(UiLanguage language) {
		if (language != null) {
			active = language;
		}
	}

	public static UiLanguage getActive() {
		return active;
	}

	public static String t(String key) {
		return t(active, key);
	}

	public static String tf(String key, Object... args) {
		return tf(active, key, args);
	}

	public static String t(UiLanguage lang, String key) {
		if (key == null) {
			return "";
		}
		final UiLanguage effective = lang != null ? lang : UiLanguage.EN;
		final Map<String, String> primary = bundleFor(effective);
		final String value = primary.get(key);
		if (value != null) {
			return value;
		}
		if (primary != EN_MAP) {
			final String fallback = EN_MAP.get(key);
			if (fallback != null) {
				return fallback;
			}
		}
		return key;
	}

	public static String tf(UiLanguage lang, String key, Object... args) {
		final String pattern = t(lang, key);
		if (args == null || args.length == 0) {
			return pattern;
		}
		try {
			return String.format(Locale.ROOT, pattern, args);
		} catch (IllegalFormatException e) {
			return pattern;
		}
	}

	public static Set<String> keys(UiLanguage lang) {
		final UiLanguage effective = lang != null ? lang : UiLanguage.EN;
		return bundleFor(effective).keySet();
	}

	private static Map<String, String> bundleFor(UiLanguage lang) {
		if (lang == UiLanguage.ZH) {
			return ZH_MAP;
		}
		if (lang == UiLanguage.JA) {
			return JA_MAP;
		}
		return EN_MAP;
	}

	private static Map<String, String> loadBundle(String path) {
		InputStream in = null;
		final ClassLoader cl = MenuI18n.class.getClassLoader();
		if (cl != null) {
			in = cl.getResourceAsStream(path);
		}
		if (in == null) {
			in = MenuI18n.class.getResourceAsStream("/" + path);
		}
		if (in == null) {
			LOGGER.log(Level.WARNING, "MenuI18n bundle not found on classpath: {0}", path);
			return Map.of();
		}
		try (InputStream stream = in;
				InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
			final Properties props = new Properties();
			props.load(reader);
			final Map<String, String> map = new LinkedHashMap<>(props.size());
			for (String name : props.stringPropertyNames()) {
				final String val = props.getProperty(name);
				if (val != null) {
					map.put(name, val);
				}
			}
			return Collections.unmodifiableMap(map);
		} catch (IOException e) {
			LOGGER.log(Level.WARNING, "Failed to load MenuI18n bundle: " + path, e);
			return Map.of();
		}
	}
}
