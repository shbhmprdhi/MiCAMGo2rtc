package lab.preview;

import java.util.*;
import java.nio.*;
import java.io.IOException;

final class Checks {
    interface Call { void go() throws IOException; }
    static void refuses(Call c) throws Exception {
        try { c.go(); throw new AssertionError("Accepted invalid fixture"); }
        catch (IOException expected) { /* desired */ }
    }
    static byte[] response(int cmd, int size, int status) {
        return ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(cmd).putInt(size).putInt(status).putInt(341).array();
    }
    public static void main(String[] args) throws Exception {
        for (int cmd : new int[]{5, 6}) {
            byte[] msg = response(cmd, 4, 0);
            for (int split=1; split<msg.length; split++) {
                var r = new Experiment.Reply(cmd);
                r.accept(Arrays.copyOf(msg,split));
                assert !r.complete();
                r.accept(Arrays.copyOfRange(msg,split,msg.length));
                assert r.complete();
                assert Arrays.equals(r.finish(), Arrays.copyOfRange(msg,12,16));
                refuses(() -> r.accept(msg));
            }
            for (int n : new int[]{-1,0,1,Experiment.LIMIT + 1})
                refuses(() -> new Experiment.Reply(cmd).accept(response(cmd,n,0)));
            refuses(() -> new Experiment.Reply(cmd).accept(response(cmd,4,2)));
            refuses(() -> new Experiment.Reply(cmd).accept(response(1,4,0)));
            var r = new Experiment.Reply(cmd);
            r.accept(response(cmd,5,0));
            refuses(r::finish);
            refuses(() -> r.accept(new byte[]{1}));
        }
        var q = new Experiment.Queue();
        var a = new Experiment.Tile(1,1,0);
        var b = new Experiment.Tile(1,1,1);
        var c = new Experiment.Tile(1,1,2);
        q.show(List.of(a,a),List.of(b,c));
        assert q.next() == a && q.next() == null;
        q.show(List.of(c),List.of(a,b));
        assert q.received(a) && q.next() == c;
        assert !q.cached.contains(new Experiment.Tile(2,1,0));
        assert !q.cached.contains(new Experiment.Tile(1,2,0));
        q.stop();
        q.show(List.of(b),List.of());
        assert !q.received(c) && q.next() == null;
        assert Experiment.model(24,100,30,false,false).contains("all 3120 ms");
        assert Experiment.model(60,100,30,true,true).contains("all 1900 ms");
        assert Experiment.model(60,100,30,true,true).contains("270 ms after jump");
        float[][] grid=Experiment.centers(10,20,210,320,3,3);
        assert grid.length==9 && grid[4][0]==110 && grid[4][1]==170;
        assert Experiment.centers(0,0,200,700,5,20).length==0;
        assert Experiment.centers(110,200,10,100,3,3).length==0;
        int[] x={0,0}, y={0xffffff,0xffffff};
        assert Experiment.settle(new int[][]{x,x,y,y,y}) == 2;
        assert Experiment.settle(new int[][]{x,y,x,y,y,y}) == 3;
        assert Experiment.settle(new int[][]{x,x,x,x,x}) == -1;
        assert Experiment.settle(new int[][]{x,x,x,y,y}) == -1;
        assert Experiment.observations(new int[]{-1,400,100}).contains("All selected unavailable");
        assert Experiment.observations(new int[]{5,7,1,2,3,4,6,8,9,10}).contains("Ninth detected 9 ms");
        System.out.println("PASS 30 fragmented replies, validation, cancellation, reprioritization, model and visual timing");
    }
}
