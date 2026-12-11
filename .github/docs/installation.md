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
- Typhon's own files are the same under the plugin and under the Fabric mod: a world saved by one is read by the other. The mod runs the magma system and the lava of every vent; it leaves the `paper/` folder as it is.
- **Paper world to Fabric or vanilla (single-player included): one extra step.** Paper keeps the overworld's `world_gen_settings.dat` in `<world>/dimensions/minecraft/overworld/data/minecraft/`, where vanilla does not look for it, and the copied world is refused with "Overworld settings missing". Copy that file to `<world>/data/minecraft/world_gen_settings.dat` (create the folders if they are missing) before you open the world. This is how Paper lays out a world, not something Typhon writes; the `typhon` folders need no change.
- A file Typhon cannot read is never overwritten: it is renamed (set aside) and reported in the log.

> [!WARNING]
> v1 does not read the data of earlier versions (`plugins/Typhon/Volcanoes`). There is no migration; volcanoes of earlier versions have to be created again.

## Blocks of the Fabric mod
The Fabric mod has its own blocks for rock and ore that vanilla has no block for (dacite, gabbro, hornfels, magnetite ore, ...). Vanilla clients cannot join a server that has them. So there are two setups:

| Setup | Blocks Typhon writes | Who can join |
|---|---|---|
| Single-player | the mod's own blocks | – |
| Dedicated server, default (vanilla-compatibility mode) | vanilla blocks only (dacite as andesite, gabbro as smooth basalt, ...) | anyone |
| Dedicated server with `"vanillaCompatibility": false` in `config/typhon.json` | the mod's own blocks | players with the mod |

- The mode is read when the server starts. Restart it after a change.
- In the mode, Typhon still knows what each block is: it keeps that in the world's `typhon` folder.
- Players who have the mod see the mod's blocks anyway, on a server in the mode and on a Paper server with the plugin. Only their own client shows them; the world keeps the vanilla blocks.
- A world with the mod's blocks loses them when it is opened without the mod: the game loads a block it does not know as air. Run `/typhon palette vanilla` first (once per dimension). It writes every block of the mod as its vanilla block. Then remove the mod, or turn the mode on.
