package me.alex4386.typhon.core.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositGround.Source;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Palette;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.lava.LavaWorld;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.testing.TerrainWorld;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.Map;

/** The v0 rock picks as a reward option (P27c): off, nothing changes; on, only the written block does, by the v0 shares. */
class RockPicksTest {
    static final int N = 100_000;

    /** How often each kind comes out of {@code n} blocks of a kind, silica and source. */
    static Map<BlockKind, Integer> count(BlockKind kind, double silica, Source source, int n, long seed) {
        Map<BlockKind, Integer> out = new EnumMap<>(BlockKind.class);
        for (int i = 0; i < n; i++) out.merge(RockPicks.pick(kind, silica, source, i % 317, 60 + i / 100_000, i / 317, seed), 1, Integer::sum);
        return out;
    }

    /** Within four standard deviations of the binomial count for share p. */
    static void near(double p, Map<BlockKind, Integer> got, BlockKind kind, int n, String what) {
        double mean = p * n, sd = Math.sqrt(n * p * (1 - p));
        int c = got.getOrDefault(kind, 0);
        assertTrue(Math.abs(c - mean) <= 4 * sd + 1, what + ": " + c + " " + kind + " of " + n + ", expected " + mean);
    }

    @Test
    void sharesBySilicaClassAreTheV0Ones() {
        Map<BlockKind, Integer> c = count(BlockKind.SCORIA, 72, Source.BALLISTIC, N, RockPicks.SEED);
        near(RockPicks.BOMB_SILICIC_AMETHYST, c, BlockKind.AMETHYST, N, "silicic bombs");
        near(RockPicks.BOMB_SILICIC_QUARTZ_ORE, c, BlockKind.QUARTZ_ORE, N, "silicic bombs");
        near(RockPicks.BOMB_SILICIC_QUARTZ, c, BlockKind.QUARTZ, N, "silicic bombs");
        assertEquals(4, c.size(), "scoria and three picks: " + c);
        // basaltic bombs: a share of 1e-4, so ten times the blocks
        c = count(BlockKind.RED_SCORIA, 50, Source.BALLISTIC, 10 * N, RockPicks.SEED);
        near(RockPicks.BOMB_BASALTIC_QUARTZ_ORE, c, BlockKind.QUARTZ_ORE, 10 * N, "basaltic bombs");
        assertEquals(2, c.size(), "red scoria and nether quartz ore: " + c);
        assertEquals(Map.of(BlockKind.SCORIA, N), count(BlockKind.SCORIA, 62, Source.BALLISTIC, N, RockPicks.SEED), "intermediate bombs: none");

        c = count(BlockKind.OBSIDIAN, 72, Source.LAVA, N, RockPicks.SEED);
        near(RockPicks.LAVA_CRYING_OBSIDIAN, c, BlockKind.CRYING_OBSIDIAN, N, "obsidian");
        c = count(BlockKind.DACITE, 67, Source.LAVA, N, RockPicks.SEED);
        near(RockPicks.LAVA_DACITIC_QUARTZ, c, BlockKind.QUARTZ, N, "dacitic lava");
        assertEquals(2, c.size(), c.toString());
        c = count(BlockKind.RHYOLITE, 72, Source.LAVA, N, RockPicks.SEED);
        near(RockPicks.LAVA_RHYOLITIC_QUARTZ, c, BlockKind.QUARTZ, N, "rhyolitic lava");
        assertEquals(2, c.size(), c.toString());
        c = count(BlockKind.RHYOLITE, 77.5, Source.LAVA, N, RockPicks.SEED);
        near(RockPicks.LAVA_HIGH_SILICA_AMETHYST, c, BlockKind.AMETHYST, N, "high-silica lava");
        near(RockPicks.LAVA_RHYOLITIC_QUARTZ, c, BlockKind.QUARTZ, N, "high-silica lava");
        assertEquals(Map.of(BlockKind.ANDESITE, N), count(BlockKind.ANDESITE, 60, Source.LAVA, N, RockPicks.SEED), "andesitic lava: none");
        assertEquals(Map.of(BlockKind.BASALT, N), count(BlockKind.BASALT, 50, Source.LAVA, N, RockPicks.SEED), "basaltic lava: none");
    }

    @Test
    void onlyJuvenileBombsAndLavaRockArePicked() {
        for (Source s : new Source[] {Source.TEPHRA, Source.PDC, Source.AVALANCHE})
            assertEquals(Map.of(BlockKind.RHYOLITE, N), count(BlockKind.RHYOLITE, 75, s, N, RockPicks.SEED), s.toString());
        // a steam blast's lithic blocks and bombs quenched in water are no juvenile bombs in air
        for (BlockKind k : new BlockKind[] {BlockKind.ROCK, BlockKind.HYALOCLASTITE, BlockKind.DEBRIS, BlockKind.PUMICE})
            assertEquals(Map.of(k, N), count(k, 75, Source.BALLISTIC, N, RockPicks.SEED), k.toString());
        assertEquals(Map.of(BlockKind.HYALOCLASTITE, N), count(BlockKind.HYALOCLASTITE, 75, Source.LAVA, N, RockPicks.SEED));
    }

