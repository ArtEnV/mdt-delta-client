package mdt.delta;

import arc.Events;
import arc.util.io.Reads;
import arc.util.io.Writes;
import mindustry.core.*;
import mindustry.game.EventType.*;
import mindustry.game.Team;
import mindustry.gen.*;
import mindustry.net.Net;
import mindustry.net.Packet;

import java.io.*;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.*;

import static mindustry.Vars.*;
import static mdt.delta.Control.*;

/** Offline v160.8 packet entry points with the transport and a single entity instrumented. */
public final class ClientModTest {
    private static final List<byte[]> sent = new ArrayList<>();
    private static final List<Integer> applied = new ArrayList<>();
    private static final ClientMod mod = new ClientMod();
    private static long clock;
    private static final int ID = 123;
    private static final long EPOCH = 411, KEY = 72;
    private static final class LocalPlayer extends Player {
        void attach(Unit u) { unit = u; }
        public boolean isAdded() { return true; }
    }

    public static void main(String[] args) throws Exception {
        Groups.init();
        content = new ContentLoader();
        Net.NetProvider transport = (Net.NetProvider)Proxy.newProxyInstance(Net.class.getClassLoader(),
            new Class<?>[]{Net.NetProvider.class}, (p, m, a) -> {
                if ("sendClient".equals(m.getName())) {
                    check(Boolean.TRUE.equals(a[1]), "control reliability");
                    ServerBinaryPacketReliableCallPacket out = (ServerBinaryPacketReliableCallPacket)a[0];
                    check(CTRL.equals(out.type), "control channel");
                    sent.add(out.contents);
                }
                return null;
            });
        net = new Net(transport);
        net.setClientConnected();
        netClient = new NetClient();
        state = new GameState();
        state.set(GameState.State.playing);
        world = new World();
        LocalPlayer local = new LocalPlayer();
        player = local;
        local.attach(UnitEntity.create());
        state.rules.fog = false;
        Version.build = 160;
        Version.revision = 8;
        headless = false;
        mod.init();
        Syncc entity = (Syncc)Proxy.newProxyInstance(Net.class.getClassLoader(), new Class<?>[]{Syncc.class},
            (p, m, a) -> {
                switch (m.getName()) {
                    case "id": return ID;
                    case "readSync": applied.add(((Reads)a[0]).i()); return null;
                    default: throw new AssertionError(m.getName());
                }
            });
        Groups.sync.add(entity);
        clock = ClientMod.now();
        net.setClientLoaded(true);
        newWorld();
        int at = sent.size();
        mod.update(clock += 4000);
        mod.update(clock += 4100);
        check(sent.size() == at, "ordinary server HELLO timeout does not retry");
        newWorld();
        offer();
        byte[] good = frame(3, 33);
        receiveData(good);
        receiveData(good);
        check(applied.equals(Arrays.asList(33)), "native read exactly once");
        mod.update(clock = ClientMod.now() + 1000);
        check(kind(last()) == ACK && ByteBuffer.wrap(last()).getInt(12) == 3, "actual native read ACK");

        // Successful native read followed by trailing bytes is rejected; never replay the partial application.
        byte[] trailing = ByteBuffer.allocate(10).putInt(ID).put((byte)0).putInt(44).put((byte)1).array();
        receiveData(new Frame(EPOCH, 4, (short)1, trailing).encode(null));
        check(kind(last()) == STOP && applied.equals(Arrays.asList(33, 44)), "native error -> STOP");
        newWorld();
        offer();
        local.attach(UnitEntity.create());
        Events.fire(new UnitChangeEvent(local, local.unit()));
        check(kind(last()) == STOP, "possession -> STOP");
        receiveData(good);
        mod.update(clock += 1);
        mod.update(clock += 700);
        check(kind(last()) == HELLO, "stable identified connection may renegotiate");
        offer();
        state.rules.fog = true;
        receiveData(good);
        check(kind(last()) == STOP, "fog -> STOP before any further native dispatch");
        state.rules.fog = false;
        at = sent.size();
        mod.update(clock += 3000);
        check(sent.size() == at, "disabled for remainder of fog world");

        newWorld();
        offer();
        local.team(Team.crux);
        receiveData(good);
        check(kind(last()) == STOP, "team change before tick -> STOP");
        newWorld();
        offer();
        Events.fire(new WorldLoadBeginEvent());
        net.setClientLoaded(false);
        receiveData(good);
        Events.fire(new WorldLoadEvent());
        net.setClientLoaded(true);
        check(applied.size() == 2, "loading queue drained without stale data application");
        mod.update(clock += 1);
        mod.update(clock += 700);
        long client = ByteBuffer.wrap(last()).getLong(4);
        receiveControl(new Challenge(client, KEY + 1, EPOCH + 1).wire);
        receiveData(good);
        check(applied.size() == 2, "epoch isolation");
        Events.fire(new ResetEvent());
        receiveData(frame(5, 55));
        check(applied.size() == 2, "reset isolation");
        check(ClientMod.now()>=0,"relative origin");
        check(!ClientMod.NativeAccess.testedX(8,"2026.12.22.B518") &&
            !ClientMod.NativeAccess.testedX(9,"unknown"),"untested versions");
        newWorld();
        offer();
        for(int i=0;i<3;i++) {
            receiveControl(message(RETRY,KEY,0).array());
            at=sent.size();
            mod.update(++clock);
            mod.update(clock+=(2000L<<i)-1);
            check(sent.size()==at,"no early retry");
            mod.update(++clock);
            check(sent.size()==at+1 && kind(last())==HELLO,"bounded reconnect");
            offer();
        }
        receiveControl(message(RETRY,KEY,0).array());
        at=sent.size();
        mod.update(++clock);
        mod.update(clock+=30000);
        check(sent.size()==at,"retry budget");
        newWorld();
        offer();
        receiveControl(message(STOP,KEY,0).array());
        at=sent.size();
        mod.update(clock+=30000);
        check(sent.size()==at,"no retry on terminal stop");
        System.out.println("PASS client backoff 2/4/8s, retry cap, final STOP, relative clock, version rejection");
        ClientSession queue=new ClientSession(new ClientSession.IO(){
            public void control(byte[] b){sent.add(b);}
            public void apply(short n,byte[] b){throw new AssertionError("unexpected data");}
        });
        queue.start(0);
        queue.control(new Challenge(ByteBuffer.wrap(last()).getLong(4),KEY,EPOCH).wire,5);
        at=sent.size();
        queue.control(message(STOP,KEY,0).array(),6506);
        check(!queue.running() && !queue.takeRetry() && sent.size()==at,"queued STOP wins over timeout");
        System.out.println("PASS queued STOP after pause, no reconnect or reply");
        net.handleClient(EntitySnapshotCallPacket.class, e -> {});
        at = sent.size();
        Events.fire(new WorldLoadEvent());
        mod.update(clock += 1);
        mod.update(clock += 700);
        check(sent.size() == at, "preserve custom native listener");
        System.out.println("PASS ClientModTest v160.8 offline native packet and entity entry points");
    }

