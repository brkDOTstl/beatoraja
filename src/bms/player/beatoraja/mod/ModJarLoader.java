package bms.player.beatoraja.mod;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.logging.Logger;

/**
 * Fail-closed opt-in JAR loader for standalone {@link BeatorajaMod} plugins located in {@code mods/}.
 * <p>
 * Security &amp; stability invariants:
 * <ul>
 *   <li>Does nothing (zero I/O overhead) when {@code mods/} does not exist.</li>
 *   <li>Rejects symlinks escaping {@code mods/} and enforces a hard cap of {@value #MAX_MOD_JARS} JARs.</li>
 *   <li>Isolates each JAR in its own {@link URLClassLoader} (delegating host APIs to the parent loader)
 *       so a corrupt or broken JAR degrades only itself and never crashes host startup.</li>
 *   <li>Every {@link URLClassLoader} is closed deterministically on unload to avoid Windows file locks.</li>
 * </ul>
 */
public final class ModJarLoader {

	public static final int MAX_MOD_JARS = 64;
	private static final Logger LOG = Logger.getLogger(ModJarLoader.class.getName());

	public record LoadedJar(
			Path jarPath,
			URLClassLoader classLoader,
			List<BeatorajaMod> mods,
			String errorMessage) implements AutoCloseable {

		public boolean failed() {
			return errorMessage != null && !errorMessage.isBlank();
		}

		@Override
		public void close() {
			if (classLoader != null) {
				try {
					classLoader.close();
				} catch (IOException ignored) {
				}
			}
		}
	}

	private ModJarLoader() {
	}

	public static Path resolveModsDirectory() {
		final String override = System.getProperty("beatoraja.mods.dir");
		if (override != null && !override.isBlank()) {
			return Path.of(override.trim()).toAbsolutePath().normalize();
		}
		return Path.of("mods").toAbsolutePath().normalize();
	}

	public static List<LoadedJar> discoverAndLoad(Path modsDir) {
		if (modsDir == null || !Files.isDirectory(modsDir, LinkOption.NOFOLLOW_LINKS)) {
			return List.of();
		}
		final Path realRoot;
		try {
			realRoot = modsDir.toRealPath();
		} catch (IOException e) {
			LOG.warning("Skipping mods directory (unresolvable): " + e.getMessage());
			return List.of();
		}

		final List<Path> jarPaths = new ArrayList<>();
		try (DirectoryStream<Path> stream = Files.newDirectoryStream(realRoot)) {
			for (Path entry : stream) {
				if (jarPaths.size() >= MAX_MOD_JARS) {
					break;
				}
				final String name = entry.getFileName() != null ? entry.getFileName().toString() : "";
				if (!name.toLowerCase(Locale.ROOT).endsWith(".jar")) {
					continue;
				}
				if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
					continue;
				}
				try {
					final Path resolved = entry.toRealPath();
					if (!resolved.startsWith(realRoot)) {
						LOG.warning("Rejected mod JAR escaping mods directory: " + name);
						continue;
					}
					jarPaths.add(resolved);
				} catch (IOException e) {
					LOG.warning("Skipping unreadable mod JAR " + name + ": " + e.getMessage());
				}
			}
		} catch (IOException e) {
			LOG.warning("Failed to scan mods directory: " + e.getMessage());
			return List.of();
		}

		jarPaths.sort(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)));
		final List<LoadedJar> results = new ArrayList<>(jarPaths.size());
		for (Path jar : jarPaths) {
			results.add(loadSingleJar(jar));
		}
		return List.copyOf(results);
	}

	public static LoadedJar loadSingleJar(Path jarPath) {
		if (jarPath == null || !Files.isRegularFile(jarPath)) {
			return new LoadedJar(jarPath, null, List.of(), "Mod JAR not found");
		}
		URLClassLoader loader = null;
		try {
			final ModApiVersion.CompatibilityResult compat;
			try (JarFile jf = new JarFile(jarPath.toFile())) {
				final Manifest manifest = jf.getManifest();
				compat = ModApiVersion.checkManifestCompatibility(
						manifest != null ? manifest.getMainAttributes() : null);
			}
			if (!compat.compatible()) {
				LOG.warning("Rejected incompatible mod JAR " + jarPath.getFileName() + ": " + compat.reason());
				return new LoadedJar(jarPath, null, List.of(), compat.reason());
			}
			final URL url = jarPath.toUri().toURL();
			loader = new URLClassLoader(new URL[]{url}, BeatorajaMod.class.getClassLoader());
			final ServiceLoader<BeatorajaMod> services = ServiceLoader.load(BeatorajaMod.class, loader);
			final List<BeatorajaMod> discovered = new ArrayList<>();
			for (BeatorajaMod mod : services) {
				if (mod != null) {
					discovered.add(mod);
				}
			}
			if (discovered.isEmpty()) {
				loader.close();
				return new LoadedJar(jarPath, null, List.of(),
						"No META-INF/services/" + BeatorajaMod.class.getName() + " provider found");
			}
			return new LoadedJar(jarPath, loader, List.copyOf(discovered), null);
		} catch (Throwable t) {
			if (loader != null) {
				try {
					loader.close();
				} catch (IOException ignored) {
				}
			}
			final String reason = (t instanceof ServiceConfigurationError || t.getMessage() != null)
					? t.getMessage()
					: t.getClass().getSimpleName();
			LOG.warning("Failed to load mod JAR " + jarPath.getFileName() + ": " + reason);
			return new LoadedJar(jarPath, null, List.of(), "Failed to load mod JAR: " + reason);
		}
	}
}
