package me.alex4386.typhon.core.command;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.typhon.core.plumbing.ConduitState;
import me.alex4386.typhon.core.plumbing.ControlMode;
import me.alex4386.typhon.core.plumbing.GuidedFeed;
import me.alex4386.typhon.core.settings.SetResult;
import me.alex4386.typhon.core.settings.Setting;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** The command tree: defined once, the same for chat, console and web, and only the new names. */
class CommandTreeTest {
    /** A host with one in-memory world, "w", of rock from Y −64 to Y 100. */
    static final class TestHost implements CommandHost {
        final SettingsLayer global = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
        final WorldRuntime runtime;

        TestHost() throws IOException {
            TestWorld world = new TestWorld();
            world.ground(-40, -40, 39, 39, -64, 100);
            runtime = WorldRuntime.open(world, "w", global, StoreIo.inline((level, message) -> {}));
        }

        @Override
        public String hostName() {
            return "test";
        }

        @Override
        public String version() {
            return "0";
        }

        @Override
        public Collection<WorldRuntime> runtimes() {
            return List.of(runtime);
        }

        @Override
        public SettingsLayer globalSettings() {
            return global;
        }

        @Override
        public SetResult setGlobal(Setting setting, double value) {
            return global.set(setting, value);
        }
    }

    /** A sender: the console (no player, no world), a player at a place, or one with fewer permissions. */
    record TestSender(String name, UUID player, String world, double x, double y, double z, boolean op) implements Sender {
        static TestSender console() {
            return new TestSender("console", null, null, Double.NaN, Double.NaN, Double.NaN, true);
        }

        static TestSender player(boolean op) {
            return new TestSender("alex", UUID.randomUUID(), "w", 0.5, 101, 0.5, op);
        }

        @Override
        public boolean has(Permission permission) {
            return op || permission.grant() == Permission.Grant.EVERYONE;
        }

        @Override
        public float yaw() {
            return 0;
        }

        @Override
        public int[] lookTarget(int reach) {
            return player == null ? null : new int[] {0, 100, 0};
        }
    }

    TestHost host;
    CommandTree tree;
    final TestSender console = TestSender.console();

    @BeforeEach
    void open() throws IOException {
        host = new TestHost();
        tree = TyphonCommands.build(host);
    }

    @AfterEach
    void close() {
        host.runtime.close();
    }

    Reply run(Sender sender, String line) {
        String[] t = CommandTree.tokens(line, false);
        return tree.dispatch(sender, t[0], java.util.Arrays.copyOfRange(t, 1, t.length));
    }

    List<String> complete(Sender sender, String line) {
        String[] t = CommandTree.tokens(line, true);
        return tree.complete(sender, t[0], java.util.Arrays.copyOfRange(t, 1, t.length));
    }

