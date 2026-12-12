package me.alex4386.plugin.typhon;

import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.plumbing.SiteSurvey;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;
import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.VolcanoManager;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogClass;
import me.alex4386.plugin.typhon.volcano.utils.VolcanoNamer;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVent;
import me.alex4386.typhon.core.job.Jobs;
import me.alex4386.typhon.core.job.ResumableJob;
import me.alex4386.typhon.core.job.StepBudget;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;

import java.io.File;
import java.util.*;

/**
 * Gaia places new volcanoes in the enabled worlds, {@link #spacing} blocks apart, at the best
 * elevated lava pocket the cave observer has seen ({@link SiteSurvey}). It only gives a volcano its
 * magma (composition, water, supply rate); what that magma does is up to the volcano's magma system.
 */
public class TyphonGaia {
    public static int spacing = 4000;
    public static Set<World> enabledWorlds = new HashSet<>();

    public static int scheduleId = -1;
    /** How often to look whether an enabled world has grown enough for another volcano (ticks). */
    public static long interval = 20 * 60 * 60;

    public static void initialize() {
        if (scheduleId == -1) scheduleId = TyphonScheduler.registerGlobalTask(TyphonGaia::runVolcanoSpawn, interval);
    }

    public static void shutdown() {
        if (scheduleId >= 0) {
            TyphonScheduler.unregisterTask(scheduleId);
            scheduleId = -1;
        }
    }

    public static void setWorldEnabled(World world, boolean enabled) {
        if (enabled) enabledWorlds.add(world);
        else enabledWorlds.remove(world);
        saveConfig();
    }

    public static void loadConfig(FileConfiguration config) {
        enabledWorlds.clear();
        for (String worldString : config.getStringList("gaia.worlds")) {
            World world = Bukkit.getWorld(worldString);
            if (world != null) enabledWorlds.add(world);
        }
        spacing = config.getInt("gaia.spacing", 4000);

        TyphonPlugin.logger.log(VolcanoLogClass.GAIA, "Loaded Gaia enabled worlds! " + enabledWorlds.size() + " worlds loaded.");
    }

    public static void saveConfig() {
        List<String> worldRawStrings = new ArrayList<>();
        for (World world : enabledWorlds) worldRawStrings.add(world.getName());

        TyphonPlugin.plugin.getConfig().set("gaia.worlds", worldRawStrings);
        TyphonPlugin.plugin.getConfig().set("gaia.spacing", spacing);
        TyphonPlugin.plugin.saveConfig();
    }

    public static long getAdequateVolcanoCount(World world) {
        return adequateCount(TyphonUtils.getAllChunkFiles(world).size());
    }

    /** One volcano per spacing squared of generated area (a region file is 512 x 512 blocks), and one more. */
    static long adequateCount(long regionFiles) {
        return regionFiles * 512L * 512L / ((long) spacing * spacing) + 1;
    }

    public static boolean isTooCloseToAVolcano(Location location) {
        return tooClose(location.getWorld(), location.getBlockX(), location.getBlockZ());
    }

    /**
     * Whether a column is within the spacing of a vent's crater rim, from the stored coordinates of
     * the vents: nothing of the world is read.
     */
    static boolean tooClose(World world, int x, int z) {
        for (Volcano volcano : TyphonPlugin.listVolcanoes.values()) {
            if (volcano.location.getWorld() == null || !volcano.location.getWorld().equals(world)) continue;
            for (VolcanoVent vent : volcano.manager.getVents()) {
                Location l = vent.location;
                if (l == null) continue;
                double d = Math.hypot(l.getX() - x, l.getZ() - z) - vent.craterRadius;
                if (d < spacing) return true;
            }
        }
        return false;
    }

    /** Set while an hourly run looks for sites, so that runs do not overlap. */
    private static final java.util.concurrent.atomic.AtomicBoolean spawning = new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * Every enabled world gets the volcanoes its generated area calls for, one site search at a time
     * (each sees the volcanoes the one before made). Nothing runs here: the searches are jobs.
     */
    public static void runVolcanoSpawn() {
        if (!spawning.compareAndSet(false, true)) return;
        List<World> worlds = new ArrayList<>(enabledWorlds);
        spawnWorlds(worlds, 0);
    }

    private static void spawnWorlds(List<World> worlds, int i) {
        if (i >= worlds.size()) {
            spawning.set(false);
            return;
        }
        World world = worlds.get(i);
        File folder = new File(world.getWorldFolder(), "region");
        // the region folder is listed on a worker, never on the server thread
        TyphonWork.QUEUE.submit(Jobs.offThread(TyphonWork.WORKERS, () -> regionNames(folder)).named("gaia count"))
                .whenFinished(h -> {
                    long have = VolcanoManager.getVolcanoesOnWorld(world).size();
                    long missing = h.succeeded() ? adequateCount(h.result().size()) - have : 0;
                    spawnMany(world, missing, () -> spawnWorlds(worlds, i + 1));
                });
    }

