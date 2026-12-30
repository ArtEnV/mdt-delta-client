package mdt.delta;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static mdt.delta.Control.*;

/** Game-thread confined. All times are monotonic milliseconds supplied by the adapter. */
public final class ClientSession {
    public interface IO {
        void control(byte[] bytes);
        void apply(short amount, byte[] data);
    }

    private final IO io;
    private final Frame[] history = new Frame[WINDOW];
    private final long[] received = new long[WINDOW];
    private final int[] seenSeq = new int[WINDOW];
    private int cursor;
    private final ByteBuffer pending = ByteBuffer.allocate(MAX_PACKED * 12);
    private long client, session, epoch, lastProgress, lastFlush, lastRepair;
    private int high, failures;
    private boolean transientStop;
    public boolean takeRetry() {
        boolean value=transientStop;
        transientStop=false;
        return value;
    }
    private boolean expired(long now) {
        if (!running() || now-lastProgress <= (negotiated() ? 6500 : 3500)) return false;
        boolean prior=negotiated();
        stop(true);
        transientStop=prior;
        return true;
    }

    public ClientSession(IO io) { this.io = io; }
    public boolean running() { return client != 0; }
    public boolean negotiated() { return session != 0; }

    public void start(long now) {
        if (running()) return;
        transientStop=false;
        client = nonce();
        lastProgress = lastFlush = now;
        lastRepair = now - 250;
        io.control(message(HELLO, client, 0).array());
    }

    public void control(byte[] wire, long now) {
        if (!running()) return;
        int type = kind(wire);
        // A matching explicit decision already in the queue wins over a local silence timer.
        if ((type == STOP || type == RETRY) && ByteBuffer.wrap(wire).getLong(4) == session) {
            stop(false);
            transientStop=type==RETRY;
            return;
        }
        if (expired(now) || type != OFFER) return;
        ByteBuffer b = ByteBuffer.wrap(wire);
        if (b.getLong(4) != client || session != 0) return;
        long key = b.getLong(12);
        int end = 22 + (b.getShort(20) & 65535);
        if (key == 0 || end > wire.length) return;
        try {
            Frame a = Frame.decode(Arrays.copyOfRange(wire, 22, end), null);
            Frame delta = Frame.decode(Arrays.copyOfRange(wire, end, wire.length), a);
            if (a.seq != 1 || delta.seq != 2 || delta.base != 1) return;
            session = key;
            epoch = a.epoch;
            high = 2; // 1 and 2 are reserved for the challenge
            lastProgress = now;
            io.control(message(READY, session, 8).putLong(delta.proof(session)).array());
        } catch (IllegalArgumentException invalid) {
            stop(false);
        }
    }

    public void data(byte[] wire, long now) {
        if (!negotiated() || expired(now)) return;
        Frame f;
        try {
            if (Frame.peekEpoch(wire) != epoch) return;
            int seq = Frame.peekSeq(wire), base = Frame.peekBase(wire);
            if (seq < 3 || high - seq >= WINDOW || seen(seq)) return;
            if (base != 0 && now - received[base % WINDOW] > 5000)
                throw new IllegalArgumentException("expired baseline");
            f = Frame.decode(wire, base == 0 ? null : history[base % WINDOW]);
        } catch (IllegalArgumentException invalid) {
            if (now - lastRepair >= 250) {
                lastRepair = now;
                if (++failures >= 3) stop(true);
                else io.control(message(REPAIR, session, 0).array());
            }
            return;
        }
        // The native sync callback can itself change the controlled unit and invalidate us.
        long key = session;
        try {
            io.apply(f.amount, f.data);
        } catch (RuntimeException failed) {
            stop(true);
            return;
        }
        if (key != session || epoch != f.epoch) return;
        history[f.seq % WINDOW] = f;
        seenSeq[f.seq % WINDOW] = f.seq;
        received[f.seq % WINDOW] = now;
        high = Math.max(high, f.seq);
        lastProgress = now;
        failures = 0;
        pending.putInt(f.seq).putLong(f.proof(key));
        if (!pending.hasRemaining()) flush(now);
    }

    private boolean seen(int seq) {
        return seenSeq[seq % WINDOW] == seq;
    }

    public void tick(long now) {
        if (!running()) return;
        for (int i=0; i<64; ++i) {
            int slot = cursor++ & (WINDOW-1);
            if (now - received[slot] > 5000) history[slot] = null;
        }
        if (expired(now)) return;
        if (pending.position() > 0 && now - lastFlush >= 60) flush(now);
    }

    private void flush(long now) {
        int n = pending.position();
        int lo=Integer.MAX_VALUE, hi=0;
        for (int i=0;i<n;i+=12) {
            int seq=pending.getInt(i);
            lo=Math.min(lo,seq);
            hi=Math.max(hi,seq);
        }
        lastFlush=now;
        if (n>=24 && hi-lo<=255) {
            // Preserve every 64-bit proof, including reordered receipts and holes.
            ByteBuffer out=message(ACK_OFFSETS,session,4+n/12*9).putInt(lo);
            for (int i=0;i<n;i+=12) out.put((byte)(pending.getInt(i)-lo)).putLong(pending.getLong(i+4));
            pending.clear();
            io.control(out.array());
        } else {
            int first=Math.min(n,MAX_ACK*12);
            byte[] a=message(ACK,session,first).put(pending.array(),0,first).array();
            byte[] b=first<n ? message(ACK,session,n-first).put(pending.array(),first,n-first).array() : null;
            pending.clear();
            io.control(a);
            if (b!=null) io.control(b);
        }
    }

    public void stop(boolean notifyServer) {
        transientStop=false;
        long old = session;
        client = epoch = session = high = failures = 0;
        pending.clear();
        Arrays.fill(history, null);
        Arrays.fill(seenSeq, 0);
        if (notifyServer && old != 0) io.control(message(STOP, old, 0).array());
    }
}
