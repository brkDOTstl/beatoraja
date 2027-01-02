package bms.player.beatoraja.skin.json;

import java.io.ByteArrayInputStream;
import java.io.CharArrayReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import bms.player.beatoraja.skin.SkinCatalog;

/** Encoding selection is per JSON file, including nested includes. Cache keys remain the original bytes. */
final class SkinJsonText {
	private static final Charset UTF8 = StandardCharsets.UTF_8;
	private static final Charset LEGACY = Charset.isSupported("windows-31j") ? Charset.forName("windows-31j") : null;

	private SkinJsonText() { }

	static Reader open(Path path) throws IOException {
		if (Files.size(path) <= SkinCatalog.MAX_HASHABLE_DEPENDENCY_BYTES) {
			return open(Files.readAllBytes(path));
		}
		// Preserve the streaming path for large, non-cacheable skins.
		final Charset encoding = valid(path, UTF8) ? UTF8 :
				LEGACY != null && valid(path, LEGACY) ? LEGACY : Charset.defaultCharset();
		final var reader = new java.io.BufferedReader(new InputStreamReader(Files.newInputStream(path), encoding));
		try {
			reader.mark(1);
			if (reader.read() != '\ufeff') reader.reset();
			return reader;
		} catch (IOException failure) {
			reader.close();
			throw failure;
		}
	}

	private static boolean valid(Path path, Charset charset) throws IOException {
		try (Reader in = Files.newBufferedReader(path, charset)) {
			final char[] block = new char[8192];
			while (in.read(block) != -1) {
				// Strict decoder must see the whole input, including a possible late non-ASCII label.
			}
			return true;
		} catch (CharacterCodingException malformed) {
			return false;
		}
	}

	static Reader open(byte[] bytes) {
		try {
			return decode(bytes, UTF8);
		} catch (CharacterCodingException invalidUtf8) {
			if (LEGACY != null) {
				try {
					return decode(bytes, LEGACY);
				} catch (CharacterCodingException invalidLegacy) {
					// Keep the previous replacement behavior for unidentified encodings.
				}
			}
			return new InputStreamReader(new ByteArrayInputStream(bytes), Charset.defaultCharset());
		}
	}

	private static Reader decode(byte[] bytes, Charset encoding) throws CharacterCodingException {
		final var chars = encoding.newDecoder().decode(ByteBuffer.wrap(bytes));
		if (chars.hasRemaining() && chars.get(0) == '\ufeff') chars.get();
		if (!chars.hasArray()) return new StringReader(chars.toString());
		return new CharArrayReader(chars.array(), chars.arrayOffset() + chars.position(), chars.remaining());
	}
}
