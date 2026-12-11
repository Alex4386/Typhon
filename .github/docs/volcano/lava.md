[<  Return to Typhon Docs](/DOCS.md)  
[<< Return to Volcano Docs](./index.md)  

# Lava

Lava is the core eruption mechanic, defining volcano shape, behavior, and hazards. Typhon simulates lava as a dynamic system based on real volcanic processes.

## How lava flows

Each vent has one lava field, simulated by Typhon's physics core in real units (metres, seconds, °C) and shown in the world through the volcano's [scale settings](../settings.md) (`scale.horizontal`, `scale.time`, `scale.volume`, `scale.lavaDisplayThickness`).

- **Flow**: lava moves to a lower neighbouring column, straight or diagonal (so a flow on level ground is round), only where the push of its own weight exceeds its yield strength, and then as fast as its viscosity allows. Both follow from its temperature and silica content.
- **Cooling**: the surface radiates and loses heat to the air (or boils water), the base loses heat to the ground. A crust grows on lava that stands still; lava that keeps moving under a crust stays hot and travels further.
- **Stopping**: lava becomes rock when it has cooled to its solidus or its crust has reached the ground. There are no timers and no dice: more supply, hotter or less silicic lava goes further.

A manual eruption and an [automatic](/.github/docs/gaia.md) one feed the same field; they differ only in who sets the supply.

### What you see in the world

A column of the field is shown as whole blocks standing on the ground:

| State of the column | Blocks |
|---|---|
| Molten, surface still glowing | `LAVA` source blocks. Lava thinner than a block is drawn thicker than it is: `scale.lavaDisplayThickness` (2.5 m) of real lava shows as one full block. From one block of real thickness on, one block per block of thickness. |
| Molten under a crust, or under water | `MAGMA_BLOCK` |
| Frozen | Rock of the lava's silica: `BASALT` below 52 wt% SiO2, `ANDESITE` to 63, dacite (shown as `ANDESITE`) to about 69, rhyolite (shown as `GRANITE`) above. A block that cooled too fast to crystallise is `OBSIDIAN`: only silicic lava, near the top and base of a flow, and only where a block is a few metres or less. Under water, lava of any composition shatters to `TUFF` (hyaloclastite) in shallow water; deeper, mafic lava forms pillow lava (shown as `BASALT`) |

- Vanilla lava levels are not used: a column is full blocks or nothing. Frozen lava is placed by its real volume: lava thinner than a block turns the surface block it froze on into lava rock and raises nothing, and the column remembers the thickness, so later flows add up (ten flows of 2 m raise a 10 m block by two blocks). The rock stays warm for a long time, and lava that runs over warm rock loses less heat to it.
- The lava blocks are placed without block updates and vanilla flow out of them is cancelled, so lava moves only where the simulation moves it. It still burns and hurts as vanilla lava does.
- Lava never loads chunks. It flows in loaded chunks and keeps the chunks it is moving in from unloading; an unloaded chunk and a WorldGuard region without the build flag act as walls. With the vent's own chunk unloaded, the lava waits.
- Lava is saved with the world, molten or not: after a restart a flow goes on from where it was, with its temperature and crust. Lava in a chunk that is not loaded waits, and takes no time, until the chunk is loaded again. Rock that cannot be placed because its chunk is not loaded or is protected is placed once it can be, also after a restart.
- If the blocks of a flow were changed while Typhon was not running (the world was edited, or a backup of the region files was put back), the lava that no longer matches its blocks is dropped when its chunk loads. A lava block someone removes while the server runs takes its lava with it.
- On `cool` lava freezes where it stands.
- A lava bucket joins a vent's field only when emptied into the vent or on or beside lava of that field; anywhere else it is vanilla lava.
- A column holds the lava of one vent at a time: where two vents' flows meet, the second ponds against the first until it has frozen.
- `scale.volume` only sets how much erupted volume a block stands for. Raising it makes the same eruption a smaller flow; slopes stay as the blocks show them.

### Supply

The supply is the volume of lava leaving the vent, in m³/s. It enters the field at the vent's core: the centre of a crater, the line of a fissure.

- An automatic volcano supplies what its magma system erupts.
- A manual eruption uses the vent's `lava.supply` if it is above 0, otherwise what its conduit carries; the Paper plugin's engines use the typical rate of the style:

| Style | Typical supply | After |
|---|---|---|
| Hawaiian | 100 m³/s | Mauna Loa 1984, Kīlauea 2018 |
| Strombolian | 1 m³/s | Effusive phases of Stromboli 2002-03, 2007 |
| Vulcanian | 1 m³/s | Arenal |
| Pelean, Lava dome | 3 m³/s | Soufrière Hills, Unzen |
| Plinian | none | |

