package mdt.delta;

import arc.Events;
import arc.struct.ObjectMap;
import arc.util.Log;
import arc.util.Time;
import arc.util.io.Reads;
import arc.util.io.ReusableByteInStream;
import mindustry.core.GameState.State;
import mindustry.core.NetClient;
import mindustry.core.Version;
import mindustry.game.EventType.*;
import mindustry.game.Team;
import mindustry.gen.*;
import mindustry.mod.Mod;
import mindustry.net.Net;

import java.io.DataInputStream;
import java.io.IOException;
import java.lang.reflect.Field;

import static mindustry.Vars.*;

/** All changes of world and protocol state run on the game thread. */
public final class ClientMod extends Mod {
    private static final long STABLE_MS = 600;
    private NativeAccess access;
    private boolean loadedWorld, attempted, blocked, knownPeer;
    private Team observedTeam;
    private Unit observedUnit;
    private long stableSince, retryAt;
    private int retries;
    private final ClientSession session = new ClientSession(new ClientSession.IO() {
        public void control(byte[] bytes) {
            if (net.client()) Call.serverBinaryPacketReliable(Control.CTRL, bytes);
        }
        public void apply(short amount, byte[] data) {
            access.apply(amount, data);
        }
    });

    @Override
    public void init() {
        if (headless || Version.build != 160 || (Version.revision != 8 && Version.revision != 9)) return;
        try {
            access = new NativeAccess();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            Log.warn("MDT delta client: native API unavailable, using native snapshots.");
            return;
        }
        if (!netClient.getBinaryPacketHandlers(Control.CTRL).isEmpty() ||
                !netClient.getBinaryPacketHandlers(Control.DATA).isEmpty()) return;
        netClient.addBinaryPacketHandler(Control.CTRL, bytes -> receive(bytes, true));
        netClient.addBinaryPacketHandler(Control.DATA, bytes -> receive(bytes, false));
        Events.on(ClientServerConnectEvent.class, e -> resetWorld());
        Events.on(WorldLoadBeginEvent.class, e -> resetWorld());
        Events.on(ResetEvent.class, e -> resetWorld());
        Events.on(StateChangeEvent.class, e -> { if (e.to == State.menu) resetWorld(); });
        Events.on(WorldLoadEvent.class, e -> {
            resetWorld();
            loadedWorld = net.client();
        });
        Events.on(UnitChangeEvent.class, e -> {
            if (e.player == player && session.running() && e.unit != observedUnit) invalidateIdentity();
        });
        Events.run(Trigger.update, () -> update(now()));
    }

    private static final long origin=System.nanoTime();
    static long now() {
        return (System.nanoTime()-origin) / 1000000L;
    }

    private void resetWorld() {
        session.stop(false);
        loadedWorld = attempted = blocked = knownPeer = false;
        retries=0; retryAt=0;
        observedUnit = null;
        observedTeam = null;
    }

    private void invalidateIdentity() {
        // An unanswered HELLO is never retried on an ordinary server.
        session.stop(true);
        attempted = !knownPeer;
        observedUnit = null;
        observedTeam = null;
    }

    private boolean eligible() {
        if (!loadedWorld || blocked) return false;
        if (!net.client() || netClient.isConnecting() || !state.isGame()) {
            if (session.running()) resetWorld();
            return false;
        }
        if (state.rules == null || state.rules.fog || world.isGenerating() || !access.compatible()) {
            blocked = true;
            session.stop(true);
            return false;
        }
        if (player == null || !player.isAdded() || player.team() == null || player.unit() == null) {
            if (session.running() || (knownPeer && observedTeam != null)) invalidateIdentity();
            observedTeam = null;
            observedUnit = null;
            return false;
        }
        return true;
    }

    private boolean sameScope() {
        return observedTeam == player.team() && observedUnit == player.unit();
    }

    void update(long time) {
        if (!eligible()) return;
        if (!sameScope()) {
            if (session.running() || (knownPeer && observedTeam != null)) invalidateIdentity();
            observedUnit = player.unit();
            observedTeam = player.team();
            stableSince = time;
        }
        // connectConfirm is posted after the game's setClientLoaded(true) queue drain.
        if (!attempted && (retryAt==0 || time>=retryAt) && time - stableSince >= STABLE_MS) {
            attempted = true;
            session.start(time);
        }
        if (session.running()) session.tick(time);
        if (session.takeRetry() && knownPeer && retries<3) {
            retryAt=time+(2000L<<retries++);
            attempted=false;
        }
    }

    private void receive(byte[] bytes, boolean control) {
        if (!session.running() || !eligible()) return;
        if (!sameScope()) {
            invalidateIdentity();
            return;
        }
        if (control) {
            session.control(bytes, now());
            knownPeer |= session.negotiated();
        } else {
            session.data(bytes, now());
        }
    }

    /** Checked counterpart of v160.8/B513 NetClient.entitySnapshot's loop. */
    static final class NativeAccess {
        private final Field loaded = field(Net.class, "clientLoaded");
        private final Field listeners = field(Net.class, "clientListeners");
        private final Field timestamp = field(NetClient.class, "lastSnapshotTimestamp");
        private Field replaying, writer, compatibleMode, mockProtocol;
        private final ReusableByteInStream stream = new ReusableByteInStream();
        private final DataInputStream input = new DataInputStream(stream);
        private final Reads reads = new Reads(input);

        NativeAccess() throws ReflectiveOperationException {
            ClassLoader loader = Net.class.getClassLoader();
            try {
                Class<?> vars = Class.forName("mindustryX.VarsX", false, loader);
                if (!testedX(Version.revision,field(vars, "version").get(null))) {
                    throw new IllegalStateException("unsupported MindustryX build");
                }
            } catch (ClassNotFoundException vanilla) {
                return;
            }
            Class<?> replay = Class.forName("mindustryX.features.ReplayController", false, loader);
            Class<?> logic = Class.forName("mindustryX.features.LogicExt", false, loader);
            replaying = field(replay, "replaying");
            writer = field(replay, "writer");
            compatibleMode = field(logic, "contentsCompatibleMode");
            mockProtocol = field(logic, "mockProtocol");
        }

        static boolean testedX(int revision,Object version) {
            return revision==8 && ("2026.11.28.B513".equals(version) || "2026.12.X39".equals(version)
                || "2026.12.18.B516".equals(version) || "2026.12.18.B517".equals(version))
                || revision==9 && "2026.12.22.B518".equals(version);
        }

        private static Field field(Class<?> type, String name) throws ReflectiveOperationException {
            Field field = type.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        }

        @SuppressWarnings("unchecked")
        boolean compatible() {
            try {
                return net.getClass() == Net.class && netClient.getClass() == NetClient.class &&
                    loaded.getBoolean(net) &&
                    !((ObjectMap<Class<?>, ?>)listeners.get(net)).containsKey(EntitySnapshotCallPacket.class) &&
                    (replaying == null || (!replaying.getBoolean(null) && writer.get(null) == null &&
                        !compatibleMode.getBoolean(null) && mockProtocol.getInt(null) == Version.build));
            } catch (IllegalAccessException | RuntimeException | LinkageError ex) {
                return false;
            }
        }

        void apply(short amount, byte[] bytes) {
            try {
                timestamp.setLong(netClient, Time.millis());
                stream.setBytes(bytes);
                for (int i = 0; i < amount; i++) NetClient.readSyncEntity(input, reads);
                if (input.available() != 0) throw new IOException("trailing entity bytes");
            } catch (IOException | IllegalAccessException e) {
                throw new IllegalStateException("native entity snapshot rejected", e);
            }
        }
    }
}
