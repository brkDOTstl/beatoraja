package bms.player.beatoraja.menu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Sparse layer of explicit setting overrides. A key that is absent inherits from the parent tier.
 * <p>
 * Serialized by libGDX {@code Json} as {@code {"values":{"hispeed":"1.5",...}}}. Values are stored as
 * canonical strings so floats round-trip exactly, and unknown ids written by a newer build are kept
 * (bounded) instead of being dropped on save.
 */
public final class PlaySettingsLayer {
	/** Upper bound on stored entries (known keys plus preserved unknown ids). */
	static final int MAX_ENTRIES = 64;
	private static final int MAX_ID_LENGTH = 64;
	private static final int MAX_VALUE_LENGTH = 64;

	private HashMap<String, String> values = new HashMap<>();

	public PlaySettingsLayer() {
	}

	private HashMap<String, String> map() {
		if (values == null) {
			values = new HashMap<>();
		}
		return values;
	}

	public boolean has(PlaySettingKey key) {
		return key != null && get(key) != null;
	}

	/** Typed value of {@code key}, or {@code null} if absent/invalid. */
	public Object get(PlaySettingKey key) {
		if (key == null) {
			return null;
		}
		String raw = map().get(key.id());
		return raw == null ? null : key.parse(raw);
	}

	/**
	 * Stores a validated value.
	 *
	 * @return {@code true} if the stored value changed
	 */
	public boolean set(PlaySettingKey key, Object value) {
		if (key == null) {
			return false;
		}
		String text = key.format(value);
		if (text == null) {
			return false;
		}
		return !text.equals(map().put(key.id(), text));
	}

	/** @return {@code true} if a value was removed */
	public boolean remove(PlaySettingKey key) {
		return key != null && map().remove(key.id()) != null;
	}

	public boolean isEmpty() {
		return map().isEmpty();
	}

	public void clear() {
		map().clear();
	}

	/** Known keys that currently hold a valid value. */
	public List<PlaySettingKey> keys() {
		List<PlaySettingKey> keys = new ArrayList<>();
		for (PlaySettingKey key : PlaySettingKey.values()) {
			if (has(key)) {
				keys.add(key);
			}
		}
		return keys;
	}

	/** Deep copy (the copy shares no mutable state with this layer). */
	public PlaySettingsLayer copy() {
		PlaySettingsLayer copy = new PlaySettingsLayer();
		copy.values = new HashMap<>(map());
		return copy;
	}

	/** Raw view for tests/diagnostics. */
	Map<String, String> rawValues() {
		return map();
	}

	/**
	 * Canonicalizes known keys (dropping invalid values) and bounds unknown entries.
	 */
	public void validate() {
		HashMap<String, String> m = map();
		Iterator<Map.Entry<String, String>> it = m.entrySet().iterator();
		while (it.hasNext()) {
			Map.Entry<String, String> e = it.next();
			String id = e.getKey();
			String raw = e.getValue();
			if (id == null || raw == null || id.length() > MAX_ID_LENGTH || raw.length() > MAX_VALUE_LENGTH) {
				it.remove();
				continue;
			}
			PlaySettingKey key = PlaySettingKey.fromId(id);
			if (key != null) {
				String canonical = key.format(raw);
				if (canonical == null) {
					it.remove();
				} else if (!canonical.equals(raw)) {
					e.setValue(canonical);
				}
			}
		}
		if (m.size() > MAX_ENTRIES) {
			// Keep every known key, drop surplus unknown ids deterministically.
			List<String> unknown = new ArrayList<>();
			for (String id : m.keySet()) {
				if (PlaySettingKey.fromId(id) == null) {
					unknown.add(id);
				}
			}
			unknown.sort(null);
			for (int i = unknown.size() - 1; i >= 0 && m.size() > MAX_ENTRIES; i--) {
				m.remove(unknown.get(i));
			}
		}
	}
}
