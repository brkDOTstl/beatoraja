package bms.player.beatoraja.skin;

import java.util.Arrays;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.g2d.BitmapFont.BitmapFontData;
import bms.player.beatoraja.video.Phase4BVideoTest.MockGL;

public final class Phase4BGraphAndSkinTest {
    public static void main(String[] args) throws Exception {
        try (MockGL gl = new MockGL()) {
            cursor(gl);
            dirtyColumns(gl);
            check(gl.created.get() == gl.deleted.get(), "texture disposal");
        }
        exactScaleRestore();
        System.out.println("Phase4BGraphAndSkinTest passed");
    }

    private static void cursor(MockGL gl) {
        var graph = new SkinNoteDistributionGraph();
        try {
            graph.updateCursor(10, 100, 400, 600, true, 800);
            check(gl.width == 50 && gl.height == 1, "one row for STRETCH");
            byte[] row = gl.pixels;
            for (int x = 0; x < 50; x++) {
                int expected = x == 2 ? 0x80ff80ff : x == 3 ? 0xff8080ff : x >= 4 && x <= 6 ? 0xffffffff : 0;
                check(java.nio.ByteBuffer.wrap(row).getInt(x * 4) == expected, "cursor coverage at " + x);
            }
            graph.setStretch(StretchType.KEEP_ASPECT_RATIO_FIT_INNER);
            graph.updateCursor(10, 100, 400, 600, true, 800);
            check(gl.height == 100, "keep original aspect ratio");
            for (int y = 0; y < gl.height; y++) {
                check(Arrays.equals(row, 0, row.length, gl.pixels, y * row.length, (y+1) * row.length), "row " + y);
            }
            graph.updateCursor(10, 100, -1, -1, false, 0);
            check(Arrays.equals(gl.pixels, new byte[gl.pixels.length]), "stale cursor");
            graph.setStretch(StretchType.STRETCH);
            graph.updateCursor(11, 100, 10800, -1, false, 0);
            check(gl.width == 55 && gl.height == 1 && gl.pixels[54 * 4] != 0, "resize and clip");
            graph.updateCursor(1200, 100, 900000, -1, false, 0);
            check(gl.pixels[4500 * 4] != 0, "long practice chart cursor overflow");
        } finally {
            graph.dispose();
            graph.dispose();
        }
    }

    private static void dirtyColumns(MockGL gl) throws Exception {
        var chip = new Pixmap(1, 1, Pixmap.Format.RGBA8888);
        chip.drawPixel(0, 0, 0xabcdefFF);
        var graph = new SkinNoteDistributionGraph(new Pixmap[]{chip}, 0, 0, 0, 0, 1, 1);
        var init = graph.getClass().getDeclaredMethod("updateGraph", int[][].class);
        var update = graph.getClass().getDeclaredMethod("updateTexture", boolean.class, int.class, int.class);
        init.setAccessible(true);
        update.setAccessible(true);
        int[][] data = {{1}, {2}, {1}, {3}};
        try {
            init.invoke(graph, (Object)data);
            check(gl.width == 20 && gl.height == 100, "initial upload");
            data[1][0] = 3;
            update.invoke(graph, false, 1, 2);
            check(gl.x == 5 && gl.width == 5 && gl.height == 100 && gl.pixels.length == 2000, "strip bounds");
            for (int i = 0; i < 5 * 100; i++) {
                check((gl.pixels[i * 4] & 255) == (i < 75 ? 0xab : 0), "strip source " + i);
            }
            data[1][0] = 0;
            update.invoke(graph, false, 1, 2);
            check(Arrays.equals(gl.pixels, new byte[2000]), "transparent columns must replace old pixels");
            update.invoke(graph, false, 2, 4);
            check(gl.x == 10 && gl.width == 10 && gl.pixels[0] != 0, "multi-column resize");
            update.invoke(graph, false, -1, 8);
            check(gl.x == 0 && gl.width == 20, "invalid range full redraw");
        } finally {
            graph.dispose();
            graph.dispose();
        }
        check(chip.isDisposed(), "graph releases chips");
    }

    private static float[] values(BitmapFontData d) {
        return new float[] {d.scaleX,d.scaleY,d.lineHeight,d.spaceXadvance,d.xHeight,d.capHeight,d.ascent,
                d.descent,d.down,d.padTop,d.padLeft,d.padBottom,d.padRight};
    }

    private static void exactScaleRestore() {
        var d = new BitmapFontData();
        SkinTextFont.restoreScale(d, 1.7f, 1.9f, 3, 4, 5, 6, 7, -8, -9, 10, 11, 12, 13);
        float[] initial = values(d);
        try (var ignored = new SkinTextFont.FontScaleSnapshot(d)) {
            d.setScale(0.33f, 1.17f);
            float[] outer = values(d);
            try (var inner = new SkinTextFont.FontScaleSnapshot(d)) {
                d.setScale(1.8f, 0.9f);
                throw new IllegalStateException("simulated draw failure");
            } catch (IllegalStateException expected) {
                check(Arrays.equals(outer, values(d)), "nested restore");
            }
        }
        check(Arrays.equals(initial, values(d)), "all thirteen metrics restored");
    }

    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}
