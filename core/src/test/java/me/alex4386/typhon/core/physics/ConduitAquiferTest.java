package me.alex4386.typhon.core.physics;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/**
 * Groundwater flows into a conduit by the head of the aquifer against the magma's pressure at each depth (Hvorslev's inflow,
 * {@link Aquifer}), not into an open hole: where the magma holds the water out, nothing flows in.
 */
class ConduitAquiferTest {
    static final ConduitConfig C = new ConduitConfig();
    static final double RHO_W = 1000;

    /** Ground of one conductivity, saturated from {@code tableM} under the vent down to the conduit's base, in 64 samples. */
    static Aquifer ground(double tableM, double lengthM, double k) {
        int n = 64;
        double step = (lengthM - tableM) / n;
        double[] d = new double[n], l = new double[n], kk = new double[n], h = new double[n];
        for (int i = 0; i < n; i++) {
            d[i] = tableM + (i + 0.5) * step;
            l[i] = step;
            kk[i] = k;
            h[i] = d[i] - tableM;
        }
        return new Aquifer(d, l, kk, h);
    }

    /** An open conduit takes Hvorslev's inflow, 2πL / asinh(L / 2r) K ρw Δh, with Δh the table's head over the middle. */
    @Test
    void anOpenConduitTakesHvorslevsInflow() {
        double table = 20, length = 800, r = 3, k = 2e-6;
        double wetted = length - table, a = wetted / (2 * r);
        double hvorslev = RHO_W * 2 * Math.PI * wetted / Math.log(a + Math.sqrt(1 + a * a)) * k * (wetted / 2);
        assertEquals(hvorslev, ground(table, length, k).openInflowKgPerS(r, RHO_W), 1e-9 * hvorslev);
    }

    /**
     * A conduit full of fragmented magma from its base (a basalt with 2 wt% water in a 500 m pipe): its pressure is the feed's,
     * shared out up the conduit. Under a high overpressure it is over the aquifer's at every depth and no water flows in,
     * though the open hole would take some. As the feed's pressure wanes, the water's head comes over it and flows in.
     */
    @Test
    void anOverpressuredConduitDrawsNoWaterAndAWaningOneDrawsIt() {
        ConduitInput in = new ConduitInput(500, 1, 2700, C);
        Magma m = new Magma(50, 1150, 2.0, 0.05);
        Aquifer ground = ground(10, 500, 1e-5);
        VentEnvironment env = VentEnvironment.DRY.withAquifer(ground, 0, Double.NaN);
        assertTrue(ground.openInflowKgPerS(1, RHO_W) > 0, "the open hole would take water");

        VentOutput high = Conduit.solve(in, m, 3e7, env);
        assertTrue(high.massRateKgPerS > 0, "it erupts");
        assertEquals(0, high.aquiferKgPerS, "overpressured: the magma holds the water out");
        assertEquals(0, high.wetKgPerS);
        ConduitPressure p = Conduit.pressure(in, m, 3e7, env);
        for (int i = 0; i < ground.size(); i++) {
            double water = C.atmosphericPressurePa + RHO_W * Magma.GRAVITY * ground.headM()[i];
            assertTrue(p.pressurePa(ground.depthM()[i]) >= water, "at " + ground.depthM()[i] + " m");
        }

        // the feed's pressure falls while it still erupts
        double before = 0, low = Double.NaN;
        for (double pa = 3e7; ; pa -= 1e5) {
            VentOutput o = Conduit.solve(in, m, pa, env);
            if (!(o.massRateKgPerS > 0)) break;
            assertTrue(o.aquiferKgPerS >= before, "the inflow grows as the pressure falls: " + o.aquiferKgPerS + " at " + pa + " Pa");
            before = o.aquiferKgPerS;
            low = pa;
        }
        assertTrue(before > 0, "waning, it draws water: " + before + " kg/s at " + low + " Pa");
        VentOutput waning = Conduit.solve(in, m, low, env);
        assertTrue(waning.wetKgPerS > 0, "and the water works on the magma");
    }

