package mdt.delta;

import java.util.Arrays;
import java.util.Random;

/** Offline Java 8 tests. All packets are synthetic. Run the main method with no arguments. */
public final class FrameTest {
    private static int decoded, rejected;

    public static void main(String[] args) {
        vectors();
        trends();
        boundaries();
        randomPairs();
        corruption();
        recovery();
        System.out.println("FrameTest OK: " + decoded + " successful byte comparisons, " +
                           rejected + " expected rejections.");
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void invalid(Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            rejected++;
            return;
        }
        throw new AssertionError("expected IllegalArgumentException");
    }

    private static void verify(Frame expected, byte[] wire, Frame anchor, int expectedBase) {
        require(wire.length <= 1128, "oversize encoding");
        require(Frame.peekBase(wire) == expectedBase, "base");
        require(Frame.peekEpoch(wire) == expected.epoch && Frame.peekSeq(wire) == expected.seq, "identity");
        Frame got = Frame.decode(wire, anchor);
        require(got.base == expectedBase && got.seq == expected.seq && got.epoch == expected.epoch, "decoded identity");
        require(got.amount == expected.amount && Arrays.equals(got.data, expected.data), "decoded content");
        require(got.proof(-37) == expected.proof(-37), "receipt mismatch");
        decoded++;
    }

    private static byte[] hex(String s) {
        byte[] result = new byte[s.length()/2];
        for (int i=0; i<result.length; i++) result[i]=(byte)Integer.parseInt(s.substring(2*i,2*i+2),16);
        return result;
    }

    private static void vectors() {
        byte[] nativeBytes = {1,2,3,4,5};
        Frame f = new Frame(-2,17,(short)1,nativeBytes);
        nativeBytes[0] = 0;
        // Independent Python struct, zlib.crc32, and hashlib.sha256 values.
        byte[] wire = hex("4d440100fffffffffffffffe000000110000000000010005431e72e80102030405");
        require(Arrays.equals(f.encode(null),wire), "full vector");
        require(f.proof(-3) == 0xe948fbd5f498f102L, "receipt vector");
        require(f.proof(3) != f.proof(-3), "receipt ignores session");
        verify(f,wire,null,0);
        Frame g = Frame.decode(wire,null);
        Arrays.fill(wire,(byte)5);
        require(Arrays.equals(f.data,g.data), "wire aliases decoded data");
    }

    private static void boundaries() {
        invalid(() -> new Frame(0,1,(short)1,new byte[5]));
        invalid(() -> new Frame(1,0,(short)1,new byte[5]));
        invalid(() -> new Frame(1,1,(short)1,null));
        invalid(() -> new Frame(1,1,(short)0,new byte[5]));
        invalid(() -> new Frame(1,1,(short)1,new byte[4]));
        invalid(() -> new Frame(1,1,(short)221,new byte[1100]));
        invalid(() -> new Frame(1,1,(short)1,new byte[1101]));
        invalid(() -> Frame.peekSeq(null));
        Frame a = new Frame(Long.MIN_VALUE,1,(short)220,new byte[1100]);
        invalid(() -> a.proof(0));
        invalid(() -> a.encode(a));
        invalid(() -> a.encode(new Frame(1,1,(short)1,new byte[5])));
        verify(a,a.encodeXor(null),null,0);
        for (int run : new int[]{1, 254, 255, 256, 510, 511, 1096, 1099, 1100}) {
            byte[] changed = new byte[1100];
            Arrays.fill(changed,1100-run,1100,(byte)0xff);
            Frame b = new Frame(a.epoch,Integer.MAX_VALUE,(short)219,changed);
            byte[] sparse = b.encode(a), dense = b.encodeXor(a);
            verify(b,sparse,a,sparse[3] == 0 ? 0 : 1);
            require(dense[3] == 3, "XOR kind");
            verify(b,dense,a,1);
        }
        Frame same = new Frame(a.epoch,44,(short)1,a.data);
        byte[] ref = same.encode(a);
        require(ref.length == 28 && ref[3] == 2,"reference");
        verify(same,ref,a,1);
        Frame shorter = new Frame(a.epoch,45,(short)1,new byte[1099]);
        verify(shorter,shorter.encode(a),null,0);
        verify(shorter,shorter.encodeXor(a),null,0);
    }

    private static void randomPairs() {
        Random rng = new Random(85976312894L);
        for (int trial=0; trial<15000; trial++) {
            int len = 5 + rng.nextInt(1096);
            byte[] before = new byte[len];
            rng.nextBytes(before);
            Frame a = new Frame(712,1,(short)(1+rng.nextInt(len/5)),before);
            byte[] after = before.clone();
            switch (trial % 6) {
                case 0: break;
                case 1: after[rng.nextInt(len)] ^= 1; break;
                case 2: rng.nextBytes(after); break;
                case 3: after = Arrays.copyOf(before,5+rng.nextInt(1096)); break;
                case 4:
                    int start = rng.nextInt(len);
                    Arrays.fill(after,start,start+rng.nextInt(len-start+1),(byte)7);
                    break;
                default:
                    for (int i=0;i<len;i+=3) after[i] ^= 33;
            }
            Frame f = new Frame(a.epoch,2,(short)(1+rng.nextInt(after.length/5)),after);
            byte[] normal = f.encode(a), dense = f.encodeXor(a);
            byte[] trend=f.encodeTrend(a).wire;
            verify(f,trend,a,trend[3]==0 ? 0 : 1);
            byte[] mask = f.encodeMask(a);
            verify(f,mask,a,mask[3] == 0 ? 0 : 1);
            verify(f,normal,a,normal[3] == 0 ? 0 : 1);
            verify(f,dense,a,dense[3] == 0 ? 0 : 1);
            require(Arrays.equals(before,a.data), "baseline mutated");
            require(normal.length <= 28 + f.data.length, "negative sparse savings");
        }
    }

