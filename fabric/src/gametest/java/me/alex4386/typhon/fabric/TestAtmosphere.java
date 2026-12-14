package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.atmos.AtmosphereInput;

/**
 * The game tests' atmosphere mod: registered through the {@code "typhon:atmosphere"} entrypoint, it
 * sets the wind towards the east to {@link #eastWind} while that is a number and leaves the air alone
 * otherwise.
 */
public final class TestAtmosphere implements AtmosphereInput.Provider {
    static volatile double eastWind = Double.NaN;

    @Override
    public AtmosphereInput input(String world) {
        return sample -> {
            double east = eastWind;
            if (east == east) {
                sample.windXMPerS = east;
                sample.windZMPerS = 0;
            }
        };
    }
}