    /**
     * Above the fragmentation level the gas carries the clasts: the conduit's pressure grows with depth by the mixture's weight,
     * (1 − φf) ρ g, under the water's ρw g. So the water flows in only below d* = t ρw / (ρw − (1 − φf) ρ), t the table's depth:
     * as the table falls (Lorenz's cone of depression), the depth where the water meets the magma falls with it.
     */
    @Test
    void theWaterMeetsTheMagmaDeeperAsTheTableFalls() {
        double length = 3000;
        ConduitInput in = new ConduitInput(length, 1, 2700, C);
        Magma m = new Magma(50, 1150, 1.5, 0.05);
        double light = (1 - C.fragmentationPorosity) * m.density(), before = 0;
        for (double table : new double[] {2, 30, 100}) {
            Aquifer ground = ground(table, length, 1e-5);
            VentEnvironment env = VentEnvironment.DRY.withAquifer(ground, 0, Double.NaN);
            VentOutput o = Conduit.solve(in, m, 1e6, env);
            double frag = o.fragmentationDepthM, shallowest = table * RHO_W / (RHO_W - light);
            assertTrue(frag > shallowest, "the table at " + table + " m: the mixture reaches below " + shallowest + " m (" + frag + " m)");
            assertTrue(o.aquiferKgPerS > 0, "the table at " + table + " m");
            ConduitPressure p = Conduit.pressure(in, m, 1e6, env);
            Aquifer.Inflow q = ground.inflow(p, 1, C.atmosphericPressurePa, RHO_W);
            assertEquals(o.aquiferKgPerS, q.kgPerS(), 1e-9 * q.kgPerS());
            double step = (length - table) / 64;
            for (int i = 0; i < ground.size(); i++) {
                double d = ground.depthM()[i];
                if (d < shallowest - step) assertEquals(0, ground.weight(i, p, C.atmosphericPressurePa, RHO_W), "at " + d + " m");
                if (d > shallowest + step && d < frag - step) assertTrue(ground.weight(i, p, C.atmosphericPressurePa, RHO_W) > 0, "at " + d + " m");
            }
            assertTrue(q.depthM() > before, "the water meets the magma at " + q.depthM() + " m with the table at " + table + " m");
            before = q.depthM();
        }
    }
    /**
     * The drift flux (Ishii 1977): the gas moves at C0 j + V. Gas carried fast with the melt takes a share near jg / C0 j; gas
     * rising through slow melt outruns it and takes a share near jg / V. A slug in a wide conduit outruns the melt more than a
     * bubble does, so coalesced gas takes the smaller share.
     */
    @Test
    void gasThatOutrunsSlowMagmaTakesLittleOfTheConduit() {
        double rho = 2700, rt = Magma.WATER_GAS_CONSTANT * 1423, water = 0.5, pa = 5e5;
        double x = (water - Magma.waterSolubilityWt(pa)) / 100, rhoGas = pa / rt;
        double homogeneous = Conduit.porosity(x, rho, rt, pa);
        // fast: 10 m/s in turbulent flow, the slip negligible
        ConduitPressure.Gas fast = new ConduitPressure.Gas(10, 1.2, 0.34 * Math.sqrt(Magma.GRAVITY * 2), 0.02, 0);
        double jg = rho * 10 * x / rhoGas, j = 10 * (1 - x) + jg;
        double c0 = 1.2 - 0.2 * Math.sqrt(rhoGas / rho);
        assertEquals(jg / (c0 * j), ConduitPressure.voidFraction(pa, rho, water, rt, fast), 2e-3 * jg / (c0 * j));
        assertTrue(ConduitPressure.voidFraction(pa, rho, water, rt, fast) < homogeneous, "C0 > 1: under the homogeneous share");
        // slow: 1 mm/s; the bubbles rise at 2 cm/s
        ConduitPressure.Gas bubbles = new ConduitPressure.Gas(1e-3, 2, 0.34 * Math.sqrt(Magma.GRAVITY * 2), 0.02, 0);
        ConduitPressure.Gas slugs = new ConduitPressure.Gas(1e-3, 2, 0.34 * Math.sqrt(Magma.GRAVITY * 2), 0.02, 1);
        double b = ConduitPressure.voidFraction(pa, rho, water, rt, bubbles), s = ConduitPressure.voidFraction(pa, rho, water, rt, slugs);
        assertTrue(b < homogeneous / 2, "bubbles outrun slow magma: " + b + " against " + homogeneous);
        assertTrue(s < b / 10, "slugs outrun it more: " + s + " against " + b);
        // the share solves α = jg / (C0 j + (1 − α)² Vb) for bubbles alone
        double jgSlow = rho * 1e-3 * x / rhoGas, jSlow = 1e-3 * (1 - x) + jgSlow, c0Slow = 2 - Math.sqrt(rhoGas / rho);
        double lighter = 1 - rhoGas / rho;
        assertEquals(b, jgSlow / (c0Slow * jSlow + (1 - b) * (1 - b) * 0.02 * lighter), 1e-9);
        // nothing exsolved, no gas
        assertEquals(0, ConduitPressure.voidFraction(1e8, rho, water, rt, bubbles));
    }

