package bms.player.beatoraja.skin.json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Regression tests for invalid JSON skin headers. */
public final class JSONSkinLoaderTest {

	private JSONSkinLoaderTest() {
	}

	public static void main(String[] args) throws IOException {
		assertInvalidHeader("{");
		assertInvalidHeader("null");
		verifyEncodings();
		System.out.println("JSONSkinLoaderTest passed");
	}

	private static void verifyEncodings() throws IOException {
		final var legacy = java.nio.charset.Charset.forName("windows-31j");
		final var utf8 = java.nio.charset.StandardCharsets.UTF_8;
		final Path folder = Files.createTempDirectory("json-skin-encoding-");
		final Path path = folder.resolve("decide.json");
		final Path part = folder.resolve("files.json");
		try {
			final String json = """
					{"type":6,"name":"Luxe sample","w":1920,"h":1080,
					  "filepath":[{"name":"背景画像","path":"bg/*.png"},
					              {"name":"フェードアウトcolor","path":"fadeout/*.png"}]}
					""";
			Files.writeString(path, json, legacy);
			checkJsonLabels(path);
			final var header = new JSONSkinLoader().loadHeader(path);
			final var old = new bms.player.beatoraja.SkinConfig.FilePath();
			old.name = new String("背景画像".getBytes(legacy), utf8);
			old.path = "buildings.png";
			final var props = new bms.player.beatoraja.SkinConfig.Property();
			props.setFile(new bms.player.beatoraja.SkinConfig.FilePath[] {old});
			final var mapped = bms.player.beatoraja.skin.SkinCustomization.resolveJsonFileLabels(header, props);
			header.setSkinConfigProperty(mapped);
			if (!old.path.equals(header.getCustomFiles()[0].getSelectedFilename())
					|| mapped == props || props.getFile()[0].name.indexOf('\ufffd') < 0)
				throw new AssertionError("lost legacy choice or changed original property");
			final var exact = new bms.player.beatoraja.SkinConfig.FilePath();
			exact.name = "背景画像";
			exact.path = "clouds.png";
			props.setFile(new bms.player.beatoraja.SkinConfig.FilePath[] {old, exact});
			final var chosen = bms.player.beatoraja.skin.SkinCustomization.resolveJsonFileLabels(header, props);
			if (chosen.getFile().length != 1 || !exact.path.equals(chosen.getFile()[0].path))
				throw new AssertionError("exact choice must win over legacy name");

			Files.writeString(path, "\ufeff" + json.replace("Luxe sample", "选曲画面"), utf8);
			checkJsonLabels(path);
			if (!"选曲画面".equals(new JSONSkinLoader().loadHeader(path).getName()))
				throw new AssertionError("UTF-8 BOM/Chinese");
			final int start = json.indexOf('[');
			final int end = json.lastIndexOf(']') + 1;
			Files.writeString(part, json.substring(start, end), legacy);
			Files.writeString(path, json.substring(0, start)
					+ "{\"include\":\"files.json\"}" + json.substring(end), utf8);
			checkJsonLabels(path);
			Files.writeString(path, " ".repeat(4 * 1024 * 1024 + 1) + json, legacy);
			try (var in = SkinJsonText.open(path)) {
				if (in.skip(4 * 1024 * 1024 + 1) <= 0) throw new AssertionError("cannot read large skin");
				final var endText = new java.io.StringWriter();
				in.transferTo(endText);
				if (!endText.toString().contains("フェードアウトcolor")) throw new AssertionError("large legacy file");
			}
		} finally {
			Files.deleteIfExists(part);
			Files.deleteIfExists(path);
			Files.deleteIfExists(folder);
		}
	}

	private static void checkJsonLabels(Path path) {
		for (var header : new bms.player.beatoraja.skin.SkinHeader[] {
				new JSONSkinLoader().loadHeader(path),
				bms.player.beatoraja.skin.SkinCatalog.loadCachedHeader(path),
				bms.player.beatoraja.skin.SkinCatalog.loadCachedHeader(path) }) {
			if (header == null || header.getCustomFiles().length != 2
					|| !"背景画像".equals(header.getCustomFiles()[0].name)
					|| !"フェードアウトcolor".equals(header.getCustomFiles()[1].name))
				throw new AssertionError("decoded labels differ between ordinary and cached JSON readers");
		}
	}

	private static void assertInvalidHeader(String contents) throws IOException {
		Path path = Files.createTempFile("json-skin-loader-test", ".json");
		try {
			Files.writeString(path, contents);
			if (new JSONSkinLoader().loadHeader(path) != null) {
				throw new AssertionError("Invalid JSON skin header must be ignored");
			}
		} finally {
			Files.deleteIfExists(path);
		}
	}
}
