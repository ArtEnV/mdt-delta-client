package mdt.delta;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static mdt.delta.Control.*;

/** One instance per ready physical connection. Never indexed by player name, UUID or address. */
final class ServerSession {
    enum State { NATIVE, CHALLENGED, NEGOTIATED, ACTIVE, FALLBACK }
    interface Send { void reliable(byte[] bytes); }
    static final int FRESH = 1600;
    private static final int MAX_AGE = 1200, MIN_REFRESH = 32;
    private final Send output;
    private final Sent[] history = new Sent[WINDOW], index = new Sent[2 * WINDOW];
    private long id, epoch, answer, started, lastRepair, rateStart, lastHello, accounting, previous;
    private int rate, repairs, lastControl, cursor;
    long lastDelta, lastReceipt, saved;
    int receipts, deltas;
    private int credit;
    State state = State.NATIVE;
    String reason = "initial";

    ServerSession(Send output) {
        this.output = output;
    }

    boolean negotiated() { return state == State.NEGOTIATED || state == State.ACTIVE; }
    boolean active(long now) { return state == State.ACTIVE && now - lastDelta <= FRESH; }
    boolean live() { return id != 0; }

    void control(byte[] wire, long now) {
        int type = kind(wire);
        if (type == 0) return;
        if (now - rateStart >= 1000) { rateStart = now; rate = 0; }
        if (++rate > 48) {
            if (live()) fallback("control-limit", true);
            return;
        }
        ByteBuffer b = ByteBuffer.wrap(wire);
        b.position(4);
        long token = b.getLong();
        if (type == HELLO) {
            if (live() || (state != State.NATIVE && now - lastHello < 500)) return;
            lastHello = started = lastRepair = now;
            id = nonce();
            epoch = nonce();
            Challenge challenge = new Challenge(token, id, epoch);
            answer = challenge.answer;
            state = State.CHALLENGED;
            reason = "challenge";
            receipts = deltas = repairs = lastControl = 0;
            lastDelta = lastReceipt = 0;
            saved = -challenge.wire.length - 150; // envelope + estimate for control TCP ACKs
            previous = 0;
            accounting = now;
            output.reliable(challenge.wire);
            return;
        }
        if (token != id) return;
        if (type == STOP) {
            fallback("peer-stop", false);
        } else if (type == READY && state == State.CHALLENGED) {
            if (now - started > 2000 || answer != b.getLong()) {
                fallback("proof", true);
                return;
            }
            state = State.NEGOTIATED;
            reason = "awaiting-delta";
            started = now;
        } else if (negotiated() && type == REPAIR && now - lastRepair >= 200) {
            lastRepair = now;
            if (++repairs >= 3) fallback("repair-limit", true);
            else {
                clearHistory();
                state = State.NEGOTIATED;
                reason = "repair";
                started = now;
            }
        } else if (negotiated() && (type == ACK || type == ACK_OFFSETS)) {
            int origin=type==ACK_OFFSETS ? b.getInt() : 0;
            saved -= 40; // conservative server-side TCP ACK cost
            while (b.hasRemaining()) {
                int seq = type==ACK_OFFSETS ? origin+(b.get()&255) : b.getInt();
                long proof = b.getLong();
                if (seq < 3) continue;
                Sent sent = history[seq % WINDOW];
                if (sent == null || sent.frame.seq != seq || sent.confirmed || now - sent.at > MAX_AGE)
                    continue;
                if (sent.frame.proof(id) != proof) {
                    fallback("receipt", true);
                    return;
                }
                sent.confirmed = true;
                receipts++;
                lastReceipt = now;
                int k = slot(sent.frame);
                if (index[k] == null || index[k].frame.seq < seq) index[k] = sent;
                if (sent.depth!=0) credit=Math.min(8192,credit+Math.max(0,sent.saving-16)/4);
                if (sent.depth != 0 && seq > lastControl) {
                    deltas++;
                    lastDelta = now;
                    lastControl = seq;
                    state = State.ACTIVE;
                    reason = "delta-receipt";
                }
            }
        }
    }

    void tick(long now) {
        if (!live()) return;
        for (int j=0; j<64; j++) {
            int k = (cursor++) & (index.length-1);
            if (index[k] != null && now - index[k].at > MAX_AGE) index[k] = null;
            if (k < history.length && history[k] != null && now - history[k].at > MAX_AGE)
                history[k] = null;
        }
        if (state == State.CHALLENGED && now - started > 2000) fallback("handshake-timeout", true);
        else if (negotiated() && now - accounting > 2400 && saved <= previous)
            fallback("no-net-gain", true);
        else if (state == State.ACTIVE && !active(now)) fallback("stale", true);
        else if (state == State.NEGOTIATED && now - started > 2400) fallback("timeout", true);
        if (now - accounting > 2400) { previous = saved; accounting = now; }
    }

    void fallback(String why, boolean notify) {
        long key = id;
        id = epoch = answer = 0;
        state = State.FALLBACK;
        reason = why;
        clearHistory();
        if (notify && key != 0) output.reliable(message(STOP, key, 0).array());
    }

    private void clearHistory() {
        credit=0;
        Arrays.fill(history, null);
        Arrays.fill(index, null);
    }

    // First entity ID and type are only a locality hint. Decode always names one exact sequence.
    static int slot(Frame f) {
        byte[] d = f.data;
        int id = (d[0] << 24) | (d[1] & 255) << 16 | (d[2] & 255) << 8 | (d[3] & 255);
        return ((id * 0x9e3779b9) ^ (d[4] * 131)) >>> 21;
    }

    static final class Sent {
        final Frame frame;
        final long at;
        final int depth, saving;
        boolean confirmed;
        Sent(Frame f, long at, int depth, int saving) { this.saving=saving; this.frame = f; this.at = at; this.depth = depth; }
    }

    /** Returns null for unmodified native delivery. Commit only once a whole split is prepared. */
    Choice plan(Batch batch, long now) {
        if (!negotiated()) return null;
        Frame f = batch.frame;
        int slot = slot(f);
        Sent prior = index[slot];
        // Stagger keyframes so all slices do not refresh in a single update.
        int depthLimit = MIN_REFRESH + (slot & 31);
        if (prior == null || !prior.confirmed || f.seq - prior.frame.seq >= WINDOW / 2 ||
                prior.frame.seq >= f.seq || now - prior.at > MAX_AGE || prior.depth >= depthLimit)
            prior = null;
        Batch.Encoding encoded = batch.choose(prior,active(now) && now-lastDelta<=600 ? credit : 0);
        if (encoded == null) return null;
        int depth = encoded.base == 0 ? 0 : prior.depth + 1;
        Frame bound = f.forPeer(epoch,encoded.mask);
        return new Choice(this, new Sent(bound, now, depth,batch.nativeSize-encoded.size), f.retag(encoded.wire, epoch),
            batch.nativeSize - encoded.size);
    }

    static final class Choice {
        final ServerSession owner;
        final Sent sent;
        final byte[] wire;
        final int saving;
        Choice(ServerSession owner, Sent sent, byte[] wire, int saving) {
            this.owner = owner; this.sent = sent; this.wire = wire; this.saving = saving;
        }
        void commit() {
            owner.saved += saving;
            if (sent.depth==0) owner.credit=Math.max(0,owner.credit-Math.max(64,16-saving));
            owner.history[sent.frame.seq % WINDOW] = sent;
        }
    }
}
