package bms.player.beatoraja.mod;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.Attributes;

/**
 * Host Mod SPI version, capability tokens, and fail-closed {@code MANIFEST.MF} compatibility rules.
 * <p>
 * Compatibility rules:
 * <ul>
 *   <li>Only when {@value #MANIFEST_API_VERSION_HEADER} is completely absent from the JAR's main
 *       manifest attributes does the host fall back to legacy API {@code 1.0} (so pre-1.1 JARs such
 *       as existing {@code beatoraja-arena-mod.jar} continue loading unmodified).</li>
 *   <li>Explicit blank values, malformed strings, different major versions, or minor versions higher
 *       than the host ({@value #CURRENT}, compared strictly by integer segments so {@code 1.10 > 1.1})
 *       are rejected fail-closed BEFORE {@code ServiceLoader} instantiation.</li>
 * </ul>
 */
public final class ModApiVersion {

	public static final String MANIFEST_API_VERSION_HEADER = "Beatoraja-Mod-Api-Version";
	public static final String MANIFEST_CAPABILITIES_HEADER = "Beatoraja-Mod-Capabilities";
	public static final String ACTIVE_MOD_PROPERTY_PREFIX = "beatoraja.mod.active.";
	public static final String NATIVE_MODS_PROPERTY = "beatoraja.mod.native";

	public static final int MAJOR = 1;
	public static final int MINOR = 1;
	public static final String CURRENT = MAJOR + "." + MINOR;

	public static final ParsedVersion HOST_VERSION = new ParsedVersion(MAJOR, MINOR);
	public static final ParsedVersion LEGACY_FALLBACK_VERSION = new ParsedVersion(1, 0);

	private static final List<String> SORTED_CAPABILITIES = List.of(
			"anti-double-activation",
			"isolated-play",
			"lifecycle-events-v2",
			"mod-api:1.1",
			"result-snapshot-v1",
			"root-song-folders",
			"select-bar-session",
			"select-filter-session",
			"short-text-input",
			"single-song-ir-gate");

	public static final Set<String> HOST_CAPABILITIES = Collections.unmodifiableSet(
			new LinkedHashSet<>(SORTED_CAPABILITIES));

	public static final String HOST_CAPABILITIES_HEADER = String.join(",", SORTED_CAPABILITIES);

	public record ParsedVersion(int major, int minor) implements Comparable<ParsedVersion> {
		public ParsedVersion {
			if (major < 0 || minor < 0) {
				throw new IllegalArgumentException("Version segments must be non-negative");
			}
		}

		@Override
		public int compareTo(ParsedVersion other) {
			final int cmp = Integer.compare(this.major, other.major);
			return cmp != 0 ? cmp : Integer.compare(this.minor, other.minor);
		}

		@Override
		public String toString() {
			return major + "." + minor;
		}
	}

	public record CompatibilityResult(
			boolean compatible,
			boolean legacyFallback,
			ParsedVersion required,
			String reason) {
	}

	private ModApiVersion() {
	}

	public static String hostCapabilitiesHeader() {
		return HOST_CAPABILITIES_HEADER;
	}

	public static String activeModPropertyKey(String modId) {
		if (modId == null || modId.isBlank()) {
			return "";
		}
		return ACTIVE_MOD_PROPERTY_PREFIX + modId.trim();
	}

	public static Set<String> parseNativeOverrideModIds(String raw) {
		if (raw == null || raw.isBlank()) {
			return Set.of();
		}
		final Set<String> ids = new LinkedHashSet<>();
		for (String part : raw.split(",")) {
			final String trimmed = part.trim();
			if (!trimmed.isEmpty()) {
				ids.add(trimmed);
			}
		}
		return Collections.unmodifiableSet(ids);
	}