    private static void trends() {
        byte[] raw=new byte[1100];
        new Random(4321).nextBytes(raw);
        Frame first=new Frame(708,1,(short)2,raw);
        for (int i:new int[]{0,256,511,767,1099}) raw[i]^=32;
        Frame second=new Frame(708,2,(short)2,raw);
        byte[] sparse=second.encodeTrend(first).wire;
        require(sparse[3]==7,"large gaps");
        verify(second,sparse,first,1);
        Frame prev=Frame.decode(sparse,first);
        for (int i:new int[]{0,256,511,767,1099}) raw[i]^=64;
        Frame third=new Frame(708,3,(short)2,raw);
        byte[] steady=third.encodeTrend(prev).wire;
        require(steady[3]==7 && steady[28]==0,"unchanged change pattern");
        verify(third,steady,prev,2);
        invalid(()->Frame.decode(steady,second));
        for (int i=0;i<sparse.length*8;i++) {
            byte[] corrupt=sparse.clone();
            corrupt[i/8]^=1<<(i%8);
            invalid(()->Frame.decode(corrupt,first));
        }
        for (int i=0;i<sparse.length;i++) {
            byte[] truncated=Arrays.copyOf(sparse,i);
            invalid(()->Frame.decode(truncated,first));
        }
        Random rng=new Random(20497);
        for(int j=0;j<10000;j++) {
            for(int k=0;k<40;k++) raw[rng.nextInt(raw.length)]^=rng.nextInt(256);
            Frame next=new Frame(708,prev.seq+1,(short)2,raw);
            Frame.Packed packed=next.encodeTrend(prev);
            verify(next,packed.wire,prev,prev.seq);
            prev=Frame.decode(packed.wire,prev);
            require(Arrays.equals(prev.pattern,packed.mask),"prediction state mismatch");
        }
        // A shared base sequence can have distinct patterns on peers with different loss.
        mindustry.gen.EntitySnapshotCallPacket packet=new mindustry.gen.EntitySnapshotCallPacket();
        packet.amount=third.amount; packet.data=third.data;
        Batch batch=new Batch(new Batch.Meter(),packet,third,null);
        Frame withPattern=Frame.decode(sparse,first);
        Batch.Encoding a=batch.choose(new ServerSession.Sent(withPattern,1234,1,0),0);
        Batch.Encoding b=batch.choose(new ServerSession.Sent(second,1234,1,0),0);
        require(a!=null && b!=null && a!=b,"cross-peer prediction cache alias");
    }

    private static void corruption() {
        Frame a = new Frame(1234,1,(short)1,new byte[42]);
        byte[] changed = a.data.clone();
        changed[4] = 99;
        changed[41] = 42;
        Frame f = new Frame(a.epoch,2,(short)2,changed);
        Frame same = new Frame(a.epoch,3,f.amount,a.data);
        for (byte[] wire : new byte[][]{f.encode(null),f.encode(a),f.encodeXor(a),f.encodeMask(a),same.encode(a)}) {
            for (int i=0; i<wire.length*8; i++) {
                byte[] copy = wire.clone();
                copy[i/8] ^= (byte)(1 << (i%8));
                invalid(() -> Frame.decode(copy,a));
            }
            for (int i=0; i<wire.length; i++) {
                byte[] copy = Arrays.copyOf(wire,i);
                invalid(() -> Frame.decode(copy,a));
            }
            invalid(() -> Frame.decode(Arrays.copyOf(wire,wire.length+1),a));
        }
        byte[] runs = f.encode(a);
        require(runs[3] == 1,"two runs");
        // Each case has a complete header so nested length and order checks are exercised.
        for (int[] edit : new int[][]{{30,0},{29,41},{30,200},{33,4},{33,5},{31,0},{22,127},{20,127}}) {
            byte[] bad = runs.clone();
            bad[edit[0]] = (byte)edit[1];
            invalid(() -> Frame.decode(bad,a));
        }
        invalid(() -> Frame.decode(runs,null));
        invalid(() -> Frame.decode(runs,new Frame(a.epoch,9,a.amount,a.data)));
        invalid(() -> Frame.decode(runs,new Frame(a.epoch+1,1,a.amount,a.data)));
        invalid(() -> Frame.decode(runs,new Frame(a.epoch,1,a.amount,changed)));
        invalid(() -> Frame.decode(runs,new Frame(a.epoch,1,a.amount,new byte[5])));
        invalid(() -> Frame.decode(new byte[1161],null));
    }

    private static void recovery() {
        Frame first = new Frame(7,1,(short)8,new byte[120]);
        Frame[] frames = new Frame[8];
        byte[][] wires = new byte[8][];
        for (int i=2; i<8; i++) {
            byte[] bytes = first.data.clone();
            bytes[i] = (byte)(2*i);
            frames[i] = new Frame(first.epoch,i,first.amount,bytes);
            wires[i] = frames[i].encode(i==6 ? null : first);
        }
        // Omit 3, reorder 5 and 4, duplicate 4. Codec has no delivery-side dedup state.
        for (int i : new int[]{2,5,4,4,7}) verify(frames[i],wires[i],first,1);
        invalid(() -> Frame.decode(wires[7],null));
        verify(frames[6],wires[6],null,0);
        verify(frames[7],frames[7].encode(frames[6]),frames[6],6);
        Frame reconnected = new Frame(8,1,first.amount,first.data);
        invalid(() -> Frame.decode(wires[2],reconnected));
    }
}
