package lab.preview;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;

/** Transport-independent, single outstanding read. An incomplete reply poisons the session. */
final class Experiment {
    static final int PICTURE = 5, CATALOGUE = 6;
    static final int LIMIT = 256 * 1024;
    static final class Reply {
        private final int expected;
        private final ByteBuffer header = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        private ByteBuffer body;
        private boolean failed;
        Reply(int expected) {
            if (expected != PICTURE && expected != CATALOGUE) throw new IllegalArgumentException();
            this.expected = expected;
        }
        private IOException reject() {
            failed = true;
            body = null;
            return new IOException("Unexpected response");
        }
        void accept(byte[] part) throws IOException {
            if (failed || part.length == 0 || complete()) throw reject();
            int p = Math.min(header.remaining(), part.length);
            header.put(part, 0, p);
            if (header.hasRemaining()) return;
            if (body == null) {
                int length = header.getInt(4);
                if (header.getInt(0) != expected || header.getInt(8) != 0 ||
                    length <= 0 || length > LIMIT) throw reject();
                body = ByteBuffer.allocate(length);
            }
            if (part.length - p > body.remaining()) throw reject();
            body.put(part, p, part.length - p);
        }
        boolean complete() { return !failed && body != null && !body.hasRemaining(); }
        byte[] finish() throws IOException {
            if (!complete()) throw reject();
            byte[] bytes = body.array();
            body = null;
            failed = true;
            return bytes;
        }
    }

    /** Stable identity in a fixture. Same camera and media epoch are required for a hit. */
    static final class Tile {
        final int camera, epoch, index;
        Tile(int camera, int epoch, int index) {
            this.camera = camera; this.epoch = epoch; this.index = index;
        }
        @Override public int hashCode() { return Objects.hash(camera, epoch, index); }
        @Override public boolean equals(Object o) {
            if (!(o instanceof Tile)) return false;
            Tile other = (Tile) o;
            return camera == other.camera && epoch == other.epoch && index == other.index;
        }
    }

    static final class Queue {
        private final LinkedHashSet<Tile> waiting = new LinkedHashSet<>();
        final Set<Tile> cached = new HashSet<>();
        private Tile active;
        private boolean stopped;
        void show(List<Tile> visible, List<Tile> rest) {
            if (stopped) return;
            waiting.clear();
            waiting.addAll(visible);
            waiting.addAll(rest);
            waiting.removeAll(cached);
            waiting.remove(active);
        }
        Tile next() {
            if (stopped || active != null || waiting.isEmpty()) return null;
            active = waiting.iterator().next();
            waiting.remove(active);
            return active;
        }
        boolean received(Tile t) {
            if (stopped || active == null || !active.equals(t)) { stop(); return false; }
            cached.add(t);
            active = null;
            return true;
        }
        void stop() { waiting.clear(); active = null; stopped = true; }
    }

    /** Assumptions in virtual milliseconds. No hardware I/O or sleeps. */
    static String model(int count, int setup, int response, boolean reuse, boolean reprioritize) {
        if (count < 9 || count > 60 || setup < 0 || setup > 5000 ||
            response <= 0 || response > 5000) throw new IllegalArgumentException();
        List<Tile> all = new ArrayList<>();
        for (int i = 0; i < count; i++) all.add(new Tile(1, 1, i));
        Queue q = new Queue();
        q.show(all.subList(0,9), all);
        int ms = 0, connections = 0, first = 0, nine = 0, bottom = 0;
        for (int i = 0; i < count; i++) {
            Tile t = q.next();
            if (i == 0 || !reuse) { ms += setup; connections++; }
            ms += response;
            if (!q.received(t)) throw new IllegalStateException();
            if (i == 0) first = ms;
            if (i == 8) {
                nine = ms;
                if (reprioritize) q.show(all.subList(count - 9, count), all);
            }
            if (bottom == 0 && q.cached.containsAll(all.subList(count - 9, count))) bottom = ms;
        }
        q.show(all, all);
        if (q.next() != null) throw new IllegalStateException();
        return count + " tiles · " + connections + " opens · " +
            (reprioritize ? "visible first" : "in order") +
            "\nFirst " + first + " · nine " + nine + " · all " + ms +
            " ms\nLast nine ready " + (bottom - nine) + " ms after jump";
    }

    static float[][] centers(float x0,float y0,float x1,float y1,int columns,int rows) {
        if(columns<2 || columns>5 || rows<2 || rows>20 || columns*rows>60 ||
            x1-x0<18*(columns-1) || y1-y0<18*(rows-1)) return new float[0][];
        float[][] points=new float[columns*rows][2];
        for(int i=0;i<points.length;i++) {
            points[i][0]=x0+(x1-x0)*(i%columns)/(columns-1);
            points[i][1]=y0+(y1-y0)*(i/columns)/(rows-1);
        }
        return points;
    }
    /** Visual proxy. Reject unchanged patches, transient matches and unstable endings. */
    static int settle(int[][] series) {
        int last = series.length - 1;
        if (last < 4) return -1;
        int[] end = series[last];
        double delta = distance(series[0], end);
        if (delta < 18) return -1;
        double threshold = Math.min(16, Math.max(5, delta * 0.20));
        int start = last;
        while (start > 0 && distance(series[start - 1], end) <= threshold) start--;
        return start > 0 && last - start >= 2 ? start : -1;
    }
    private static double distance(int[] a, int[] b) {
        if (a.length == 0 || a.length != b.length) throw new IllegalArgumentException();
        long diff = 0;
        for (int i = 0; i < a.length; i++)
            for (int shift = 0; shift <= 16; shift += 8)
                diff += Math.abs(((a[i] >> shift) & 255) - ((b[i] >> shift) & 255));
        return (double)diff / (a.length * 3);
    }
    static String observations(int[] times) {
        int[] sorted = times.clone();
        Arrays.sort(sorted);
        int missing = 0;
        while (missing < sorted.length && sorted[missing] < 0) missing++;
        int n = sorted.length - missing;
        if (n == 0) return "No reliable transitions. Start with placeholders and hold the final grid still.";
        return "Stable changes " + n + "/" + times.length +
            "\nFirst detected " + sorted[missing] + " ms" +
            "\nNinth detected " + (n >= 9 ? sorted[missing + 8] + " ms" : "unavailable") +
            "\nAll selected " + (missing == 0 ? sorted[sorted.length - 1] + " ms" : "unavailable") +
            "\nTile order (ms) " + Arrays.toString(times) + "\n−1 means unknown. Times start at the selected baseline.";
    }
}