	/**
	 * Parses a strict {@code <major>.<minor>} ASCII non-negative integer version string.
	 * Returns {@code null} for null, blank, malformed, negative, 3-segment, or overflowing values.
	 */
	public static ParsedVersion parse(String raw) {
		if (raw == null || raw.isEmpty()) {
			return null;
		}
		final String trimmed = raw.trim();
		final int dot = trimmed.indexOf('.');
		if (dot <= 0 || dot != trimmed.lastIndexOf('.') || dot >= trimmed.length() - 1) {
			return null;
		}
		final String majorPart = trimmed.substring(0, dot);
		final String minorPart = trimmed.substring(dot + 1);
		final int major = parseAsciiNonNegativeInt(majorPart);
		final int minor = parseAsciiNonNegativeInt(minorPart);
		if (major < 0 || minor < 0) {
			return null;
		}
		return new ParsedVersion(major, minor);
	}

	/**
	 * Validates {@value #MANIFEST_API_VERSION_HEADER} from a JAR's main manifest attributes.
	 * Only an absent header falls back to {@code 1.0}; an explicitly present blank header is rejected.
	 */
	public static CompatibilityResult checkManifestCompatibility(Attributes mainAttributes) {
		if (mainAttributes == null) {
			return new CompatibilityResult(true, true, LEGACY_FALLBACK_VERSION, null);
		}
		final Attributes.Name key = new Attributes.Name(MANIFEST_API_VERSION_HEADER);
		if (!mainAttributes.containsKey(key)) {
			return new CompatibilityResult(true, true, LEGACY_FALLBACK_VERSION, null);
		}
		final String value = mainAttributes.getValue(key);
		if (value == null || value.trim().isEmpty()) {
			return new CompatibilityResult(false, false, null,
					"Invalid empty " + MANIFEST_API_VERSION_HEADER + " manifest header");
		}
		return checkRequiredVersion(value);
	}

	/**
	 * Validates an explicitly declared {@code <major>.<minor>} version string against the host API.
	 * Passing {@code null} represents an absent declaration (legacy {@code 1.0} fallback); passing
	 * an empty or blank string is rejected fail-closed.
	 */
	public static CompatibilityResult checkDeclaredVersion(String declaredOrNull) {
		if (declaredOrNull == null) {
			return new CompatibilityResult(true, true, LEGACY_FALLBACK_VERSION, null);
		}
		if (declaredOrNull.trim().isEmpty()) {
			return new CompatibilityResult(false, false, null,
					"Invalid empty " + MANIFEST_API_VERSION_HEADER + " value");
		}
		return checkRequiredVersion(declaredOrNull);
	}

	private static CompatibilityResult checkRequiredVersion(String raw) {
		final ParsedVersion parsed = parse(raw);
		if (parsed == null) {
			return new CompatibilityResult(false, false, null,
					"Malformed " + MANIFEST_API_VERSION_HEADER + " '" + raw.trim()
							+ "' (expected <major>.<minor>, host provides " + CURRENT + ")");
		}
		if (parsed.major() != MAJOR) {
			return new CompatibilityResult(false, false, parsed,
					"Incompatible " + MANIFEST_API_VERSION_HEADER + ": mod requires " + parsed
							+ ", host provides " + CURRENT);
		}
		if (parsed.minor() > MINOR) {
			return new CompatibilityResult(false, false, parsed,
					"Host Mod API too old for " + MANIFEST_API_VERSION_HEADER + ": mod requires " + parsed
							+ ", host provides " + CURRENT);
		}
		return new CompatibilityResult(true, false, parsed, null);
	}

	private static int parseAsciiNonNegativeInt(String s) {
		if (s.isEmpty() || s.length() > 10) {
			return -1;
		}
		long value = 0;
		for (int i = 0; i < s.length(); i++) {
			final char ch = s.charAt(i);
			if (ch < '0' || ch > '9') {
				return -1;
			}
			value = value * 10 + (ch - '0');
			if (value > Integer.MAX_VALUE) {
				return -1;
			}
		}
		return (int) value;
	}
}
