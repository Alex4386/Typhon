[<  Return to Typhon Docs](/DOCS.md)

# Automatic volcanoes: modes and Gaia
<p align="right">Last Updated: <b>v1</b></p>

Typhon can run a volcano by itself. Nothing is rolled or timed: magma rises from a deep source,
collects in reservoirs, and erupts when a dike reaches the surface. What a volcano does follows
from that state.

## Modes
Every volcano is in one of three modes. `/volcano <v> mode [dynamics|guided|manual]` shows or
changes it; field state (heat, magma, reservoirs) is never reset by a change.

| | `dynamics` | `guided` | `manual` |
|---|---|---|---|
| Deep supply | applied | applied | none |
| Who starts an eruption | physics | you, by naming a style | you |
| How it ends | physics | physics, or `stop` | `stop` |

- A volcano you create with `/typhon create` is `guided`; one Gaia creates is `dynamics`.
- In `guided` and `manual` no body erupts by itself: dikes do not leave the bodies, and the deep
  source stops taking supply once it is full. Bodies still cool, crystallise and pressurise.
- A `manual` start holds the reservoir under the vent (or the deep source) at the pressure that
  gives the vent's `lava.supply`, and refills it from below by what erupts, until `stop`. With
  `manual.hold` at `supply` it feeds the body `lava.supply` from below and lets its pressure
  follow physics instead. It works only in manual mode, and leaving manual mode stops it. A body
  one manual eruption holds is not open to another start, and a reservoir under `hold pressure` is
  not taken by a manual start.
- `stop` plugs a conduit in every mode. `pause` and `resume` halt and continue all of a volcano's
  physics.

## How a dynamics volcano behaves
- **Supply.** Magma enters the deep source at `plumbing.supply` and raises its pressure. When the
  source's roof fails, a dike leaves it.
- **Dikes and reservoirs.** A dike rises until it stalls (buoyancy, toughness, or freezing), spreads
  as a sill, or reaches the surface. Repeated sills build a reservoir. `/volcano <v> plumbing` shows
  all of it.
- **Eruption.** It starts when a dike reaches the surface and ends when the flow becomes too slow
  to keep the conduit molten. There is no eruption timer.
- **Style.** Lava, bombs, ash and pyroclastic flows follow from the magma, the conduit and any
  water over the vent; the style is named from what the eruption does.
- **Lightning.** Ash columns charge up. Sparks crackle at the vent, flashes and thunder fill the
  plume, and now and then lightning strikes the ground under it. Strikes start fires and hit
  lightning rods (`effects.lightningStrikes`). Lava fountains with little ash stay quiet.
- **Bombs.** Bombs land where drag and wind take them and build cones. Those that land on a
  block a player placed can break it or set it alight, and those that hit a player in the open
  hurt them. What it takes to break a block depends on its material: glass breaks first, then
  tiles, metal, wood and stone, and concrete last. Ash lying on a roof softens the blow. A roof over
  your head keeps you safe until it breaks. `bombs.apparentHitArea` sets how large a target is.
- **Steam blasts.** When boiling ground water throws off its sealed cap, the crater's rock flies out
  as bombs and lands around it.
- **Air blasts.** When a dome's plug blows out, or water and magma explode near the surface, a
  pressure wave runs out from the vent. Near it the wave hurts players and mobs and throws them
  away; being thrown against a wall hurts most. Farther out it breaks the windows that face the
  vent, and closer in doors and masonry (`effects.blastHarm`, `effects.blastGlass`).
- **Flank vents.** A dike that comes up away from the main vent opens a vent there, as a fissure
  along the dike. Narrow parts of the fissure freeze first, until one crater is left. When the vent
  freezes shut and no reservoir lies under it, the vent is removed; its lava stays.
- **Caldera.** When magma leaves a reservoir, the rock over it can break along a ring fault. The
  block inside the ring then sinks into the reservoir as friction on the ring lets it: in sudden
  drops with a quake each, or slowly. The ground inside the ring goes down with it in whole blocks,
  with players, builds and vents on it; the ring becomes a scarp. A dike leaving the reservoir later
  starts on the ring fault.

Time at real pace is slow: a new site may take years of simulated time before its first eruption.
`/volcano <v> sprint <years>` runs a volcano's history ahead and stops when a dike reaches the
surface, so that eruption happens live; `sprint <years> through` runs through eruptions and records
them. A sprint uses a coarse model by default: 10 000 years take seconds. Against the full model it
keeps reservoir volume and depth within a factor of 2, temperature within 100 K, and the number of
eruptions within one or 30 %. Add `exact` to run the full model, which is much slower.

## Tuning
The site's magma is the volcano's [`source.*` nodes](./volcano/config_nodes.md); how much it
supplies, and the rest of the plumbing, are [settings](./settings.md) of the volcano:

```
/volcano <v> set plumbing.supply 0.2
/volcano <v> set source.silica 68
/volcano <v> set scale.time 60
```

`/typhon settings world <world> <key> <value>` or `/typhon settings global <key> <value>` changes a
setting for every volcano that does not set its own.

## Gaia: new volcanoes as the world grows
Gaia is the Paper plugin's. It creates volcanoes in the worlds you allow. Each new site gets a
magma, water content and supply drawn once from the world seed and its position, starts in
`dynamics` mode, and lives through `gaia.siteAge` years of history in the background before players
meet it. By default Gaia is not allowed in any world.

| Command | Effect |
|---|---|
| `/typhon gaia` | The enabled worlds and how many volcanoes each has and should have. |
| `/typhon gaia enable <world>` | Let Gaia create volcanoes in the world. |
| `/typhon gaia disable <world>` | Stop Gaia creating volcanoes in the world. |
| `/typhon gaia spacing [blocks]` | Get or set the least distance between two volcanoes (default 4000). |
| `/typhon gaia spawn [here\|<world>] [at …]` | `here`: a site at the position. With a world: one site where Gaia finds room. |
| `/typhon gaia candidates [world]` | The lava pockets seen in loaded chunks, with their scores (also on the Fabric mod). |
| `/typhon list [world]` | The volcanoes of a world. |

Once an hour Gaia checks whether a world has grown enough for another volcano.
