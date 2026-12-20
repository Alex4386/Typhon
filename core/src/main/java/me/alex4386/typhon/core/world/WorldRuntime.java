package me.alex4386.typhon.core.world;

import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.engine.Diagnostics;
import me.alex4386.typhon.core.engine.EngineSet;
import me.alex4386.typhon.core.job.JobHandle;
import me.alex4386.typhon.core.job.JobScheduler;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.engine.WorldService;
import me.alex4386.typhon.core.express.BlockExpression;
import me.alex4386.typhon.core.field.Domains;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.field.Fields;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.gas.GasField;
import me.alex4386.typhon.core.geo.Geothermal;
import me.alex4386.typhon.core.heat.HeatField;
import me.alex4386.typhon.core.inspect.Inspector;
import me.alex4386.typhon.core.lava.LavaEngine;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.lava.LavaWorld;
import me.alex4386.typhon.core.palette.PaletteCells;
import me.alex4386.typhon.core.palette.PaletteWorld;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.plumbing.PlumbingWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.Clock;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.UnresolvedSettingException;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.store.SaveReport;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.store.VolcanoFiles;
import me.alex4386.typhon.core.store.VolcanoRecord;
import me.alex4386.typhon.core.store.WorldStore;
import me.alex4386.typhon.core.water.CaveObserver;
import me.alex4386.typhon.core.water.Groundwater;