    @Test
    void picksAreDeterministicPerSeed() {
        Map<BlockKind, Integer> a = count(BlockKind.SCORIA, 72, Source.BALLISTIC, N, 7), b = count(BlockKind.SCORIA, 72, Source.BALLISTIC, N, 7);
        assertEquals(a, b);
        int same = 0, picked = 0;
        for (int i = 0; i < N; i++) {
            BlockKind p = RockPicks.pick(BlockKind.SCORIA, 72, Source.BALLISTIC, i, 64, -i, 7);
            BlockKind q = RockPicks.pick(BlockKind.SCORIA, 72, Source.BALLISTIC, i, 64, -i, 8);
            if (p != BlockKind.SCORIA) picked++;
            if (p != BlockKind.SCORIA && p == q) same++;
        }
        assertTrue(same < picked / 2, "another seed picks other blocks: " + same + " of " + picked);
    }

    @Test
    void picksAreVanillaBlocksThatReadBackAsThemselvesAndMeltAsTheirRock() {
        BlockKind[][] standsIn = {{BlockKind.AMETHYST, BlockKind.RHYOLITE}, {BlockKind.QUARTZ, BlockKind.RHYOLITE},
                {BlockKind.QUARTZ_ORE, BlockKind.RHYOLITE}, {BlockKind.CRYING_OBSIDIAN, BlockKind.OBSIDIAN}};
        for (BlockKind[] p : standsIn) {
            String id = Palette.placed(p[0]);
            assertTrue(id.startsWith("minecraft:"), id);
            assertEquals(null, Palette.modPlaced(p[0]), "no mod block: " + p[0]);
            assertEquals(p[0], Palette.natural(id), "reads back as itself");
            assertTrue(HostWorld.ground(p[0]) && DepositLedger.solid(p[0]) && !RockTable.isVoid(p[0]));
            assertEquals(RockTable.density(p[1]), RockTable.density(p[0]));
            assertEquals(RockTable.conductivity(p[1]), RockTable.conductivity(p[0]));
            assertEquals(RockTable.specificHeat(p[1]), RockTable.specificHeat(p[0]));
            assertEquals(RockTable.silicaWt(p[1], 60, 60), RockTable.silicaWt(p[0], 60, 60), "melts as " + p[1]);
        }
    }

    // ---- the hooks ----

    /** A ledger over a flat test world with its writer, the picks on or off. */
    static final class LedgerRig implements DepositLedger.Context {
        final TestWorld world = new TestWorld();
        final DepositLedger ledger;
        final BlockWriter writer = new BlockWriter();
        final boolean picks;

        LedgerRig(boolean picks) {
            this.picks = picks;
            world.ground(-40, -40, 40, 40, 0, 47);
            ledger = new DepositLedger(new WorldReads(world), null, this);
            ledger.writer = writer;
            writer.receipt(BlockWriter.DEPOSIT, ledger::receipt);
        }

        void drainAll() {
            for (int t = 0; t < 200 && ledger.owedBlocks() > 0; t++) {
                writer.newTick(5000);
                ledger.drain(StepBudget.unlimited());
                writer.flushAll(world);
            }
            assertEquals(0, ledger.owedBlocks());
        }

        @Override
        public double clockS() {
            return 0;
        }

        @Override
        public double ambientC(int x, int z) {
            return 15;
        }

        @Override
        public double diffusivity() {
            return 1e-6;
        }

        @Override
        public boolean rockPicks() {
            return picks;
        }
    }

    /** Silicic bombs on one half, silicic ash on the other, three blocks deep; drained. */
    static LedgerRig bombs(boolean picks) {
        LedgerRig rig = new LedgerRig(picks);
        for (int x = -40; x <= 40; x++)
            for (int z = -40; z <= 40; z++) {
                boolean bomb = x < 0;
                rig.ledger.book(x, z, 47, 3, 1, bomb ? BlockKind.SCORIA : BlockKind.ASH, bomb ? Source.BALLISTIC : Source.TEPHRA, 72, 20, 0, false);
            }
        rig.drainAll();
        return rig;
    }

