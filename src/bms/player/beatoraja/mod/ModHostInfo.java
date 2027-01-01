package bms.player.beatoraja.mod;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Immutable read-only snapshot of host Mod API version, capabilities, and key filesystem paths.
 * Exposes read-only metadata without handing out mutable host {@code Config} references.
 */
public record ModHostInfo(
		String modApiVersion,
		Set<String> capabilities,
		String hostVariant,
		String playerName,
		String songDbPath,
		String tablePath,
		String skinPath,
		List<String> bmsRoots,
		Path modsDirectory) {

	public ModHostInfo {
		modApiVersion = (modApiVersion == null || modApiVersion.isBlank()) ? ModApiVersion.CURRENT : modApiVersion;
		capabilities = capabilities == null ? Set.of() : Set.copyOf(capabilities);
		hostVariant = (hostVariant == null || hostVariant.isBlank()) ? "beatoraja-e" : hostVariant;
		playerName = playerName == null ? "" : playerName;
		songDbPath = songDbPath == null ? "" : songDbPath;
		tablePath = tablePath == null ? "" : tablePath;
		skinPath = skinPath == null ? "" : skinPath;
		bmsRoots = bmsRoots == null ? List.of() : List.copyOf(bmsRoots);
	}
}