    /** Viana et al. 2003 at large Eötvös number: Dumitrescu's 0.34 in fluid liquid, falling as Nf in very viscous liquid. */
    @Test
    void aSlugRisesAtTheInviscidFroudeNumberInFluidMagmaAndSlowerInViscousMagma() {
        assertEquals(0.34, Conduit.slugFroude(1e7), 1e-4);
        double at300 = Conduit.slugFroude(300);
        assertTrue(at300 > 0.32 && at300 < 0.34, "about saturated at Nf 300 (Abubakar & Matar 2021): " + at300);
        // viscous limit: 0.34 (Nf / 31.08)^1.0295
        assertEquals(0.34 * Math.pow(0.1 / 31.08, 1.0295), Conduit.slugFroude(0.1), 1e-3 * Conduit.slugFroude(0.1));
    }

    /**
     * The groundwater mixes with the magma at the magma's own pressure where it flows in, not at the rock's: no more than the
     * water's own head there, since it flows in only where its pressure is over the magma's.
     */
    /**
     * The magma's level from the head balance: a feed whose head is under the vent holds a static column, (P_feed − P_vent) /
     * ρ g high. Over its top the conduit is open: the water there flows in against the vent's pressure alone, as into an open
     * hole, and meets the magma at its level. A flowing conduit's column reaches the vent.
     */
    @Test
    void overTheMagmasLevelTheWaterFlowsInAsIntoAnOpenHoleAndMeetsTheMagmaThere() {
        double length = 1000, r = 2;
        Magma m = new Magma(50, 1150, 0.5, 0.05);
        double crust = m.density() - 100;
        ConduitInput in = new ConduitInput(length, r, crust, C);
        Aquifer ground = ground(10, length, 1e-5);
        VentEnvironment env = VentEnvironment.DRY.withAquifer(ground, 0, Double.NaN);
        double ambient = C.atmosphericPressurePa;

        // at the lithostatic feed the denser magma stands under the vent: L (1 − ρc / ρ)
        ConduitPressure p = Conduit.pressure(in, m, 0, env);
        double level = length * (1 - crust / m.density());
        assertEquals(level, p.levelM(), 1e-9 * level);
        assertEquals(0, Conduit.solve(in, m, 0, env).massRateKgPerS, "it does not flow");
        int over = 0;
        for (int i = 0; i < ground.size(); i++) {
            double d = ground.depthM()[i];
            if (d >= level) continue;
            over++;
            assertEquals(ground.weight(i, null, ambient, RHO_W), ground.weight(i, p, ambient, RHO_W), "over the level, at " + d + " m: an open hole");
            assertEquals(p.levelM(), p.meetsAtM(d), "its water meets the magma at the level");
        }
        assertTrue(over > 0, "the level lies under some of the aquifer");
        Aquifer.Inflow q = ground.inflow(p, r, ambient, RHO_W);
        assertTrue(q.kgPerS() > 0);
        assertTrue(q.depthM() >= p.levelM(), "the water meets the magma at or under its level: " + q.depthM() + " m against " + level + " m");

        // the feed's head falls: the level falls with it, and more of the aquifer lies over it
        ConduitPressure lower = Conduit.pressure(in, m, -m.density() * Magma.GRAVITY * 100, env);
        assertEquals(p.levelM() + 100, lower.levelM(), 1e-6);
        assertTrue(ground.inflow(lower, r, ambient, RHO_W).kgPerS() > q.kgPerS(), "a lower level takes more water");

        // overpressured, it flows: the column reaches the vent
        ConduitPressure flowing = Conduit.pressure(in, m, 1e7, env);
        assertTrue(Conduit.solve(in, m, 1e7, env).massRateKgPerS > 0);
        assertEquals(0, flowing.levelM());
    }