    private static void spawnMany(World world, long left, Runnable then) {
        if (left <= 0) {
            then.run();
            return;
        }
        spawnRandomVolcano(world, made -> {
            if (made == null) then.run();
            else spawnMany(world, left - 1, then);
        });
    }

    /** The names of the region files ({@code r.<x>.<z>.mca}) in a folder, sorted. Any thread. */
    static List<String> regionNames(File folder) {
        File[] files = folder.listFiles();
        List<String> names = new ArrayList<>();
        if (files != null) for (File f : files) if (!f.isDirectory() && f.getName().endsWith(".mca")) names.add(f.getName());
        names.sort(Comparator.naturalOrder());
        return names;
    }

    /**
     * Looks for a site and makes a volcano there; {@code done} is told the volcano, or null when no
     * place was found. A volcano Gaia makes runs itself: its plumbing is given the years of
     * {@code gaia.siteAge} to live through (a sprint, in the background), so that what players find
     * has a history. The site is the best elevated lava pocket seen so far that keeps the spacing;
     * only while none is known, a column drawn from the world's seed.
     *
     * <p>All of it is jobs: the region folder is listed on a worker, the draws are tried a budget's
     * worth at a time against the stored vent coordinates (no block is read), the chosen column's
     * chunk is loaded by the server's asynchronous chunk system, and the volcano is made on the thread
     * that owns that chunk.
     */
    public static void spawnRandomVolcano(World world, java.util.function.Consumer<Volcano> done) {
        File folder = new File(world.getWorldFolder(), "region");
        int made = VolcanoManager.getActiveVolcanoesOnWorld(world).size();
        ResumableJob<int[]> search = Jobs.offThread(TyphonWork.WORKERS, () -> regionNames(folder))
                .then(names -> new SiteSearch(world, names, made)).named("gaia site");
        TyphonWork.QUEUE.submit(search).whenFinished(h -> {
            int[] site = h.succeeded() ? h.result() : null;
            if (site == null) {
                done.accept(null);
                return;
            }
            TyphonWork.QUEUE.submit(new SiteCreate(world, site).at(TyphonWork.at(world, site[0], site[2])).named("gaia create"))
                    .whenFinished(c -> done.accept(c.succeeded() ? c.result() : null));
        });
    }

    /** The column of a site: {x, y, z, seeded (1) or a lava pocket (0)}; null when none keeps the spacing. */
    private static final class SiteSearch implements ResumableJob<int[]> {
        private final World world;
        private final List<String> regions;
        private final int made;
        private final long seed;
        private int attempt = -1;
        private int[] site;

        SiteSearch(World world, List<String> regions, int made) {
            this.world = world;
            this.regions = regions;
            this.made = made;
            this.seed = world.getSeed();
        }

        @Override
        public boolean step(StepBudget budget) {
            if (attempt < 0) {
                attempt = 0;
                site = pocket();
                budget.work(16);
                if (site != null) return true;
            }
            for (; attempt < 999; attempt++) {
                if (budget.spent()) return false;
                budget.work(4);
                int[] column = seededColumn(attempt);
                if (column == null || tooClose(world, column[0], column[2])) continue;
                site = column;
                return true;
            }
            return true;
        }

        /** The best elevated lava pocket the cave observer has seen that keeps the spacing, or null. */
        private int[] pocket() {
            WorldRuntime runtime = TyphonWorlds.opened(world);
            if (runtime == null) return null;
            SiteSurvey.Candidate best;
            synchronized (runtime) {
                List<WorldVolcano> volcanoes = new ArrayList<>(runtime.volcanoes());
                int[] sites = new int[volcanoes.size() * 2];
                for (int i = 0; i < volcanoes.size(); i++) {
                    sites[2 * i] = volcanoes.get(i).record.ventX;
                    sites[2 * i + 1] = volcanoes.get(i).record.ventZ;
                }
                int lavaY = runtime.profile().lavaLevelObserved() ? runtime.profile().lavaLevelY() : runtime.world.minY();
                best = SiteSurvey.choose(runtime.caves.lavaPockets(), sites, lavaY, spacing);
            }
            if (best == null || tooClose(world, best.x(), best.z())) return null;
            return new int[] {best.x(), best.y(), best.z(), 0};
        }

