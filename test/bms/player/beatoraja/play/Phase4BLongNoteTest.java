package bms.player.beatoraja.play;

import java.util.Random;
import bms.model.LongNote;
import bms.model.TimeLine;
import bms.player.beatoraja.play.LaneRenderer.LongNoteGeometry;

public final class Phase4BLongNoteTest {
    public static void main(String[] args) {
        var tls = chart(90, 1);
        LongNote end = pair(tls, 2, 88, 0);
        for (int j = 0; j < tls.length; j++) {
            tls[j].setScroll(.5 + (j % 7) * .25);
            if (j % 3 == 1) tls[j].setStop(3500);
        }
        var geometry = new LongNoteGeometry(tls);
        compare(tls, end, geometry, "STOP / variable scroll");
        tls[30].setScroll(3.25);
        compare(tls, end, geometry, "mid-span edit");
        tls[30].setScroll(-.875);
        compare(tls, end, new LongNoteGeometry(tls), "negative scroll");
        tls[30].setScroll(1);
        tls[23].setSection(tls[22].getSection());
        compare(tls, end, new LongNoteGeometry(tls), "duplicate section");
        tls[23].setSection(23 / 16.0);
        tls[53] = new TimeLine(53 / 16.0, 516000L, 1);
        compare(tls, end, new LongNoteGeometry(tls), "time regression");
        tls[53] = new TimeLine(53 / 16.0, 530000L, 1);
        tls[0].setScroll(1e23);
        compare(tls, end, new LongNoteGeometry(tls), "cancellation");
        dense();
        System.out.println("Phase4BLongNoteTest passed");
    }

    private static TimeLine[] chart(int count, int lanes) {
        TimeLine[] result = new TimeLine[count];
        for (int i = 0; i < count; i++) {
            result[i] = new TimeLine(i / 16.0, i * 10000L, lanes);
            result[i].setScroll(1.0);
        }
        return result;
    }

    private static LongNote pair(TimeLine[] tls, int from, int to, int lane) {
        LongNote head = new LongNote(1), tail = new LongNote(2);
        tls[from].setNote(lane, head);
        tls[to].setNote(lane, tail);
        head.setPair(tail);
        return tail;
    }

    private static void compare(TimeLine[] tls, LongNote end, LongNoteGeometry geo, String label) {
        Random rand = new Random(701);
        for (int i = 0; i < 600; i++) {
            long now = i < 90 ? i * 10000L : rand.nextInt(900001) - 20000;
            long limit = i % 3 == 1 ? now + rand.nextInt(500000) : Long.MAX_VALUE;
            double scale = i % 2 == 0 ? 632.0 : rand.nextDouble() * 4000;
            int next = 0;
            while (next < tls.length && tls[next].getMicroTime() <= now) next++;
            geo.beginPass(false);
            double actual = geo.height(2, end, next, now, limit, scale);
            boolean clipped = geo.clipped;
            geo.beginPass(true); // practice always uses the original segment loop
            double expected = geo.height(2, end, next, now, limit, scale);
            if (clipped != geo.clipped || Float.compare((float)actual, (float)expected) != 0
                    || (actual > 0) != (expected > 0)) {
                throw new AssertionError(label + " at " + now + " " + actual + " != " + expected);
            }
            for (double correction : new double[]{0.0, -.75, .5}) {
                double adjustment = clipped || now == end.getMicroTime() ? 0 : correction;
                if (Float.compare((float)(actual + adjustment), (float)(expected + adjustment)) != 0) {
                    throw new AssertionError(label + " smoothed coordinate differs");
                }
            }
        }
    }

    private static void dense() {
        var tls = chart(2500, 35);
        var ends = new LongNote[35];
        for (int i = 0; i < ends.length; i++) ends[i] = pair(tls, 50 + i, 90 + i, i);
        var geo = new LongNoteGeometry(tls);
        for (int i = 0; i < 3; i++) {
            double slow = measure(geo, ends, true, i == 2);
            double fast = measure(geo, ends, false, i == 2);
            if (Double.compare(slow, fast) != 0 || slow <= 0) throw new AssertionError("dense checksum");
        }
    }

    private static double measure(LongNoteGeometry geo, LongNote[] ends, boolean scan, boolean report) {
        double total = 0;
        long before = System.nanoTime();
        for (int f = 0; f < 10000; f++) {
            geo.beginPass(scan);
            long now = 500000L + f;
            for (int i = 0; i < ends.length; i++) {
                total += geo.height(50+i, ends[i], 51, now, Long.MAX_VALUE, 720);
            }
        }
        if (report) System.out.printf("LN %s 10000 frames %.3f ms checksum=%.3f%n",
                scan ? "scan" : "index", (System.nanoTime() - before) * 1e-6, total);
        return total;
    }
}