    @Test
    void theGroundwaterMixesAtTheMagmasPressureWhereItEnters() {
        double length = 3000;
        ConduitInput in = new ConduitInput(length, 1, 2700, C);
        Magma m = new Magma(50, 1150, 1.5, 0.05);
        Aquifer ground = ground(30, length, 1e-5);
        VentEnvironment env = VentEnvironment.DRY.withAquifer(ground, 0, Double.NaN);
        ConduitPressure p = Conduit.pressure(in, m, 1e6, env);
        Aquifer.Inflow q = ground.inflow(p, 1, C.atmosphericPressurePa, RHO_W);
        assertTrue(q.kgPerS() > 0, "it takes water");
        VentEnvironment at = env.withAquiferDepth(q.depthM());
        double ambient = C.atmosphericPressurePa;
        MagmaWater.Conditions w = Conduit.waterConditions(in, m, at, ambient, 0, q.kgPerS(), ambient, p);
        assertEquals(p.pressurePa(q.depthM()), w.pressurePa(), 1e-9 * w.pressurePa());
        double rock = ambient + 2700 * Magma.GRAVITY * q.depthM();
        assertTrue(w.pressurePa() < rock, "under the rock's weight: " + w.pressurePa() + " against " + rock);
    }

    /**
     * A hole under the water table floods (products maar-confinement): water stands over the magma up to the table, and the
     * column's top carries it. The level h is where ρ (L − h) + ρw (h − t) = ρc L at the lithostatic feed: deeper than under an
     * open, dry hole. The water in the hole is at the table's head, so the ground gives none over the level, and the coherent
     * magma under it holds the rest out. What meets the magma at the level is confined at ρw g (h − t).
     */
    @Test
    void aHoleUnderTheTableFloodsAndItsWaterConfinesTheMixAtTheLevel() {
        double length = 1000, r = 2, table = 20;
        Magma m = new Magma(50, 1150, 0.5, 0.05);
        double rho = m.density(), crust = rho - 100, g = Magma.GRAVITY;
        ConduitInput in = new ConduitInput(length, r, crust, C);
        Aquifer ground = ground(table, length, 1e-5);
        VentEnvironment open = VentEnvironment.DRY.withAquifer(ground, 0, Double.NaN);
        VentEnvironment flooded = open.withHole(ConduitHole.flooded(table, RHO_W));
        double ambient = C.atmosphericPressurePa;

        ConduitPressure dry = Conduit.pressure(in, m, 0, open), p = Conduit.pressure(in, m, 0, flooded);
        double level = ((rho - crust) * length - RHO_W * table) / (rho - RHO_W);
        assertEquals(level, p.levelM(), 1e-9 * level);
        assertTrue(p.levelM() > dry.levelM(), "the water's weight holds the column lower: " + p.levelM() + " m against " + dry.levelM() + " m");
        assertEquals(0, Conduit.solve(in, m, 0, flooded).massRateKgPerS, "it does not flow");

        // over the level the hole's water is at the table's head: the ground gives none there
        for (int i = 0; i < ground.size(); i++) {
            double d = ground.depthM()[i];
            if (d >= level) continue;
            double water = ambient + RHO_W * g * ground.headM()[i];
            assertEquals(water, p.pressurePa(d), 1e-9 * water, "at " + d + " m");
        }
        assertTrue(ground.inflow(p, r, ambient, RHO_W).kgPerS() < 1e-6 * ground.inflow(dry, r, ambient, RHO_W).kgPerS(),
                "the flooded hole takes no water from the ground over its level, the open one does");

        // what meets the magma at its level is confined by the water over it
        double confined = ambient + RHO_W * g * (level - table);
        assertEquals(confined, p.confinementPa(p.levelM()), 1e-9 * confined);
        VentEnvironment at = flooded.withAquiferDepth(p.levelM());
        MagmaWater.Conditions w = Conduit.waterConditions(in, m, at, ambient, 0, 1, ambient, p);
        assertEquals(confined, w.pressurePa(), 1e-9 * confined);
        MagmaWater.Conditions none = Conduit.waterConditions(in, m, open.withAquiferDepth(dry.levelM()), ambient, 0, 1, ambient, dry);
        assertEquals(ambient, none.pressurePa(), 1e-9 * ambient, "an open, dry hole: at the vent's pressure");

        // overpressured, it flows: the column reaches the vent and nothing stands over it
        assertEquals(0, Conduit.pressure(in, m, 1e7, flooded).levelM());
    }