        /**
         * A column near the middle of a region file the world has generated, both drawn from the seed
         * with the number of volcanoes and the attempt: world generation, the same for the same world.
         */
        private int[] seededColumn(int attempt) {
            if (regions.isEmpty()) return null;
            // r.<x>.<z>.mca
            String[] parts = regions.get((int) (SiteSurvey.draw(seed, made, attempt, 6) * regions.size())).split("\\.");
            if (parts.length != 4 || !parts[0].equals("r") || !parts[3].equalsIgnoreCase("mca")) return null;
            try {
                // a region file holds 32x32 chunks; its middle, then 214 to 412 blocks out
                int cx = (Integer.parseInt(parts[1]) * 32 + 16) * 16 + 8, cz = (Integer.parseInt(parts[2]) * 32 + 16) * 16 + 8;
                double distance = 214 + 198 * SiteSurvey.draw(seed, made, attempt, 7), angle = 2 * Math.PI * SiteSurvey.draw(seed, made, attempt, 8);
                return new int[] {cx + (int) Math.round(distance * Math.cos(angle)), 0, cz + (int) Math.round(distance * Math.sin(angle)), 1};
            } catch (NumberFormatException e) {
                return null;
            }
        }

        @Override
        public int[] result() {
            return site;
        }
    }

    /** Loads the site's chunk asynchronously, then makes the volcano on the thread that owns it. */
    private static final class SiteCreate implements ResumableJob<Volcano> {
        private final World world;
        private final int[] site;
        private java.util.concurrent.CompletableFuture<Chunk> chunk;
        private Volcano made;

        SiteCreate(World world, int[] site) {
            this.world = world;
            this.site = site;
        }

        @Override
        public boolean ready() {
            return chunk == null || chunk.isDone();
        }

        @Override
        public boolean step(StepBudget budget) {
            if (chunk == null) {
                chunk = world.getChunkAtAsync(site[0] >> 4, site[2] >> 4, true);
                budget.work(1);
                return false;
            }
            if (chunk.isCompletedExceptionally() || tooClose(world, site[0], site[2])) return true;
            // the volcano pins the world's geometry: wait until the look for the lava level there has ended
            WorldRuntime runtime = TyphonWorlds.opened(world);
            if (runtime != null) {
                boolean settled;
                synchronized (runtime) {
                    settled = runtime.lavaLevelSettled(site[0], site[2]);
                }
                budget.work(1);
                if (!settled) return false;
            }
            Location target = site[3] == 1 ? TyphonUtils.getHighestRocklikes(world.getBlockAt(site[0], 0, site[2])).getLocation()
                    : new Location(world, site[0], site[1], site[2]);
            made = spawnSite(target);
            budget.work(64);
            return true;
        }

        @Override
        public Volcano result() {
            return made;
        }
    }

    /**
     * A Gaia site at a location: the volcano is made with the site's magma and supply, in dynamics
     * mode, and lives through {@code gaia.siteAge} years in the background (a sprint through its
     * eruptions, which places no blocks).
     */
    public static Volcano spawnSite(Location target) {
        Volcano volcano = spawnVolcano(target);
        if (volcano == null) return null;
        volcano.autoStart.setEnabled(true);
        synchronized (volcano.runtime()) {
            volcano.autoStart.plumbing().sprint(volcano.autoStart.settings().get(Settings.GAIA_SITE_AGE), true, false);
        }
        volcano.trySave(true);
        TyphonPlugin.logger.log(VolcanoLogClass.GAIA, "Gaia has created a new volcano: " + volcano.name);
        return volcano;
    }

    /**
     * Creates a volcano at the location, fed with the magma and the supply its site has (a function of
     * the world's seed and the column: {@link SiteSurvey}).
     */
    public static Volcano spawnVolcano(Location target) {
        Block baseBlock = TyphonUtils.getHighestRocklikes(target);
        String name = VolcanoNamer.generate();
        try {
            Volcano volcano = Volcano.create(name, baseBlock.getLocation());

            long seed = target.getWorld().getSeed();
            int x = baseBlock.getX(), z = baseBlock.getZ();
            Magma supply = SiteSurvey.supplyMagma(seed, x, z);
            volcano.autoStart.setSupplyMagma(supply);
            volcano.autoStart.settings().set(Settings.PLUMBING_SUPPLY, SiteSurvey.supplyM3PerS(seed, x, z));
            volcano.mainVent.lavaFlow.settings.silicateLevel = supply.silicaWt() / 100;
            // no style and no status are set: the classifier styles what erupts, and the alert follows the unrest

            volcano.trySave(true);
            TyphonBlueMapUtils.addVolcanoOnMap(volcano);

            return volcano;
        } catch (Exception e) {
            // a name that is taken, a world that needs an explicit scale first, a folder that cannot be written
            TyphonPlugin.logger.warn(VolcanoLogClass.GAIA, "Gaia could not create a volcano: " + e.getMessage());
            return null;
        }
    }
}
