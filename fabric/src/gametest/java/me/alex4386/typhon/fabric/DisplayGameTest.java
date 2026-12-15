package me.alex4386.typhon.fabric;

import com.mojang.authlib.GameProfile;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import me.alex4386.typhon.core.display.DisplayLook;
import me.alex4386.typhon.core.display.DisplayMotion;
import me.alex4386.typhon.core.display.Displays;
import me.alex4386.typhon.core.display.VirtualDisplay;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.visual.VisualProtocol;
import me.alex4386.typhon.core.world.WorldRuntime;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Virtual displays on a real server: a vanilla client (a player whose connection keeps what it is
 * sent) gets the packets, a client with the mod gets none, and the bytes on the wire are measured
 * with the game's own codec, both for Polymer's records and for the packets the Paper plugin sends
 * (FancySitula's, a teleport per keyframe).
 */
public class DisplayGameTest {
    private static final Logger LOGGER = LoggerFactory.getLogger("typhon-test");

    /** A connection that keeps every packet it is asked to send. */
    static final class Capture extends Connection {
        final List<Packet<?>> sent = new ArrayList<>();

        Capture() {
            super(PacketFlow.SERVERBOUND);
        }

        @Override
        public void send(Packet<?> packet, @Nullable ChannelFutureListener listener, boolean flush) {
            sent.add(packet);
        }
    }

    static ServerPlayer player(ServerLevel level, Capture connection, String name) {
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), name), false);
        ServerPlayer player = new ServerPlayer(level.getServer(), level, cookie.gameProfile(), cookie.clientInformation());
        new EmbeddedChannel(connection);
        level.getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
        return player;
    }

    /** Bytes of a packet on the wire: its length prefix, the uncompressed-marker of a compressed connection, id and body. */
    static int wireBytes(MinecraftServer server, Packet<?> packet) {
        if (packet instanceof BundlePacket<?> bundle) {
            // the delimiter has no body and is not in the codec (the pipeline adds it): id 0, marker, length
            int n = 2 * 3;
            for (Packet<?> p : bundle.subPackets()) n += wireBytes(server, p);
            return n;
        }
        ProtocolInfo<ClientGamePacketListener> info = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(server.registryAccess()));
        ByteBuf buf = Unpooled.buffer();
        try {
            @SuppressWarnings("unchecked")
            Packet<? super ClientGamePacketListener> p = (Packet<? super ClientGamePacketListener>) packet;
            info.codec().encode(buf, p);
            int body = buf.readableBytes() + 1; // the data-length marker: 0 below the compression threshold
            return body + varIntSize(body);
        } finally {
            buf.release();
        }
    }

    static int varIntSize(int v) {
        int n = 1;
        while ((v & ~0x7f) != 0) {
            v >>>= 7;
            n++;
        }
        return n;
    }

    /** The packets of displays among what a connection was sent, by kind; the rest is dropped. */
    static final class Sorted {
        final List<Packet<?>> spawns = new ArrayList<>(), datas = new ArrayList<>(), moves = new ArrayList<>(), removes = new ArrayList<>();
        final IntSet ids = new IntSet();
        long bytes;

        void add(MinecraftServer server, Packet<?> p, java.util.function.IntPredicate ours) {
            if (p instanceof ClientboundBundlePacket b) {
                boolean display = false;
                for (Packet<?> s : b.subPackets()) display |= s instanceof ClientboundAddEntityPacket a && a.getType() == net.minecraft.world.entity.EntityTypes.BLOCK_DISPLAY;
                if (!display) return;
                spawns.add(p);
                for (Packet<?> s : b.subPackets()) if (s instanceof ClientboundAddEntityPacket a) ids.add(a.getId());
            } else if (p instanceof ClientboundSetEntityDataPacket d && ours.test(d.id())) {
                datas.add(p);
            } else if ((p instanceof ClientboundMoveEntityPacket m && ours.test(moveId(m)))
                    || (p instanceof ClientboundEntityPositionSyncPacket s && ours.test(s.id()))
                    || (p instanceof ClientboundTeleportEntityPacket t && ours.test(t.id()))) {
                moves.add(p);
            } else if (p instanceof ClientboundRemoveEntitiesPacket r && r.entityIds().intStream().anyMatch(ours::test)) {
                removes.add(p);
            } else {
                return;
            }
            bytes += wireBytes(server, p);
        }

        int mean(MinecraftServer server, List<Packet<?>> list) {
            long n = 0;
            for (Packet<?> p : list) n += wireBytes(server, p);
            return list.isEmpty() ? 0 : (int) Math.round((double) n / list.size());
        }
    }

    static int moveId(ClientboundMoveEntityPacket m) {
        try {
            var f = ClientboundMoveEntityPacket.class.getDeclaredField("entityId");
            f.setAccessible(true);
            return f.getInt(m);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static final class IntSet {
        final it.unimi.dsi.fastutil.ints.IntOpenHashSet set = new it.unimi.dsi.fastutil.ints.IntOpenHashSet();

        void add(int i) {
            set.add(i);
        }
    }

    @GameTest
    public void virtualDisplaysReachAVanillaClientAndNotAModClient(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        Capture plainLink = new Capture();
        ServerPlayer plain = player(level, plainLink, "display-vanilla");
        ServerPlayer mod = helper.makeMockServerPlayerInLevel();
        try {
            for (ServerPlayer p : new ServerPlayer[] {plain, mod}) {
                p.teleportTo(level, origin.getX() + 0.5, origin.getY() + 2, origin.getZ() + 0.5, Set.of(), 0, 0, true);
            }
            FabricInspect.hello(mod, VisualProtocol.VERSION);
            long tick = 0;
            for (; tick < Displays.JOIN_GRACE_TICKS; tick++) step(server, runtime);
            plainLink.sent.clear();

            // one bomb, thrown in front of the player
            DisplayLook bomb = DisplayLook.block("minecraft:magma_block", 0.8f, 0.8f, 0.8f, 0, 0, 0, 1, 15, 128);
            int id = runtime.displays.add(bomb, new DisplayMotion(origin.getX() + 0.5, origin.getY() + 3, origin.getZ() + 6,
                    0.1, 0.4, 0.05, 0, -0.04, 0, runtime.tickCount() + 1));
            step(server, runtime);
            helper.assertTrue(FabricDisplays.shownCount(plain.getUUID()) == 1, "the vanilla client has the display");
            helper.assertTrue(FabricDisplays.shownCount(mod.getUUID()) == 0, "the mod client has none");
            helper.assertTrue(runtime.displays.find(mod.getUUID()).bytes() == 0, "and is sent nothing");
            var entityIds = FabricDisplays.entityIds(plain.getUUID(), id);
            helper.assertTrue(entityIds.size() == 1, "one entity: " + entityIds);
            int entity = entityIds.getInt(0);
            Sorted one = new Sorted();
            for (Packet<?> p : plainLink.sent) one.add(server, p, i -> i == entity);
            helper.assertTrue(one.spawns.size() == 1, "spawned as one bundle: " + plainLink.sent);
            ClientboundAddEntityPacket add = null;
            for (Packet<?> s : ((ClientboundBundlePacket) one.spawns.getFirst()).subPackets()) if (s instanceof ClientboundAddEntityPacket a) add = a;
            helper.assertTrue(add != null && add.getType() == net.minecraft.world.entity.EntityTypes.BLOCK_DISPLAY, "a block display");
            int keyframe = (int) runtime.settings.get(Settings.DISPLAY_KEYFRAME_TICKS);
            for (int k = 0; k < 3 * keyframe; k++) step(server, runtime);
            one = new Sorted();
            for (Packet<?> p : plainLink.sent) one.add(server, p, i -> i == entity);
            helper.assertTrue(one.moves.size() >= 3, "it moves by keyframes: " + one.moves.size());
            // it cools: a new look is a data update
            runtime.displays.look(id, DisplayLook.block("minecraft:blackstone", 0.8f, 0.8f, 0.8f, 0, 0, 0, 1, -1, 128));
            step(server, runtime);

            runtime.displays.remove(id);
            step(server, runtime);
            one = new Sorted();
            for (Packet<?> p : plainLink.sent) one.add(server, p, i -> i == entity);
            helper.assertTrue(one.datas.size() == 1, "its new look reached the client, and only that: " + one.datas.size());
            helper.assertTrue(one.removes.size() == 1, "and it goes away");
            helper.assertTrue(FabricDisplays.shownCount(plain.getUUID()) == 0, "the holder is gone");
            int polymerSpawn = one.mean(server, one.spawns), polymerData = one.mean(server, one.datas), polymerMove = one.mean(server, one.moves),
                    polymerRemove = one.mean(server, one.removes);

            // what the Paper plugin sends for the same bomb (FancyDisplays: every field it sets, a teleport per
            // keyframe), with an id from the server's counter as Paper gives it
            int paperId = eu.pb4.polymer.virtualentity.api.VirtualEntityUtils.requestEntityId();
            int paperSpawn = wireBytes(server, new ClientboundBundlePacket(List.of(
                    new ClientboundAddEntityPacket(paperId, UUID.randomUUID(), 1e4 + 0.5, 70.25, -1e4 + 0.5, 0, 0,
                            net.minecraft.world.entity.EntityTypes.BLOCK_DISPLAY, 0, Vec3.ZERO, 0),
                    paperData(paperId, bomb, keyframe))));
            int paperData = wireBytes(server, paperData(paperId, bomb, keyframe));
            int paperMove = wireBytes(server, ClientboundTeleportEntityPacket.teleport(paperId,
                    new PositionMoveRotation(new Vec3(1e4 + 0.123, 70.456, -1e4 + 0.789), Vec3.ZERO, 0, 0), Set.of(), false));
            int paperRemove = wireBytes(server, new ClientboundRemoveEntitiesPacket(paperId));
            LOGGER.info("Display bytes, Polymer (Fabric): spawn {} data {} move {} remove {}; FancySitula (Paper): spawn {} data {} teleport {} remove {}",
                    polymerSpawn, polymerData, polymerMove, polymerRemove, paperSpawn, paperData, paperMove, paperRemove);
            VirtualDisplay.Costs paper = Displays.TELEPORT_COSTS, fabric = FabricDisplays.COSTS;
            helper.assertTrue(near(paper.spawn(), paperSpawn) && near(paper.data(), paperData) && near(paper.move(), paperMove)
                    && near(paper.remove() + paper.removeId(), paperRemove),
                    "Paper's costs are what its packets weigh: " + paper + " against " + paperSpawn + "/" + paperData + "/" + paperMove + "/" + paperRemove);
            helper.assertTrue(near(fabric.spawn(), polymerSpawn) && near(fabric.data(), polymerData) && near(fabric.move(), polymerMove) && near(fabric.remove() + fabric.removeId(), polymerRemove),
                    "Polymer's costs are what its packets weigh: " + fabric + " against " + polymerSpawn + "/" + polymerData + "/" + polymerMove + "/" + polymerRemove);

            // a load of 200 bombs in flight, under a visual.bytesPerTick below what it asks for (about 1450 B/tick at the
            // default): what the vanilla client is sent stays within the setting, and the rest waits
            double limit = 1024;
            // a global setting: set on the global layer, and checked that it took
            helper.assertTrue(runtime.settings.parent().set(Settings.VISUAL_BYTES_PER_TICK, limit).applied(), "the limit is set");
            helper.assertTrue(runtime.settings.get(Settings.VISUAL_BYTES_PER_TICK) == limit, "and the world reads it");
            plainLink.sent.clear();
            runtime.displays.test(200, origin.getX() + 0.5, origin.getY() + 2, origin.getZ() + 0.5, runtime.tickCount() + 400);
            long bytesBefore = runtime.displays.find(plain.getUUID()).bytes();
            int ticks = 300;
            for (int k = 0; k < ticks; k++) step(server, runtime);
            Sorted load = new Sorted();
            for (Packet<?> p : plainLink.sent) load.add(server, p, i -> load.ids.set.contains(i));
            double wire = (double) load.bytes / ticks, costed = (double) (runtime.displays.find(plain.getUUID()).bytes() - bytesBefore) / ticks;
            LOGGER.info("Display load of 200 bombs: {} B/tick on the wire ({} as costed), {} spawns, {} data, {} moves, {} removes; limit {} B/tick; "
                    + "mean bytes spawn {} data {} move {} remove {}",
                    Math.round(wire), Math.round(costed), load.spawns.size(), load.datas.size(), load.moves.size(), load.removes.size(), limit,
                    load.mean(server, load.spawns), load.mean(server, load.datas), load.mean(server, load.moves), load.mean(server, load.removes));
            // the same records as the Paper plugin sends them (a teleport per keyframe)
            double asPaper = (load.spawns.size() * (double) paperSpawn + load.datas.size() * (double) paperData + load.moves.size() * (double) paperMove
                    + load.removes.size() * (double) paperRemove) / ticks;
            LOGGER.info("The same records from the Paper plugin: {} B/tick", Math.round(asPaper));
            // at the default the load costs about 1400 B/tick: here the limit is what bounds it, so it is filled
            helper.assertTrue(costed >= limit * 0.9, "the load fills the limit: " + costed);
            helper.assertTrue(costed <= limit * 1.01 + (fabric.spawn() + fabric.move()) / (double) ticks, "the planner keeps to the setting: " + costed);
            helper.assertTrue(wire <= limit * 1.25, "and so does the wire, within the costs' error: " + wire);
            helper.assertTrue(runtime.displays.find(mod.getUUID()).bytes() == 0, "the mod client still gets nothing");
        } finally {
            runtime.settings.parent().set(Settings.VISUAL_BYTES_PER_TICK, Settings.INHERIT);
            runtime.displays.test(0, 0, 0, 0, 0);
            for (ServerPlayer p : new ServerPlayer[] {plain, mod}) {
                FabricInspect.quit(p);
                FabricDisplays.quit(p);
                server.getPlayerList().remove(p);
            }
        }
        helper.assertTrue(runtime.displays.find(plain.getUUID()) == null, "a player who leaves is forgotten");
        helper.succeed();
    }

    @GameTest
    public void aDrawnBombIsADisplayForAVanillaClientAndALaunchRecordForAModClient(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        Capture plainLink = new Capture();
        ServerPlayer plain = player(level, plainLink, "bomb-vanilla");
        ServerPlayer mod = helper.makeMockServerPlayerInLevel();
        try {
            for (ServerPlayer p : new ServerPlayer[] {plain, mod}) {
                p.teleportTo(level, origin.getX() + 0.5, origin.getY() + 2, origin.getZ() - 8.5, Set.of(), 0, 0, true);
            }
            FabricInspect.hello(mod, VisualProtocol.VERSION);
            for (long t = 0; t < Displays.JOIN_GRACE_TICKS; t++) step(server, runtime);
            plainLink.sent.clear();
            // a 0.5 m clast thrown at 20 m/s, 20° from the vertical, in calm standard air: a flight of about 4 s
            me.alex4386.typhon.core.physics.Column.Air air = me.alex4386.typhon.core.physics.Column.Air.STANDARD;
            double mpb = 1, secondsPerTick = 0.1;
            me.alex4386.typhon.core.products.Launcher.Flight f = new me.alex4386.typhon.core.products.Launcher.Flight();
            float[] path = me.alex4386.typhon.core.products.BombFlight.path(0.5, 2000, 1, 20, Math.toRadians(20), 0, air::at, 0,
                    me.alex4386.typhon.core.products.Launcher.Ground.FLAT, secondsPerTick, f);
            helper.assertTrue(path != null && f.landed, "the clast lands");
            int ticks = me.alex4386.typhon.core.products.BombFlight.ticks(path);
            var launch = new me.alex4386.typhon.core.products.BombLaunch(1, "main", origin.getX(), origin.getY() + 1, origin.getZ(), mpb, 0.5, 2000,
                    1, 20, Math.toRadians(20), 0, 0, 1100, 1.0, f.yM, secondsPerTick, air, path, 50, runtime.tickCount());
            long heldBefore = runtime.bombDisplay.held;
            runtime.bombDisplay.launch(launch);
            helper.assertTrue(runtime.bombDisplay.held == heldBefore + 1, "the landing column waits for the drawn bomb");
            step(server, runtime);
            helper.assertTrue(FabricDisplays.shownCount(plain.getUUID()) == 1, "the vanilla client has the bomb");
            helper.assertTrue(FabricDisplays.shownCount(mod.getUUID()) == 0, "the mod client has no display");
            for (int k = 0; k < ticks + 4; k++) step(server, runtime);
            Sorted seen = new Sorted();
            for (Packet<?> p : plainLink.sent) seen.add(server, p, i -> seen.ids.set.contains(i));
            helper.assertTrue(seen.spawns.size() == 1, "spawned once: " + seen.spawns.size());
            helper.assertTrue(seen.datas.size() >= 1, "it cooled: its look changed");
            helper.assertTrue(seen.removes.size() == 1, "and it went when it landed");
            helper.assertTrue(FabricDisplays.shownCount(plain.getUUID()) == 0, "gone");
            me.alex4386.typhon.core.visual.Viewer m = runtime.feed.find(mod.getUUID());
            helper.assertTrue(m != null && m.bytes(VisualProtocol.BOMBS) > 0, "the mod client was sent the launch record");
        } finally {
            for (ServerPlayer p : new ServerPlayer[] {plain, mod}) {
                FabricInspect.quit(p);
                FabricDisplays.quit(p);
                server.getPlayerList().remove(p);
            }
        }
        helper.succeed();
    }

    @GameTest
    public void aCurtainOfFireIsOneGlowingDisplayPerSegmentForAVanillaClient(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        Capture plainLink = new Capture();
        ServerPlayer plain = player(level, plainLink, "curtain-vanilla");
        ServerPlayer mod = helper.makeMockServerPlayerInLevel();
        // its own drawer on the world's displays: the runtime's own takes down what no erupting vent gives it
        me.alex4386.typhon.core.products.FountainDisplay draw = new me.alex4386.typhon.core.products.FountainDisplay(runtime.displays, runtime.settings);
        try {
            for (ServerPlayer p : new ServerPlayer[] {plain, mod}) {
                p.teleportTo(level, origin.getX() + 0.5, origin.getY() + 2, origin.getZ() - 20.5, Set.of(), 0, 0, true);
            }
            FabricInspect.hello(mod, VisualProtocol.VERSION);
            for (long t = 0; t < Displays.JOIN_GRACE_TICKS; t++) step(server, runtime);
            plainLink.sent.clear();
            // three segments of 4 blocks along a strike of 0.6435 rad, a fountain 12 blocks high
            java.util.List<me.alex4386.typhon.core.products.FountainDisplay.Part> parts = new java.util.ArrayList<>();
            for (int i = -1; i <= 1; i++)
                parts.add(new me.alex4386.typhon.core.products.FountainDisplay.Part(origin.getX() + 0.5 + i * 3.2, origin.getZ() + 0.5 + i * 2.4, 4, 0.5));
            draw.fountain("test/rift", me.alex4386.typhon.core.products.FountainDisplay.curtain(parts, Math.atan2(3, 4), origin.getY() + 1, 12,
                    draw.cap()), runtime.tickCount());
            draw.end();
            step(server, runtime);
            helper.assertTrue(FabricDisplays.shownCount(plain.getUUID()) == 3, "the vanilla client has one display per segment: "
                    + FabricDisplays.shownCount(plain.getUUID()));
            helper.assertTrue(FabricDisplays.shownCount(mod.getUUID()) == 0, "the mod client has none: it draws particles");
            Sorted seen = new Sorted();
            for (Packet<?> p : plainLink.sent) seen.add(server, p, i -> seen.ids.set.contains(i));
            helper.assertTrue(seen.spawns.size() == 3, "spawned as three: " + seen.spawns.size());
            for (Packet<?> spawn : seen.spawns) {
                ClientboundAddEntityPacket add = null;
                for (Packet<?> s : ((ClientboundBundlePacket) spawn).subPackets()) if (s instanceof ClientboundAddEntityPacket a) add = a;
                helper.assertTrue(add != null && add.getType() == net.minecraft.world.entity.EntityTypes.BLOCK_DISPLAY, "a block display");
            }
            // the eruption stops: no fountain in the next pass, and the displays go
            draw.end();
            step(server, runtime);
            helper.assertTrue(FabricDisplays.shownCount(plain.getUUID()) == 0, "gone with the fountain");
        } finally {
            draw.end();
            draw.end();
            for (ServerPlayer p : new ServerPlayer[] {plain, mod}) {
                FabricInspect.quit(p);
                FabricDisplays.quit(p);
                server.getPlayerList().remove(p);
            }
        }
        helper.succeed();
    }

    @GameTest
    public void aDensityCurrentsPuffsReachAVanillaClientAndNotAModClient(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        Capture plainLink = new Capture();
        ServerPlayer plain = player(level, plainLink, "pdc-vanilla");
        ServerPlayer mod = helper.makeMockServerPlayerInLevel();
        // its own drawer on the world's displays (products P13d), fed one passage by hand
        me.alex4386.typhon.core.products.pdc.PdcDisplay draw = new me.alex4386.typhon.core.products.pdc.PdcDisplay(runtime.displays, runtime.settings);
        try {
            for (ServerPlayer p : new ServerPlayer[] {plain, mod}) {
                p.teleportTo(level, origin.getX() + 0.5, origin.getY() + 2, origin.getZ() - 20.5, Set.of(), 0, 0, true);
            }
            FabricInspect.hello(mod, VisualProtocol.VERSION);
            for (long t = 0; t < Displays.JOIN_GRACE_TICKS; t++) step(server, runtime);
            plainLink.sent.clear();
            // a surge 100 m deep over a cell on the puffs' grid, arriving now and passing for a minute of the world clock
            double now = runtime.clockS();
            int b = me.alex4386.typhon.core.products.pdc.PdcDisplay.STRIDE * me.alex4386.typhon.core.products.pdc.DenseLayer.BLOCKS_PER_CELL;
            int x = Math.floorDiv(origin.getX(), b) * b, z = Math.floorDiv(origin.getZ(), b) * b;
            me.alex4386.typhon.core.field.FieldView.Current surge = new me.alex4386.typhon.core.field.FieldView.Current(Double.NaN, Double.NaN, 0, 0,
                    0, 0, 0, 0, now, now + 60, 5, 20, 100, 20, 0, 0.4f, 0.6f, 2200, 0.3f, 600, 1e-4f);
            draw.passage(now, x, z, origin.getY(), 10, surge, now);
            draw.tick(now, runtime.tickCount());
            step(server, runtime);
            helper.assertTrue(draw.puffs() == 1, "one puff at the arrival");
            helper.assertTrue(FabricDisplays.shownCount(plain.getUUID()) == 1, "the vanilla client has the puff: "
                    + FabricDisplays.shownCount(plain.getUUID()));
            helper.assertTrue(FabricDisplays.shownCount(mod.getUUID()) == 0, "the mod client has none: it draws the cells itself");
            helper.assertTrue(runtime.displays.find(mod.getUUID()).bytes() == 0, "and is sent no entity");
            Sorted seen = new Sorted();
            for (Packet<?> p : plainLink.sent) seen.add(server, p, i -> seen.ids.set.contains(i));
            helper.assertTrue(seen.spawns.size() == 1, "spawned as one block display: " + seen.spawns.size());
            // the passage ends: the puff goes
            draw.tick(now + 60, runtime.tickCount());
            step(server, runtime);
            helper.assertTrue(draw.puffs() == 0 && FabricDisplays.shownCount(plain.getUUID()) == 0, "gone at the end of the passage");
        } finally {
            draw.clear();
            for (ServerPlayer p : new ServerPlayer[] {plain, mod}) {
                FabricInspect.quit(p);
                FabricDisplays.quit(p);
                server.getPlayerList().remove(p);
            }
        }
        helper.succeed();
    }

    /**
     * One tick of the world, without a wall-time limit: the other game tests run in the same server at the
     * same time, and on a busy machine the planner's slice may not reach this test's player in the tick the
     * assertions look at. What is tested here is what a client is sent; the planner's time budget is tested in
     * core ({@code DisplaysTest}), and the byte limit still holds here.
     */
    private static void step(MinecraftServer server, WorldRuntime runtime) {
        FabricDisplays.report(server);
        FabricInspect.report(server);
        runtime.tick(1, Long.MAX_VALUE);
        FabricDisplays.drain(server);
        FabricInspect.drain(server);
    }

    /** Within 15 % (ids and coordinates change the size of a varint by a byte or two). */
    private static boolean near(int cost, int measured) {
        return Math.abs(cost - measured) <= Math.max(2, 0.15 * measured);
    }

    /** The entity data FancyDisplays sets, as FancySitula sends it (every field it was given). */
    @SuppressWarnings("unchecked")
    private static ClientboundSetEntityDataPacket paperData(int id, DisplayLook look, int period) {
        List<SynchedEntityData.DataValue<?>> values = new ArrayList<>();
        values.add(value(Display.class, "DATA_TRANSFORMATION_INTERPOLATION_START_DELTA_TICKS_ID", 0));
        values.add(value(Display.class, "DATA_TRANSFORMATION_INTERPOLATION_DURATION_ID", period));
        values.add(value(Display.class, "DATA_POS_ROT_INTERPOLATION_DURATION_ID", period));
        values.add(value(Display.class, "DATA_TRANSLATION_ID", new Vector3f(look.tx(), look.ty(), look.tz())));
        values.add(value(Display.class, "DATA_SCALE_ID", new Vector3f(look.sx(), look.sy(), look.sz())));
        values.add(value(Display.class, "DATA_LEFT_ROTATION_ID", new Quaternionf(look.qx(), look.qy(), look.qz(), look.qw())));
        values.add(value(Display.class, "DATA_RIGHT_ROTATION_ID", new Quaternionf()));
        values.add(value(Display.class, "DATA_BRIGHTNESS_OVERRIDE_ID", look.brightness() << 4 | look.brightness() << 20));
        values.add(value(Display.class, "DATA_VIEW_RANGE_ID", look.rangeBlocks() / 64f));
        values.add(value(Display.BlockDisplay.class, "DATA_BLOCK_STATE_ID", Blocks.MAGMA_BLOCK.defaultBlockState()));
        return new ClientboundSetEntityDataPacket(id, values);
    }

    @SuppressWarnings("unchecked")
    private static SynchedEntityData.DataValue<?> value(Class<?> owner, String field, Object v) {
        try {
            var f = owner.getDeclaredField(field);
            f.setAccessible(true);
            return SynchedEntityData.DataValue.create((EntityDataAccessor<Object>) f.get(null), v);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
