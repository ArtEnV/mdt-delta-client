package mdt.delta;

import java.nio.ByteBuffer;
import mindustry.gen.ClientBinaryPacketUnreliableCallPacket;
import mindustry.gen.EntitySnapshotCallPacket;
import mindustry.net.ArcNetProvider;

/** One public broadcast. Caches are bounded by the maximum number of sessions. */
final class Batch {
    static final class Meter {
        private final ArcNetProvider.PacketSerializer codec = new ArcNetProvider.PacketSerializer();
        private final ByteBuffer buffer = ByteBuffer.allocate(4096);
        int size(Object packet) {
            buffer.clear();
            codec.write(buffer, packet);
            return buffer.position();
        }
    }
    static ClientBinaryPacketUnreliableCallPacket packet(byte[] wire) {
        ClientBinaryPacketUnreliableCallPacket p = new ClientBinaryPacketUnreliableCallPacket();
        p.type = Control.DATA;
        p.contents = wire;
        return p;
    }

    static final class Encoding {
        final int base, size;
        final byte[] wire, mask;
        Encoding(byte[] wire, Meter meter) {
            this(wire,meter,null);
        }
        Encoding(byte[] wire, Meter meter, byte[] mask) {
            this.mask = mask;
            this.wire = wire;
            this.base = Frame.peekBase(wire);
            this.size = meter.size(packet(wire));
        }
    }
    final Frame frame;
    final int nativeSize;
    private final Meter meter;
    private Encoding full;
    private final int[] keys = new int[8];
    private final Encoding[] values = new Encoding[keys.length];
    private final byte[][] patterns = new byte[keys.length][];
    private int used;
    private final Frame probe;

    Batch(Meter meter, EntitySnapshotCallPacket original, Frame frame, Frame probe) {
        this.frame = frame;
        this.probe = probe;
        this.meter = meter;
        nativeSize = meter.size(original);
    }

    private Encoding diff(Frame base) {
        for (int i = 0; i < used; ++i) if (keys[i] == base.seq && java.util.Arrays.equals(patterns[i],base.pattern)) return values[i];
        if (used == keys.length || frame.data.length != base.data.length) return null;
        Frame.Packed packed=frame.encodeTrend(base.withEpoch(frame.epoch));
        Encoding candidate = new Encoding(packed.wire, meter,packed.mask);
        // Leave room for small LZ4 differences caused by the per-session epoch and CRC.
        if (candidate.base == 0 || candidate.size + 12 >= nativeSize) candidate = null;
        keys[used] = base.seq;
        patterns[used] = base.pattern;
        values[used++] = candidate;
        return candidate;
    }

    Encoding choose(ServerSession.Sent prior,int credit) {
        if (prior != null) return diff(prior.frame);
        // No acknowledged baseline. Seed only an observed repeat whose predicted
        // saving compensates for a keyframe. This probe is never sent as a reference.
        if (probe == null || probe.seq >= frame.seq) {
            // A newly shifted public slice may last only a few ticks. Fund its
            // first keyframe with a fraction of savings already confirmed by this peer.
            if (credit<64) return null;
            if (full==null) full=new Encoding(frame.encode(null),meter);
            return full.size-nativeSize+16<=credit ? full : null;
        }
        Encoding prediction = diff(probe);
        if (prediction == null) return null;
        if (full == null) full = new Encoding(frame.encode(null), meter);
        return 2 * nativeSize > full.size + prediction.size + 16 ? full : null;
    }
}
