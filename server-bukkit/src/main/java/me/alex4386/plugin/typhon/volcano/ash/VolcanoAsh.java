package me.alex4386.plugin.typhon.volcano.ash;

import me.alex4386.plugin.typhon.TyphonCache;
import me.alex4386.plugin.typhon.TyphonUtils;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogClass;
import me.alex4386.plugin.typhon.volcano.utils.VolcanoMath;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVent;
import me.alex4386.typhon.core.visual.VentVisual;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Damageable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.*;


public class VolcanoAsh {
    VolcanoVent vent;

    List<VolcanoPyroclasticFlow> pyroclasticFlows = new ArrayList<>();
    /** Blocks of ash this vent's ash fall and pyroclastic flows have placed. */
    public long blocksPlaced = 0;
    private boolean shuttingDown = false;

    public VolcanoAsh(VolcanoVent vent) { this.vent = vent; }

    public void initialize() {
        shuttingDown = false;
        this.vent.volcano.logger.log(
                VolcanoLogClass.ASH, "Initializing VolcanoAsh for vent " + vent.getName());
    }

    public void shutdown() {
        this.vent.volcano.logger.log(
                VolcanoLogClass.ASH, "Shutting down VolcanoAsh for vent " + vent.getName());
        this.shutdownPyroclasticFlows();
    }

    public void shutdownPyroclasticFlows() {
        shuttingDown = true;
        for (VolcanoPyroclasticFlow pyroclasticFlow : this.pyroclasticFlows) {
            pyroclasticFlow.shutdown(false);
        }
    }

    public int maxTravelDistance() {
        int baseY = Math.max(vent.location.getBlockY(), vent.location.getWorld().getSeaLevel());
        int heightY = Math.max(vent.getSummitBlock().getY() - baseY, 0);

        if (heightY == 0) return baseY;

        int tmpSummit = heightY / 2;
        return tmpSummit * 12;
    }

    Map<Block, TyphonCache<Block>> lowestCaches = new HashMap<>();

    public Block getPyroclasticFlowTargetBlock(boolean evenFlow) {
        Block coreBlock = this.vent.getCoreBlock();
        Block target = null;

        double sum = 0;
        int count = 0;

        if (evenFlow) {
            TyphonCache<Block> lowestCache = lowestCaches.get(coreBlock);
            if (lowestCache != null && !lowestCache.isExpired()) {
                target = lowestCache.getTarget();
            } else {
                List<Block> blocks = VolcanoMath.getAccurateHollowCircle(coreBlock, this.vent.getRadius());
                for (Block block : blocks) {
                    Block highest = TyphonUtils.getHighestRocklikes(block);

                    Location direction = block.getLocation().subtract(coreBlock.getLocation()).multiply(1.0 / this.vent.getRadius());
                    Block extended = TyphonUtils.getHighestRocklikes(coreBlock.getLocation().add(direction.clone().multiply(this.vent.getRadius() * 1.5)));
                    Block extendedHighest = TyphonUtils.getHighestRocklikes(extended);

                    double y = Math.max(highest.getY(), extendedHighest.getY());

                    if (target == null || target.getY() > y) {
                        target = highest;
                    }

                    sum += y;
                    count++;
                }

                if (target != null) {
                    double average = sum / count;
                    if (target.getY() < average - 5) {
                        target = null;
                    }

                    if (target != null) {
                        lowestCaches.put(coreBlock, new TyphonCache<>(target, 20));
                    }
                }
            }
        }

        if (target == null) {
            double angle = Math.random() * Math.PI * 2;
            double x = this.vent.getRadius() * Math.cos(angle);
            double z = this.vent.getRadius() * Math.sin(angle);

            target = TyphonUtils.getHighestRocklikes(coreBlock.getRelative((int) x, 0, (int) z));
        }

        return target;
    }

    public VolcanoPyroclasticFlow triggerPyroclasticFlow() {
        return this.triggerPyroclasticFlow(this.getPyroclasticFlowTargetBlock(Math.random() < 0.1));
    }

    public VolcanoPyroclasticFlow triggerPyroclasticFlow(Block srcblock) {
        if (shuttingDown) return null;

        Location target = srcblock.getLocation();
        target.setY(srcblock.getWorld().getMaxHeight());
        Block block = TyphonUtils.getHighestRocklikes(target);

        this.vent.getVolcano().logger.log(VolcanoLogClass.ASH, "Triggering Pyroclastic Flows @ "+TyphonUtils.blockLocationTostring(block));
        VolcanoPyroclasticFlow flow = new VolcanoPyroclasticFlow(TyphonUtils.getHighestRocklikes(block).getLocation().add(0, 1, 0), this);

        this.pyroclasticFlows.add(flow);
        flow.initialize();

        return flow;
    }

    public int activePyroclasticFlows() {
        return this.pyroclasticFlows.size();
    }

    /** The heads of the running pyroclastic flows, relative to {@code origin}; their temperature is not modelled. */
    public List<VentVisual.PdcFront> visualFlows(Location origin) {
        List<VentVisual.PdcFront> fronts = new ArrayList<>();
        for (VolcanoPyroclasticFlow flow : this.pyroclasticFlows) {
            if (flow.isFinished) continue;
            fronts.add(new VentVisual.PdcFront((float) (flow.location.getX() - origin.getX()),
                    (float) (flow.location.getY() - origin.getY()), (float) (flow.location.getZ() - origin.getZ()),
                    flow.radius, Float.NaN));
        }
        return fronts;
    }

    public void processAshCloudHeat(BlockDisplay bd) {
        if (bd.isValid()) {
            float radius = bd.getTransformation().getScale().x;

            // add lava particles in pyroclastic clouds
            for (int i = 0; i < 8 * Math.random(); i++) {
                double distance = Math.random() * radius;
                double theta = Math.random() * 2 * Math.PI;
                double theta2 = Math.random() * 2 * Math.PI;

                double x = distance * Math.sin(theta);
                double twoDimBit = distance * Math.cos(theta);

                double y = twoDimBit * Math.sin(theta2);
                double z = twoDimBit * Math.cos(theta2);

                Location particleLoc = bd.getLocation().clone();
                particleLoc.add(x,y,z);

                bd.getWorld().spawnParticle(Particle.LAVA, particleLoc, 1);
            }

            Collection<Entity> entities = bd.getWorld().getNearbyEntities(bd.getLocation(), radius, radius, radius);
            for (Entity entity : entities) {
                if (entity instanceof Damageable) {
                    Damageable target = (Damageable) entity;
                    if (!target.isInvulnerable() && target.getHealth() > 0 && target.isValid()) {
                        target.setHealth(0.1);
                        target.setFireTicks(100);
                        if (!(entity instanceof Player)) entity.remove();
                    }
                }
            }
        }
    }
}