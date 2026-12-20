package bms.player.beatoraja.menu;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Thread-safe, fail-closed in-memory registry for external MOD / plugin settings UIs exposed inside
 * the native in-game ESC menu.
 *
 * <p>Performs zero disk JAR scanning and zero blocking I/O on the render thread. Invalid schemas
 * downgrade only the offending MOD to a read-only error entry, and duplicate MOD IDs mark all
 * conflicting entries as read-only errors rather than silently shadowing.
 */
public final class ModMenuRegistry {

	public static final int MAX_GROUPS = 16;
	public static final int MAX_ITEMS = 128;
	public static final int MAX_SELECT_OPTIONS = 64;

	public enum ItemType {
		TOGGLE,
		SLIDER,
		STEPPER,
		SELECT,
		STATUS,
		ACTION
	}

	public record SelectOption(String value, String label) {
	}

	public enum StatusTone {
		NEUTRAL,
		ACCENT,
		WARN,
		ERROR
	}

	public record StatusValue(String text, StatusTone tone) {
		public StatusValue {
			text = text != null ? text : "";
			tone = tone != null ? tone : StatusTone.NEUTRAL;
		}
	}

	public record ModItem(
			String key,
			ItemType type,
			String label,
			String hint,
			double min,
			double max,
			double step,
			String unit,
			List<SelectOption> options,
			boolean readOnly,
			boolean confirm,
			String applyTiming) {
		public ModItem {
			options = options != null ? List.copyOf(options) : List.of();
		}
	}

	public record ModGroup(String id, String title, List<ModItem> items) {
		public ModGroup {
			items = items != null ? List.copyOf(items) : List.of();
		}
	}

	public record ModStateSnapshot(
			String revision,
			Map<String, Object> values,
			Map<String, StatusValue> status,
			String errorMessage) {
		public ModStateSnapshot {
			values = immutableCopy(values);
			status = immutableCopy(status);
		}
	}

	public record ModActionResult(
			boolean ok,
			String revision,
			Map<String, Object> values,
			Map<String, StatusValue> status,
			String message) {
		public ModActionResult {
			values = immutableCopy(values);
			status = immutableCopy(status);
		}
	}

	public interface ModBackend {
		ModStateSnapshot readState() throws Exception;

		ModActionResult applyValue(String key, Object value, String expectedRevision) throws Exception;

		ModActionResult triggerAction(String key, String expectedRevision) throws Exception;
	}

	public record RegisteredMod(
			String id,
			String name,
			String version,
			String fallbackHint,
			List<ModGroup> groups,
			ModBackend backend,
			String conflictOrError) {
		public RegisteredMod {
			groups = groups != null ? List.copyOf(groups) : List.of();
		}

		public boolean isReadOnlyError() {
			return conflictOrError != null && !conflictOrError.isBlank();
		}
	}

	private final Object lock = new Object();
	private final List<RegisteredMod> entries = new ArrayList<>();

	public RegisteredMod register(RegisteredMod mod) {
		if (mod == null) {
			return null;
		}
		final RegisteredMod validated = validateSingle(mod);
		synchronized (lock) {
			final String id = validated.id();
			boolean duplicateFound = false;
			if (id != null && !id.isBlank()) {
				for (int i = 0; i < entries.size(); i++) {
					final RegisteredMod existing = entries.get(i);
					if (id.equals(existing.id())) {
						duplicateFound = true;
						entries.set(i, downgradeError(existing, MenuI18n.tf("mod.err.conflict", id)));
					}
				}
			}
			final RegisteredMod toStore = duplicateFound
					? downgradeError(validated, MenuI18n.tf("mod.err.conflict", id))
					: validated;
			entries.add(toStore);
			return toStore;
		}
	}

	public boolean unregister(String id) {
		if (id == null) {
			return false;
		}
		synchronized (lock) {
			return entries.removeIf(m -> id.equals(m.id()));
		}
	}

	public List<RegisteredMod> getLoadedMods() {
		synchronized (lock) {
			return List.copyOf(entries);
		}
	}

	public RegisteredMod findById(String id) {
		if (id == null) {
			return null;
		}
		synchronized (lock) {
			for (RegisteredMod mod : entries) {
				if (id.equals(mod.id())) {
					return mod;
				}
			}
			return null;
		}
	}

	public void clear() {
		synchronized (lock) {
			entries.clear();
		}
	}

	public static ModStateSnapshot safeReadState(RegisteredMod mod) {
		if (mod == null) {
			return new ModStateSnapshot(null, Map.of(), Map.of(), MenuI18n.t("mod.err.notFound"));
		}
		if (mod.isReadOnlyError()) {
			return new ModStateSnapshot(null, Map.of(), Map.of(), mod.conflictOrError());
		}
		if (mod.backend() == null) {
			return new ModStateSnapshot(null, Map.of(), Map.of(), MenuI18n.t("mod.err.noBackend"));
		}
		try {
			final ModStateSnapshot snapshot = mod.backend().readState();
			if (snapshot == null) {
				return new ModStateSnapshot(null, Map.of(), Map.of(), MenuI18n.t("mod.err.nullState"));
			}
			return snapshot;
		} catch (Throwable t) {
			return new ModStateSnapshot(null, Map.of(), Map.of(), MenuI18n.tf("mod.err.readFailed", safeMessage(t)));
		}
	}

