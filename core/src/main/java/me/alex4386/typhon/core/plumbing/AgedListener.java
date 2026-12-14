package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.SettingsLayer;

/**
 * Who builds the products of eruptions that ran inside a sprint (products plan P8): the edifice. A volcano
 * hands its eruptions over one at a time, each when the builder is ready for the next of that volcano.
 */
public interface AgedListener {
    /** Whether the builder takes the next eruption of a volcano now. */
    boolean ready(long uid);

    /** Builds an eruption's products: its bombs, tephra and lava; its density currents are booked as unbuilt. */
    void build(long uid, AgedProducts products, GeoScale scale, SettingsLayer settings);

    AgedListener NONE = new AgedListener() {
        @Override
        public boolean ready(long uid) {
            return true;
        }

        @Override
        public void build(long uid, AgedProducts products, GeoScale scale, SettingsLayer settings) {}
    };
}
