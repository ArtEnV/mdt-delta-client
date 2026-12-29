package mdt.delta;

import java.nio.ByteBuffer;
import java.security.SecureRandom;

/** Reliable control messages. Big-endian. The game transports DATA over UDP only. */
public final class Control {
    private Control() {}
    public static final String CTRL = "mdsc3", DATA = "mds3";
    static final int HELLO = 1, OFFER = 2, READY = 3, ACK = 4, REPAIR = 5, STOP = 6, ACK_OFFSETS = 7, RETRY = 8;
    static final int MAX_ACK = 96, MAX_PACKED = 127, WINDOW = 1024, MAX_CONTROL = 12 + MAX_ACK * 12;
    private static final int TAG = 0x4d530300;
    private static final SecureRandom random = new SecureRandom();

    static long nonce() {
        long n;
        do n = random.nextLong(); while (n == 0);
        return n;
    }

    static ByteBuffer message(int type, long id, int extra) {
        return ByteBuffer.allocate(12 + extra).putInt(TAG | type).putLong(id);
    }

    static int kind(byte[] wire) {
        if (wire == null || wire.length < 12 || wire.length > MAX_CONTROL) return 0;
        ByteBuffer b = ByteBuffer.wrap(wire);
        int tag = b.getInt();
        if ((tag & ~255) != TAG || b.getLong() == 0) return 0;
        int size = b.remaining();
        switch (tag & 255) {
            case HELLO: case RETRY: case STOP: case REPAIR: return size == 0 ? tag & 255 : 0;
            case READY: return size == 8 ? READY : 0;
            case ACK: return size > 0 && size % 12 == 0 ? ACK : 0;
            case ACK_OFFSETS:
                if (size<4+2*9 || (size-4)%9!=0 || (size-4)/9>MAX_PACKED) return 0;
                int origin=b.getInt();
                if (origin<3) return 0;
                // Validate the whole envelope before letting any receipt change state.
                for (int i=16;i<wire.length;i+=9)
                    if ((wire[i]&255)>Integer.MAX_VALUE-origin) return 0;
                return ACK_OFFSETS;
            case OFFER: return size >= 8 + 2 + 33 + 28 ? OFFER : 0;
            default: return 0;
        }
    }

    /** The response must be computed on the decoded delta, never on the transmitted checksum. */
    static final class Challenge {
        final byte[] wire;
        final long answer;
        Challenge(long client, long session, long epoch) {
            byte[] data = new byte[128];
            random.nextBytes(data);
            Frame seed = new Frame(epoch, 1, (short)1, data);
            data[random.nextInt(data.length)] ^= 0x55;
            Frame change = new Frame(epoch, 2, (short)1, data);
            byte[] a = seed.encode(null), b = change.encodeTrend(seed).wire;
            wire = message(OFFER, client, 10 + a.length + b.length).putLong(session)
                .putShort((short)a.length).put(a).put(b).array();
            answer = change.proof(session);
        }
    }
}
