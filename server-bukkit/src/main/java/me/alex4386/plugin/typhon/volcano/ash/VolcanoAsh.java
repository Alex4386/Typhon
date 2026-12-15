package me.alex4386.plugin.typhon.volcano.ash;

import me.alex4386.plugin.typhon.volcano.log.VolcanoLogClass;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVent;

/** A vent's ash on Paper. Density currents, the column and its ash fall are the core's (products P6, P11 to P13). */
public class VolcanoAsh {
    VolcanoVent vent;

    public VolcanoAsh(VolcanoVent vent) { this.vent = vent; }

    public void initialize() {
        this.vent.volcano.logger.log(
                VolcanoLogClass.ASH, "Initializing VolcanoAsh for vent " + vent.getName());
    }

    public void shutdown() {
        this.vent.volcano.logger.log(
                VolcanoLogClass.ASH, "Shutting down VolcanoAsh for vent " + vent.getName());
    }
}