    /** A line as the dispatcher has it: under execute ... run, or with the namespaced root. */
    @Test
    void theCommandIsFoundInsideExecuteAndUnderItsNamespace() {
        org.junit.jupiter.api.Assertions.assertArrayEquals(new String[] {"typhon", "inspect", "on"},
                tree.commandTokens("execute as @p run typhon inspect on", false));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new String[] {"vol", "Etna", "start"},
                tree.commandTokens("/execute positioned 0 64 0 run execute as @p run vol Etna start", false));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new String[] {"typhon", "list"}, tree.commandTokens("typhon:typhon list", false));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new String[] {"typhon", ""}, tree.commandTokens("execute run typhon ", true));
        org.junit.jupiter.api.Assertions.assertEquals(0, tree.commandTokens("execute run say hi", false).length);
    }

    @Test
    void pathsAndPermissionsAreUniqueAndEveryNodeSaysWhatItDoes() {
        Set<String> paths = new HashSet<>();
        for (Node n : tree.all()) {
            assertTrue(paths.add(n.path()), "two nodes at " + n.path());
            if (!n.isParam()) assertFalse(n.help().isBlank(), n.path() + " has no help");
            assertTrue(n.permission().node().startsWith("typhon"), n.path() + ": " + n.permission().node());
        }
        assertEquals(List.of("typhon", "volcano"), tree.roots().stream().map(r -> r.name).toList());
        assertEquals("volcano", tree.aliases().get("vol"));
    }

    /** Section 7.2 of the design, with the owner's decisions (three modes, sprint, extend, holds). */
    @Test
    void theTreeIsTheDesignedOne() {
        Set<String> expected = Set.of(
                "/typhon", "/typhon help", "/typhon create", "/typhon list", "/typhon near", "/typhon inspect", "/typhon inspect layer",
                "/typhon inspect depth", "/typhon inspect overlay", "/typhon inspect pin", "/typhon inspect unpin", "/typhon inspect pins",
                "/typhon inspect watch",
                "/typhon settings", "/typhon settings global", "/typhon settings world", "/typhon settings volcano",
                "/typhon settings volcano <volcano>", "/typhon gaia", "/typhon gaia enable", "/typhon gaia disable", "/typhon gaia spawn",
                "/typhon gaia candidates", "/typhon gaia spacing", "/typhon sprint", "/typhon recover", "/typhon web", "/typhon web list",
                "/typhon web revoke", "/typhon palette", "/typhon palette vanilla", "/typhon debug",
                "/typhon debug engines", "/typhon debug budget", "/typhon debug section", "/typhon debug dump", "/typhon debug cell", "/typhon debug displays",
                "/typhon debug map",
                "/volcano", "/volcano <volcano>", "/volcano <volcano> help", "/volcano <volcano> start", "/volcano <volcano> stop",
                "/volcano <volcano> pause", "/volcano <volcano> resume", "/volcano <volcano> mode", "/volcano <volcano> set",
                "/volcano <volcano> vent", "/volcano <volcano> vent add", "/volcano <volcano> vent <vent>", "/volcano <volcano> vent <vent> help",
                "/volcano <volcano> vent <vent> set", "/volcano <volcano> vent <vent> style", "/volcano <volcano> vent <vent> extend",
                "/volcano <volcano> vent <vent> main", "/volcano <volcano> vent <vent> goto", "/volcano <volcano> vent <vent> cool",
                "/volcano <volcano> vent <vent> remove", "/volcano <volcano> vent <vent> erupt",
                "/volcano <volcano> vent <vent> erupt dome",
                "/volcano <volcano> vent <vent> erupt collapse", "/volcano <volcano> vent <vent> erupt slide",
                "/volcano <volcano> vent <vent> erupt quake",
                "/volcano <volcano> plumbing", "/volcano <volcano> plumbing chamber", "/volcano <volcano> plumbing dikes",
                "/volcano <volcano> plumbing conduit", "/volcano <volcano> plumbing gas", "/volcano <volcano> plumbing unrest",
                "/volcano <volcano> plumbing freeze", "/volcano <volcano> sprint", "/volcano <volcano> sprint status",
                "/volcano <volcano> sprint cancel", "/volcano <volcano> campaign", "/volcano <volcano> campaign start",
                "/volcano <volcano> campaign status", "/volcano <volcano> campaign preview", "/volcano <volcano> campaign retarget",
                "/volcano <volcano> campaign cancel", "/volcano <volcano> forecast", "/volcano <volcano> hold", "/volcano <volcano> hold dikes", "/volcano <volcano> hold conduit",
                "/volcano <volcano> hold pressure", "/volcano <volcano> hold state", "/volcano <volcano> hold clear",
                "/volcano <volcano> intrude", "/volcano <volcano> intrude dike", "/volcano <volcano> intrude sill",
                "/volcano <volcano> recover", "/volcano <volcano> goto", "/volcano <volcano> cool", "/volcano <volcano> rename",
                "/volcano <volcano> delete");
        Set<String> actual = new HashSet<>();
        for (Node n : tree.all()) actual.add(n.path());
        assertEquals(new java.util.TreeSet<>(expected), new java.util.TreeSet<>(actual));
    }

    @Test
    void theConsoleAndTheWebGiveAPositionWhereAPlayerHasOne() {
        Reply refused = run(console, "typhon create Etna guided");
        assertFalse(refused.ok());
        assertTrue(refused.lines().get(0).contains("at <x> <y> <z>"), refused.lines().toString());
        Reply made = run(console, "typhon create Etna guided at 0 100 0 w");
        assertTrue(made.ok(), made.lines().toString());
        WorldVolcano v = host.runtime.volcano("Etna");
        assertEquals(ControlMode.GUIDED, v.mode());
        Reply player = run(TestSender.player(true), "typhon create Hekla");
        assertTrue(player.ok(), player.lines().toString());
        assertEquals(ControlMode.GUIDED, host.runtime.volcano("Hekla").mode(), "a volcano a user creates is guided");
        // every command runs from the console: the ones that act at a position with "at"
        assertTrue(run(console, "typhon near at 0 100 0 w").ok());
        assertTrue(run(console, "typhon debug cell at 0 50 0 w").ok());
        assertTrue(run(console, "volcano Etna").ok());
        assertTrue(run(console, "vol Etna plumbing").ok(), "/vol is /volcano");
    }

    @Test
    void chatAndWebGetTheSameData() {
        run(console, "typhon create Etna dynamics at 0 100 0 w");
        TestSender web = new TestSender("web", null, null, Double.NaN, Double.NaN, Double.NaN, true);
        for (String line : new String[] {"volcano Etna", "volcano Etna plumbing", "volcano Etna vent main", "typhon list"}) {
            Reply a = run(console, line), b = run(web, line);
            assertTrue(a.ok(), line);
            assertEquals(a.data(), b.data(), line);
            assertEquals(a.lines(), b.lines(), line);
        }
    }

    @Test
    void oldNamesAreNotCommands() {
        run(console, "typhon create Etna at 0 100 0 w");
        for (String old : new String[] {"typhon successor", "typhon constructions", "typhon status Etna", "typhon start Etna",
                "typhon delete Etna", "typhon gaia worlds w", "typhon gaia bubble 10", "typhon gaia enable-world w",
                "typhon debug bluemap_rerender Etna", "typhon debug inspect heat", "volcano Etna mainvent start",
                "volcano Etna subvent x start", "volcano Etna autostart enable", "volcano Etna quickcool", "volcano Etna magmachamber",
                "volcano Etna dike", "volcano Etna summit", "volcano Etna succession enable", "volcano Etna teleport",
                "volcano Etna updaterate 10", "volcano Etna vent main config erupt:style hawaiian", "volcano Etna vent main switch",
                "volcano Etna vent main lavadome start", "volcano Etna set erupt:style hawaiian", "volcano Etna vent main set lavaflow:supply 5",
                "volcano Etna set magma:frictionFactor 0.1", "volcano Etna plumbing age 10"}) {
            Reply r = run(console, old);
            assertFalse(r.ok(), old + " is not a command: " + r.lines());
        }
    }

    @Test
    void completionNamesTheChildrenAndTheArguments() {
        run(console, "typhon create Etna at 0 100 0 w");
        TestSender op = TestSender.player(true);
        assertTrue(complete(op, "typhon ").containsAll(List.of("create", "list", "near", "settings", "gaia", "debug", "sprint")));
        assertEquals(List.of("create"), complete(op, "typhon cr"));
        assertEquals(List.of("Etna"), complete(op, "volcano E"));
        assertTrue(complete(op, "volcano Etna ").containsAll(List.of("start", "stop", "mode", "vent", "plumbing", "hold", "sprint", "intrude")));
        assertTrue(complete(op, "volcano Etna mode ").containsAll(List.of("dynamics", "guided", "manual")));
        List<String> start = complete(op, "volcano Etna start ");
        assertTrue(start.containsAll(List.of("main", "manual", "reservoir", "hawaiian", "plinian")), start.toString());
        assertTrue(complete(op, "volcano Etna vent main set magma.").contains("magma.silica"));
        assertTrue(complete(op, "volcano Etna set conduit.f").contains("conduit.friction"));
        assertFalse(complete(op, "volcano Etna set ").contains("world.biomeChanges"), "a world setting is not a volcano's");
        // what a host does not run is not offered
        List<String> vent = complete(op, "volcano Etna vent main ");
        assertTrue(vent.contains("set") && vent.contains("extend"), vent.toString());
        assertFalse(vent.contains("erupt") || vent.contains("goto"), "a host without those engines does not offer them: " + vent);
        assertFalse(run(op, "volcano Etna vent main erupt quake").ok());
        // a player without the permission sees what everyone may use
        TestSender guest = TestSender.player(false);
        assertEquals(List.of("list", "near"), complete(guest, "typhon ").stream().filter(s -> !s.equals("help")).toList());
        assertFalse(run(guest, "typhon create Hekla").ok());
        assertTrue(run(guest, "typhon list").ok());
        assertTrue(run(guest, "volcano Etna").ok(), "the info of a volcano is for everyone");
    }

    @Test
    void settingsAndNodesShareNoGroupAndSetShowsWhereAValueComesFrom() {
        Set<String> clash = new HashSet<>(ConfigNodes.settingGroups());
        clash.retainAll(ConfigNodes.nodeGroups());
        assertEquals(Set.of(), clash);
        run(console, "typhon create Etna manual at 0 100 0 w");
        Reply show = run(console, "volcano Etna vent main set magma.silica");
        assertTrue(show.lines().get(0).contains("inherited from source.silica"), show.lines().toString());
        assertTrue(run(console, "volcano Etna vent main set magma.silica 62").ok());
        WorldVolcano v = host.runtime.volcano("Etna");
        assertEquals(62, v.ventMagma("main").silicaWt());
        assertTrue(run(console, "volcano Etna vent main set magma.silica inherit").ok());
        assertEquals(v.plumbing.site().supply.silicaWt(), v.ventMagma("main").silicaWt(), "inherit follows source.silica again");
        assertTrue(run(console, "volcano Etna set source.silica 58").ok());
        assertEquals(58, v.ventMagma("main").silicaWt(), 1e-9, "the vent follows the site");
        assertFalse(run(console, "volcano Etna vent main set magma.silica 99").ok(), "out of range");
        assertFalse(run(console, "volcano Etna vent main set eruption.style hawaiian").ok(), "eruption.style is not a node in manual mode");
        Reply setting = run(console, "volcano Etna set conduit.friction 0.05");
        assertTrue(setting.ok() && setting.lines().get(0).contains("set on this volcano"), setting.lines().toString());
        assertFalse(run(console, "volcano Etna set world.biomeChanges on").ok(), "a world setting cannot be set per volcano");
        assertFalse(run(console, "volcano Etna vent main set conduit.friction 1").ok(), "a setting is the volcano's, not a vent's");
        assertTrue(run(console, "typhon settings world w speed.succession 20").ok());
        assertEquals(20, v.settings.get(Settings.SPEED_SUCCESSION));
        assertTrue(run(console, "typhon settings world w speed.succession inherit").ok());
        assertEquals(100, v.settings.get(Settings.SPEED_SUCCESSION));
    }

    /** Cl and F are magma inputs like the rest: the site's until set, kept when the supply is computed again, and saved. */
    @Test
    void chlorineAndFluorineAreTunableLikeTheOtherMagmaInputs() throws Exception {
        run(console, "typhon create Etna manual at 0 100 0 w");
        WorldVolcano v = host.runtime.volcano("Etna");
        double mantleF = v.plumbing.site().supply.metals().fWt();
        assertTrue(mantleF > 0, "the mantle melt carries F");
        assertTrue(run(console, "volcano Etna vent main set magma.fluorine").lines().get(0).contains("inherited from source.fluorine"));
        assertTrue(run(console, "volcano Etna set source.fluorine 0.15").ok());
        assertEquals(0.15, v.plumbing.site().supply.metals().fWt(), 1e-12);
        assertEquals(0.15, v.ventMagma("main").metals().fWt(), 1e-12, "the vent follows the site");
        // the supply's metals computed again (new silica) keep the F the site set
        assertTrue(run(console, "volcano Etna set source.silica 58").ok());
        assertEquals(0.15, v.plumbing.site().supply.metals().fWt(), 1e-12);
        assertTrue(run(console, "volcano Etna vent main set magma.chlorine 0.4").ok());
        assertEquals(0.4, v.ventMagma("main").metals().clWt(), 1e-12);
        assertEquals(0.15, v.ventMagma("main").metals().fWt(), 1e-12);
        assertTrue(run(console, "volcano Etna vent main set magma.chlorine inherit").ok());
        assertEquals(v.plumbing.site().supply.metals().clWt(), v.ventMagma("main").metals().clWt());
        assertFalse(run(console, "volcano Etna set source.fluorine 3").ok(), "out of range");
        // saved with the site
        String json = v.plumbing.toJson().toString();
        v.plumbing.site().fluorineWt = Double.NaN;
        v.plumbing.load(com.google.gson.JsonParser.parseString(json).getAsJsonObject());
        assertEquals(0.15, v.plumbing.site().fluorineWt);
        assertTrue(Double.isNaN(v.plumbing.site().chlorineWt), "Cl was never set on the site");
        assertEquals(json, v.plumbing.toJson().toString());
    }

    @Test
    void theThreeModesStartTheirOwnWay() {
        run(console, "typhon create Etna manual at 0 100 0 w");
        WorldVolcano v = host.runtime.volcano("Etna");
        assertFalse(run(console, "volcano Etna start hawaiian").ok(), "a style is for guided mode");
        Reply manual = run(console, "volcano Etna start");
        assertTrue(manual.ok(), manual.lines().toString());
        assertNotNull(v.plumbing.conduit("main").manual, "a manual eruption on the deep source");
        assertFalse(run(console, "volcano Etna vent main extend 1d").ok(), "a manual eruption runs until stop");
        assertTrue(run(console, "volcano Etna stop").ok());
        assertNull(v.plumbing.conduit("main"));

        assertTrue(run(console, "volcano Etna start").ok());
        Reply left = run(console, "volcano Etna mode guided");
        assertTrue(left.ok());
        assertNull(v.plumbing.conduit("main"), "a manual eruption runs only in manual mode");
        assertTrue(String.join("\n", left.lines()).contains("Closed main"), left.lines().toString());
        Reply manualInGuided = run(console, "volcano Etna start manual");
        assertFalse(manualInGuided.ok());
        assertTrue(manualInGuided.lines().get(0).contains("manual mode"), manualInGuided.lines().toString());
        Reply noStyle = run(console, "volcano Etna start");
        assertFalse(noStyle.ok());
        assertTrue(noStyle.lines().get(0).contains("name a style"), noStyle.lines().toString());
        // the style is solved on a worker and the conduit opens in a later tick of the world: the sender is told then
        List<String> told = new ArrayList<>();
        Sender telling = new Sender() {
            public String name() { return "console"; }
            public boolean has(Permission permission) { return true; }
            public UUID player() { return null; }
            public String world() { return null; }
            public double x() { return Double.NaN; }
            public double y() { return Double.NaN; }
            public double z() { return Double.NaN; }
            public float yaw() { return 0; }
            public int[] lookTarget(int reach) { return null; }
            @Override public void tell(String line) { told.add(line); }
        };
        Reply guided = run(telling, "volcano Etna start hawaiian for 6h");
        assertTrue(guided.ok(), guided.lines().toString());
        assertTrue(String.join("\n", guided.lines()).contains("Solving"), guided.lines().toString());
        for (int i = 0; i < 200_000 && told.isEmpty(); i++) host.runtime.tick(0);
        assertTrue(String.join("\n", told).contains("6.0 h (0.25 game days, 6000 ticks)"), told.toString());
        ConduitState c = v.plumbing.conduit("main");
        assertInstanceOf(GuidedFeed.class, c.feed());
        assertEquals(6 * 3600, c.guidedTargetS);
        // the time asked counts the style; the replies say the eruption wanes on after it
        assertTrue(String.join(" ", told).contains("It shows hawaiian for about 6.0 h"), told.toString());
        assertTrue(String.join(" ", told).contains("then it wanes until physics ends it"), told.toString());
        Reply extended = run(console, "volcano Etna vent main extend 2d");
        assertTrue(extended.ok(), extended.lines().toString());
        assertTrue(extended.lines().get(0).contains("now shows hawaiian for about") && extended.lines().get(0).contains("then it wanes"),
                extended.lines().toString());
        assertEquals(2 * 86400, c.guidedTargetS - c.system.eruptionElapsedS, 1e-6);
        assertTrue(Reports.conduitLine(v, c).contains("hawaiian for about"), Reports.conduitLine(v, c));
        double target = c.guidedTargetS;
        c.guidedTargetS = c.system.eruptionElapsedS;
        boolean erupting = c.system.erupting;
        assertTrue(Reports.conduitLine(v, c).contains("hawaiian time over" + (erupting ? ", waning" : "")), Reports.conduitLine(v, c));
        c.guidedTargetS = target;
        assertTrue(run(console, "volcano Etna vent main extend indefinite").ok());
        assertTrue(Double.isInfinite(c.guidedTargetS));
        assertTrue(run(console, "volcano Etna hold").lines().stream().anyMatch(l -> l.contains("duration main hawaiian indefinite")));
        assertTrue(run(console, "volcano Etna vent main set eruption.style strombolian").ok(), "a guided volcano's default style");
        assertTrue(run(console, "volcano Etna mode dynamics").ok());
        assertNull(v.plumbing.conduit("main"), "a solved feed has no physical source in dynamics mode");
        assertFalse(run(console, "volcano Etna start").ok(), "dynamics: start opens on a reservoir, and there is none");
    }

    /**
     * A height goal through the real wiring: the summit read from the surface model, then raised by
     * the runtime's ledger listener, both in block Y; a goal at the world's top limit is refused.
     */
    @Test
    void aHeightGoalReadsTheSummitTheLedgerRaises() {
        run(console, "typhon create Etna manual at 0 100 0 w");
        WorldVolcano v = host.runtime.volcano("Etna");
        assertTrue(run(console, "volcano Etna mode guided").ok());
        int maxY = host.runtime.world.maxY();
        assertFalse(run(console, "volcano Etna campaign start height:" + maxY + " hawaiian/indefinite").ok(), "no block is ever at the top limit");
        Reply start = run(console, "volcano Etna campaign start height:" + (maxY - 1) + " hawaiian/indefinite");
        assertTrue(start.ok(), start.lines().toString());
        me.alex4386.typhon.core.plumbing.Campaign c = v.plumbing.campaign();
        for (int i = 0; i < 20; i++) host.runtime.tick(1);
        // where the surface model has not seen the ground the summit is not known yet; deposits near the vent tell it: one on
        // a column the surface model keeps (one in four, the cell's middle), one on a column it does not
        for (int[] at : new int[][] {{6, 2}, {5, 0}})
            host.runtime.lava.deposits.book(at[0], at[1], 100, 1.2, 1, me.alex4386.typhon.core.platform.BlockKind.ASH,
                    me.alex4386.typhon.core.deposit.DepositGround.Source.TEPHRA, 60, 100, 0, false);
        for (int i = 0; i < 2000 && (host.runtime.lava.deposits.owedBlocks() > 0 || !(c.summitY() >= 101)); i++) {
            host.runtime.tick(1);
            host.runtime.serveAll(); // the host writes the queued blocks
        }
        assertEquals(me.alex4386.typhon.core.platform.BlockKind.ASH, host.runtime.world.kind(5, 101, 0));
        assertEquals(me.alex4386.typhon.core.platform.BlockKind.ASH, host.runtime.world.kind(6, 101, 2));
        assertEquals(101, c.summitY(), "one block of ash on the ground at Y 100: the summit is the Y of that block");
        assertEquals(c.summitY(), v.summitY("main", me.alex4386.typhon.core.plumbing.Plumbing.MAIN_VENT_BLOCKS), "the ledger and the surface model agree");
        assertEquals(me.alex4386.typhon.core.plumbing.Campaign.Status.RUNNING, c.status());
    }

    @Test
    void aCampaignIsStartedWatchedRetargetedAndCancelled() {
        run(console, "typhon create Etna manual at 0 100 0 w");
        WorldVolcano v = host.runtime.volcano("Etna");
        assertFalse(run(console, "volcano Etna campaign start height:150 hawaiian/6h").ok(), "a style is for guided mode");
        assertFalse(run(console, "volcano Etna campaign start tall").ok(), "no such goal");
        assertTrue(run(console, "volcano Etna mode guided").ok());
        assertFalse(run(console, "volcano Etna campaign start height:150").ok(), "no style named and none set on the vent");
        assertFalse(run(console, "volcano Etna campaign start none hawaiian/indefinite").ok(), "an eruption until the goal needs a goal");
        Reply start = run(console, "volcano Etna campaign start main volume:1e12 hawaiian/6h repose/1d strombolian");
        assertTrue(start.ok(), start.lines().toString());
        assertNotNull(v.plumbing.campaign());
        for (int i = 0; i < 200_000 && v.plumbing.conduit("main") == null; i++) host.runtime.tick(1);
        assertNotNull(v.plumbing.conduit("main"), "the first phase opened in a tick of the world");
        Reply status = run(console, "volcano Etna campaign");
        assertTrue(String.join("\n", status.lines()).contains("Phase 1 of 3: hawaiian/6.0h"), status.lines().toString());
        Reply retarget = run(console, "volcano Etna campaign retarget vei:2");
        assertTrue(retarget.ok(), retarget.lines().toString());
        assertTrue(retarget.lines().get(0).contains("VEI 2"), retarget.lines().toString());
        List<String> told = new ArrayList<>();
        Sender telling = new Sender() {
            public String name() { return "console"; }
            public boolean has(Permission permission) { return true; }
            public UUID player() { return null; }
            public String world() { return null; }
            public double x() { return Double.NaN; }
            public double y() { return Double.NaN; }
            public double z() { return Double.NaN; }
            public float yaw() { return 0; }
            public int[] lookTarget(int reach) { return null; }
            @Override public void tell(String line) { told.add(line); }
        };
        // a timed tick can leave a conduit step waiting for its column on a worker (41bffc03): the step ends in
        // a later tick, preview or not. Finish it first, so that the check sees only what the preview does.
        host.runtime.tick(0, Long.MAX_VALUE);
        String before = v.plumbing.toJson().toString();
        assertTrue(run(telling, "volcano Etna campaign preview").ok());
        for (int i = 0; i < 200_000 && told.isEmpty(); i++) host.runtime.tick(0);
        assertTrue(String.join("\n", told).contains("Goal an eruption of VEI 2"), told.toString());
        assertEquals(before, v.plumbing.toJson().toString(), "a preview changes nothing");
        assertTrue(run(console, "volcano Etna campaign cancel").ok());
        assertEquals(me.alex4386.typhon.core.plumbing.Campaign.Status.CANCELLED, v.plumbing.campaign().status());
        assertFalse(run(console, "volcano Etna campaign cancel").ok(), "nothing left to cancel");
    }

    @Test
    void ventsAreAddedMadeMainAndRemoved() {
        run(console, "typhon create Etna at 0 100 0 w");
        assertTrue(run(console, "volcano Etna vent add east fissure 90 at 10 100 0 w").ok());
        WorldVolcano v = host.runtime.volcano("Etna");
        assertEquals(2, v.vents().size());
        assertFalse(run(console, "volcano Etna vent add east").ok(), "the name is taken (and the console gives no position)");
        assertTrue(run(console, "volcano Etna vent east main").ok());
        assertEquals("east", v.mainVent().name());
        assertNotNull(v.vent("main"), "the old main vent stays, under its name");
        assertFalse(run(console, "volcano Etna vent east remove").ok(), "not the main vent");
        assertTrue(run(console, "volcano Etna vent main remove").ok());
        assertNull(v.vent("main"));
    }

    @Test
    void holdsIntrusionsSprintsAndDumps() throws IOException {
        run(console, "typhon create Etna dynamics at 0 100 0 w");
        WorldVolcano v = host.runtime.volcano("Etna");
        assertTrue(run(console, "volcano Etna hold dikes").ok());
        assertTrue(v.plumbing.holdDikes);
        assertTrue(run(console, "volcano Etna hold clear").ok());
        assertFalse(v.plumbing.holdDikes);
        assertTrue(run(console, "volcano Etna intrude sill 800 2e7").ok());
        assertEquals(1, v.plumbing.sills().size());
        assertTrue(run(console, "volcano Etna sprint 10").lines().get(0).contains("coarse"));
        assertFalse(v.plumbing.sprintStatus().exact(), "coarse is the default");
        assertFalse(v.plumbing.sprintStatus().through());
        assertTrue(run(console, "volcano Etna sprint status").lines().get(0).contains("of 10.0 years"));
        assertTrue(run(console, "volcano Etna sprint 10 through exact").ok());
        assertTrue(v.plumbing.sprintStatus().exact());
        assertTrue(v.plumbing.sprintStatus().through());
        assertTrue(run(console, "volcano Etna sprint 10 exact").ok());
        assertTrue(v.plumbing.sprintStatus().exact());
        assertFalse(v.plumbing.sprintStatus().through());
        assertTrue(run(console, "volcano Etna sprint cancel").ok());
        assertNull(v.plumbing.sprintStatus());
        Reply forecast = run(console, "volcano Etna forecast");
        assertTrue(forecast.ok() && forecast.lines().get(0).contains("estimate"), forecast.lines().toString());
        assertTrue(forecast.data().getAsJsonObject("forecast").get("estimate").getAsBoolean(), "the web gets the figures as data");
        assertFalse(run(console, "volcano Etna forecast nowhere").ok(), "an unknown vent");
        for (String report : new String[] {"chamber", "dikes", "conduit", "gas", "unrest"})
            assertTrue(run(console, "volcano Etna plumbing " + report).ok(), report);
        assertTrue(run(console, "typhon debug budget magma Etna").ok());
        assertTrue(run(console, "typhon debug engines w").ok());
        assertFalse(run(console, "typhon debug dump Etna ../evil").ok(), "a file name only");
        assertTrue(run(console, "volcano Etna plumbing freeze").ok());
        assertTrue(v.plumbing.sills().isEmpty());
        assertTrue(run(console, "volcano Etna rename Hekla").ok());
        assertNotNull(host.runtime.volcano("Hekla"));
        assertTrue(run(console, "volcano Hekla delete").ok());
        assertNull(host.runtime.volcano("Hekla"));
    }

    @Test
    void aSectionIsSampledInBudgetedPiecesWithTheSameRows() throws Exception {
        TestHost h = new TestHost();
        Reports.SectionJob whole = new Reports.SectionJob(h.runtime, "heat", -20, 0, 20, 5);
        assertTrue(whole.step(me.alex4386.typhon.core.job.StepBudget.unlimited()));
        Reports.SectionJob pieces = new Reports.SectionJob(h.runtime, "heat", -20, 0, 20, 5);
        int steps = 1;
        while (!pieces.step(me.alex4386.typhon.core.job.StepBudget.ofUnits(64))) steps++;
        assertTrue(steps > 3, "split over several steps: " + steps);
        assertEquals(whole.result(), pieces.result());
    }

    @Test
    void theInspectCommandsActOnThePlayersSession() {
        TestSender alex = TestSender.player(true);
        assertFalse(run(console, "typhon inspect on").ok(), "the console has no look");
        assertTrue(run(alex, "typhon inspect on").ok());
        var inspect = host.runtime.inspect;
        assertTrue(inspect.find(alex.player()).on);
        assertTrue(run(alex, "typhon inspect layer magma").ok());
        assertEquals(me.alex4386.typhon.core.inspect.InspectLayer.MAGMA, inspect.find(alex.player()).layer);
        assertTrue(run(alex, "typhon inspect layer stress").ok());
        assertEquals(me.alex4386.typhon.core.inspect.InspectLayer.STRESS, inspect.find(alex.player()).layer);
        assertTrue(run(alex, "typhon inspect layer wind").ok());
        assertEquals(me.alex4386.typhon.core.inspect.InspectLayer.WIND, inspect.find(alex.player()).layer);
        assertTrue(run(alex, "typhon inspect layer airborne_ash").ok());
        assertEquals(me.alex4386.typhon.core.inspect.InspectLayer.AIRBORNE_ASH, inspect.find(alex.player()).layer);
        assertTrue(run(alex, "typhon inspect layer ash").ok());
        assertEquals(me.alex4386.typhon.core.inspect.InspectLayer.ASH, inspect.find(alex.player()).layer);
        assertFalse(run(alex, "typhon inspect layer seismic").ok(), "a layer that does not exist is not offered");
        assertTrue(run(alex, "typhon inspect depth 23").ok());
        assertEquals(23, inspect.find(alex.player()).probeDepth);
        assertTrue(run(alex, "typhon inspect depth off").ok());
        assertEquals(0, inspect.find(alex.player()).probeDepth);
        assertFalse(run(alex, "typhon inspect depth deep").ok());
        Reply pinned = run(alex, "typhon inspect pin vent");
        assertTrue(pinned.ok(), pinned.lines().toString());
        assertEquals("vent", inspect.find(alex.player()).pins[0].label);
        assertEquals(100, inspect.find(alex.player()).pins[0].y, "the block the player looks at");
        assertTrue(run(alex, "typhon inspect pin at 5 90 5").ok(), "a position, without a label");
        assertEquals(90, inspect.find(alex.player()).pins[1].y);
        assertTrue(run(alex, "typhon inspect pin rim at 6 90 6").ok());
        assertEquals("rim", inspect.find(alex.player()).pins[2].label);
        assertTrue(run(alex, "typhon inspect pins").lines().size() >= 4);
        assertTrue(run(alex, "typhon inspect watch 30").ok());
        assertTrue(run(alex, "typhon inspect unpin 2").ok());
        assertFalse(run(alex, "typhon inspect unpin 2").ok());
        assertTrue(run(alex, "typhon inspect unpin all").ok());
        assertEquals(0, inspect.find(alex.player()).pinCount());
        assertTrue(run(alex, "typhon inspect overlay").ok());
        assertTrue(inspect.find(alex.player()).overlay);
        assertTrue(run(alex, "typhon inspect").ok(), "toggles");
        assertFalse(inspect.find(alex.player()).on);
        assertFalse(run(TestSender.player(false), "typhon inspect on").ok(), "needs typhon.inspect");
        Reply cell = run(console, "typhon debug cell at 0 50 0 w");
        assertTrue(cell.ok() && cell.data().has("temperatureC") && cell.data().has("magmaFraction") && cell.data().get("volcano") != null,
                "the reply's data has the whole sample: " + cell.data());
    }

    @Test
    void theCommandsPageIsTheTree() throws IOException {
        Path doc = Path.of("..", ".github", "docs", "commands.md");
        List<String> table = CommandsDoc.table(TyphonCommands.build(PermissionsYaml.nowhere()));
        String text = Files.isRegularFile(doc) ? Files.readString(doc) : "";
        int start = text.indexOf(CommandsDoc.START), end = text.indexOf(CommandsDoc.END);
        List<String> found = start < 0 || end < 0 ? List.of() : List.of(text.substring(start + CommandsDoc.START.length(), end).strip().split("\r?\n"));
        if (!found.equals(table)) {
            Path out = Path.of("build", "commands-table.md");
            Files.writeString(out, String.join("\n", table) + "\n");
            fail("commands.md does not list the tree as it is; the table it should hold is in " + out.toAbsolutePath());
        }
    }

    @Test
    void thePermissionsOfThePluginAreTheTrees() {
        var nodes = PermissionsYaml.nodes(tree);
        for (Node n : tree.all()) assertTrue(nodes.containsKey(n.permission().node()), n.path());
        assertEquals(Permission.Grant.EVERYONE, nodes.get("typhon.list").grant());
        assertEquals(Permission.Grant.EVERYONE, nodes.get("typhon.volcano.info").grant());
        assertEquals(Permission.Grant.OPERATOR, nodes.get("typhon").grant(), "the root grants all, so it is not everyone's");
        String yaml = PermissionsYaml.yaml(tree);
        assertTrue(yaml.contains("  typhon.volcano:\n") && yaml.contains("      typhon.volcano.start: true"), "a parent lists its children");
        List<String> everyone = new ArrayList<>();
        for (var e : nodes.entrySet()) if (e.getValue().grant() == Permission.Grant.EVERYONE) everyone.add(e.getKey());
        assertEquals(List.of("typhon.list", "typhon.near", "typhon.volcano.info"), everyone);
    }
}
