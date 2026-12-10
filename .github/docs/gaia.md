[<  Return to Typhon Docs](/DOCS.md)

# Automatic volcanoes: the magma system and Gaia
<p align="right">Last Updated: <b>v1</b></p>

Typhon can run a volcano by itself. Nothing is rolled or timed: every automatic volcano owns a simulated magma chamber, and what the volcano does follows from the state of that chamber.

Manual control is unchanged. A volcano only runs itself after you enable it, and you can still start, stop and configure any vent by command.

## How an automatic volcano behaves
- **Recharge.** Magma enters the chamber at the supply rate and raises its pressure. The vent status follows the unrest this causes: `DORMANT`, `MINOR_ACTIVITY`, `MAJOR_ACTIVITY`, then `ERUPTION_IMMINENT` shortly before the chamber wall fails.
- **Eruption.** The eruption starts when the chamber pressure reaches the wall strength. It ends when the pressure has drained so far that the magma freezes in the conduit. There is no eruption timer.
- **Style.** Lava output, bombs, ash and pyroclastic flows follow from the magma (composition, temperature, water), the conduit and any water over the vent. The eruption style shown by `/vol <name> mainvent style` is an estimate made from what the eruption is doing; it is not an input.
- **Between eruptions** the magma cools and crystallises, becoming richer in silica and water, unless fresh supply keeps it mafic.
- **Flank vents.** When the volcano has grown so tall that the chamber can no longer push magma to the summit, the next eruption opens a new vent on the flank.
- **Caldera.** When an eruption drains the chamber below the strength of its roof, the summit collapses into a caldera.
- **Water.** A vent under shallow water erupts explosively (Surtseyan); deep water suppresses the explosions.

## Running a volcano automatically
| Command | Effect |
|---|---|
| `/vol <name> autostart` | Show the chamber pressure, magma, unrest, current eruption and scale. |
| `/vol <name> autostart enable` | Let the magma system run this volcano. |
| `/vol <name> autostart disable` | Return to manual control. A running eruption keeps going until you stop it. |

The first time you enable it on a volcano you configured by hand, the magma is derived from the main vent: silica from `lavaflow:silicateLevel`, water from `lavaflow:gasContent`.

While the volcano runs itself, these settings of the erupting vent are set for you: eruption style, `lavaflow:silicateLevel`, the lava output and `explosion:bombs:min/max` (set to 0, because the bombs are thrown from the simulated bomb output; your values return when the eruption ends). If you stop the vent by hand during an automatic eruption, it stays stopped until the next eruption. If you started the main vent by hand before the chamber fails, that eruption stays yours: the chamber drains, but your style, bombs and lava output are not touched and the vent is not stopped for you.

Lava, bombs and ash are each placed until the blocks in the world add up to the erupted volume divided by the volume one block stands for (`scale.horizontal`³ × `scale.volume`).

## Tuning
All tunables are [config nodes](./volcano/config_nodes.md#magma-system) of any vent of the volcano, for example:

```
/vol <name> mainvent config magma:supplyRateM3PerS 0.2
/vol <name> mainvent config magma:supplySilicaWt 68
/vol <name> mainvent config scale.time 60
```

### Scale
Real volcanoes do not fit in a Minecraft world, so scale settings translate between the two. They are [settings](./settings.md) of the volcano, set like any config node under their settings key (`-1` follows the world again). A volcano that does not set one follows its world, and the world the server: `/typhon settings world <world> scale.time 60` or `/typhon settings global scale.time 60` changes it for all of them at once.

| Node | Meaning | Default |
|---|---|---|
| `scale.horizontal` | Real metres one block stands for. Pinned when the volcano is created; changing it re-scales the volcano, and lava that is out freezes first. | 10 |
| `scale.time` | Simulated seconds per server tick. Live. | 3.6 (one Minecraft day is one real day) |
| `scale.volume` | Real m³ per m³ of block space. Pinned. | 1 |
| `scale.lavaDisplayThickness` | Real thickness of molten lava that is shown as one full block. Live. | 2.5 |

With the defaults, a basaltic volcano erupts about every three simulated years, which is about 15 days of server uptime. Raise `scale.time` for more frequent eruptions and lower `scale.volume` for larger ones.

## Gaia: new volcanoes as the world grows
Gaia creates volcanoes in the worlds you allow. Each new volcano gets randomly drawn magma (48 to 75 wt% SiO2, 0.2 to 6 wt% water, a supply of 0.001 to 0.1 m³/s), has autostart enabled, and erupts for the first time as soon as it appears. A volcano that appears under water interacts with that water.

By default Gaia is not allowed in any world.

| Command | Effect |
|---|---|
| `/typhon gaia` | List the enabled worlds. |
| `/typhon gaia enable-world <world>` | Let Gaia create volcanoes in the world. |
| `/typhon gaia disable-world <world>` | Stop Gaia creating volcanoes in the world. |
| `/typhon gaia bubble <?blocks>` | Get or set the distance kept between volcanoes (default 4000). |
| `/typhon gaia worlds <world>` | Show how many volcanoes the world has and should have. |
| `/typhon gaia worlds <world> balance` | Create volcanoes up to that number now. |
| `/typhon gaia worlds <world> spawn` | Create one volcano now. |

Gaia looks at the region files the world has already generated and places a volcano near one of them, at least one bubble away from every other volcano. Once an hour it checks whether the world has grown enough for another one.

`/typhon create` without a name creates a volcano with random magma at your location. It stays manual until you run `/vol <name> autostart enable`.
