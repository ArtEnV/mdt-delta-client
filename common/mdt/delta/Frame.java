package mdt.delta;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.zip.CRC32;

/** A decoded snapshot. Treat data as read-only, including after passing it to the game. */
public final class Frame {
    public static final int MAX = 1100;
    private static final int HEADER = 28, MAGIC = 0x4d44;
    private static final int FULL = 0, RUNS = 1, REF = 2, XOR = 3, MASK = 6, TREND = 7;
    public final long epoch;
    public final int seq, base;
    public final short amount;
    public final byte[] data;
    // Nonzero positions of THIS frame relative to its acknowledged parent.
    // Kept with the reconstructed frame. Never require a second history lookup.
    final byte[] pattern;

    public Frame(long epoch, int seq, short amount, byte[] data) {
        this(epoch, seq, 0, amount, copyInput(data, amount));
    }

    private Frame(long epoch, int seq, int base, short amount, byte[] owned) {
        this(epoch, seq, base, amount, owned, null);
    }
    private Frame(long epoch, int seq, int base, short amount, byte[] owned, byte[] pattern) {
        this.pattern = pattern;
        if (epoch == 0 || seq <= 0) throw new IllegalArgumentException("invalid frame identity");
        this.epoch = epoch;
        this.seq = seq;
        this.base = base;
        this.amount = amount;
        this.data = owned;
    }

    private static byte[] copyInput(byte[] data, short amount) {
        if (data == null) throw new IllegalArgumentException("missing bytes");
        checkSize(data.length, amount);
        return data.clone();
    }

    private static void checkSize(int size, short amount) {
        if (size > MAX || amount <= 0 || 5 * amount > size)
            throw new IllegalArgumentException("invalid native length or entity count");
    }

    public byte[] encode(Frame baseline) {
        return encode(baseline, false);
    }

    /** Alternative representation for transports applying their own LZ4 compression. */
    public byte[] encodeXor(Frame baseline) {
        return encode(baseline, true);
    }

    /** Group sparse byte changes into a bitset and a stream of non-zero residuals.
     * LZ4 can compress repeated field layouts without tagging every separate run. */
    public byte[] encodeMask(Frame baseline) {
        if (baseline == null || baseline.epoch != epoch || baseline.seq >= seq ||
                baseline.data.length != data.length || Arrays.equals(data, baseline.data))
            return encode(baseline);
        byte[] buf = new byte[HEADER + data.length];
        int cursor = HEADER + (data.length+7)/8;
        for (int i=0; i<data.length; ++i) {
            byte v = (byte)(data[i] ^ baseline.data[i]);
            if (v == 0) continue;
            if (cursor >= buf.length-1) return encode(null);
            buf[HEADER+i/8] |= (byte)(1 << (i%8));
            buf[cursor++] = v;
        }
        headerBytes(buf, MASK, baseline.seq);
        return Arrays.copyOf(buf,cursor);
    }

    private void headerBytes(byte[] wire, int kind, int base) {
        ByteBuffer h = ByteBuffer.wrap(wire);
        h.putShort((short)MAGIC).put((byte)1).put((byte)kind).putLong(epoch).putInt(seq)
            .putInt(base).putShort(amount).putShort((short)data.length);
        h.putInt(checksum(wire, data));
    }

    private byte[] encode(Frame baseline, boolean dense) {
        if (baseline != null && (baseline.epoch != epoch || baseline.seq >= seq))
            throw new IllegalArgumentException("baseline outside frame history");
        int kind = FULL;
        int size = data.length;
        if (baseline != null && baseline.data.length == size) {
            if (Arrays.equals(data, baseline.data)) kind = REF;
            else kind = dense ? XOR : RUNS;
        }
        byte[] wire = new byte[HEADER + (kind == REF ? 0 : size)];
        if (kind == RUNS) {
            int end = writeRuns(wire, baseline.data);
            if (end < 0) kind = FULL;
            else wire = Arrays.copyOf(wire, end);
        }
        if (kind == FULL) System.arraycopy(data, 0, wire, HEADER, size);
        if (kind == XOR) {
            for (int i = 0; i < size; i++) wire[HEADER+i] = (byte)(data[i] ^ baseline.data[i]);
        }
        headerBytes(wire, kind, kind == FULL ? 0 : baseline.seq);
        return wire;
    }

