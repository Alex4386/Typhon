[<  Return to Typhon Docs](/DOCS.md)

# Inspect tool
<p align="right">Last Updated: <b>v1</b></p>

The inspect tool shows what the simulation holds at the block you look at: rock temperature,
groundwater, gas, lava, magma, and the chamber of the volcano whose ground it is. Values update
every `inspect.updateTicks` (5 ticks).

`/typhon inspect on` turns it on and puts the tool (a recovery compass named *Inspect*) in your
inventory. `/typhon inspect off` turns it off. Permission `typhon.inspect`.

## Using the tool
| Action | What it does |
|---|---|
| right click | next layer |
| sneak + right click | previous layer |
| left click on a block | pin it, or unpin it if it is pinned |
| sneak + scroll | probe one block deeper or shallower |

The tool never breaks a block. Every action has a command too (see below).

## Layers
| Layer | Line | Bar |
|---|---|---|
| `overview` | volcano, temperature, water table, worst gas | chamber pressure against the pressure that breaks its wall |
| `heat` | temperature, highest temperature reached, background, steam | temperature |
| `water` | depth of the water table, saturation, boiling point | saturation |
| `gas` | CO2, SO2, H2S, sulfur in the ground | worst gas against its damage limit |
| `lava` | thickness, temperature, crust | lava temperature |
| `magma` | silica, temperature, crystals, reservoir, forecast | crystals against the lock-up fraction |
| `stress` | load on the rock against its strength, the plane it breaks on, slip and damage | load against strength |
| `ground` | how far the ground moved, the whole blocks it moved the column by and still owes, a step, crack or ridge there, and on a caldera floor how far it dropped and how much of the ring broke | how far it moved up |
| `plants` | plants growing back on killed ground: the stage shown and the one due, cover of moss, herbs, shrubs and trees, age, distance to surviving plants, the tree line, and what holds them back | the stage shown |
| `wind` | wind at the block's height and where it comes from, the wind at the tropopause, air temperature, pressure, humidity, rain and thunder | wind speed |
| `ash` | fallen ash and lapilli: thickness, dry load, how much fell wet, soluble fluoride, and the load on a roof there | the roof's load, or the thickness |
| `lahar` | the last lahar here: how deep and fast it ran, how much of it was sediment, what kind of flow it was, and whether it still flows | its depth |
| `ice` | snow and ice under the block: its thickness, the water pressure head at its bed, and the meltwater vault nearest it with its water, how close its seal is to floating, and its flood | how close the seal is to floating, or the thickness |
| `flank` | how close the flank is to sliding: the lowest factor of safety of the slip surfaces through the column (below 1 it fails) and the volume above that surface | one over the factor of safety |
| `airborne_ash` | ash in the air near the ground | its concentration |

Without the mod you see the line above the hotbar, a boss bar, and dust around the block and your
pins. With the Fabric mod you see a panel with every layer at once and your pins with their recent
values instead.

## Probe and pins
- `/typhon inspect depth <blocks|off>` samples that many blocks below the block you look at, so you
  can read a chamber or a water table without digging. The line then starts with the depth in metres.
- `/typhon inspect pin [label] [at …]` pins the block you look at, or a position. At most 8 pins.
  Pins are sampled once a second; the last two minutes are kept.
- `/typhon inspect pins` lists the pins with every layer's value.
- `/typhon inspect watch [seconds]` shows how each pin changed over the window, per minute.
- `/typhon inspect unpin <n|all>` removes pins.

## Fabric mod
- `/typhon inspect overlay [on|off]`: the server sends the cells of the shown layer around the block
  you look at. The mod receives them but does not draw them yet.
- Keys for next layer, pin, overlay, deeper and shallower are in the controls menu under
  *Typhon inspect*. They are unbound until you bind them.
- A player with the mod near a volcano who has inspect on is also sent the volcano's plumbing,
  magma, heat and gas, for screens that come later. Players without inspect on are not.
  `visual.bytesPerTick` limits what each player is sent.
