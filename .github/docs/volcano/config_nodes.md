[<  Return to Typhon Docs](/DOCS.md)  
[<< Return to Volcano Docs](./index.md)  

# Volcano and Vent Nodes
<p align="right">Last Updated: <b>v1</b></p>

A node is a value of one volcano or one vent that is not a [setting](../settings.md). `set` reaches
both, with the same keys:

- `/volcano <v> set [key] [value|inherit]`: the volcano's settings and its nodes.
- `/volcano <v> vent <vent> set [key] [value|inherit]`: the nodes of one vent.

Without a key the command lists every key with its value and where the value comes from. A vent
node set to `inherit` follows the volcano again (`magma.*` follows `source.*`). A key's group, the
text before the first dot, belongs either to settings or to nodes, never to both.

## The site (volcano nodes)
What the deep source of the volcano is supplied with. The vents' `magma.*` follow these until set.

| Key | Unit | Meaning |
|---|---|---|
| `source.silica` | wt% | SiO2 of the supplied magma, 40 to 80. |
| `source.temperature` | °C | Its temperature. |
| `source.water` | wt% | Its dissolved water: basalt 0.5–1, andesite 2–4, rhyolite 4–6. |
| `source.co2` | wt% | Its dissolved CO2. |
| `source.sulfur` | wt% | Its dissolved sulfur. |
| `source.chlorine`, `source.fluorine` | wt% | Its Cl and F. Until set, what the mantle melt of the site's setting carries (basalt about 0.01 Cl and 0.02 F). F differs a lot between volcanoes. |

How much the site supplies is the setting `plumbing.supply` (m³/s).

## A vent's magma and manual flux (vent nodes)
`magma.*` is the vent's own magma: what intrusions place, and what a guided start begins its search
from where no reservoir lies under the vent. A manual start erupts the body under the vent, held at
`lava.supply`.

| Key | Unit | Meaning |
|---|---|---|
| `magma.silica`, `magma.temperature`, `magma.water`, `magma.co2`, `magma.sulfur`, `magma.chlorine`, `magma.fluorine` | wt%, °C | The magma; each follows `source.*` until set. |
| `lava.supply` | m³/s | Dense-rock flux a manual start at this vent holds. `0`: what the conduit carries at a typical overpressure. |
| `eruption.style` | | Guided mode only: the style `start` asks for when none is named (`hawaiian`, `strombolian`, `vulcanian`, `pelean`, `plinian`, `lava_dome`, or `none`). The solver finds the conditions for it; nothing is forced. |
| `eruption.keepStyle` | on/off | Whether a guided eruption, or a manual one started on a style, is solved again when its surroundings change the observed style (the sea reaches the vent). |

## Engines of the Paper plugin
These nodes belong to engines only the Paper plugin has. The Fabric mod does not list them.

| Key | Kind | Meaning |
|---|---|---|
| `lava.acceptPoured` | volcano | Whether lava a player pours near a vent joins the volcano's lava field. |
| `lava.allowPickUp` | volcano | Whether players may take the volcano's lava with a bucket. |
| `recovery.enabled` | volcano, vent | Whether plants return to cooled ground. A vent follows the volcano until set. |
| `recovery.soilChance`, `recovery.treeChance` | volcano | Chance per pass that rock weathers to soil, and that a tree grows. Legacy random rolls, kept until the succession stage replaces them. |
| `bombs.power.min`, `bombs.power.max` | vent | Explosion power of a landing bomb. |
| `bombs.radius.min`, `bombs.radius.max` | vent | Bomb radius (blocks). |
| `bombs.interval` | vent | Ticks between two bomb salvos. |
| `bombs.baseY` | vent | Height bombs are launched from; `auto`: the summit. See [baseY](eruption.md#basey-of-the-vent). |
| `bombs.count.min`, `bombs.count.max` | vent | Bombs of one manual explosion. |
| `explosion.size`, `explosion.damageSize` | vent | Power of the explosions at the vent, and of those that break blocks. |
| `vent.radius` | vent | Crater radius (blocks). |
| `vent.shape` | vent | `crater` or `fissure`. Changing it never changes the angle. See [Vent shape](vents.md#vent-shape). |
| `vent.fissure.length` | vent | Length of a fissure (blocks). |
| `vent.fissure.angle` | vent | Direction of a fissure (degrees), or `auto`: the direction you look in. `auto` is refused from the web. |
| `slide.angle` | vent | Direction of a landslide (degrees), or `auto`: the steepest falling flank around the vent. |

## What became of the old keys
The colon keys of earlier versions are gone. The [changelog](/CHANGELOG.md) lists each old key
with its new name. The coefficients of
the conduit model are settings now (`conduit.*`, `clast.*`, `unrest.*`), per volcano.