    /**
     * Diatreme fill (products maar-confinement): debris over the level stands on the column by its weight, dry over the table
     * and saturated under it; the water floods the open hole under the debris. The level is where the feed's head takes that
     * load, and what meets the magma there is confined by all of it. The fill's pores are at the table's head: no inflow over
     * the level.
     */
    @Test
    void debrisFillingTheHoleConfinesTheMixByItsWeight() {
        double length = 1000, r = 2, table = 20, fill = 30, dryDensity = 2000, porosity = 0.22;
        Magma m = new Magma(50, 1150, 0.5, 0.05);
        double rho = m.density(), crust = rho - 100, g = Magma.GRAVITY;
        ConduitInput in = new ConduitInput(length, r, crust, C);
        Aquifer ground = ground(table, length, 1e-5);
        ConduitHole hole = new ConduitHole(table, 0, fill, dryDensity, porosity, RHO_W);
        VentEnvironment env = VentEnvironment.DRY.withAquifer(ground, 0, Double.NaN).withHole(hole);
        double ambient = C.atmosphericPressurePa;

        // by hand: the debris dry to the table, saturated under it, then water to the level
        double debris = dryDensity * g * table + (dryDensity + porosity * RHO_W) * g * (fill - table);
        assertEquals(debris, hole.loadPa(fill), 1e-9 * debris);
        ConduitPressure p = Conduit.pressure(in, m, 0, env);
        double h = p.levelM();
        assertTrue(h > fill, "the level lies under the debris: " + h + " m");
        double load = debris + RHO_W * g * (h - fill);
        assertEquals(load, hole.loadPa(h), 1e-9 * load);
        double feed = ambient + crust * g * length;
        assertEquals(feed - rho * g * (length - h), ambient + load, 1e-9 * feed, "the feed's head takes the load over the level");
        assertTrue(h > Conduit.pressure(in, m, 0, VentEnvironment.DRY.withAquifer(ground, 0, Double.NaN).withHole(ConduitHole.flooded(table, RHO_W))).levelM(),
                "the debris is heavier than the water it replaces");

        assertEquals(ambient + load, p.confinementPa(h), 1e-9 * feed);
        assertTrue(ground.inflow(p, r, ambient, RHO_W).kgPerS() < 1e-6, "the fill's pores are at the table's head");

        // debris over the vent confines water meeting a flowing conduit's magma there
        ConduitHole over = new ConduitHole(table, -5, fill, dryDensity, porosity, RHO_W);
        ConduitPressure flowing = Conduit.pressure(in, m, 1e7, VentEnvironment.DRY.withHole(over));
        assertEquals(0, flowing.levelM());
        assertEquals(ambient + dryDensity * g * 5, flowing.confinementPa(0), 1e-9 * ambient);
        assertEquals(ambient, flowing.pressurePa(0), 1e-9 * ambient);
    }