	public static ModActionResult safeApplyValue(
			RegisteredMod mod, String key, Object value, String expectedRevision) {
		if (mod == null) {
			return new ModActionResult(false, null, Map.of(), Map.of(), MenuI18n.t("mod.err.notFound"));
		}
		if (mod.isReadOnlyError()) {
			return new ModActionResult(false, null, Map.of(), Map.of(), mod.conflictOrError());
		}
		if (mod.backend() == null) {
			return new ModActionResult(false, null, Map.of(), Map.of(), MenuI18n.t("mod.err.noBackend"));
		}
		try {
			final ModActionResult result = mod.backend().applyValue(key, value, expectedRevision);
			if (result == null) {
				return new ModActionResult(false, expectedRevision, Map.of(), Map.of(), MenuI18n.t("mod.err.nullResult"));
			}
			return result;
		} catch (Throwable t) {
			return new ModActionResult(false, expectedRevision, Map.of(), Map.of(),
					MenuI18n.tf("mod.err.applyFailed", safeMessage(t)));
		}
	}

	public static ModActionResult safeTriggerAction(
			RegisteredMod mod, String key, String expectedRevision) {
		if (mod == null) {
			return new ModActionResult(false, null, Map.of(), Map.of(), MenuI18n.t("mod.err.notFound"));
		}
		if (mod.isReadOnlyError()) {
			return new ModActionResult(false, null, Map.of(), Map.of(), mod.conflictOrError());
		}
		if (mod.backend() == null) {
			return new ModActionResult(false, null, Map.of(), Map.of(), MenuI18n.t("mod.err.noBackend"));
		}
		try {
			final ModActionResult result = mod.backend().triggerAction(key, expectedRevision);
			if (result == null) {
				return new ModActionResult(false, expectedRevision, Map.of(), Map.of(), MenuI18n.t("mod.err.nullResult"));
			}
			return result;
		} catch (Throwable t) {
			return new ModActionResult(false, expectedRevision, Map.of(), Map.of(),
					MenuI18n.tf("mod.err.actionFailed", safeMessage(t)));
		}
	}

	private static RegisteredMod validateSingle(RegisteredMod mod) {
		if (mod.isReadOnlyError()) {
			return downgradeError(mod, mod.conflictOrError());
		}
		if (mod.id() == null || mod.id().isBlank()) {
			return downgradeError(mod, MenuI18n.t("mod.err.emptyId"));
		}
		if (mod.name() == null || mod.name().isBlank()) {
			return downgradeError(mod, MenuI18n.t("mod.err.emptyName"));
		}
		if (mod.backend() == null) {
			return downgradeError(mod, MenuI18n.t("mod.err.missingBackend"));
		}
		final List<ModGroup> groups = mod.groups();
		if (groups.size() > MAX_GROUPS) {
			return downgradeError(mod, MenuI18n.tf("mod.err.tooManyGroups", MAX_GROUPS));
		}
		final Set<String> groupIds = new HashSet<>();
		final Set<String> itemKeys = new HashSet<>();
		int totalItems = 0;
		for (ModGroup group : groups) {
			if (group == null || group.id() == null || group.id().isBlank()) {
				return downgradeError(mod, MenuI18n.t("mod.err.invalidGroupId"));
			}
			if (!groupIds.add(group.id())) {
				return downgradeError(mod, MenuI18n.tf("mod.err.duplicateGroupId", group.id()));
			}
			for (ModItem item : group.items()) {
				totalItems++;
				if (totalItems > MAX_ITEMS) {
					return downgradeError(mod, MenuI18n.tf("mod.err.tooManyItems", MAX_ITEMS));
				}
				if (item == null || item.key() == null || item.key().isBlank()) {
					return downgradeError(mod, MenuI18n.t("mod.err.invalidItemKey"));
				}
				if (item.type() == null) {
					return downgradeError(mod, MenuI18n.tf("mod.err.missingItemType", item.key()));
				}
				if (item.label() == null || item.label().isBlank()) {
					return downgradeError(mod, MenuI18n.tf("mod.err.missingItemLabel", item.key()));
				}
				if (!itemKeys.add(item.key())) {
					return downgradeError(mod, MenuI18n.tf("mod.err.duplicateItemKey", item.key()));
				}
				if (item.type() == ItemType.SELECT) {
					final List<SelectOption> opts = item.options();
					if (opts.size() > MAX_SELECT_OPTIONS) {
						return downgradeError(mod, MenuI18n.tf("mod.err.tooManyOptions", MAX_SELECT_OPTIONS, item.key()));
					}
					final Set<String> optValues = new HashSet<>();
					for (SelectOption opt : opts) {
						if (opt == null || opt.value() == null || opt.value().isBlank()) {
							return downgradeError(mod, MenuI18n.tf("mod.err.emptyOptionValue", item.key()));
						}
						if (!optValues.add(opt.value())) {
							return downgradeError(mod, MenuI18n.tf("mod.err.duplicateOptionValue", opt.value(), item.key()));
						}
					}
				}
			}
		}
		return mod;
	}

	private static RegisteredMod downgradeError(RegisteredMod mod, String error) {
		return new RegisteredMod(
				mod.id(),
				mod.name() != null && !mod.name().isBlank() ? mod.name() : Objects.toString(mod.id(), "unknown"),
				mod.version() != null ? mod.version() : "",
				mod.fallbackHint() != null ? mod.fallbackHint() : "",
				List.of(),
				null,
				error);
	}

	private static <V> Map<String, V> immutableCopy(Map<String, V> source) {
		if (source == null || source.isEmpty()) {
			return Map.of();
		}
		return Collections.unmodifiableMap(new LinkedHashMap<>(source));
	}

	private static String safeMessage(Throwable t) {
		if (t == null) {
			return "unknown";
		}
		final String msg = t.getMessage();
		return (msg != null && !msg.isBlank()) ? msg : t.getClass().getSimpleName();
	}
}
