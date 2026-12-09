package me.alex4386.plugin.typhon.physics;

/**
 * What an observatory would measure.
 *
 * @param quakesPerDay volcano-tectonic quake rate; accelerates as the wall nears failure (Voight 1988)
 * @param tremorPowerW seismic power radiated by magma moving in the conduit
 * @param upliftM ground uplift above the chamber from a pressurised point source (Mogi 1958)
 * @param gasFluxKgPerS water vapour reaching the surface, erupting or not
 */
public record Unrest(double quakesPerDay, double tremorPowerW, double upliftM, double gasFluxKgPerS) {}
