package me.alex4386.plugin.typhon.volcano.erupt;

import me.alex4386.plugin.typhon.TyphonUtils;
import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.utils.VolcanoNamer;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVent;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVentStatus;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVentType;

import org.bukkit.Location;
import org.json.simple.JSONObject;

import java.util.List;

public class VolcanoErupt {
    VolcanoVent vent;
    VolcanoEruptStyle style = VolcanoEruptStyle.STROMBOLIAN;

    private boolean erupting = false;

    public VolcanoErupt(VolcanoVent vent) {
        this.vent = vent;
    }

    public void start() {
        if (this.vent != null && this.vent.isKillSwitchActive())
            return;

        if (this.erupting)
            return;

        if (this.style.flowsLava()) {
            this.startFlowingLava();
        }

        if (this.style.isExplosive()) {
            this.startExploding();
        }

        if (this.style == VolcanoEruptStyle.HAWAIIAN) {
            // this kind of eruption generates bigger base, therefore we should reset baseY.
            this.vent.bombs.resetBaseY();
        }

        this.vent.resetCurrentMetrics();
        this.erupting = true;
    }

    public void stop() {
        this.stopExploding();
        this.stopFlowingLava();

        this.erupting = false;
    }

    public void updateVentConfig() {
        if (this.vent == null)
            return;

        if (this.style == VolcanoEruptStyle.HAWAIIAN
                || this.style == VolcanoEruptStyle.STROMBOLIAN) {
            if (this.vent.getType() == VolcanoVentType.FISSURE) {
                int prevFissureLength = this.vent.fissureLength;
                int targetLength = (int) Math.max(
                    this.vent.getVolcanicRadius() * 2,
                    this.vent.fissureLength);

                if (this.vent.fissureLength >= 0) {
                    this.vent.fissureLength = Math.min(
                        targetLength,
                        this.vent.maxFissureLength);
                } else {
                        this.vent.fissureLength = targetLength;
                }
                
                if (prevFissureLength != this.vent.fissureLength) {
                    this.vent.flushCache();
                }
            }
        }
    }

    public boolean isErupting() {
        return this.erupting;
    }

    public VolcanoEruptStyle getStyle() {
        // System.out.println("[getStyle] "+this.style.lavaMultiplier+", "+this.style.bombMultiplier+", "+this.style.ashMultiplier);
        return this.style;
    }

    public void setStyle(VolcanoEruptStyle style) {
        this.style = style;
        this.vent.flushCache();

        if (this.isErupting()) {
            this.stop();
            this.start();
        }
    }

    public void startFlowingLava() {
        if (this.vent != null && this.vent.isKillSwitchActive())
            return;

        this.vent.initialize();
        this.vent.setStatus(VolcanoVentStatus.ERUPTING);
        this.vent.lavaFlow.resetThisFlow();
        this.vent.lavaFlow.settings.flowing = true;
    }

    public void stopFlowingLava() {
        if (this.vent != null && this.vent.isKillSwitchActive())
            return;

        vent.lavaFlow.settings.flowing = false;
        this.vent.setStatus((!this.vent.isExploding()) ? VolcanoVentStatus.MAJOR_ACTIVITY : this.vent.getStatus());
        this.vent.cool();

        if (this.vent.getStatus() != VolcanoVentStatus.ERUPTING) {
            this.vent.record.endEjectaTrack();
        }
    }

    public void startExploding() {
        this.vent.initialize();
        this.vent.setStatus(VolcanoVentStatus.ERUPTING);
        this.vent.explosion.running = true;

        if (this.vent.erupt.getStyle().canFormCaldera) {
            if (!this.vent.caldera.isSettedUp()) this.vent.caldera.autoSetup();
            this.vent.caldera.startErupt();
        }
    }

    public void stopExploding() {
        this.vent.explosion.running = false;
        this.vent.setStatus((!this.vent.isFlowingLava()) ? VolcanoVentStatus.MAJOR_ACTIVITY : this.vent.getStatus());

        if (this.vent.getStatus() != VolcanoVentStatus.ERUPTING) {
            this.vent.record.endEjectaTrack();
        }
    }

    public void importConfig(JSONObject json) {
        this.setStyle(VolcanoEruptStyle.getVolcanoEruptStyle((String) json.get("style")));
    }

    public JSONObject exportConfig() {
        JSONObject json = new JSONObject();
        json.put("style", this.style.toString());

        return json;
    }
}
