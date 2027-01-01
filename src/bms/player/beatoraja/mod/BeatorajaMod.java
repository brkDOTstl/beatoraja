package bms.player.beatoraja.mod;

import java.util.List;

import bms.player.beatoraja.menu.ModMenuRegistry;

/**
 * Service Provider Interface (SPI) for standalone external beatoraja Mods loaded from {@code mods/*.jar}
 * via {@link java.util.ServiceLoader}.
 * <p>
 * Mods are completely decoupled from host core: when uninstalled or disabled, the host runs with
 * zero mod-specific UI, state, or gameplay side effects.
 */
public interface BeatorajaMod {

	/** Stable unique identifier (e.g. {@code "example.custom-mod"}). */
	String id();

	/** Human-readable display name shown in ESC -&gt; Mods. */
	String name();

	/** Semantic version string (e.g. {@code "1.0.0"}). */
	String version();

	/** Short description or fallback hint for ESC -&gt; Mods. */
	default String description() {
		return "";
	}

	/** Optional initial enabled state on first load (default {@code true}). */
	default boolean enabledByDefault() {
		return true;
	}

	/** Optional extra groups exposed inside ESC -&gt; Mods alongside the host's Enable toggle. */
	default List<ModMenuRegistry.ModGroup> menuGroups() {
		return List.of();
	}

	/** Optional menu backend handling custom setting changes and actions inside ESC -&gt; Mods. */
	default ModMenuRegistry.ModBackend menuBackend() {
		return null;
	}

	/**
	 * Optional case-insensitive substrings identifying legacy {@code -javaagent} JARs that conflict
	 * with this native SPI mod (e.g. {@code List.of("songrequest")}).
	 * <p>
	 * When a matching {@code -javaagent} is already attached to the JVM and {@link #id()} is NOT listed
	 * in {@code -Dbeatoraja.mod.native}, {@link ModRuntime} declines to enable this mod fail-closed
	 * and records a diagnostic message instead of allowing dual activation.
	 */
	default List<String> conflictingJavaAgentTokens() {
		return List.of();
	}

	/** Invoked once after the mod JAR is discovered and instantiated. */
	default void onLoad(ModHostContext host) {
	}

	/** Invoked whenever the mod transitions from disabled to enabled. */
	default void onEnable(ModHostContext host) {
	}

	/** Invoked whenever the mod transitions from enabled to disabled (must release timers/overlays). */
	default void onDisable() {
	}

	/**
	 * Invoked at most once during host shutdown ({@code MainController.dispose()} / {@code ModRuntime.close()})
	 * after {@link #onDisable()} (if enabled) and immediately before {@link #onUnload()}.
	 * Not called on runtime disable toggles or explicit single-mod unloads.
	 */
	default void onDispose() {
	}

	/** Invoked at most once on host shutdown (after {@link #onDispose()}) or explicit mod unload. */
	default void onUnload() {
	}
}