    @Test
    void bombBlocksArePickedAndTheLedgerKeepsItsLayers() {
        LedgerRig off = bombs(false), on = bombs(true);
        int picked = 0, bombBlocks = 0;
        for (int x = -40; x <= 40; x++)
            for (int z = -40; z <= 40; z++) {
                var a = off.ledger.stored(x, 50, z);
                var b = on.ledger.stored(x, 50, z);
                assertEquals(a.topY, b.topY);
                assertEquals(a.layers(), b.layers());
                for (int i = 0; i < a.layers(); i++) assertEquals(a.kind(i), b.kind(i), "the layer keeps its kind");
                for (int y = 48; y <= 50; y++) {
                    BlockKind k = off.world.kind(x, y, z), p = on.world.kind(x, y, z);
                    assertEquals(x < 0 ? BlockKind.SCORIA : BlockKind.ASH, k);
                    if (x < 0) bombBlocks++;
                    if (k == p) continue;
                    assertTrue(x < 0, "only bombs are picked");
                    assertEquals(RockPicks.pick(k, 72, Source.BALLISTIC, x, y, z, RockPicks.SEED), p, "the hash's pick");
                    picked++;
                }
            }
        double share = RockPicks.BOMB_SILICIC_AMETHYST + RockPicks.BOMB_SILICIC_QUARTZ_ORE + RockPicks.BOMB_SILICIC_QUARTZ;
        assertTrue(Math.abs(picked - share * bombBlocks) < 4 * Math.sqrt(bombBlocks * share), picked + " of " + bombBlocks);
    }

    static final Magma RHYOLITE = new Magma(74, 850, 0.1, 0);
    static final GeoScale SCALE = new GeoScale(1, 40, 63, 1);
    static final int R = 40, Y0 = 80, Y1 = 140;

    /**
     * A rhyolite dome at a metre a block: a vent erupting 5 m³/s for half an hour on a slope, then frozen at once. Returns the field's and the
     * ledger's state, and fills the blocks.
     */
    static long[] dome(boolean picks, BlockKind[] blocks) {
        TerrainWorld world = new TerrainWorld((x, z) -> 100 - Math.floorDiv(x, 3));
        SettingsLayer settings = new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE);
        settings.set(Settings.REWARD_ROCK_PICKS, picks ? 1 : 0);
        LavaConfig config = new LavaConfig();
        config.maxCellUpdatesPerStep = config.maxBlocksPerStep = Integer.MAX_VALUE;
        LavaField field = new LavaWorld(new WorldReads(world)).field(1, "main", config, SCALE, settings, 0, 0);
        field.source(0, 0, 5, RHYOLITE);
        for (int t = 0; t < 1800; t += 10) {
            field.lava.advance(world, 10);
            field.step(world, 10);
        }
        long before = field.stateHash();
        field.freezeAll(world);
        int n = 0;
        for (int x = -R; x < R; x++)
            for (int z = -R; z < R; z++)
                for (int y = Y0; y <= Y1; y++) blocks[n++] = world.kind(x, y, z);
        return new long[] {before, field.stateHash(), Double.doubleToLongBits(field.lava.deposits.bookedM)};
    }

    @Test
    void lavaRockIsPickedAndTheFlowRunsAsWithout() {
        int size = 2 * R * 2 * R * (Y1 - Y0 + 1);
        BlockKind[] off = new BlockKind[size], on = new BlockKind[size];
        long[] a = dome(false, off), b = dome(true, on);
        assertEquals(a[0], b[0], "the same lava, bit for bit");
        assertEquals(a[1], b[1], "the same lava once frozen");
        assertEquals(a[2], b[2], "the same deposit");
        Map<BlockKind, Integer> offKinds = new EnumMap<>(BlockKind.class), onKinds = new EnumMap<>(BlockKind.class);
        int n = 0, rock = 0, picked = 0;
        for (int x = -R; x < R; x++)
            for (int z = -R; z < R; z++)
                for (int y = Y0; y <= Y1; y++, n++) {
                    offKinds.merge(off[n], 1, Integer::sum);
                    onKinds.merge(on[n], 1, Integer::sum);
                    // every block is what it is with the picks off, or the hash's pick of that block (a floor block the lava
                    // turned to lava rock is not picked: it is mostly the ground under the lava)
                    if (off[n] == BlockKind.RHYOLITE || off[n] == BlockKind.OBSIDIAN) rock++;
                    if (on[n] == off[n]) continue;
                    assertEquals(RockPicks.pick(off[n], RHYOLITE.silicaWt(), Source.LAVA, x, y, z, RockPicks.SEED), on[n], x + "," + y + "," + z);
                    picked++;
                }
        System.out.println("rock picks off " + offKinds + ", on " + onKinds);
        assertTrue(picked > 0 && rock > 0, "lava rock was written, and some picked: " + picked + " of " + rock);
        for (BlockKind k : new BlockKind[] {BlockKind.AMETHYST, BlockKind.QUARTZ, BlockKind.CRYING_OBSIDIAN, BlockKind.QUARTZ_ORE})
            assertEquals(0, offKinds.getOrDefault(k, 0), "off: no " + k);
    }
}