    private static void newWorld() {
        clock = ClientMod.now() - 701;
        Events.fire(new WorldLoadEvent());
        int at = sent.size();
        mod.update(++clock);
        mod.update(clock += 700);
        check(sent.size() == at + 1 && kind(last()) == HELLO, "one HELLO per ready world");
    }

    private static void offer() throws Exception {
        long client = ByteBuffer.wrap(last()).getLong(4);
        Challenge challenge = new Challenge(client, KEY, EPOCH);
        receiveControl(challenge.wire);
        check(kind(last()) == READY && ByteBuffer.wrap(last()).getLong(12) == challenge.answer, "challenge READY");
    }

    private static byte[] frame(int seq, int value) {
        byte[] bytes = ByteBuffer.allocate(9).putInt(ID).put((byte)0).putInt(value).array();
        return new Frame(EPOCH, seq, (short)1, bytes).encode(null);
    }
    private static byte[] last() { return sent.get(sent.size() - 1); }

    private static void receiveData(byte[] bytes) throws Exception {
        ClientBinaryPacketUnreliableCallPacket packet = new ClientBinaryPacketUnreliableCallPacket();
        packet.type = DATA;
        packet.contents = bytes;
        deliver(packet);
    }

    private static void receiveControl(byte[] bytes) throws Exception {
        ClientBinaryPacketReliableCallPacket packet = new ClientBinaryPacketReliableCallPacket();
        packet.type = CTRL;
        packet.contents = bytes;
        deliver(packet);
    }

    private static void deliver(Packet packet) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        packet.write(new Writes(new DataOutputStream(bytes)));
        byte[] payload = bytes.toByteArray();
        packet.read(new Reads(new DataInputStream(new ByteArrayInputStream(payload))), payload.length);
        net.handleClientReceived(packet);
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