    // Emit (absolute offset, count, nonzero XOR bytes). Stop if full is as small.
    private int writeRuns(byte[] wire, byte[] previous) {
        int out = HEADER;
        for (int i = 0; i < data.length;) {
            if (data[i] == previous[i]) {
                i++;
                continue;
            }
            int start = i;
            while (i < data.length && i - start < 255 && data[i] != previous[i]) i++;
            int count = i - start;
            if (out + 3 + count >= wire.length) return -1;
            wire[out++] = (byte)(start >>> 8);
            wire[out++] = (byte)start;
            wire[out++] = (byte)count;
            for (int p = start; p < i; p++) wire[out++] = (byte)(data[p] ^ previous[p]);
        }
        return out;
    }

    // Server-side fan-out. Never retag untrusted bytes. Different sessions have
    // separate wire epochs even when sharing the same public delta calculation.
    Frame withEpoch(long target) {
        return new Frame(target, seq, base, amount, data, pattern);
    }

    Frame forPeer(long target, byte[] mask) {
        return new Frame(target, seq, base, amount, data, mask);
    }

    /** Compress the change bitmap by transmitting only toggled positions.
     * One unsigned gap byte per toggle. Zero escapes advance by 255 without a toggle.
     * Fall back to the ordinary mask when the gap stream is longer. */
    static final class Packed {
        final byte[] wire, mask;
        Packed(byte[] wire, byte[] mask) { this.wire=wire; this.mask=mask; }
    }

    Packed encodeTrend(Frame baseline) {
        byte[] ordinary=encodeMask(baseline);
        if (ordinary[3]!=MASK) return new Packed(ordinary,null);
        int n=(data.length+7)/8;
        byte[] mask=Arrays.copyOfRange(ordinary,HEADER,HEADER+n);
        byte[] prediction=baseline.pattern;
        // The gap scratch space never exceeds the bitmap length.
        byte[] gaps=new byte[n];
        int pos=-1, count=1;
        for (int i=0;i<n;i++) {
            int bits=(mask[i] ^ (prediction==null?0:prediction[i])) & 255;
            while (bits!=0) {
                int next=i*8+Integer.numberOfTrailingZeros(bits);
                while (next-pos>255) {
                    if (count>=n) return new Packed(ordinary,mask);
                    gaps[count++]=0; pos+=255;
                }
                if (count>=n) return new Packed(ordinary,mask);
                gaps[count++]=(byte)(next-pos);
                pos=next;
                bits&=bits-1;
            }
        }
        if (count>=n) return new Packed(ordinary,mask);
        gaps[0]=(byte)(count-1);
        byte[] wire=new byte[ordinary.length-n+count];
        System.arraycopy(gaps,0,wire,HEADER,count);
        System.arraycopy(ordinary,HEADER+n,wire,HEADER+count,ordinary.length-HEADER-n);
        headerBytes(wire,TREND,baseline.seq);
        return new Packed(wire,mask);
    }

    byte[] retag(byte[] encoded, long target) {
        byte[] result = encoded.clone();
        ByteBuffer header = ByteBuffer.wrap(result);
        header.putLong(4, target);
        header.putInt(24, checksum(result, data));
        return result;
    }

    /** Peeks validate header shape only. Call decode before consuming or acknowledging. */
    public static long peekEpoch(byte[] wire) { return header(wire).getLong(4); }
    public static int peekSeq(byte[] wire) { return header(wire).getInt(12); }
    public static int peekBase(byte[] wire) { return header(wire).getInt(16); }

    private static ByteBuffer header(byte[] wire) {
        if (wire == null || wire.length < HEADER || wire.length > HEADER + MAX)
            throw new IllegalArgumentException("invalid wire size");
        ByteBuffer h = ByteBuffer.wrap(wire);
        if (h.getShort(0) != MAGIC || h.get(2) != 1)
            throw new IllegalArgumentException("unsupported frame");
        int kind = h.get(3), seq = h.getInt(12), base = h.getInt(16);
        if (h.getLong(4) == 0 || seq <= 0 || base < 0 || base >= seq || (base == 0) != (kind == FULL))
            throw new IllegalArgumentException("invalid wire identity");
        int size = h.getShort(22) & 65535;
        checkSize(size, h.getShort(20));
        int payload = wire.length - HEADER;
        switch (kind) {
            case FULL: case XOR: if (payload == size) return h; break;
            case REF: if (payload == 0) return h; break;
            case TREND: if (payload >= 2 && payload < size) return h; break;
            case MASK: if (payload > (size+7)/8 && payload < size) return h; break;
            case RUNS: if (payload >= 4 && payload < size) return h; break;
            default: break;
        }
        throw new IllegalArgumentException("invalid payload type or length");
    }

