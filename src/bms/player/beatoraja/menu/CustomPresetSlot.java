package bms.player.beatoraja.menu;

/** One of the player's custom presets (save / apply / clear). */
public final class CustomPresetSlot {
	static final int MAX_NAME_LENGTH = 64;

	private String name = "";
	private PlaySettingsLayer values = new PlaySettingsLayer();

	public CustomPresetSlot() {
	}

	public String getName() {
		return name != null ? name : "";
	}

	public void setName(String name) {
		this.name = sanitizeName(name);
	}

	public PlaySettingsLayer getValues() {
		if (values == null) {
			values = new PlaySettingsLayer();
		}
		return values;
	}

	public void setValues(PlaySettingsLayer values) {
		this.values = values != null ? values.copy() : new PlaySettingsLayer();
	}

	/** An empty slot has no stored values. */
	public boolean isEmpty() {
		return getValues().isEmpty();
	}

	public void clear() {
		name = "";
		getValues().clear();
	}

	public void validate() {
		name = sanitizeName(name);
		getValues().validate();
	}

	public CustomPresetSlot copy() {
		CustomPresetSlot copy = new CustomPresetSlot();
		copy.name = getName();
		copy.values = getValues().copy();
		return copy;
	}

	private static String sanitizeName(String value) {
		if (value == null) {
			return "";
		}
		String trimmed = value.strip();
		StringBuilder sb = new StringBuilder(Math.min(trimmed.length(), MAX_NAME_LENGTH));
		trimmed.codePoints().filter(cp -> !Character.isISOControl(cp)).limit(MAX_NAME_LENGTH)
				.forEach(sb::appendCodePoint);
		return sb.toString();
	}
}