import java.io.IOException;
import java.lang.System.Logger.Level;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Everything Typhon runs in one world (dimension), wired the same way on every host: the world's
 * settings layer, its physical clock, its cached reads, its store, its lava, its subsurface engines
 * and its volcanoes.
 *
 * <p>The host opens one per loaded world, tells it what happens to the world ({@link #blockChanged},
 * {@link #chunkLoaded} and {@link #chunkUnloaded}, or {@link #sectionLoaded} and
 * {@link #sectionUnloaded} where sections load one by one), calls {@link #tick} once per server tick,
 * {@link #save} whenever the host saves that world and {@link #close} when the world unloads or the
 * server stops. Used from one thread at a time: a host with several world threads (Folia) guards each
 * runtime with one lock.
 *
 * <p>{@link #tick} is the simulation and never touches the world, so it may run on a thread that owns
 * no chunk. What the engines want from the world is queued in {@link #service} and performed by
 * {@link #serve} on a thread that owns the chunk ({@link #serveAll} where one thread owns them all).
 * Listeners on other threads read {@link #view()} without the lock.
 */
public final class WorldRuntime implements AutoCloseable {
    /** Regions nobody asked for in this long are dropped from memory by a save. */
    private static final long IDLE_NANOS = 5 * 60 * 1_000_000_000L;

    /** The host's world as the engines see it: read back exact where Typhon placed a stand-in ({@link #cells}). */
    public final HostWorld world;
    /** Where Typhon placed a vanilla block that does not say what it is: the store {@code palette.cells}. */
    public final PaletteCells cells;
    /** The world layer. */
    public final SettingsLayer settings;
    public final WorldReads reads;
    /** Null for a world without a save directory: everything lives in memory. */
    public final WorldStore store;
    public final LavaWorld lava;
    /** The subsurface engines in their order, each with its share of the world's time slice. */
    public final EngineSet engines = new EngineSet();
    /** Where the ground ends under chunks nobody has loaded, and the climate. */
    public final SurfaceModel surface;
    /** The geometries field sections are in. */
    public final Domains domains = new Domains();
    public final WorldService service;
    /** The one writer of blocks: every engine queues here, and a tick's writes are shared out between the classes. */
    public final BlockWriter writes = new BlockWriter();
    /** Writes the magma into the world's blocks and takes back what is done to them. */
    public final BlockExpression express;
    public final HeatField heat;
    /** The water table: simulated only, no water block is ever written for it. */
    public final Groundwater water;
    /** Reads flooded caves and lava pockets out of the loaded sections near the fields. */
    public final CaveObserver caves;
    public final GasField gas;
    /** The geothermal features: what warm, wet and gassy ground is, and what of it stands in the world. */
    public final Geothermal geo;
    /** Vegetation succession on the ground the ledger killed (products plan P25). */
    public final me.alex4386.typhon.core.succession.SuccessionWorld succession;
    /** The magma: resolved cells, reservoirs, deformation, and the plumbing of each volcano. */
    public final PlumbingWorld plumbing;
    /** What eruptions throw, fall and flow, and the deposit ledger they book into ({@code lava.deposits}). */
    public final me.alex4386.typhon.core.products.ProductsEngine products;
    /** The one terrain model: heights, slopes, flow directions, contributing areas and basins that flowing products read. */
    public final me.alex4386.typhon.core.terrain.Terrain terrain;
    /** The air: wind, temperature, pressure, rain and thunder that products read; another mod's input registers here. */
    public final me.alex4386.typhon.core.atmos.Atmosphere atmosphere;
    public final Fields fields;
    /** The inspect tool: sessions, pins and what each inspecting player is shown. */
    public final Inspector inspect;
    /** What each player is sent over the visual channel, and the inspect view of players without the mod. */
    public final me.alex4386.typhon.core.visual.VisualFeed feed;
    /** Virtual display entities and what each player without the mod is sent of them. */
    public final me.alex4386.typhon.core.display.Displays displays;
    /** The bombs' display tier: drawn bombs as displays and launch records (products P4). */
    public final me.alex4386.typhon.core.products.BombDisplay bombDisplay;
    /** Lava fountains as glowing displays for players without the mod, a fissure's per segment (products P10d). */
    public final me.alex4386.typhon.core.products.FountainDisplay fountainDisplay;
    /** Density currents for players without the mod and the mod's {@code PDC} messages (products P13d). */
    public final me.alex4386.typhon.core.products.pdc.PdcDisplay pdcDisplay;
    /** Flowing lahars as mud displays, for every player (products P26f). */
    public final me.alex4386.typhon.core.products.lahar.LaharDisplay laharDisplay;
    /**
     * Products events (products P26f, P22e): {@code Lahars.Started}, {@code Jokulhlaups.Flood} and {@code FlankFailure}, for
     * the hosts to announce or log ({@link #drainProductEvents}).
     */
    private final java.util.ArrayDeque<Object> productEvents = new java.util.ArrayDeque<>();
    /** Pumice rafts as displays, and the blocks players stand on over them (products P15d). */
    public final me.alex4386.typhon.core.products.RaftDisplay raftDisplay;
    /** Discoloured water over submarine fountains (products P15d). */
    public final me.alex4386.typhon.core.products.DiscolouredWater discolouredWater = new me.alex4386.typhon.core.products.DiscolouredWater();
    /** What bombs hit besides the ground: the hosts report players' blocks and players here (products plan P5). */
    public final me.alex4386.typhon.core.products.BombTargets bombTargets = new me.alex4386.typhon.core.products.BombTargets();
    /** The glass players placed, as hosts report it (products P13c): what the density currents break. */
    public final me.alex4386.typhon.core.products.pdc.Windows windows = new me.alex4386.typhon.core.products.pdc.Windows();
    public final Diagnostics diagnostics;
    /** Radiant heat: the hot surfaces, the section copies around receivers, and the flux each receiver gets (products P29). */
    public final me.alex4386.typhon.core.radiant.RadiantField radiant;
    /**
     * The world's own jobs: passes over its simulation too large for one tick (reports, ...), run at
     * the end of each {@link #tick} with what the engines and inspect left of the slice (at least an
     * eighth of it), on the thread that ticks the world and under its lock. File work chains an
     * {@link me.alex4386.typhon.core.job.IoJob} on {@link #ioExecutor}.
     */
    public final JobScheduler jobs;
    private final FieldView view = new FieldView();
    private final StepBudget serveBudget = new StepBudget(0), adoptBudget = new StepBudget(0);
    /** Share of a tick's time slice that serving the world's reads may take on top of it, and the least it gets (ns). */
    private static final double SERVICE_SHARE = 0.25;
    private static final long SERVICE_MIN_NANOS = 100_000;
    /** Written by the world's thread, read by the hosts' (a player's region thread on Folia): volatile. */
    private volatile double clockS;
    private long tickCount, sliceNanos;
    private ScaleDomain worldDomain;
    private long worldDomainTried = -1;
    private final StoreIo io;
    private final Map<String, WorldVolcano> volcanoes = new LinkedHashMap<>();
    /**
     * {@link #volcanoes} in its order, made again whenever it changes: {@link #domainAt} is asked per cell, and an
     * iterator over the map's values was made each time (performance, not physics).
     */
    private WorldVolcano[] volcanoOrder = new WorldVolcano[0];
    /** Places (256-block squares) where a look at loaded chunks found no lava level. */
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet noLavaLevel = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
    /** Looks for the lava level not finished yet, worked off where the world is served. */
    private final java.util.ArrayDeque<LavaLevelObserver.Scan> lavaScans = new java.util.ArrayDeque<>();
    /** Places whose last look ended without a level (with too little loaded to be sure): a create there goes on with the fallback. */
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet lavaScanned = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
    /** Volcanoes made while their world's lava level was being looked for: re-pinned to the world's geometry when it is found. */
    private final List<WorldVolcano> provisional = new ArrayList<>();
    private boolean closed;
    /** The host's weather, read once per tick. */
    private me.alex4386.typhon.core.platform.Weather weather = me.alex4386.typhon.core.platform.Weather.CLEAR;

    private WorldRuntime(HostWorld host, SettingsLayer settings, WorldStore store, StoreIo io) {
        this.cells = new PaletteCells(store);
        this.world = new PaletteWorld(host, cells);
        this.settings = settings;
        this.store = store;
        this.io = io;
        this.jobs = new JobScheduler(e -> {
            if (io != null) io.log(Level.WARNING, "Typhon: a world job failed: " + e);
        });
        this.reads = new WorldReads(world);
        this.surface = new SurfaceModel(store);
        this.service = new WorldService(reads, surface, engines, writes);
        this.terrain = new me.alex4386.typhon.core.terrain.Terrain(surface);
        terrain.sources((x, z) -> reads.cached(x, z) && reads.state(x, z) == HostWorld.STATE_OPEN ? reads.floorY(x, z, HostWorld.UNKNOWN) : HostWorld.UNKNOWN,
                world::generatorHeight, (x, z) -> datumY(x, z));
        surface.listen(terrain);
        this.atmosphere = new me.alex4386.typhon.core.atmos.Atmosphere(surface, settings, this::weather);
        this.heat = new HeatField(surface, domains, this::domainAt, settings, store, service);
        // the melt-source level is the bottom of the generated world; not the observed lava level, which a
        // world without natural lava has none of (and a lava flow near the first vent would be taken for it)
        heat.bottomY(world::minY);
        heat.ceilingY(world::maxY);
        heat.view(view);
        this.water = new Groundwater(surface, domains, this::domainAt, settings, heat, store);
        water.bottomY(world::minY);
        water.air(this::airC);
        water.view(view);
        reads.observe((x, z, floorY, standing, kind) -> {
            surface.observe(x, z, floorY, standing > 0);
            terrain.floor(x, z, floorY);
            water.observed(x, z, floorY, standing, kind);
        });
        this.caves = new CaveObserver(water, surface, service, reads, settings);
        caves.range(world::minY, world::maxY, () -> profile().lavaLevelObserved() ? profile().lavaLevelY() : HostWorld.UNKNOWN);
        this.gas = new GasField(surface, domains, this::domainAt, settings, water, heat, store);
        gas.view(view);
        gas.terrain(terrain);
        // what the gas leaves in the ground: sulfur that seals its pores, acid that turns it to clay
        water.gas(new Groundwater.Gas() {
            @Override
            public double sulfurKgPerM2(int x, int z) {
                return gas.sulfurKgPerM2(x, z);
            }

            @Override
            public double acidDosePpmS(int x, int z) {
                return gas.acidDosePpmS(x, z);
            }
        });
        gas.listen(water::gasChanged);
        // the observer first: what it learns of a flooded cave holds the heads the same tick
        this.plumbing = new PlumbingWorld(heat, this::domainAt, domains, surface, water, gas, service, store);
        plumbing.bottomY(this::sourceY);
        plumbing.terrain(terrain);
        // the pore water's thermal pressurisation solves off the world's thread (products P22d)
        plumbing.workers(me.alex4386.typhon.core.job.WorkerPool.shared());
        plumbing.atmosphere(atmosphere);
        // a vent's own column is not one the surface model samples: asked for here, read by a later serve (products P14c)
        plumbing.standingWater(new PlumbingWorld.StandingWater() {
            @Override
            public int blocks(int x, int z) {
                if (reads.cached(x, z)) return reads.water(x, z);
                reads.request(x, z, HostWorld.UNKNOWN);
                return 0;
            }

            @Override
            public int floorY(int x, int z) {
                if (reads.cached(x, z)) return reads.floorY(x, z, HostWorld.UNKNOWN);
                reads.request(x, z, HostWorld.UNKNOWN);
                return HostWorld.UNKNOWN;
            }

            // a crater lake's water the vent took (products P15b): the top block goes in the feature share, and the reads hold
            // the column one block shallower until the world's own change comes back
            @Override
            public boolean drain(int x, int z) {
                if (!reads.cached(x, z) || reads.state(x, z) != HostWorld.STATE_OPEN) return false;
                int floor = reads.floorY(x, z, HostWorld.UNKNOWN), water = reads.water(x, z);
                if (floor == HostWorld.UNKNOWN || water <= 0) return false;
                if (writes.allowance(BlockWriter.FEATURE) <= 0) {
                    writes.unmet(BlockWriter.FEATURE, 1);
                    return false;
                }
                writes.place(BlockWriter.FEATURE, x, floor + water, z, me.alex4386.typhon.core.platform.BlockKind.AIR, BlockWriter.MODE_DRY);
                reads.update(x, z, floor, water - 1, reads.surfaceKind(x, z));
                return true;
            }
        });
        heat.bottom(plumbing);
        this.lava = store == null ? new LavaWorld(reads) : new LavaWorld(reads, store);
        lava.ambient = this::airC;
        lava.rockPicks = () -> settings.enabled(Settings.REWARD_ROCK_PICKS);
        lava.geodes = () -> settings.enabled(Settings.REWARD_GEODES);
        lava.geodeMinFlowM = () -> settings.get(Settings.REWARD_GEODE_MIN_FLOW);
        // a fountain's jet goes through the lava standing over its vent (products P10, Wilson, Parfitt & Head 1995), and its
        // weight loads the conduit's exit (products P16d, Huppert et al. 1982)
        plumbing.standingLava(new me.alex4386.typhon.core.plumbing.PlumbingWorld.StandingLava() {
            @Override
            public double depthM(int x, int z) {
                me.alex4386.typhon.core.lava.LavaField field = lava.fieldAt(x, z);
                return field == null ? 0 : field.standingM(x, z);
            }

            @Override
            public double densityKgPerM3(int x, int z) {
                me.alex4386.typhon.core.lava.LavaField field = lava.fieldAt(x, z);
                return field == null ? Double.NaN : field.standingDensityKgPerM3(x, z);
            }
        });
        lava.heat = heat;
        lava.writer = writes;
        lava.view = view;
        writes.receipt(BlockWriter.LAVA, lava::receipt);
        // the one deposit ledger: lava books its rock there, every other product what it leaves
        lava.deposits.writer = writes;
        writes.receipt(BlockWriter.DEPOSIT, lava.deposits::receipt);
        lava.deposits.listen((x, z, topY, belowWater) -> {
            surface.observe(x, z, topY, belowWater);
            terrain.floor(x, z, topY);
            // a campaign reads its goal when the ground moves near its vent, not on every tick
            for (WorldVolcano v : volcanoOrder) {
                me.alex4386.typhon.core.plumbing.Campaign c = v.plumbing.campaign();
                if (c != null) c.topMoved(x, z, topY, v.ventXZ(c.vent));
            }
        });
        this.products = new me.alex4386.typhon.core.products.ProductsEngine(lava.deposits, me.alex4386.typhon.core.job.WorkerPool.shared());
        plumbing.columns(products.lightning);
        products.bombs(new me.alex4386.typhon.core.products.BombField(lava.deposits, new me.alex4386.typhon.core.products.BombField.World() {
            @Override
            public double surfaceY(int x, int z) {
                // the floor the world reads hold where they hold one: the terrain's tile can lag a change (a crater dug)
                if (reads.cached(x, z)) {
                    int floor = reads.floorY(x, z, HostWorld.UNKNOWN);
                    if (floor != HostWorld.UNKNOWN) return floor + 1;
                }
                return terrain.surfaceY(x, z);
            }

            @Override
            public boolean onDisk(int x, int z) {
                if (reads.cached(x, z) && reads.floorY(x, z, HostWorld.UNKNOWN) != HostWorld.UNKNOWN) return false;
                // the terrain's height between cell centres reads the surface cells around the column
                int c = me.alex4386.typhon.core.field.SurfaceModel.CELL;
                return surface.onDisk(x - c, z - c) | surface.onDisk(x + c, z - c) | surface.onDisk(x - c, z + c) | surface.onDisk(x + c, z + c);
            }

            @Override
            public double waterBlocks(int x, int z) {
                return reads.cached(x, z) ? reads.water(x, z) : 0;
            }

            @Override
            public boolean splash(long uid, String vent, int x, int z, double volumeM3, me.alex4386.typhon.core.physics.Magma magma) {
                me.alex4386.typhon.core.lava.LavaField field = lava.find(uid, vent);
                if (field == null) return false;
                field.add(x, z, volumeM3, magma);
                return true;
            }

            @Override
            public double pondM(long uid, String vent, int x, int z) {
                me.alex4386.typhon.core.lava.LavaField field = lava.find(uid, vent);
                return field == null ? 0 : field.meltM(x, z);
            }

            @Override
            public double drain(long uid, String vent, int x, int z) {
                me.alex4386.typhon.core.lava.LavaField field = lava.find(uid, vent);
                return field == null ? 0 : field.drain(x, z);
            }

            @Override
            public double clockS() {
                return lava.clockS();
            }
        }));
        plumbing.bombs(products.bombs());
        // a phreatomagmatic explosion that widened its vent's crater: dug by the steam-blast digger, its rock thrown as tuff (P14b)
        plumbing.craters(new me.alex4386.typhon.core.plumbing.CraterListener() {
            @Override
            public void grew(long uid, int x, int topY, int z, me.alex4386.typhon.core.products.ExplosionCrater.Blast blast, double steamPa,
                             double steamK, me.alex4386.typhon.core.settings.GeoScale scale, me.alex4386.typhon.core.settings.SettingsLayer settings) {
                phreatomagmaticCrater(uid, x, topY, z, blast, steamPa, steamK, scale, settings);
            }

            @Override
            public void subsided(long uid, int x, int topY, int z, double radiusM, double sinkM, double fromDepthM, double kg, double steamPa,
                                 double steamK, me.alex4386.typhon.core.settings.GeoScale scale,
                                 me.alex4386.typhon.core.settings.SettingsLayer settings) {
                craterSank(x, topY, z, radiusM, sinkM, fromDepthM, kg, steamPa, steamK, scale, settings);
            }

            @Override
            public boolean digging(int x, int z) {
                return geo.digging(x, z);
            }
        });
        // the column's ash falls through the world's air onto the ash raster (products P6)
        products.tephra(new me.alex4386.typhon.core.products.Tephra(new me.alex4386.typhon.core.products.AshGround(store), products.solvers,
                new me.alex4386.typhon.core.products.Tephra.World() {
                    private final me.alex4386.typhon.core.atmos.Atmosphere.Sample sample = new me.alex4386.typhon.core.atmos.Atmosphere.Sample();

                    @Override
                    public double clockS() {
                        return lava.clockS();
                    }

                    @Override
                    public double humidity(int x, int z) {
                        return atmosphere.sample(x, z, 0, lava.clockS(), sample).humidity;
                    }

                    @Override
                    public double rainMPerS(int x, int z) {
                        return atmosphere.sample(x, z, 0, lava.clockS(), sample).rainMPerS;
                    }

                    @Override
                    public boolean known(int x, int z) {
                        return !surface.onDisk(x, z);
                    }

                    @Override
                    public boolean wet(int x, int z) {
                        return surface.wet(x, z);
                    }

                    @Override
                    public boolean loaded(int x, int z) {
                        return reads.cached(x, z) && reads.state(x, z) == HostWorld.STATE_OPEN;
                    }
                }));
        plumbing.tephra(products.tephra());
        // what lands becomes deposits and roof loads in the open chunks, the rest when they load (products P7)
        products.deposits(new me.alex4386.typhon.core.products.AshDeposits(products.tephra().ground(), lava.deposits, writes,
                new me.alex4386.typhon.core.products.AshDeposits.World() {
                    private final me.alex4386.typhon.core.atmos.Atmosphere.Sample sample = new me.alex4386.typhon.core.atmos.Atmosphere.Sample();

                    @Override
                    public double clockS() {
                        return lava.clockS();
                    }

                    @Override
                    public int floorY(int x, int z) {
                        if (!reads.cached(x, z)) {
                            reads.request(x, z, HostWorld.UNKNOWN);
                            return HostWorld.UNKNOWN;
                        }
                        if (reads.state(x, z) == HostWorld.STATE_OPEN) return reads.floorY(x, z, HostWorld.UNKNOWN);
                        return me.alex4386.typhon.core.products.AshDeposits.NO_FLOOR;
                    }

                    @Override
                    public int knownFloorY(int x, int z) {
                        if (reads.cached(x, z) && reads.state(x, z) == HostWorld.STATE_OPEN) return reads.floorY(x, z, HostWorld.UNKNOWN);
                        double y = terrain.knownY(x, z);
                        return y == y ? (int) Math.floor(y) - 1 : HostWorld.UNKNOWN;
                    }

                    @Override
                    public int waterBlocks(int x, int z) {
                        return reads.cached(x, z) ? reads.water(x, z) : 0;
                    }

                    @Override
                    public double metresPerBlock(int x, int z) {
                        ScaleDomain domain = domainAt(x, z);
                        return domain == null ? Double.NaN : domain.scale.metresPerBlock();
                    }

                    @Override
                    public double rainMPerS(int x, int z) {
                        return atmosphere.sample(x, z, 0, lava.clockS(), sample).rainMPerS;
                    }

                    @Override
                    public double airC(int x, int z) {
                        return WorldRuntime.this.airC(x, z);
                    }

                    @Override
                    public long roof(int x, int z) {
                        return bombTargets.roofAt(x, z);
                    }

                    @Override
                    public double displayM() {
                        return settings.get(Settings.SCALE_ASH_DISPLAY_THICKNESS);
                    }
                }));
        // the collapse of erupting columns runs over the ground as dense density currents, off the tick (products P11)
        products.pdc(new me.alex4386.typhon.core.products.pdc.Pdc(products.solvers, products.ledger,
                new me.alex4386.typhon.core.products.pdc.Pdc.World() {
                    @Override
                    public double clockS() {
                        return lava.clockS();
                    }

                    @Override
                    public void require(int x0, int z0, int x1, int z1) {
                        terrain.require(x0, z0, x1, z1);
                    }

                    @Override
                    public me.alex4386.typhon.core.terrain.TerrainView terrain() {
                        return terrain.snapshot();
                    }

                    @Override
                    public boolean onDisk(int x0, int z0, int x1, int z1) {
                        // the terrain's heights between cell centres reach one surface cell beyond the rectangle
                        int c = me.alex4386.typhon.core.field.SurfaceModel.CELL;
                        return surface.onDisk(x0 - c, z0 - c) | surface.onDisk(x1 + c, z0 - c) | surface.onDisk(x0 - c, z1 + c)
                                | surface.onDisk(x1 + c, z1 + c);
                    }

                    @Override
                    public double surfaceY(int x, int z) {
                        return terrain.surfaceY(x, z);
                    }

                    @Override
                    public boolean wet(int x, int z) {
                        return surface.wet(x, z);
                    }

                    @Override
                    public int floorY(int x, int z) {
                        if (reads.cached(x, z) && reads.state(x, z) == HostWorld.STATE_OPEN) return reads.floorY(x, z, HostWorld.UNKNOWN);
                        double y = terrain.knownY(x, z);
                        return y == y ? (int) Math.floor(y) - 1 : HostWorld.UNKNOWN;
                    }

                    @Override
                    public double airC(int x, int z) {
                        return WorldRuntime.this.airC(x, z);
                    }

                    @Override
                    public void heat(int x, int z, double joules) {
                        heat.addSurfaceHeat(x, z, joules);
                    }

                    @Override
                    public void steam(long uid, int x, int z, double kg) {
                        gas.injectSurface(x, z, me.alex4386.typhon.core.gas.GasSpecies.H2O, kg, uid);
                    }

                    @Override
                    public double displayM() {
                        return settings.get(Settings.SCALE_ASH_DISPLAY_THICKNESS);
                    }

                    /** The last table made: kept while nothing in it changed (aged phases ask again and again at one vent). */
                    me.alex4386.typhon.core.physics.Column.Air lastAir;

                    @Override
                    public me.alex4386.typhon.core.physics.Column.Air air(int x, int ventY, int z, me.alex4386.typhon.core.settings.GeoScale scale) {
                        double clock = lava.clockS();
                        lastAir = me.alex4386.typhon.core.physics.Column.Air.of(lastAir, atmosphere.column(x, z), atmosphere.input(), x, z,
                                scale.elevationM(ventY + 1), clock == clock ? clock : 0);
                        return lastAir;
                    }

                    @Override
                    public int seaLevelY() {
                        return world.seaLevel();
                    }

                    @Override
                    public boolean apparentHitArea() {
                        return settings.enabled(Settings.BOMBS_APPARENT_HIT_AREA);
                    }

                    @Override
                    public int frozen(int x, int z) {
                        // the snow and ice blocks from the floor down, in loaded sections only (products P26c)
                        if (!reads.cached(x, z) || reads.state(x, z) != HostWorld.STATE_OPEN) return 0;
                        BlockKind top = reads.surfaceKind(x, z);
                        if (top != BlockKind.SNOW && top != BlockKind.ICE) return 0;
                        int floor = reads.floorY(x, z, HostWorld.UNKNOWN);
                        if (floor == HostWorld.UNKNOWN) return 0;
                        int snow = 0, ice = 0, minY = world.minY();
                        for (int y = floor; y > floor - me.alex4386.typhon.core.products.pdc.Pdc.MAX_FROZEN_BLOCKS; y--) {
                            if (minY != HostWorld.UNKNOWN && y < minY) break;
                            if (!world.loaded(x >> 4, y >> 4, z >> 4)) break;
                            BlockKind k = world.kind(x, y, z);
                            if (k == BlockKind.SNOW) snow++;
                            else if (k == BlockKind.ICE) ice++;
                            else break;
                        }
                        return ice << 8 | snow;
                    }
                }));
        // rain the surface of fresh tephra cannot take in runs off as lahars, off the tick (products P26b)
        products.lahars(new me.alex4386.typhon.core.products.lahar.Lahars(products.solvers, products.ledger,
                new me.alex4386.typhon.core.products.lahar.Lahars.World() {
                    @Override
                    public double clockS() {
                        return lava.clockS();
                    }

                    @Override
                    public double rainPerDownfall() {
                        return atmosphere.rainPerDownfall();
                    }

                    @Override
                    public double downfall(int x, int z) {
                        return surface.downfall(x, z);
                    }

                    @Override
                    public void require(int x0, int z0, int x1, int z1) {
                        terrain.require(x0, z0, x1, z1);
                    }

                    @Override
                    public me.alex4386.typhon.core.terrain.TerrainView terrain() {
                        return terrain.snapshot();
                    }

                    @Override
                    public boolean onDisk(int x0, int z0, int x1, int z1) {
                        int c = me.alex4386.typhon.core.field.SurfaceModel.CELL;
                        return surface.onDisk(x0 - c, z0 - c) | surface.onDisk(x1 + c, z0 - c) | surface.onDisk(x0 - c, z1 + c)
                                | surface.onDisk(x1 + c, z1 + c);
                    }

                    @Override
                    public double surfaceY(int x, int z) {
                        return terrain.surfaceY(x, z);
                    }

                    @Override
                    public boolean wet(int x, int z) {
                        return surface.wet(x, z);
                    }

                    @Override
                    public int floorY(int x, int z) {
                        if (reads.cached(x, z) && reads.state(x, z) == HostWorld.STATE_OPEN) return reads.floorY(x, z, HostWorld.UNKNOWN);
                        double y = terrain.knownY(x, z);
                        return y == y ? (int) Math.floor(y) - 1 : HostWorld.UNKNOWN;
                    }

                    @Override
                    public double groundCapacity(int x, int z) {
                        return reads.cached(x, z) ? me.alex4386.typhon.core.water.SurfaceInfiltration.ground(reads.surfaceKind(x, z)) : Double.NaN;
                    }

                    @Override
                    public me.alex4386.typhon.core.settings.GeoScale scale(int x, int z) {
                        ScaleDomain domain = domainAt(x, z);
                        return domain == null ? null : domain.scale;
                    }

                    @Override
                    public double airC(int x, int z) {
                        return WorldRuntime.this.airC(x, z);
                    }

                    @Override
                    public double displayM() {
                        return settings.get(Settings.SCALE_ASH_DISPLAY_THICKNESS);
                    }

                    @Override
                    public int seaLevelY() {
                        return world.seaLevel();
                    }
                }));
        // the ledger tells the lahars where fine tephra came to rest
        products.ledger.bookings = products.lahars();
        // vents under snow and ice melt their vaults, and the ice cauldrons over them sink (products P26d)
        me.alex4386.typhon.core.products.lahar.Glacier glacier = new me.alex4386.typhon.core.products.lahar.Glacier(
                new me.alex4386.typhon.core.products.lahar.Glacier.World() {
                    @Override
                    public int floorY(int x, int z) {
                        if (reads.cached(x, z)) return reads.state(x, z) == HostWorld.STATE_OPEN ? reads.floorY(x, z, HostWorld.UNKNOWN) : HostWorld.UNKNOWN;
                        reads.request(x, z, HostWorld.UNKNOWN);
                        return HostWorld.UNKNOWN;
                    }

                    @Override
                    public BlockKind kind(int x, int y, int z) {
                        int minY = world.minY();
                        if (minY != HostWorld.UNKNOWN && y < minY) return null;
                        return world.loaded(x >> 4, y >> 4, z >> 4) ? world.kind(x, y, z) : null;
                    }

                    @Override
                    public void lowered(int x, int z, int floorY, BlockKind kind) {
                        if (reads.cached(x, z)) reads.update(x, z, floorY, reads.water(x, z), kind);
                    }

                    @Override
                    public double airC(int x, int z) {
                        return WorldRuntime.this.airC(x, z);
                    }
                });
        glacier.writer(writes);
        products.glacier(glacier);
        plumbing.ice(glacier);
        // the flanks' factor of safety, searched off the tick (products P22b) and again where the ground changes (P22c)
        products.flank(new me.alex4386.typhon.core.products.flank.FlankStability(products.solvers,
                new me.alex4386.typhon.core.products.flank.FlankStability.World() {
                    @Override
                    public me.alex4386.typhon.core.products.flank.FlankStability.Volcano volcano(long uid) {
                        WorldVolcano v = WorldRuntime.this.volcano(uid);
                        return v == null ? null : new me.alex4386.typhon.core.products.flank.FlankStability.Volcano(v.record.ventX, v.record.ventZ, v.scale());
                    }

                    @Override
                    public long[] volcanoes() {
                        return volcanoUids;
                    }

                    @Override
                    public double surfaceY(int x, int z) {
                        return terrain.surfaceY(x, z);
                    }

                    @Override
                    public double upliftNotWrittenM(int x, int z) {
                        return flankUpliftNotWrittenM(x, z);
                    }

                    @Override
                    public double waterTableM(int x, int z) {
                        return water.headM(x, z);
                    }

                    @Override
                    public void inputs(long uid, int x, int z, double groundM, double reliefM, int fromLevel, int toLevel,
                            me.alex4386.typhon.core.products.flank.FlankStability.ColumnInputs out) {
                        flankInputs(uid, x, z, groundM, reliefM, fromLevel, toLevel, out);
                    }
                }));
        // the vaults' meltwater drains under the ice along Shreve's potential and floods out as lahars (products P26e)
        me.alex4386.typhon.core.products.lahar.Jokulhlaups jokulhlaups = new me.alex4386.typhon.core.products.lahar.Jokulhlaups(products.solvers,
                new me.alex4386.typhon.core.products.lahar.Jokulhlaups.World() {
                    @Override
                    public double clockS() {
                        return lava.clockS();
                    }

                    @Override
                    public int floorY(int x, int z) {
                        if (reads.cached(x, z)) return reads.state(x, z) == HostWorld.STATE_OPEN ? reads.floorY(x, z, HostWorld.UNKNOWN) : HostWorld.UNKNOWN;
                        reads.request(x, z, HostWorld.UNKNOWN);
                        return HostWorld.UNKNOWN;
                    }

                    @Override
                    public int frozen(int x, int z) {
                        return glacier.frozen(x, z);
                    }
                });
        jokulhlaups.lahars(products.lahars()::melt);
        glacier.drainage(jokulhlaups);
        products.jokulhlaups(jokulhlaups);
        // what the flank search reads, when it changes: the surface, the rock (alteration, failed cells), the water
        // table and the ground's deformation (products P22c)
        surface.listen(new SurfaceModel.Listener() {
            @Override
            public void surfaceChanged(int x, int z, int oldTopY, int topY) {
                int x0 = x & -SurfaceModel.CELL, z0 = z & -SurfaceModel.CELL;
                products.flank().surfaceChanged(x0, z0, x0 + SurfaceModel.CELL - 1, z0 + SurfaceModel.CELL - 1);
            }

            @Override
            public void climateChanged(int chunkX, int chunkZ) {}
        });
        water.onPatchStepped(key -> {
            int x0 = me.alex4386.typhon.core.platform.Keys.regionX(key) << me.alex4386.typhon.core.platform.Keys.REGION_SHIFT;
            int z0 = me.alex4386.typhon.core.platform.Keys.regionZ(key) << me.alex4386.typhon.core.platform.Keys.REGION_SHIFT;
            int side = 1 << me.alex4386.typhon.core.platform.Keys.REGION_SHIFT;
            products.flank().waterChanged(x0, z0, x0 + side - 1, z0 + side - 1);
        });
        water.onAltered(column -> {
            int x = me.alex4386.typhon.core.platform.Keys.columnX(column), z = me.alex4386.typhon.core.platform.Keys.columnZ(column);
            int side = Math.max(1, water.cellBlocks(x, z)), x0 = Math.floorDiv(x, side) * side, z0 = Math.floorDiv(z, side) * side;
            products.flank().groundChanged(x0, z0, x0 + side - 1, z0 + side - 1);
        });
        plumbing.stress.listen((x, y, z) -> {
            ScaleDomain domain = domainAt(x, z);
            int side = domain == null ? 1 : 1 << domain.grid.shift;
            products.flank().groundChanged(x, z, x + side - 1, z + side - 1);
        });
        plumbing.written.scanned((x0, z0, x1, z1) -> products.flank().deformed(x0, z0, x1, z1));
        // recharge takes no more than the surface's capacity, the rain beyond which runs off (products P26b)
        water.surfaceCapacity((x, z) -> {
            int floor = reads.cached(x, z) && reads.state(x, z) == HostWorld.STATE_OPEN ? reads.floorY(x, z, HostWorld.UNKNOWN) : HostWorld.UNKNOWN;
            if (floor == HostWorld.UNKNOWN) return Double.NaN;
            me.alex4386.typhon.core.deposit.DepositGround.Column g = products.ledger.storedIfLoaded(x, floor, z);
            if (g == null || g.topY != floor || g.layers() == 0) return Double.NaN;
            return me.alex4386.typhon.core.water.SurfaceInfiltration.capacity(g, lava.clockS(), Double.NaN);
        });
        // the domes over the vents collapse by their sectors' stability; hot cores run as density currents (products P17c)
        products.dome(new me.alex4386.typhon.core.products.DomeCollapse(products.ledger, new me.alex4386.typhon.core.products.DomeCollapse.World() {
            @Override
            public me.alex4386.typhon.core.lava.LavaField field(long uid, String vent) {
                return lava.find(uid, vent);
            }

            @Override
            public int floorY(int x, int z) {
                if (reads.cached(x, z) && reads.state(x, z) == HostWorld.STATE_OPEN) return reads.floorY(x, z, HostWorld.UNKNOWN);
                double y = terrain.knownY(x, z);
                return y == y ? (int) Math.floor(y) - 1 : HostWorld.UNKNOWN;
            }

            @Override
            public double clockS() {
                return lava.clockS();
            }
        }));
        products.dome().pdc(products.pdc());
        plumbing.dome(products.dome());
        // each booked cell's passage is published for the effects (products P13a)
        products.pdc().view(view);
        // what floats drifts as pumice rafts, sinks or strands, over the terrain and the sea level where no chunk is loaded (products P15c)
        products.rafts(new me.alex4386.typhon.core.products.Rafts(lava.deposits, new me.alex4386.typhon.core.products.Rafts.World() {
            private final me.alex4386.typhon.core.atmos.Atmosphere.Sample sample = new me.alex4386.typhon.core.atmos.Atmosphere.Sample();

            @Override
            public double clockS() {
                return lava.clockS();
            }

            @Override
            public boolean water(int x, int z) {
                if (reads.cached(x, z) && reads.state(x, z) == HostWorld.STATE_OPEN) return reads.water(x, z) > 0;
                if (surface.observed(x, z)) return surface.wet(x, z);
                int sea = world.seaLevel();
                double y = terrain.surfaceY(x, z);
                return sea != HostWorld.UNKNOWN && y == y && y < sea;
            }

            @Override
            public int floorY(int x, int z) {
                if (reads.cached(x, z) && reads.state(x, z) == HostWorld.STATE_OPEN) {
                    int floor = reads.floorY(x, z, HostWorld.UNKNOWN);
                    if (floor != HostWorld.UNKNOWN) return floor;
                }
                double y = terrain.surfaceY(x, z);
                return y == y ? (int) Math.floor(y) - 1 : HostWorld.UNKNOWN;
            }

            @Override
            public double waterC(int x, int z) {
                // the air's temperature, liquid (flag: the water holds no temperature of its own; as the density currents')
                return Math.clamp(WorldRuntime.this.airC(x, z), 0, 100);
            }

            @Override
            public void wind(int x, int z, double[] out) {
                // 10 m over the water's surface: the sea level, else the water the reads hold
                ScaleDomain domain = domainAt(x, z);
                int sea = world.seaLevel();
                double surfaceY = sea != HostWorld.UNKNOWN ? sea : floorY(x, z) + 1 + (reads.cached(x, z) ? Math.max(0, reads.water(x, z)) : 0);
                double heightM = (domain == null ? 0 : Math.max(0, domain.scale.elevationM(surfaceY))) + 10;
                atmosphere.sample(x, z, heightM, lava.clockS(), sample);
                out[0] = sample.windXMPerS;
                out[1] = sample.windZMPerS;
            }

            @Override
            public void warn(String message) {
                if (io != null) io.log(Level.WARNING, message);
            }
        }));
        // and what they do to trees and wood goes to the writer's alterations (products P13b)
        products.pdc().writer(writes);
        // and the glass players placed breaks where they pass it (products P13c)
        products.pdc().windows(windows);
        plumbing.pdc(products.pdc());
        // the air blasts of explosions break what players placed and are handed to the hosts for bodies (products P17d)
        products.blasts.writer(writes);
        products.blasts.windows(windows);
        plumbing.blasts((uid, x, y, z, energyJ, depthM, scale) -> products.blasts.blast(x, y, z, energyJ, depthM, scale, lava.clockS(),
                settings.enabled(Settings.EFFECTS_BLAST_HARM), settings.enabled(Settings.EFFECTS_BLAST_GLASS)));
        // the edifice of eruptions that ran inside sprints, built through the same kernels (products P8)
        products.edifice(new me.alex4386.typhon.core.products.Edifice(products.tephra().ground(), products.bombs(), products.tephra(),
                new me.alex4386.typhon.core.products.Edifice.World() {
                    @Override
                    public double clockS() {
                        return lava.clockS();
                    }

                    @Override
                    public me.alex4386.typhon.core.physics.Column.Air air(int x, int ventY, int z) {
                        ScaleDomain domain = domainAt(x, z);
                        double ventM = domain == null ? 0 : domain.scale.elevationM(ventY + 1);
                        double clock = lava.clockS();
                        return me.alex4386.typhon.core.physics.Column.Air.of(atmosphere.column(x, z), atmosphere.input(), x, z, ventM, clock == clock ? clock : 0);
                    }

                    @Override
                    public double airC(int x, int z) {
                        return WorldRuntime.this.airC(x, z);
                    }

                    @Override
                    public double sinSlope(int x, int z) {
                        double s = terrain.sinDescent(x, z, me.alex4386.typhon.core.plumbing.Forecast.SLOPE_BLOCKS);
                        return s == s ? s : 0;
                    }
                }));
        plumbing.aged(products.edifice());
        heat.addSource(lava);
        // the ground's structure: what broke, and the lava rock the flows left
        water.stress(plumbing.stress);
        water.deposits(lava::lavaRock);
        this.express = new BlockExpression(plumbing, surface, service, writes, view, settings);
        this.geo = new Geothermal(surface, domains, this::domainAt, settings, water, gas, heat, reads, service, writes, view, store);
        geo.air(this::airC);
        // plants it kills are booked, so their succession has a clock (P25)
        geo.deposits(lava.deposits);
        water.explosions(this::hydrothermalExplosion);
        // the geodes' blocks (reward.geodes) go back to them, every other feature block to the geothermal features
        me.alex4386.typhon.core.reward.Geodes geodes = lava.deposits.geodes;
        writes.receipt(BlockWriter.FEATURE, (x, y, z, kind, mode, done) -> {
            if (!geodes.receipt(x, y, z, kind, mode, done)) geo.written(x, y, z, kind, mode, done);
        });
        moveColumns();
        engines.add(caves, 0.05);
        // before the heat field: what the magma gives the ground this tick is conducted this tick
        engines.add(plumbing, 0.25);
        // after the plumbing: what erupts this tick flows this tick; before the heat field, which the flows warm
        engines.add(new LavaEngine(lava), 1);
        // after the lava, before the heat field: a deposit warms the ground the tick it lands (share: an estimate, D11)
        engines.add(products, 1);
        engines.add(heat, 1);
        // after what changes the ground (lava, deposits), before the gas that drifts down it (share: an estimate, products plan G5)
        engines.add(terrain, me.alex4386.typhon.core.terrain.Terrain.SHARE);
        engines.add(water, 0.5);
        engines.add(gas, 0.25);
        // after the fields it names its cells from
        engines.add(geo, 0.25);
        // after what kills plants (lava, deposits, geothermal ground) and the fields that hold them back
        this.succession = new me.alex4386.typhon.core.succession.SuccessionWorld(lava.deposits, writes,
                new me.alex4386.typhon.core.succession.SuccessionWorld.World() {
                    @Override
                    public double speed() {
                        return settings.get(Settings.SPEED_SUCCESSION);
                    }

                    @Override
                    public double metresPerBlock(int x, int z) {
                        ScaleDomain domain = domainAt(x, z);
                        return domain != null ? domain.scale.metresPerBlock() : settings.get(Settings.SCALE_HORIZONTAL);
                    }

                    @Override
                    public double elevationM(int x, int y, int z) {
                        ScaleDomain domain = domainAt(x, z);
                        return domain != null ? domain.scale.elevationM(y) : Double.NaN;
                    }

                    @Override
                    public double climateC(int x, int z) {
                        return surface.climateC(x, z);
                    }

                    @Override
                    public double downfall(int x, int z) {
                        return surface.downfall(x, z);
                    }

                    @Override
                    public boolean tolerates(int x, int y, int z) {
                        return me.alex4386.typhon.core.geo.EffectRules.plantsTolerate(heat.temperatureC(x, y, z),
                                gas.ppm(me.alex4386.typhon.core.gas.GasSpecies.SO2, x, y + 1, z));
                    }

                    @Override
                    public int minY() {
                        return world.minY();
                    }

                    @Override
                    public int maxY() {
                        return world.maxY();
                    }
                });
        engines.add(succession, me.alex4386.typhon.core.succession.SuccessionWorld.SHARE);
        // the roofs' collapses (products P7), the glass the density currents broke (P13c) and the plants that grew back (P25)
        me.alex4386.typhon.core.succession.SuccessionWorld plants = succession;
        writes.receipt(BlockWriter.ALTER, (x, y, z, kind, mode, done) -> {
            products.deposits().receipt(x, y, z, kind, mode, done);
            products.pdc().receipt(x, y, z, kind, mode, done);
            plants.receipt(x, y, z, kind, mode, done);
        });
        // last: it draws what the tick made of the magma
        engines.add(express, 0.25);
        caves.ownLava(column -> lava.taken(Keys.columnX(column), Keys.columnZ(column))
                || geo.holdsColumn(Keys.columnX(column), Keys.columnZ(column))
                || express.draws(Keys.columnX(column) >> Keys.SECTION_SHIFT, Keys.columnZ(column) >> Keys.SECTION_SHIFT));
        this.fields = new Fields(heat, water, gas, surface, lava, this::domainAt);
        this.diagnostics = new Diagnostics(fields, engines, heat, water, gas, caves, service, writes);
        fields.magma(plumbing.cells, plumbing.deformation, plumbing.written);
        fields.features(geo);
        this.feed = new me.alex4386.typhon.core.visual.VisualFeed(this);
        this.displays = new me.alex4386.typhon.core.display.Displays(settings);
        this.bombDisplay = new me.alex4386.typhon.core.products.BombDisplay(displays, feed, lava.deposits, settings, this::tickCount, lava::clockS);
        products.bombs().display(bombDisplay);
        this.fountainDisplay = new me.alex4386.typhon.core.products.FountainDisplay(displays, settings);
        this.pdcDisplay = new me.alex4386.typhon.core.products.pdc.PdcDisplay(displays, settings);
        products.pdc().display(pdcDisplay);
        this.laharDisplay = new me.alex4386.typhon.core.products.lahar.LaharDisplay(displays, settings);
        // the cells a lahar passes: published for the harm (FieldView.Mudflow) and drawn (products P26f)
        products.lahars().passages((x, z, floor, mpb, m) -> {
            view.mudflow(x, z, m);
            laharDisplay.passage(x, z, floor, mpb, m, lava.clockS());
        });
        products.lahars().events(this::productEvent);
        products.jokulhlaups().events(this::productEvent);
        // a flank whose critical surface fell below F = 1 (products P22e): told, no blocks written until P23
        products.flank().events(this::productEvent);
        this.raftDisplay = new me.alex4386.typhon.core.products.RaftDisplay(displays, this::waterTopY);
        products.bombs().targets(bombTargets);
        // the ash in the air where players are: fog levels and what they breathe (products P9)
        products.air(new me.alex4386.typhon.core.products.AshAir(products.tephra(), view, new me.alex4386.typhon.core.products.AshAir.World() {
            @Override
            public java.util.Collection<me.alex4386.typhon.core.display.DisplayViewer> viewers() {
                return displays.viewers();
            }

            @Override
            public double metresPerBlock(int x, int z) {
                me.alex4386.typhon.core.field.ScaleDomain domain = domainAt(x, z);
                return domain != null ? domain.scale.metresPerBlock() : settings.get(Settings.SCALE_HORIZONTAL);
            }
        }));
        // and what density currents leave in it (products P13d)
        products.air().passages(lava::clockS);
        this.inspect = new Inspector(this, fields, feed);
        this.radiant = new me.alex4386.typhon.core.radiant.RadiantField(new RadiantWorld());
        // either switch on: the sources are copied; ignition's own work only while its switch is on
        radiant.gate = () -> settings.enabled(Settings.EFFECTS_RADIANT_HARM) || settings.enabled(Settings.EFFECTS_RADIANT_IGNITION);
        radiant.ignitionGate = () -> settings.enabled(Settings.EFFECTS_RADIANT_IGNITION);
        engines.observe(radiant.sections);
        if (store != null) clockS = store.world().clockS();
        lava.clock(clockS);
    }

    /** The block level of the deep melt: the bottom of the generated world, or where the scale puts the melt source in a world without one. */
    private int sourceY() {
        int min = world.minY();
        if (min != HostWorld.UNKNOWN) return min;
        double datum = settings.getOrNaN(Settings.SCALE_DATUM_Y), depth = settings.getOrNaN(Settings.SCALE_MELT_SOURCE_DEPTH),
                underground = settings.getOrNaN(Settings.SCALE_UNDERGROUND);
        return datum == datum && depth == depth && underground > 0 ? (int) Math.floor(datum - depth / underground) : 0;
    }

    /** The world's name, as its host calls it. */
    public String name() {
        return settings.name();
    }

    /** The world's physical clock (s): every engine's time. It runs at the world's {@code scale.time} from the day the world was first opened. */
    public double clockS() {
        return clockS;
    }

    /** The host's weather as of the last tick. */
    public me.alex4386.typhon.core.platform.Weather weather() {
        return weather;
    }

    /** Snapshots of the fields for listeners on other threads: no lock, at most one tick old. */
    public FieldView view() {
        return view;
    }

    /**
     * The geometry a field section at a column is allocated in: the domain of the nearest volcano,
     * or the world's own where it has none. Null where the world's scale has no value (it needs an
     * explicit {@code scale.underground} and has no volcano): no field can be allocated there.
     */
    public ScaleDomain domainAt(int x, int z) {
        WorldVolcano nearest = null;
        long best = Long.MAX_VALUE;
        for (WorldVolcano volcano : volcanoOrder) {
            long dx = volcano.record.ventX - x, dz = volcano.record.ventZ - z, d = dx * dx + dz * dz;
            if (d < best) {
                best = d;
                nearest = volcano;
            }
        }
        if (nearest != null) return nearest.domain();
        if (worldDomain != null || worldDomainTried == tickCount) return worldDomain;
        worldDomainTried = tickCount; // an unresolved scale is asked about once per tick, not once per cell
        try {
            GeoScale scale = GeoScale.resolve(settings);
            worldDomain = domains.ownerless(scale);
            if (worldDomain == null) worldDomain = domains.create(0, scale);
            worldDomain.follow(settings);
        } catch (UnresolvedSettingException e) {
            worldDomain = null;
        }
        return worldDomain;
    }

    private void volcanoesChanged() {
        volcanoOrder = volcanoes.values().toArray(new WorldVolcano[0]);
        long[] uids = new long[volcanoOrder.length];
        for (int i = 0; i < uids.length; i++) uids[i] = volcanoOrder[i].record.uid;
        volcanoUids = uids;
    }

    /** The volcanoes' uids, in {@link #volcanoOrder}: what the flank search looks for volcanoes never searched in. */
    private long[] volcanoUids = new long[0];

    /** Air temperature over a column (°C): the biome climate at the datum, colder with the height of the ground above it. */
    public double airC(int x, int z) {
        double climate = surface.climateC(x, z);
        ScaleDomain domain = domainAt(x, z);
        if (domain == null || !surface.observed(x, z)) return climate;
        return climate - SurfaceModel.LAPSE_K_PER_M * Math.max(0, domain.scale.elevationM(surface.topY(x, z, domain.scale.datumY()) + 1));
    }

    /**
     * Opens the world: reads {@code <save directory>/typhon} if there is one, and every volcano in it.
     * A file that this version cannot read is set aside and logged ({@code <name>.unreadable}); the
     * world then starts without what it held.
     *
     * @param name what settings listings call the world
     * @param global the layer the world's settings follow
     * @param io the writer every world of the host shares; not closed by the runtime
     */
    public static WorldRuntime open(HostWorld world, String name, SettingsLayer global, StoreIo io) throws IOException {
        Path directory = world.saveDirectory();
        Path typhon = directory == null ? null : directory.resolve("typhon");
        WorldStore store = typhon == null ? null : WorldStore.open(typhon, io);
        SettingsLayer settings = new SettingsLayer(SettingsLayer.Level.WORLD, name, global, LavaLevelObserver.profile(world));
        if (store != null) {
            try {
                settings.load(store.world().settings());
            } catch (IllegalArgumentException e) {
                io.setAside(typhon.resolve("world.json"), e.getMessage());
                store = WorldStore.open(typhon, io);
            }
            if (store.world().lavaLevelY() != WorldProfile.UNKNOWN)
                settings.profile(settings.profile().withLavaLevel(store.world().lavaLevelY()));
        }
        WorldRuntime runtime = new WorldRuntime(world, settings, store, io);
        if (store != null) {
            try {
                runtime.domains.load(store.world().domains());
                runtime.plumbing.cells.load();
                if (store.world().heatBudget() != null) {
                    runtime.heat.budget.load(store.world().heatBudget());
                    runtime.heat.stored(runtime.heat.budget.storedJ);
                }
                runtime.caves.load(store.world().lavaPockets());
                runtime.gas.loadBudgets(store.world().gasBudgets());
                runtime.geo.loadCraters(store.world().craters());
                runtime.products.rafts().load(store.world().rafts());
                if (runtime.products.bombs() != null) runtime.products.bombs().load(store.world().bombs());
            } catch (IOException e) {
                throw new IOException("world.json: " + e.getMessage());
            }
            VolcanoFiles files = store.volcanoes();
            for (String volcano : files.names()) {
                VolcanoRecord record = files.read(volcano);
                if (record == null) continue; // set aside by the store
                try {
                    runtime.volcanoes.put(record.name, new WorldVolcano(runtime, record, true));
                    runtime.volcanoesChanged();
                } catch (IOException e) {
                    files.setAside(volcano, e.getMessage());
                }
            }
            // a domain follows the speed settings of its volcano, or of the world once that is gone
            for (ScaleDomain domain : new ArrayList<>(runtime.domains.all())) {
                WorldVolcano owner = domain.ownerUid() == 0 ? null : runtime.volcano(domain.ownerUid());
                if (owner != null) {
                    domain.follow(owner.settings);
                } else {
                    domain.follow(settings);
                    if (domain.ownerUid() != 0) runtime.domains.clearOwner(domain.ownerUid());
                }
            }
        }
        return runtime;
    }

    public WorldProfile profile() {
        return settings.profile();
    }

    /**
     * Looks for the world's lava level around a position unless it is known already; the derived
     * underground scale uses the world's bottom until one observation succeeds. Hosts call it around
     * the spawn when the world opens; {@link #create} calls it around the vent.
     *
     * <p>The look ({@link LavaLevelObserver.Scan}, at most {@link LavaLevelObserver#MAX_READS} blocks)
     * is not made here: it is started, and worked off with what is left of the serve budget each
     * time the whole world is served ({@link #serveAll}), a few columns a tick. A host whose regions
     * serve their own chunks (Folia) steps it with {@link #stepLavaLevel} on a thread that may read
     * the place. A place where loaded chunks were looked at and showed no lava
     * level is remembered until the world is opened again, and not looked at twice: a world without
     * bottom lava costs one look per place, not one per volcano.
     *
     * @return whether the level is known now
     */
    public boolean observeLavaLevel(int x, int z) {
        if (profile().lavaLevelObserved()) return true;
        int level = store == null ? WorldProfile.UNKNOWN : store.world().lavaLevelY();
        if (level != WorldProfile.UNKNOWN) {
            settings.profile(profile().withLavaLevel(level));
            return true;
        }
        long place = Keys.column(x >> Keys.REGION_SHIFT, z >> Keys.REGION_SHIFT);
        if (noLavaLevel.contains(place)) return false;
        for (LavaLevelObserver.Scan scan : lavaScans) if (scan.square() == place) return false;
        lavaScans.add(new LavaLevelObserver.Scan(world, x, z));
        return false;
    }

    /**
     * Whether the lava level around a position is as known as it gets: known, or a look there ended
     * without one. Starts that look otherwise ({@link #observeLavaLevel}). A place whose look ended
     * on too little loaded ground counts once, and is looked at again the next time.
     */
    public boolean lavaLevelSettled(int x, int z) {
        long place = Keys.column(x >> Keys.REGION_SHIFT, z >> Keys.REGION_SHIFT);
        if (profile().lavaLevelObserved() || noLavaLevel.contains(place) || lavaScanned.remove(place)) return true;
        return observeLavaLevel(x, z);
    }

    /** Looks for the lava level started and not finished. */
    public int lavaLevelScans() {
        return lavaScans.size();
    }

    /**
     * Works off the looks for the lava level within {@code budget} (a column at least). The caller
     * may read the blocks around the place looked at: a host with one world thread, or on Folia the
     * region that owns the place ({@link #lavaLevelPlace}).
     */
    public void stepLavaLevel(StepBudget budget) {
        stepLavaScans(budget);
    }

    /** Block x and z of the look for the lava level to step next, or null. */
    public int[] lavaLevelPlace() {
        LavaLevelObserver.Scan scan = lavaScans.peek();
        return scan == null ? null : new int[] {scan.centreX(), scan.centreZ()};
    }

    private void stepLavaScans(StepBudget budget) {
        LavaLevelObserver.Scan scan = lavaScans.peek();
        while (scan != null) {
            if (!scan.step(budget)) return;
            lavaScans.poll();
            scanned(scan);
            scan = lavaScans.peek();
            if (budget.spent()) return;
        }
    }

    private void scanned(LavaLevelObserver.Scan scan) {
        LavaLevelObserver.Observation seen = scan.result();
        if (profile().lavaLevelObserved()) return;
        if (seen.levelY() == HostWorld.UNKNOWN) {
            if (seen.nothingThere()) noLavaLevel.add(scan.square());
            else lavaScanned.add(scan.square());
            return;
        }
        if (store != null) store.world().lavaLevelY(seen.levelY());
        settings.profile(profile().withLavaLevel(seen.levelY()));
        lavaScans.clear();
        // volcanoes made while the look ran pinned the fallback geometry: they take the world's now
        for (WorldVolcano volcano : provisional) {
            if (volcano.deleted) continue;
            for (me.alex4386.typhon.core.settings.Setting s : Settings.all())
                if (volcano.rescales(s, Settings.INHERIT)) volcano.set(s, Settings.INHERIT);
        }
        provisional.clear();
    }

    // ---- volcanoes ----

    public Collection<WorldVolcano> volcanoes() {
        return Collections.unmodifiableCollection(volcanoes.values());
    }

    /** The volcano of that name (as written), or null. */
    public WorldVolcano volcano(String name) {
        return volcanoes.get(name);
    }

    /** The volcano of that uid, or null. */
    public WorldVolcano volcano(long uid) {
        for (WorldVolcano volcano : volcanoOrder) if (volcano.record.uid == uid) return volcano;
        return null;
    }

    /** The volcano whose name differs from {@code name} at most in case, or null: two such names are one folder on Windows and macOS. */
    public WorldVolcano volcanoIgnoringCase(String name) {
        for (WorldVolcano volcano : volcanoes.values()) if (volcano.record.name.equalsIgnoreCase(name)) return volcano;
        return null;
    }

    /**
     * Creates a volcano with its vent at x, y, z. Its geometry (the pinned settings) is what the
     * world's settings say now, and stays that.
     *
     * @throws IllegalArgumentException if the name cannot be a volcano's, or is taken in this world
     * @throws UnresolvedSettingException if a scale needs an explicit value in this world first
     */
    public WorldVolcano create(String name, int x, int y, int z) {
        String problem = VolcanoFiles.checkName(name);
        if (problem != null) throw new IllegalArgumentException(problem);
        if (volcanoIgnoringCase(name) != null)
            throw new IllegalArgumentException("a volcano named \"" + volcanoIgnoringCase(name).record.name + "\" exists in this world");
        boolean settled = lavaLevelSettled(x, z);
        WorldVolcano volcano = new WorldVolcano(this, VolcanoRecord.create(name, x, y, z));
        volcanoes.put(name, volcano);
        volcanoesChanged();
        if (!settled) provisional.add(volcano);
        return volcano;
    }

    /**
     * Writes a new volcano's own file (its {@code volcano.json}) on the store's writer, without a
     * world save: it exists from the moment it is created. Its domain is made again from its
     * settings if a crash comes before the next world save.
     */
    public void writeVolcano(WorldVolcano volcano) {
        if (store == null || closed || volcanoes.get(volcano.record.name) != volcano) return;
        if (volcano.sync()) store.volcanoes().write(volcano.record);
    }

    /** Reads a column's ground for the flank search (products P22c): one reader, one view of the world per volcano. */
    private final me.alex4386.typhon.core.products.flank.FlankInputs flankReader = new me.alex4386.typhon.core.products.flank.FlankInputs();
    private final FlankGround flankGround = new FlankGround();
    private final double[] flankWanted = new double[3];

    /**
     * The world as the flank search reads a volcano's ground: the heat field's cell material where it holds the point,
     * else the volcano's crust ({@code BASALT} where it has none); the magma cells; the groundwater's alteration and
     * table; the failed stress cells; the heat field's temperature.
     */
    private final class FlankGround implements me.alex4386.typhon.core.products.flank.FlankInputs.Ground {
        me.alex4386.typhon.core.settings.GeoScale scale;
        me.alex4386.typhon.core.field.CrustColumn crust;
        WorldVolcano volcano;

        private int y(double elevationM) {
            return (int) Math.floor(scale.yAtElevation(elevationM));
        }

        @Override
        public BlockKind kind(int x, double elevationM, int z) {
            BlockKind k = heat.material(x, y(elevationM), z);
            if (k != null) return k;
            return crust == null ? BlockKind.BASALT : crust.kindAt(elevationM);
        }

        @Override
        public double magmaShare(int x, double elevationM, int z) {
            return plumbing.cells.m(x, y(elevationM), z);
        }

        @Override
        public double alteration(int x, int z, double elevationM) {
            return water.alteration(x, z, elevationM);
        }

        @Override
        public void failed(int x, int z, java.util.function.DoubleConsumer elevationM) {
            ScaleDomain domain = domainAt(x, z);
            int side = domain == null ? 1 : 1 << domain.grid.shift, cx = Math.floorDiv(x, side) * side, cz = Math.floorDiv(z, side) * side;
            if (!plumbing.stress.anyIn(cx, cz)) return;
            me.alex4386.typhon.core.settings.GeoScale s = scale;
            plumbing.stress.column(cx, cz, (bx, y, bz, cell) -> elevationM.accept(s.elevationM(y + 0.5)));
        }

        @Override
        public double tableM(int x, int z) {
            return water.headM(x, z);
        }

        @Override
        public double temperatureC(int x, double elevationM, int z) {
            return heat.temperatureC(x, y(elevationM), z);
        }

        @Override
        public double excessPa(int x, double elevationM, int z) {
            return volcano == null ? 0 : volcano.plumbing.thermalExcessPa(x, elevationM, z);
        }
    }

    /** A column's ground for the flank search, levels {@code from} to {@code to} of its profile ({@link me.alex4386.typhon.core.products.flank.FlankInputs}). */
    private void flankInputs(long uid, int x, int z, double groundM, double reliefM, int from, int to,
                             me.alex4386.typhon.core.products.flank.FlankStability.ColumnInputs out) {
        WorldVolcano v = volcano(uid);
        if (v == null) return;
        flankGround.scale = v.scale();
        flankGround.crust = v.plumbing.site().crust;
        flankGround.volcano = v;
        flankReader.column(flankGround, x, z, groundM, reliefM, v.settings.get(Settings.STRESS_RESIDUAL_FRICTION), from, to, out);
    }

    /**
     * Uplift of a column the deformation wants and has not written to blocks yet (m): what it wants less the whole
     * blocks written, each the surface length of a block where the column has a scale (products P22c).
     */
    private double flankUpliftNotWrittenM(int x, int z) {
        plumbing.written.wanted(x, z, flankWanted);
        ScaleDomain domain = domainAt(x, z);
        double mpb = domain == null ? 0 : domain.scale.horizontalMetresPerBlock();
        return flankWanted[2] - plumbing.written.writtenUp(x, z) * mpb;
    }

    /**
     * Deletes a volcano and its folder (with what the host keeps in it). Freeze its lava first
     * ({@link LavaField#freezeAll}): lava it still holds is let go as it stands, and is vanilla lava
     * from then on. What froze on the ground stays the world's.
     */
    public void delete(WorldVolcano volcano) {
        if (volcanoes.remove(volcano.record.name) != volcano) return;
        volcanoesChanged();
        volcano.deleted = true;
        products.flank().forget(volcano.record.uid);
        provisional.remove(volcano);
        volcano.plumbing.freeze();
        plumbing.remove(volcano.plumbing);
        for (LavaField field : volcano.lavaFields()) lava.remove(field);
        // its field sections keep their geometry and relax as ordinary rock, at the world's speeds
        for (ScaleDomain domain : new ArrayList<>(domains.all())) if (domain.ownerUid() == volcano.record.uid) domain.follow(settings);
        domains.clearOwner(volcano.record.uid);
        volcano.settings.detach();
        if (store != null) store.volcanoes().delete(volcano.record.name);
    }

    /**
     * Renames a volcano and moves its folder. Region data names it by uid and is not touched.
     *
     * @throws IllegalArgumentException if the name cannot be a volcano's, or is taken in this world
     */
    public void rename(WorldVolcano volcano, String name) {
        String old = volcano.record.name;
        if (old.equals(name)) return;
        String problem = VolcanoFiles.checkName(name);
        if (problem != null) throw new IllegalArgumentException(problem);
        WorldVolcano other = volcanoIgnoringCase(name);
        if (other != null && other != volcano)
            throw new IllegalArgumentException("a volcano named \"" + other.record.name + "\" exists in this world");
        if (store != null) {
            if (old.equalsIgnoreCase(name)) {
                // only the case changes: on a case-insensitive file system the target "exists", so go through a third name
                String between = old + ".renaming";
                store.volcanoes().rename(old, between);
                store.volcanoes().rename(between, name);
            } else {
                store.volcanoes().rename(old, name);
            }
        }
        volcanoes.remove(old);
        volcano.record.name = name;
        volcano.settings.rename(name);
        volcanoes.put(name, volcano);
        volcanoesChanged();
        save(); // the folder has moved already: its file must not go on naming the old one
    }

    /**
     * The ground's deformation moves block columns (products P20c): a column waits while lava lies on
     * it or the deposit ledger owes it blocks; a move starts under the deposits, never through a drawn
     * magma body; after it the ledger's entry, the floor the reads hold (and so the surface model,
     * the terrain and the groundwater), the vents on it and the campaigns near it follow.
     */
    private void moveColumns() {
        me.alex4386.typhon.core.plumbing.DeformationWriter moves = plumbing.written;
        moves.writer = writes;
        writes.guard(express::shown);
        writes.receipt(BlockWriter.MOVE, moves::receipt);
        moves.columns = new me.alex4386.typhon.core.plumbing.DeformationWriter.Columns() {
            @Override
            public boolean start(int x, int z, int[] out) {
                if (lava.taken(x, z)) return false;
                if (!reads.cached(x, z)) {
                    reads.request(x, z, HostWorld.UNKNOWN);
                    return false;
                }
                int floor = reads.state(x, z) == HostWorld.STATE_OPEN ? reads.floorY(x, z, HostWorld.UNKNOWN) : HostWorld.UNKNOWN;
                if (floor == HostWorld.UNKNOWN || !lava.deposits.ready(x, floor, z)) return false;
                me.alex4386.typhon.core.deposit.DepositGround.Column g = lava.deposits.storedIfLoaded(x, floor, z);
                int start = floor;
                if (g != null && g.topY == floor) {
                    if (g.owed > 0) return false;
                    start = Math.min(floor, g.baseY);
                }
                out[0] = start;
                out[1] = floor;
                return true;
            }

            /** The ground at the bottom of the crack, where it is plain ground; else rock. */
            @Override
            public BlockKind fill(int x, int z) {
                BlockKind kind = reads.cached(x, z) ? reads.surfaceKind(x, z) : BlockKind.ROCK;
                return switch (kind) {
                    case SOIL, SAND, GRAVEL, CLAY, SEDIMENT, DENSE_ROCK, ROCK -> kind;
                    default -> BlockKind.ROCK;
                };
            }
        };
        moves.listen(new me.alex4386.typhon.core.plumbing.DeformationListener() {
            @Override
            public void moved(int x, int z, int fromY, int dy) {
                lava.deposits.moved(x, z, fromY, dy);
                // a vent on the column goes with its ground
                for (WorldVolcano v : volcanoOrder) v.columnMoved(x, z, fromY, dy);
                if (!reads.cached(x, z) || reads.state(x, z) != HostWorld.STATE_OPEN) {
                    reads.invalidate(x, z);
                    return;
                }
                int floor = reads.floorY(x, z, HostWorld.UNKNOWN), top = HostWorld.shifted(floor, fromY, dy);
                // the surface model, the terrain and the groundwater are told through the reads' floor observer
                reads.update(x, z, top, reads.water(x, z), reads.surfaceKind(x, z));
                for (WorldVolcano v : volcanoOrder) {
                    me.alex4386.typhon.core.plumbing.Campaign c = v.plumbing.campaign();
                    if (c != null) c.topMoved(x, z, top, v.ventXZ(c.vent));
                }
            }

            /** The floor under a crack is read again: what it holds now (air, water flowed in, a refused block) is the host's to say. */
            @Override
            public void cracked(int x, int z, int topY, boolean opened) {
                reads.invalidate(x, z);
                reads.request(x, z, topY);
            }
        });
    }

    // ---- what the host reports ----

    /** {@link #tick(long, long)} with all of {@code budget.tickMillis}: for a host with one world, and tests. */
    public void tick(long ticks) {
        tick(ticks, (long) (settings.get(Settings.BUDGET_TICK_MILLIS) * 1e6));
    }

    /**
     * One or more server ticks passed: the world's clock runs on at the world's {@code scale.time}
     * and the engines do what is due, within {@code budgetNanos} of wall time (this world's slice of
     * {@code budget.tickMillis}: {@link StepBudget#slices} by {@link EngineSet#dueWork}).
     * Simulation only: nothing here touches the world's blocks, so any thread may call it under the
     * world's lock. It asks the host for its weather ({@link HostWorld#weather}) once: the caller is the
     * thread the host reads its weather on.
     */
    public void tick(long ticks, long budgetNanos) {
        long startNanos = System.nanoTime();
        clockS += Clock.seconds(settings, ticks);
        tickCount++;
        // a value the host keeps, not a block: read here, once, for everything that samples the air this tick
        me.alex4386.typhon.core.platform.Weather now = world.weather();
        weather = now == null ? me.alex4386.typhon.core.platform.Weather.CLEAR : now;
        lava.clock(clockS);
        sliceNanos = budgetNanos;
        service.newTick((int) settings.get(Settings.WATER_SCAN_SECTIONS_PER_TICK));
        for (WorldVolcano volcano : volcanoOrder) volcano.plumbing.enabled = volcano.record.enabled; // hosts set the record
        writes.newTick((int) settings.get(Settings.WORLD_BLOCK_WRITES));
        // the tick owns no chunk: a read of terrain that is not cached is asked for, and made when the world is served
        reads.defer(true);
        try {
            // a save in pieces is a snapshot of one moment: the engines wait for it, and owe the time
            if (savingJob == null) engines.step(clockS, budgetNanos);
        } finally {
            reads.defer(false);
        }
        heat.publish();
        view.publish();
        cells.publish();
        // the inspect tool takes what the engines left of the slice, and at least an eighth of it, so that it always gets on
        long left = budgetNanos == Long.MAX_VALUE ? Long.MAX_VALUE : budgetNanos - (System.nanoTime() - startNanos);
        inspect.tick(tickCount, budgetNanos == Long.MAX_VALUE ? StepBudget.unlimited() : new StepBudget(Math.max(budgetNanos / 8, left)));
        feed.tick(tickCount);
        // like the inspect tool: what the engines left of the slice, and at least an eighth of it (no work without displays).
        // Three such floors can overrun a slice the engines used up by 3/8; a shared floor starved the display planner in
        // the game tests, so they stay until the tick guard says how to re-tune them (flag).
        left = budgetNanos == Long.MAX_VALUE ? Long.MAX_VALUE : budgetNanos - (System.nanoTime() - startNanos);
        bombDisplay.tick(tickCount);
        fountainDisplays();
        pdcDisplay.tick(lava.clockS(), tickCount);
        laharDisplay.tick(lava.clockS(), tickCount);
        // the rafts' display: what the engines left of the slice, and at least a 32nd of it, the parcels near players first (flag)
        left = budgetNanos == Long.MAX_VALUE ? Long.MAX_VALUE : budgetNanos - (System.nanoTime() - startNanos);
        raftDisplays(budgetNanos == Long.MAX_VALUE ? StepBudget.unlimited() : new StepBudget(Math.max(budgetNanos / RAFT_DISPLAY_FLOOR, left)));
        // before the world's jobs: a source pass it starts gets this tick's share
        radiant.tick();
        // what the rafts' display and the radiant pass left of the slice: not what was left before them
        left = budgetNanos == Long.MAX_VALUE ? Long.MAX_VALUE : budgetNanos - (System.nanoTime() - startNanos);
        displays.tick(tickCount, budgetNanos == Long.MAX_VALUE ? StepBudget.unlimited() : new StepBudget(Math.max(budgetNanos / 8, left)));
        if (jobs.pending() > 0) {
            left = budgetNanos == Long.MAX_VALUE ? Long.MAX_VALUE : budgetNanos - (System.nanoTime() - startNanos);
            jobs.run(budgetNanos == Long.MAX_VALUE ? StepBudget.unlimited() : new StepBudget(Math.max(budgetNanos / 8, left)));
        }
    }

    /**
     * Runs tasks on the store's writer thread, after the writes queued before them: the executor of
     * a world job's file work. Inline where the world keeps no writer.
     */
    public java.util.concurrent.Executor ioExecutor() {
        return io != null ? io.executor() : Runnable::run;
    }

    /** Ticks this runtime has run since it was opened. */
    public long tickCount() {
        return tickCount;
    }

    /** Top solid block of a column as the surface model has it (the world's datum where nothing is known). */
    public int surfaceY(int x, int z) {
        return surface.topY(x, z, datumY(x, z));
    }

    /** The datum of the geometry a column is in, else the world's. */
    private int datumY(int x, int z) {
        ScaleDomain domain = domainAt(x, z);
        return domain != null ? domain.scale.datumY() : (int) settings.getOrNaN(Settings.SCALE_DATUM_Y);
    }

    /**
     * Hands the effects the engines made near players to the host, which shows them; players with the
     * mod near one are also sent it. Call after {@link #tick}, under the world lock.
     */
    public void drainEffects(me.alex4386.typhon.core.geo.WorldEffect.Sink sink) {
        me.alex4386.typhon.core.geo.WorldEffect.Sink both = (kind, x, y, z, intensity) -> {
            feed.effect(kind, x, y, z, intensity);
            sink.effect(kind, x, y, z, intensity);
        };
        geo.drainEffects(both);
        products.lightning.drainEffects(both);
        pdcDisplay.drainEffects(both);
        discolouredWater.drainEffects(both);
    }

    /**
     * This tick's share of {@code totalNanos} ({@code budget.tickMillis} of the global layer) for each
     * world: in proportion to the work its engines had due in their last tick, with a floor of 5 %.
     * The shares sum to the total.
     */
    public static long[] slices(WorldRuntime[] worlds, long totalNanos) {
        long[] due = new long[worlds.length], out = new long[worlds.length];
        for (int i = 0; i < worlds.length; i++) due[i] = worlds[i].engines.dueWork();
        StepBudget.slices(totalNanos, due, out);
        return out;
    }

    private StepBudget serveBudget() {
        serveBudget.reset(Math.max(SERVICE_MIN_NANOS, (long) (sliceNanos * SERVICE_SHARE)));
        return serveBudget;
    }

    /**
     * World access for one chunk: the block writes queued there, and the bulk reads, terrain columns,
     * surface probes and climate the engines asked for there. The caller owns the chunk (Folia: a
     * region task; ask {@link #pendingChunks} after {@link #tick}).
     */
    public void serve(int chunkX, int chunkZ) {
        lava.adopt(world, chunkX, chunkZ);
        view.publishHeld();
        service.serve(chunkX, chunkZ, world, serveBudget());
        geo.serve(world, chunkX, chunkZ);
        cells.publish();
    }

    /** Chunks with work for {@link #serve}: a host with region threads schedules one call for each after {@link #tick}. */
    public void pendingChunks(java.util.function.LongConsumer chunkKeys) {
        service.pendingChunks(chunkKeys);
        lava.pendingChunks(chunkKeys);
        geo.pendingChunks(chunkKeys);
    }

    /**
     * A hydrothermal explosion threw out its cap: its crater is dug, what was in it is thrown out as
     * ejecta through the bomb field (products plan P5), and the volcano whose ground it is tells the host.
     */
    public void hydrothermalExplosion(me.alex4386.typhon.core.water.Groundwater.Explosion e) {
        // the cap leaves at once; the ejecta's blocks wait until the crater is written, so the dig does not take them for ground
        if (geo.crater(e, () -> products.bombs().craterDug(e.x(), e.z()))) blast(e);
        plumbing.explosion(e);
    }

    /**
     * A phreatomagmatic explosion widened its vent's crater (products plan P14b): the ring between the
     * old cone and the new is dug, and its rock thrown out through the bomb field, landing once the crater
     * is written: as tuff on the ring, as the crater's loose fill within it (products maar-fill).
     */
    private void phreatomagmaticCrater(long uid, int x, int topY, int z, me.alex4386.typhon.core.products.ExplosionCrater.Blast b, double steamPa,
                                       double steamK, me.alex4386.typhon.core.settings.GeoScale scale,
                                       me.alex4386.typhon.core.settings.SettingsLayer volcano) {
        if (!geo.crater(x, z, b.radiusM(), b.coneDepthM(), b.oldRadiusM(), b.oldDepthM(), () -> products.bombs().craterDug(x, z))) return;
        double clock = lava.clockS();
        me.alex4386.typhon.core.physics.Column.Air air = me.alex4386.typhon.core.physics.Column.Air.of(atmosphere.column(x, z), atmosphere.input(), x, z,
                scale.elevationM(topY), clock == clock ? clock : 0);
        products.bombs().blast(x, topY, z, b.coneDepthM(), b.radiusM(), b.dugM3() * me.alex4386.typhon.core.products.BombField.LITHIC_DENSITY, steamPa,
                steamK, me.alex4386.typhon.core.platform.BlockKind.TUFF, b.radiusM(), air, scale, volcano);
    }

    /**
     * A vent's crater floor sank into the room its explosions emptied under it (products maar-fill): the ground within the
     * crater is lowered, and the room's {@code kg} thrown out from {@code fromDepthM} under the floor through the bomb field,
     * landing once that is written: as tuff on the ring, as the crater's loose fill within it.
     */
    private void craterSank(int x, int topY, int z, double radiusM, double sinkM, double fromDepthM, double kg, double steamPa, double steamK,
                            me.alex4386.typhon.core.settings.GeoScale scale, me.alex4386.typhon.core.settings.SettingsLayer volcano) {
        if (!geo.crater(x, z, radiusM, sinkM, radiusM, 0, () -> products.bombs().craterDug(x, z))) return;
        double clock = lava.clockS();
        me.alex4386.typhon.core.physics.Column.Air air = me.alex4386.typhon.core.physics.Column.Air.of(atmosphere.column(x, z), atmosphere.input(), x, z,
                scale.elevationM(topY), clock == clock ? clock : 0);
        products.bombs().blast(x, topY, z, Math.max(sinkM, fromDepthM), radiusM, kg, steamPa, steamK, me.alex4386.typhon.core.platform.BlockKind.TUFF,
                radiusM, air, scale, volcano);
    }

    /** The ejecta of a hydrothermal explosion: thrown through the bomb field. */
    private void blast(me.alex4386.typhon.core.water.Groundwater.Explosion e) {
        ScaleDomain domain = domainAt(e.x(), e.z());
        if (domain != null) {
            me.alex4386.typhon.core.settings.GeoScale scale = domain.scale;
            double groundM = scale.elevationM(e.y() + 1), clock = lava.clockS();
            me.alex4386.typhon.core.physics.Column.Air air = me.alex4386.typhon.core.physics.Column.Air.of(atmosphere.column(e.x(), e.z()),
                    atmosphere.input(), e.x(), e.z(), groundM, clock == clock ? clock : 0);
            // the water over the focus stands to the ground (flag: a hot-spring field; a deeper table lowers it)
            double hydrostatic = me.alex4386.typhon.core.water.Groundwater.WATER_DENSITY * me.alex4386.typhon.core.heat.Hydrothermal.GRAVITY
                    * e.focusDepthM();
            products.bombs().blast(e.x(), e.y() + 1, e.z(), e.focusDepthM(), e.craterRadiusM(), e.overpressurePa(), hydrostatic, air, scale,
                    settings);
        }
    }

    /**
     * Hands the bomb hits fired since the last drain to the host, which applies them where each target is: at
     * most {@code world.blockWrites} a call, oldest first, the rest on the next. Under the world lock, after {@link #tick}.
     */
    public void drainHits(me.alex4386.typhon.core.products.BombHit.Sink sink) {
        // a hit may break a block, light one and play a sound: at most a tick's block writes of them, the rest next tick
        products.bombs().drainHits(sink, (int) settings.get(Settings.WORLD_BLOCK_WRITES));
    }

    /**
     * Hands the air blasts of the explosions since the last drain to the host (products P17d), which applies
     * {@link me.alex4386.typhon.core.products.BlastHarm} to the players and mobs near its players, on the thread that owns each.
     * Only while {@code effects.blastHarm} is on. Under the world lock, after {@link #tick}.
     */
    public void drainBlasts(me.alex4386.typhon.core.products.Blasts.Sink sink) {
        products.blasts.drain(sink);
    }

    /**
     * Hands the blocks radiant heat has brought to ignition to the host, which sets the fire where each
     * one is ({@link me.alex4386.typhon.core.radiant.RadiantIgnition.Event}): at most
     * {@code world.blockWrites} a call, oldest first, the rest on the next. Under the world lock, after {@link #tick}.
     */
    public void drainIgnitions(me.alex4386.typhon.core.radiant.RadiantIgnition.Sink sink) {
        radiant.ignition.drain(sink, (int) settings.get(Settings.WORLD_BLOCK_WRITES));
    }

    /** Most products events kept for the hosts; older ones go (a host that never drains them keeps no more). */
    static final int MAX_PRODUCT_EVENTS = 256;

    private void productEvent(Object e) {
        if (productEvents.size() >= MAX_PRODUCT_EVENTS) productEvents.poll();
        productEvents.add(e);
    }

    /**
     * Hands the products events since the last call to a host (products P26f, P22e): {@code Lahars.Started},
     * {@code Jokulhlaups.Flood} and {@code FlankFailure}. Under the world lock.
     */
    public void drainProductEvents(java.util.function.Consumer<Object> sink) {
        while (!productEvents.isEmpty()) sink.accept(productEvents.poll());
    }

    /** Where players are (blocks): what is nearest to one is written first, and what is near one is shown and heard. */
    public void viewers(int n, int[] xs, int[] ys, int[] zs) {
        express.viewers(n, xs, zs);
        geo.viewers(n, xs, ys, zs);
    }

    /** {@link #serve} for every chunk with queued work: for hosts where one thread owns the whole world. Call right after {@link #tick}. */
    public void serveAll() {
        // stored lava is taken up chunk by chunk, with a share of its own as large as the serve's
        adoptBudget.reset(Math.max(SERVICE_MIN_NANOS, (long) (sliceNanos * SERVICE_SHARE)));
        lava.adopt(world, adoptBudget);
        view.publishHeld();
        // terrain read again with what the take-up left of its share (a tile at least)
        lava.refreshTerrain(adoptBudget);
        StepBudget budget = serveBudget();
        service.serveAll(world, budget);
        geo.serveAll(world);
        // with what the serve left, and a column at least: it reads blocks anywhere, so only where one thread owns the world
        stepLavaScans(budget);
        cells.publish();
    }

    /**
     * A block changed by anything but the core's own writes. Its {@code palette.cells} entry is
     * dropped: what is there now was not placed by Typhon, even where it has the same id.
     */
    public void blockChanged(int x, int y, int z) {
        blockChanged(x, y, z, Long.MAX_VALUE);
    }

    /**
     * {@link #blockChanged(int, int, int)} for a change the host noted earlier: the entry is dropped
     * only if no entry of its section changed after {@code entriesSince} ({@link PaletteCells#stamp}
     * when the change was noted), so a block core booked again since keeps its new entry.
     * {@link Long#MIN_VALUE} keeps the entry: for a block that falls, whose entry its host moves itself.
     */
    public void blockChanged(int x, int y, int z, long entriesSince) {
        if (entriesSince != Long.MIN_VALUE) cells.dropUnchangedSince(x, y, z, entriesSince);
        reads.blockChanged(x, y, z);
        engines.blockChanged(x, y, z);
    }

    /** A column of sections loaded (hosts with column chunks): every section of the vertical range. */
    public void chunkLoaded(int cx, int cz) {
        reads.chunkLoaded(cx, cz);
        int min = world.minY(), max = world.maxY();
        // a host without a vertical range reports sections: sectionLoaded
        if (min != HostWorld.UNKNOWN && max != HostWorld.UNKNOWN) {
            // the stored stand-ins of the column are read first, so the store checks them with the rest
            cells.columnLoaded(cx, cz, min >> Keys.SECTION_SHIFT, (max - 1) >> Keys.SECTION_SHIFT);
            if (store != null) store.columnLoaded(cx, cz, min >> Keys.SECTION_SHIFT, (max - 1) >> Keys.SECTION_SHIFT, world);
        }
        lava.columnLoaded(cx, cz);
        lava.deposits.columnLoaded(cx, cz);
        plumbing.written.columnLoaded(cx, cz);
        products.deposits().chunkLoaded(cx, cz);
        succession.chunkLoaded(cx, cz);
        service.chunkLoaded(cx, cz); // only a flag: nothing is read in the load path
    }

    /**
     * One 16³ section loaded (hosts with cubic chunks). Only what that section can change is looked
     * at again: the stored data of that section, and the cached columns whose surface is in it or unknown.
     */
    public void sectionLoaded(int sx, int sy, int sz) {
        reads.sectionLoaded(sx, sy, sz);
        cells.sectionLoaded(sx, sy, sz);
        if (store != null) store.sectionLoaded(Keys.section(sx, sy, sz), world);
        lava.columnLoaded(sx, sz);
        lava.deposits.columnLoaded(sx, sz);
        plumbing.written.columnLoaded(sx, sz);
        products.deposits().chunkLoaded(sx, sz);
        succession.sectionLoaded(sx, sy, sz);
        service.chunkLoaded(sx, sz);
    }

    public void chunkUnloaded(int cx, int cz) {
        reads.chunkUnloaded(cx, cz);
        radiant.sections.chunkUnloaded(cx, cz);
        products.deposits().chunkUnloaded(cx, cz);
        succession.chunkUnloaded(cx, cz);
        windows.chunkUnloaded(cx, cz);
        cells.columnUnloaded(cx, cz);
        int min = world.minY(), max = world.maxY();
        if (min != HostWorld.UNKNOWN && max != HostWorld.UNKNOWN)
            for (int sy = min >> Keys.SECTION_SHIFT; sy <= (max - 1) >> Keys.SECTION_SHIFT; sy++) engines.sectionUnloaded(Keys.section(cx, sy, cz));
    }

    /** One 16³ section unloaded (hosts with cubic chunks): the cached columns whose surface was in it are forgotten. */
    public void sectionUnloaded(int sx, int sy, int sz) {
        reads.sectionUnloaded(sx, sy, sz);
        engines.sectionUnloaded(Keys.section(sx, sy, sz));
    }

    /**
     * Every erupting fountain as displays for players without the mod (P10d): a pipe's one box, a
     * fissure's one per segment that carries flow, on the floor of its own column where that is read
     * (the vent's floor elsewhere). Nothing while no player is reported.
     */
    private void fountainDisplays() {
        me.alex4386.typhon.core.products.FountainDisplay draw = fountainDisplay;
        int cap = draw.cap();
        if (cap > 0 && !displays.viewers().isEmpty()) {
            List<me.alex4386.typhon.core.products.FountainDisplay.Part> parts = new java.util.ArrayList<>();
            for (WorldVolcano volcano : volcanoes.values()) {
                GeoScale scale = volcano.scale();
                for (WorldVolcano.Vent vent : volcano.vents()) {
                    me.alex4386.typhon.core.plumbing.ConduitState c = volcano.plumbing.conduit(vent.name());
                    if (c == null || !c.system.erupting || c.lastOutput == null || !(c.lastOutput.fountainHeightM > 0)) continue;
                    double height = scale.metresToBlocks(c.lastOutput.fountainHeightM);
                    int floor = volcano.ventFloor(vent);
                    List<me.alex4386.typhon.core.products.FountainDisplay.Piece> pieces;
                    if (c.segments().isEmpty()) {
                        pieces = List.of(me.alex4386.typhon.core.products.FountainDisplay.pipe(vent.x() + 0.5, floor + 1, vent.z() + 0.5,
                                scale.metresToBlocks(2 * c.radiusM), height));
                    } else {
                        parts.clear();
                        List<me.alex4386.typhon.core.plumbing.Segment> segments = c.segments();
                        for (int i = 0; i < segments.size(); i++) {
                            me.alex4386.typhon.core.plumbing.Segment s = segments.get(i);
                            double own = c.fountainHeightM(i);
                            if (c.share(s) > 0 && own > 0)
                                parts.add(new me.alex4386.typhon.core.products.FountainDisplay.Part(s.x, s.z, scale.metresToBlocks(s.lengthM),
                                        scale.metresToBlocks(s.widthM), scale.metresToBlocks(own)));
                        }
                        pieces = me.alex4386.typhon.core.products.FountainDisplay.curtain(parts, c.strikeRad, floor + 1, cap);
                        java.util.ArrayList<me.alex4386.typhon.core.products.FountainDisplay.Piece> footed = new java.util.ArrayList<>(pieces.size());
                        for (me.alex4386.typhon.core.products.FountainDisplay.Piece p : pieces) {
                            int px = (int) Math.floor(p.x()), pz = (int) Math.floor(p.z());
                            int f = reads.cached(px, pz) && reads.state(px, pz) == HostWorld.STATE_OPEN ? reads.floorY(px, pz, HostWorld.UNKNOWN) : HostWorld.UNKNOWN;
                            footed.add(f == HostWorld.UNKNOWN ? p
                                    : new me.alex4386.typhon.core.products.FountainDisplay.Piece(p.x(), f + 1, p.z(), p.length(), p.thickness(),
                                            p.height(), p.strikeRad()));
                        }
                        pieces = footed;
                    }
                    draw.fountain(volcano.uid() + "/" + vent.name(), pieces, tickCount);
                }
            }
        }
        draw.end();
    }

    /**
     * The water's surface at a column: the top of its highest water block, or {@link HostWorld#UNKNOWN} where no water
     * stands. The world reads where they hold the column, else the sea level where an observation saw water or the terrain
     * lies below it. Reads nothing that is not cached.
     */
    public int waterTopY(int x, int z) {
        if (reads.cached(x, z) && reads.state(x, z) == HostWorld.STATE_OPEN) {
            int water = reads.water(x, z), floor = reads.floorY(x, z, HostWorld.UNKNOWN);
            return water > 0 && floor != HostWorld.UNKNOWN ? floor + 1 + water : HostWorld.UNKNOWN;
        }
        int sea = world.seaLevel();
        if (sea == HostWorld.UNKNOWN) return HostWorld.UNKNOWN;
        if (surface.observed(x, z)) return surface.wet(x, z) ? sea : HostWorld.UNKNOWN;
        double y = terrain.surfaceY(x, z);
        return y == y && y < sea ? sea : HostWorld.UNKNOWN;
    }

    /**
     * The rafts' display gets at least this part of a tick's slice (its reciprocal), when the engines used up the slice: a
     * floor, so that the rafts near players keep moving. A performance choice, flagged: 1/32 of 2 ms is about 60 µs.
     */
    static final int RAFT_DISPLAY_FLOOR = 32;

    /**
     * Pumice rafts as displays and each player's standable tops (products P15d); every {@link
     * me.alex4386.typhon.core.products.DiscolouredWater#PERIOD_TICKS}, the discoloured water over each vent whose submarine
     * fountain falls back now.
     */
    private void raftDisplays(StepBudget budget) {
        me.alex4386.typhon.core.products.Rafts rafts = products.rafts();
        if (rafts != null)
            raftDisplay.tick(rafts, displays.viewers(), settings.enabled(Settings.DISPLAY_RAFT_FOOTING), tickCount, budget);
        if (!me.alex4386.typhon.core.products.DiscolouredWater.due(tickCount) || displays.viewers().isEmpty()) return;
        for (WorldVolcano volcano : volcanoes.values()) {
            GeoScale scale = volcano.scale();
            for (WorldVolcano.Vent vent : volcano.vents()) {
                me.alex4386.typhon.core.plumbing.ConduitState c = volcano.plumbing.conduit(vent.name());
                if (c == null || !c.system.erupting || c.lastOutput == null || !(c.lastOutput.submarineFountainKgPerS > 0)) continue;
                int top = waterTopY(vent.x(), vent.z());
                if (top == HostWorld.UNKNOWN) continue;
                discolouredWater.vent(vent.x() + 0.5, top, vent.z() + 0.5, Math.max(1, scale.metresToBlocks(c.lastOutput.submarineRunoutM)),
                        displays.viewers());
            }
        }
    }

    /** What the radiant field reads of this world, on its thread under its lock. */
    private final class RadiantWorld implements me.alex4386.typhon.core.radiant.RadiantField.World {
        private final me.alex4386.typhon.core.atmos.Atmosphere.Sample sample = new me.alex4386.typhon.core.atmos.Atmosphere.Sample();

        @Override
        public double clockS() {
            return lava.clockS();
        }

        @Override
        public long tickCount() {
            return tickCount;
        }

        @Override
        public LavaWorld lava() {
            return lava;
        }

        @Override
        public GeoScale scaleAt(int x, int z) {
            ScaleDomain domain = domainAt(x, z);
            return domain == null ? null : domain.scale;
        }

        @Override
        public int floorY(int x, int z) {
            return reads.cached(x, z) && reads.state(x, z) == HostWorld.STATE_OPEN ? reads.floorY(x, z, HostWorld.UNKNOWN) : HostWorld.UNKNOWN;
        }

        @Override
        public void vents(me.alex4386.typhon.core.radiant.RadiantField.VentSink sink) {
            for (WorldVolcano volcano : volcanoes.values()) {
                for (WorldVolcano.Vent vent : volcano.vents()) {
                    me.alex4386.typhon.core.plumbing.ConduitState c = volcano.plumbing.conduit(vent.name());
                    if (c == null || !c.system.erupting || c.lastOutput == null || !(c.lastOutput.fountainHeightM > 0)) continue;
                    double exitK = c.lastOutput.exitTemperatureK;
                    if (!(exitK > 0)) exitK = (c.magma() != null ? c.magma() : volcano.plumbing.site().supply).temperatureK();
                    int floor = volcano.ventFloor(vent);
                    if (!c.segments().isEmpty()) {
                        curtains(c, floor, exitK, volcano.scale(), sink);
                        continue;
                    }
                    sink.vent(vent.x(), floor + 1, vent.z(), c.radiusM, c.lastOutput.fountainHeightM, exitK,
                            airC(vent.x(), vent.z()), volcano.scale());
                }
            }
        }

        /**
         * A fissure's fountain (P10d): one curtain per segment that carries flow, on the floor of its own
         * column (the vent's where that is not known), its length along the strike, its slot as thick,
         * as high as its own slot's fountain. An end is open where no other segment that fountains touches it
         * along the strike.
         */
        private void curtains(me.alex4386.typhon.core.plumbing.ConduitState c, int ventFloor, double exitK, GeoScale scale,
                me.alex4386.typhon.core.radiant.RadiantField.VentSink sink) {
            java.util.List<me.alex4386.typhon.core.plumbing.Segment> segments = c.segments();
            double cos = Math.cos(c.strikeRad), sin = Math.sin(c.strikeRad), bm = scale.metresPerBlock();
            for (int i = 0; i < segments.size(); i++) {
                me.alex4386.typhon.core.plumbing.Segment s = segments.get(i);
                double height = c.fountainHeightM(i);
                if (!(c.share(s) > 0) || !(height > 0)) continue;
                double along = s.x * cos + s.z * sin;
                int ends = me.alex4386.typhon.core.radiant.RadianceSources.Copy.Curtain.OPEN_BOTH;
                for (int j = 0; j < segments.size(); j++) {
                    me.alex4386.typhon.core.plumbing.Segment o = segments.get(j);
                    if (o == s || !(c.share(o) > 0) || !(c.fountainHeightM(j) > 0)) continue;
                    double gap = o.x * cos + o.z * sin - along, touch = 1.01 * (s.lengthM + o.lengthM) / 2 / bm;
                    if (gap > 0 && gap <= touch) ends &= ~me.alex4386.typhon.core.radiant.RadianceSources.Copy.Curtain.OPEN_END;
                    if (gap < 0 && -gap <= touch) ends &= ~me.alex4386.typhon.core.radiant.RadianceSources.Copy.Curtain.OPEN_START;
                }
                int floor = floorY(s.blockX(), s.blockZ());
                if (floor == HostWorld.UNKNOWN) floor = ventFloor;
                sink.curtain(new me.alex4386.typhon.core.radiant.RadianceSources.Copy.Curtain(s.x, floor + 1, s.z, s.lengthM, s.widthM,
                        c.strikeRad, ends, height, exitK, airC(s.blockX(), s.blockZ()), scale));
            }
        }

        @Override
        public me.alex4386.typhon.core.terrain.TerrainView terrain() {
            return terrain.snapshot();
        }

        @Override
        public void air(int x, int y, int z, double[] out) {
            ScaleDomain domain = domainAt(x, z);
            double heightM = domain == null ? 0 : domain.scale.elevationM(y);
            double clock = lava.clockS();
            atmosphere.sample(x, z, heightM, clock == clock ? clock : 0, sample);
            out[0] = sample.temperatureK - 273.15;
            out[1] = sample.humidity;
        }

        @Override
        public int minY() {
            return world.minY();
        }

        @Override
        public int maxY() {
            return world.maxY();
        }

        @Override
        public void requestSection(long sectionKey) {
            service.requestSection(sectionKey, 1);
        }

        @Override
        public JobScheduler jobs() {
            return jobs;
        }

        @Override
        public java.util.concurrent.Executor workers() {
            return me.alex4386.typhon.core.job.WorkerPool.shared();
        }
    }

    // ---- saving ----

    /**
     * The save hook for a world that is going away, a server that stops and an explicit save: writes
     * what changed since the last save (regions, volcanoes, world.json) and nothing else, at once. A
     * save in pieces under way is finished first. Hosts save running worlds with {@link #saveInPieces}.
     *
     * @return what was written, or null for a world without a save directory
     */
    public SaveReport save() {
        if (store == null || closed) return null;
        SaveJob job = new SaveJob();
        while (!job.step(StepBudget.unlimited())) {
            // all of it, at once
        }
        return job.result();
    }

    /**
     * The save hook of a running world (the host's world save): the same save as {@link #save}, taken
     * in pieces within the tick's budget, the files encoded and written on the store's writer. While it
     * is taken the engines do not step: the snapshot is of one moment, and the clock goes on; the
     * engines catch up on the time after it, as after any tick their budget did not cover. A second
     * call while one is under way gives that one.
     *
     * @return the save's handle, done when the last file is queued; null for a world without a save directory
     */
    public JobHandle<SaveReport> saveInPieces() {
        if (store == null || closed) return null;
        if (saving != null && savingJob != null) return saving;
        SaveJob job = new SaveJob();
        saving = jobs.submit(job.withPriority(me.alex4386.typhon.core.job.Priority.HIGH));
        saving.whenFinished(h -> saving = null);
        return saving;
    }

    /** Set by {@link #close} for its save. */
    private boolean closing;

    /** The save in pieces under way, or null. */
    private JobHandle<SaveReport> saving;
    /** Its job, which {@link #save} finishes at once. */
    private SaveJob savingJob;

    /** Whether a save in pieces is under way: the engines wait for it. */
    public boolean saving() {
        return savingJob != null;
    }

    /**
     * A save, a piece at a time: what the engines and the lava mark for it, then each volcano's file,
     * then the regions one by one, then world.json and the books.
     */
    private final class SaveJob implements me.alex4386.typhon.core.job.ResumableJob<SaveReport> {
        private int phase, at;
        private List<WorldVolcano> list;
        private WorldStore.Save save;
        private SaveReport report;
        private boolean finished;

        SaveJob() {
            // a save at once finishes the save in pieces under way: what that one took is not taken twice
            if (savingJob != null && savingJob != this) {
                SaveJob other = savingJob;
                while (!other.step(StepBudget.unlimited())) {
                    // the rest of it
                }
            }
            savingJob = this;
        }

        @Override
        public String name() {
            return "save";
        }

        @Override
        public boolean step(StepBudget budget) {
            if (finished) return true;
            if (closed) {
                // closed meanwhile: close saved everything already
                finished = true;
                done();
                return true;
            }
            while (true) {
                switch (phase) {
                    case 0 -> {
                        // each engine marks its dirty regions and prunes: a piece each
                        if (at < engines.engines().size()) {
                            if (engines.engines().get(at).beforeSave(budget)) at++;
                            budget.work(StepBudget.SAMPLE);
                            break;
                        }
                        lava.beforeSave();
                        // the clock of a world that holds nothing is nobody's time: such a world is never written
                        if (!volcanoes.isEmpty() || !domains.all().isEmpty()) store.world().clockS(clockS);
                        if (domains.dirty()) store.world().domains(domains.toJson());
                        store.world().heatBudget(heat.budget.isZero() ? null : heat.budget.toJson());
                        if (caves.dirty()) store.world().lavaPockets(caves.toJson());
                        store.world().gasBudgets(gas.budgetsToJson());
                        store.world().craters(geo.cratersToJson());
                        // the rafts' parcels as they are now, written over the next steps (phase 1)
                        products.rafts().beginSave();
                        if (products.bombs() != null) store.world().bombs(products.bombs().toJson());
                        store.world().settings(settings.overrides());
                        // a volcano.json that could not be written is written again, whether the volcano changed since or not
                        for (String name : store.volcanoes().takeFailed()) {
                            WorldVolcano volcano = volcanoes.get(name);
                            if (volcano != null) volcano.unsaved();
                        }
                        list = new ArrayList<>(volcanoes.values());
                        phase = 1;
                        at = 0;
                        budget.work(StepBudget.SAMPLE);
                    }
                    case 1 -> {
                        com.google.gson.JsonArray rafts = products.rafts().saveSome(budget);
                        if (rafts == null) return false;
                        store.world().rafts(rafts);
                        phase = 2;
                    }
                    case 2 -> {
                        // a volcano's file is made a tree here and its text on the writer
                        if (at < list.size()) {
                            WorldVolcano volcano = list.get(at++);
                            if (!volcano.deleted && volcano.sync()) store.volcanoes().write(volcano.record);
                            budget.work(StepBudget.SAMPLE);
                            break;
                        }
                        save = store.beginSave();
                        phase = 3;
                    }
                    case 3 -> {
                        if (!store.saveSome(save, budget.timed() ? budget : null)) return false;
                        phase = 4;
                    }
                    default -> {
                        report = store.finishSave(save);
                        if (report.failures() > 0)
                            io.log(Level.ERROR, "Typhon could not write " + report.failures() + " file(s) of world \"" + settings.name()
                                    + "\"; the files of the save before are still there");
                        // a world that closes drops every region anyway: looking for the idle ones only held its close up
                        if (!closing) store.unloadIdle(IDLE_NANOS);
                        heat.afterSave();
                        water.afterSave();
                        gas.afterSave();
                        geo.afterSave();
                        finished = true;
                        done();
                        return true;
                    }
                }
                if (budget.spent()) return false;
            }
        }

        private void done() {
            if (savingJob == this) savingJob = null;
        }

        @Override
        public SaveReport result() {
            return report;
        }

        @Override
        public void cancel() {
            // dropped by close: close saves at once, which takes what this one had not
            done();
        }
    }

    /**
     * Makes the block writes still queued, saves (the files are written on the store's writer; a read
     * of one waits for it), and takes the world's layers out of the settings tree.
     */
    @Override
    public void close() {
        if (closed) return;
        // what the engines hold as written has to be in the blocks when they are saved: lava whose
        // write was still queued would otherwise be missing from the world when it opens again.
        // A section this thread may not touch refuses its writes, and the receipts say so.
        writes.flushAll(world);
        // tephra being booked into chunks goes back to the raster, which is saved
        products.deposits().close();
        // the ash in the air leaves the view: nothing reads a closed world's fog or breath
        if (products.air() != null) {
            products.air().close();
            view.publish();
        }
        closing = true;
        save();
        closed = true;
        jobs.clear();
        products.close();
        if (store != null) store.close();
        for (WorldVolcano volcano : new ArrayList<>(volcanoes.values())) volcano.settings.detach();
        settings.detach();
    }

    public boolean closed() {
        return closed;
    }
}
