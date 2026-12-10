[< Return to Typhon Docs](/DOCS.md)  

# Installation

## Requirements
* **PaperMC** for Minecraft® 1.21.
* **Java 21** or higher
* A Really beefy (multithreading capable) computer/server
* Bandwidth to cover up extreme usage of FallingBlock and Particles  
  (Can use up to `72Mbps` per player)
* **A lot of RAM** (4GiB or more recommended)

## Install
1. Download the latest version of the plugin from the [releases page](https://github.com/Alex4386/Typhon/releases/latest)
   - **Note**: If you want to test the latest features, you can download the latest build from the [actions page](https://github.com/Alex4386/Typhon/actions/workflows/build.yml)
2. If you are going to use `BlueMap`, download and install the plugin.
3. Place the downloaded jar file in the `plugins` folder of your server.
4. Start the server.

## Where Typhon keeps its data
Volcanoes are part of the world they are in. Everything Typhon knows about a world is in the folder `typhon` inside that world's save folder (for a dimension: inside the dimension's folder, next to its `region` folder):

| Path | What |
|---|---|
| `typhon/world.json` | The world's [settings](/.github/docs/settings.md) and its observed lava level. |
| `typhon/volcanoes/<name>/volcano.json` | The volcano: position, settings, magma system, lava fields. Read by the plugin and by the Fabric mod. |
| `typhon/volcanoes/<name>/paper/` | What only the plugin knows about the volcano (vents, bombs, succession, ...). |
| `typhon/regions/<layer>/r.<x>.<y>.<z>.bin` | Per-block data such as flowing lava, in region files like the world's own. |

- The data is written when the world is saved (autosave, `/save-all`, shutdown), so a backup of the world folder is a consistent backup of its volcanoes. Copying or moving a world moves its volcanoes with it.
- `plugins/Typhon/config.yml` keeps the server-wide options only. On Fabric the server-wide settings are in `config/typhon-server.json`.
- Typhon's own files are the same under the plugin and under the Fabric mod: a world saved by one is read by the other. The mod runs the magma system and the lava of the main vent; it leaves the `paper/` folder as it is.
- **Paper world to Fabric or vanilla (single-player included): one extra step.** Paper keeps the overworld's `world_gen_settings.dat` in `<world>/dimensions/minecraft/overworld/data/minecraft/`, where vanilla does not look for it, and the copied world is refused with "Overworld settings missing". Copy that file to `<world>/data/minecraft/world_gen_settings.dat` (create the folders if they are missing) before you open the world. This is how Paper lays out a world, not something Typhon writes; the `typhon` folders need no change.
- A file Typhon cannot read is never overwritten: it is renamed (set aside) and reported in the log.

> [!WARNING]
> v1 does not read the data of earlier versions (`plugins/Typhon/Volcanoes`). There is no migration; volcanoes of earlier versions have to be created again.