`/volcano <v> vent <vent> set lava.supply <m3_per_second>`

### Lava domes

A dome is not a separate mechanism: lava that is silicic and cool enough is too stiff to run and piles up over the vent. In guided mode `/volcano <v> start lava_dome` asks for one. On the Paper plugin `/volcano <v> vent <vent> erupt dome start` still starts its dome engine by hand, and `erupt dome explode` sends a pyroclastic flow down from the vent.

## Lava under water

Lava that enters water is quenched: it shows as magma blocks, cools much faster, and sends up steam at the water surface.

| In Nature | In Typhon |
|:---------:|:--------:|
| ![Image](https://github.com/user-attachments/assets/5926e99c-3b70-4d60-9dee-22c086c96e7b) | ![Pillow Lava in Typhon](/.github/docs/volcano/assets/pillow_lava.png) |

## Silica Content

Silica content determines lava viscosity and flow behavior. Low-silica lava flows easily and far, while high-silica lava is highly viscous and barely flows.

### Lava Types

| Lava Type | Silica % | Flow Behavior | Cooling Products |
|-----------|----------|---------------|------------------|
| **Ultramafic** | <41% | Extremely fluid | DEEPSLATE, COBBLED_DEEPSLATE, NETHERRACK |
| **Mafic** | 41-45% | Very fluid | BASALT, POLISHED_BASALT, DEEPSLATE |
| **Basaltic** | 45-52% | Fluid, extensive flows | BASALT, POLISHED_BASALT |
| **Basaltic-Andesitic** | 52-57% | Moderately fluid | ANDESITE, TUFF, BASALT, POLISHED_BASALT |
| **Andesitic** | 57-63% | Thick, moderate flows | ANDESITE, TUFF |
| **Andesitic-Dacitic** | 63-68% | Thick, limited flows | ANDESITE, TUFF, QUARTZ_BLOCK, OBSIDIAN, GRANITE |
| **Dacitic** | 68-72% | Very thick, short flows | STONE, OBSIDIAN, QUARTZ_BLOCK, AMETHYST_BLOCK, GRANITE |
| **Rhyolitic** | >72% | Extremely viscous | STONE, OBSIDIAN, QUARTZ_BLOCK, AMETHYST_BLOCK, GRANITE |

> [!TIP]  
> Curious about the technical implementation? Check the [VolcanoComposition.java](/server-bukkit/src/main/java/me/alex4386/plugin/typhon/volcano/VolcanoComposition.java) source code for details.

### Viscosity

Silica content determines lava viscosity:

- **Low-Silica (Basaltic)**: Flows far and fast, creating vast lava fields
- **Medium-Silica (Andesitic)**: Creates shorter, thicker flows and steeper volcanoes
- **High-Silica (Rhyolitic)**: Minimal flow, forms lava domes that grow upward

Viscosity and yield strength are computed from the silica content and the temperature of the lava as it cools; see [How lava flows](#how-lava-flows).

## Gas Content

Gas content determines eruption explosivity. Gas-rich magma creates violent eruptions, while gas-poor magma produces gentler eruptions.

**Effects of higher gas content**:
- More explosive eruptions
- Larger ash clouds
- More volcanic bombs
- Greater pyroclastic flow potential

## Managing Your Volcano's Lava

### Setting Silica

A vent erupts the magma of the body under it. What the deep source is supplied with is the
volcano's: `/volcano <v> set source.silica <wt%>`. A vent's own magma, which intrusions place, is
`/volcano <v> vent <vent> set magma.silica <wt%>`; it follows the source until set.
- 45–52 wt%: basalt, fluid lava
- 52–63 wt%: andesite, moderate flows
- 63 wt% and more: dacite and rhyolite, thick, barely flowing lava

### Setting Water

Dissolved water is what makes a magma explosive: `/volcano <v> vent <vent> set magma.water <wt%>`
(and `source.water` for the site). Typical values: basalt 0.5–1, andesite 2–4, rhyolite 4–6 wt%.

### Freezing lava at once

For server administrators or in emergency situations, you can instantly solidify all lava of a volcano:
`/volcano <v> cool`

For one vent:
`/volcano <v> vent <vent> cool`

> [!WARNING]
> Freezing at once freezes thick lava that would have kept flowing, which can leave unrealistic piles of rock.
>
> It's best reserved for emergency server management rather than normal gameplay.