    public static Frame decode(byte[] wire, Frame baseline) {
        ByteBuffer h = header(wire);
        int kind = h.get(3), base = h.getInt(16);
        long epoch = h.getLong(4);
        byte[] result, pattern=null;
        if (kind == FULL) {
            result = Arrays.copyOfRange(wire, HEADER, wire.length);
        } else {
            if (baseline == null || baseline.epoch != epoch || baseline.seq != base ||
                baseline.data.length != h.getShort(22))
                throw new IllegalArgumentException("missing or mismatched baseline");
            result = baseline.data.clone();
            if (kind == RUNS) readRuns(wire, result);
            if (kind == MASK || kind == TREND) {
                int masks = (result.length+7)/8, cursor = HEADER+masks;
                if (kind == MASK) pattern=Arrays.copyOfRange(wire,HEADER,cursor);
                else {
                    int count=wire[HEADER]&255;
                    cursor=HEADER+1+count;
                    if (count+1>=masks || cursor>=wire.length || (count>0 && wire[cursor-1]==0))
                        throw new IllegalArgumentException("invalid gap count");
                    pattern=baseline.pattern==null ? new byte[masks] : baseline.pattern.clone();
                    int pos=-1;
                    for (int i=HEADER+1;i<cursor;i++) {
                        int gap=wire[i]&255;
                        pos+=gap==0 ? 255 : gap;
                        if (pos>=result.length) throw new IllegalArgumentException("gap overflow");
                        if (gap!=0) pattern[pos/8]^=(byte)(1<<(pos%8));
                    }
                }
                for (int i=0; i<masks; ++i) {
                    int flags = pattern[i] & 255;
                    while (flags != 0) {
                        int at = i*8 + Integer.numberOfTrailingZeros(flags);
                        if (at >= result.length || cursor >= wire.length || wire[cursor] == 0)
                            throw new IllegalArgumentException("invalid delta mask");
                        result[at] ^= wire[cursor++];
                        flags &= flags-1;
                    }
                }
                if (cursor != wire.length) throw new IllegalArgumentException("trailing delta");
            }
            if (kind == XOR) {
                for (int i = 0; i < result.length; i++) result[i] ^= wire[HEADER+i];
            }
        }
        if (checksum(wire, result) != h.getInt(24))
            throw new IllegalArgumentException("frame checksum mismatch");
        return new Frame(epoch, h.getInt(12), base, h.getShort(20), result,pattern);
    }

    private static void readRuns(byte[] wire, byte[] result) {
        int minStart = 0;
        for (int i = HEADER; i < wire.length;) {
            if (i + 3 > wire.length) throw new IllegalArgumentException("partial run");
            int start = (wire[i] & 255) << 8 | (wire[i+1] & 255);
            int count = wire[i+2] & 255;
            i += 3;
            if (count == 0 || start < minStart || start + count > result.length || i + count > wire.length)
                throw new IllegalArgumentException("invalid run bounds");
            for (int p = start; p < start + count; p++) {
                byte change = wire[i++];
                if (change == 0) throw new IllegalArgumentException("empty difference");
                result[p] ^= change;
            }
            minStart = start + count + (count == 255 ? 0 : 1);
        }
    }

    private static int checksum(byte[] wire, byte[] original) {
        CRC32 crc = new CRC32();
        crc.update(wire, 0, 24);
        crc.update(original);
        return (int)crc.getValue();
    }

    // The server validates many receipts per update. Reuse the digest and fixed-size
    // scratch space per thread. No game or connection data is retained in the arrays.
    private static final class Digester {
        private final MessageDigest sha;
        private final ByteBuffer header = ByteBuffer.allocate(22);
        private final byte[] result = new byte[32];
        private final ByteBuffer resultView = ByteBuffer.wrap(result);
        Digester() {
            try { sha = MessageDigest.getInstance("SHA-256"); }
            catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        }
        long proof(Frame f, long session) {
            header.clear();
            header.putLong(session).putLong(f.epoch).putInt(f.seq).putShort(f.amount);
            sha.update(header.array());
            sha.update(f.data);
            try {
                sha.digest(result,0,result.length);
                return resultView.getLong(0);
            } catch (java.security.DigestException e) {
                throw new IllegalStateException(e);
            } finally {
                Arrays.fill(header.array(),(byte)0);
                Arrays.fill(result,(byte)0);
            }
        }
    }
    private static final ThreadLocal<Digester> DIGEST = ThreadLocal.withInitial(Digester::new);

    /** Receipt for this connection and reconstructed payload. It does not attest a client binary. */
    public long proof(long session) {
        if (session == 0) throw new IllegalArgumentException("zero session");
        return DIGEST.get().proof(this,session);
    }
}