    /**
     * The wet-fill state (products wet-fill): flow runs through a flooded hole whose magma stands under the table. The water the
     * ground lets into the hole over the level, drawn to the vent's pressure, breaks up W / R* of magma there, R* the peak ratio
     * at the water's confinement over the level: that is what flows, all of it broken up and carried up the hole. The same hole
     * at rest takes no water and nothing flows. A deeper level takes more water and lets more magma through; a column whose top
     * stands over the table, in the dry part of the hole, lets none.
     */
    @Test
    void magmaRisingIntoTheFloodedHoleIsBrokenUpByTheWaterThere() {
        double length = 1000, r = 2, table = 20;
        Magma m = new Magma(50, 1150, 0.5, 0.05);
        double rho = m.density(), crust = rho - 100, g = Magma.GRAVITY, ambient = C.atmosphericPressurePa;
        ConduitInput in = new ConduitInput(length, r, crust, C);
        Aquifer ground = ground(table, length, 1e-5);
        VentEnvironment rest = VentEnvironment.DRY.withAquifer(ground, 0, Double.NaN).withHole(ConduitHole.flooded(table, RHO_W));
        VentEnvironment drawn = rest.withHole(ConduitHole.flooded(table, RHO_W).withDrawn(true));

        assertEquals(0, Conduit.solve(in, m, 0, rest).massRateKgPerS, "at rest it does not flow");
        VentOutput o = Conduit.solve(in, m, 0, drawn);
        ConduitPressure p = Conduit.pressure(in, m, 0, drawn);
        double level = ((rho - crust) * length - RHO_W * table) / (rho - RHO_W);
        assertEquals(level, p.levelM(), 1e-9 * level, "the level is the head balance's");

        // the water: what the ground lets in over the level into a hole at the vent's pressure, meeting the magma at the level
        assertTrue(o.aquiferKgPerS > 0, "the drawn hole takes water from the ground");
        for (int i = 0; i < ground.size(); i++) {
            if (ground.depthM()[i] < level) assertEquals(ground.weight(i, null, ambient, RHO_W), ground.weight(i, p, ambient, RHO_W), "an open hole over the level");
            else assertEquals(0, ground.weight(i, p, ambient, RHO_W), "the magma holds it out under the level");
        }
        assertEquals(ground.inflow(p, r, ambient, RHO_W).kgPerS(), o.aquiferKgPerS, 1e-9 * o.aquiferKgPerS);
        assertEquals(level, ground.inflow(p, r, ambient, RHO_W).depthM(), 1e-9 * level, "it meets the magma at the level");

        // confined by the water standing over the level; the magma it breaks up is W / R* there
        double confined = ambient + RHO_W * g * (level - table);
        MagmaWater.Conditions at = new MagmaWater.Conditions(m.temperatureK(), C.clastHeatCapacityJPerKgK, Conduit.waterConditions(in, m,
                drawn.withAquiferDepth(level), ambient, 0, 1, ambient, p).waterK(), confined, ambient).quantised();
        MagmaWater.Peak peak = MagmaWater.peak(at);
        assertTrue(peak.conversion() > 0, "the water does work at " + confined + " Pa");
        assertEquals(o.aquiferKgPerS / peak.ratio(), o.massRateKgPerS, 1e-9 * o.massRateKgPerS);
        assertEquals(o.massRateKgPerS, o.wetKgPerS, 1e-9 * o.wetKgPerS, "all of it broken up by the water");
        assertEquals(o.massRateKgPerS, o.columnKgPerS, 1e-9 * o.columnKgPerS, "and carried up the hole");
        assertEquals(0, o.lavaKgPerS);
        assertEquals(0, o.bombKgPerS);
        assertEquals(peak.mix().pressurePa(), o.steamPressurePa, 1e-9 * o.steamPressurePa);
        assertEquals(level, o.fragmentationDepthM, 1e-9 * level);
        assertTrue(o.wetWorkW > 0);
        assertEquals(o.massRateKgPerS / rho, o.drainM3PerS, 1e-12);
        assertEquals(o.drainM3PerS, Conduit.drain(in, m, 0, drawn).drainM3PerS, 1e-12, "the drain is the same");

        // a lower feed: a deeper level, more water, more magma through
        double lower = -(rho - RHO_W) * g * 100;
        VentOutput deeper = Conduit.solve(in, m, lower, drawn);
        assertEquals(level + 100, Conduit.pressure(in, m, lower, drawn).levelM(), 1e-6);
        assertTrue(deeper.aquiferKgPerS > o.aquiferKgPerS && deeper.massRateKgPerS > o.massRateKgPerS,
                "deeper: " + deeper.massRateKgPerS + " kg/s against " + o.massRateKgPerS);

        // the column's top over the table stands in the dry part of the hole: nothing meets it
        double over = Conduit.standingOverpressurePa(in, m, drawn, table / 2);
        assertEquals(table / 2, Conduit.pressure(in, m, over, drawn).levelM(), 1e-6);
        assertEquals(0, Conduit.solve(in, m, over, drawn).massRateKgPerS, "a dry top: nothing flows");
        assertEquals(table, Conduit.wetTopM(in, drawn));
        assertTrue(Double.isNaN(Conduit.wetTopM(in, rest)), "at rest the hole has no wet-fill state");
    }
}
