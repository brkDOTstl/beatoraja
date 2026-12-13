package bms.player.beatoraja;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.GZIPOutputStream;

/** Exercise the actual .brd reader without opening a player profile or database. */
public final class ReplayFileTestSupport {
    private ReplayFileTestSupport() { }

    public static ReplayData read(String json) throws IOException {
        var file = Files.createTempFile("beatoraja-parity-", ".brd");
        try {
            try (var out = new GZIPOutputStream(Files.newOutputStream(file))) {
                out.write(json.getBytes(StandardCharsets.UTF_8));
            }
            var replay = PlayDataAccessor.readReplayFile(file, ReplayData.class);
            if (replay == null || !replay.validate()) throw new AssertionError("Invalid replay fixture");
            return replay;
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
