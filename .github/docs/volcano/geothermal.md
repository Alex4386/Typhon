[<  Return to Typhon Docs](/DOCS.md)  
[<< Return to Volcano Docs](./index.md)  

# Geothermal Activity

Magma under a volcano heats the ground above it, and the groundwater in it. Where that heat and
water reach the surface, Typhon shows what they do there. Nothing is rolled: each feature appears
where the heat, the water and the gas of the ground call for it, and goes when they stop.

## Features

| Feature | Where | What you see |
|---|---|---|
| Warm ground | ground warmer than the air | snow and ice melt, and no new snow forms |
| Fumarole | more steam rises than the soil can condense, above the water table | jets of steam and their sound; no blocks |
| Sulfur | gas has left sulfur in the ground | `sulfur` blocks, and `sulfur_spike`s on sulfur |
| Hot spring | the water table reaches the ground, 37 °C up to boiling | a pool of 1 to 4 blocks, with `potent_sulfur` at its floor once sulfur is there |
| Periodic geyser | water boiling under the ground, not fed fast enough | a pool over `potent_sulfur` with a `magma_block` under it |
| Continuous geyser | water boiling at depth and fed as fast as it boils | a pool over `potent_sulfur` with lava under it |
| Cinnabar | 80 to 160 °C, wet ground beside a spring or geyser, with sulfur | `cinnabar` around the pool's rim |

The geyser states (waiting, erupting, continuous) are the game's own: Typhon places the blocks and
the game works out the state from the water above and the block below. A periodic geyser waits 15
to 30 seconds plus 10 seconds per block of water over it, then erupts.

With `world.biomeChanges` on, the ground around a potent sulfur pool becomes the `sulfur_caves`
biome.

A feature that loses its heat or water goes: its pool drains and the magma or lava under it turns
to rock. Sulfur and cinnabar stay.

Sulfur shows slowly. A real sulfur crust is a few centimetres thick, so one block of sulfur stands
for 2 cm of crust (`scale.sulfurDisplayThickness`). Lower it to see sulfur sooner.

## Effects

Each of these can be switched off per world (see [Settings](/.github/docs/settings.md)). Switching
one off changes nothing in the simulation.

- **Boiling water** (`effects.evaporation`): water standing on ground hotter than boiling boils
  away. A water or powder snow bucket emptied there is lost as steam. Seas, rivers and lakes are
  never boiled away.
- **Burns** (`effects.burn`): players and mobs on ground above 120 °C catch fire, longer the
  hotter it is.
- **Gas** (`effects.gasDamage`): volcanic gas near the ground causes nausea, then poison. Mobs that
  poison does not affect take the damage directly.
- **No spawns** (`effects.spawnSuppression`): mobs do not spawn on ground above 50 °C or in gas
  that causes nausea.
- **Cooking**: raw food dropped on ground above 70 °C cooks after about as much heat as a furnace
  gives (`effects.cookDose`).
- **Copper**: acid gas weathers copper by one stage per 100 ppm for an hour
  (`effects.copperDose`). Waxed copper stays.
- **Plants**: plants die on soil above 60 °C or in gas that causes nausea. Trees lose their
  leaves; above 300 °C they burn away.
- **Underground**: near warm rock you see heat shimmer and hear it (`effects.warmRock`); near
  magma you hear a rumble and dust falls (`effects.magmaCueRange`).
- **Earthquakes**: every earthquake of the magma system shakes players who feel it, harder the
  closer they are.
