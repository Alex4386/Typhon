[<  Return to Typhon Docs](/DOCS.md)  
[<< Return to Volcano Docs](./index.md)  

# Volcanic Vents

Volcanic eruptions don't always occur from a single crater at the summit. Magma reaches the surface
through several openings: craters, fissures, and vents on the flanks.

<img src="/.github/docs/volcano/assets/multi-vents.png" align="center" width="400" />

A volcano in Typhon has one or more vents, each with its own shape, erupting on its own.

## Vent shape

### Crater
A circular opening. Lava fountains and flows spread from its centre, and repeated eruptions build a
symmetric cone.

```
/volcano <v> vent <vent> set vent.shape crater
/volcano <v> vent <vent> set vent.radius <blocks>
```

### Fissure
A line that erupts along its length, a "curtain of fire". It builds elongated ridges and lava
fields rather than a cone.

```
/volcano <v> vent <vent> set vent.shape fissure
/volcano <v> vent <vent> set vent.fissure.angle auto
/volcano <v> vent <vent> set vent.fissure.length <blocks>
```

`vent.fissure.angle auto` takes the direction you look in.

## Several vents
A volcano's first vent is called `main`. More vents come two ways:

- **You add one**: `/volcano <v> vent add <name> [crater|fissure] [degrees|auto] [at …]`, at your
  position or the one you give.
- **A dike opens one**: when magma breaks out on the flank instead of at the main vent, the volcano
  gets a vent there, named `flank-1`, `flank-2` and so on.

`/volcano <v> vent` lists the vents. `/volcano <v> vent <vent> main` makes a vent the main one, and
`/volcano <v> vent <vent> remove` removes a vent that is not.

### Monogenetic and polygenetic vents
Whether a vent can erupt again follows from the plumbing under it, and `/volcano <v> vent <vent>`
shows it with the reason:

- **polygenetic**: a reservoir lies under the vent, so its conduit can reopen;
- **monogenetic**: the vent was fed by a dike straight from the deep source; once that dike
  freezes, the next pulse breaks out somewhere else.

No command sets it, and it can change as a reservoir forms or dies.

## Commands of a vent
| Command | What it does |
|---|---|
| `/volcano <v> vent <vent>` | Alert, the style asked for and the style observed, genesis, lava, and the summit with its direction and distance from you. |
| `/volcano <v> start [vent] …` / `stop [vent]` | Open or plug the vent's conduit. See [Eruption](./eruption.md). |
| `/volcano <v> vent <vent> set [key] [value]` | The vent's [nodes](./config_nodes.md). |
| `/volcano <v> vent <vent> style <style> [apply]` | What a style needs of the reservoir under the vent. |
| `/volcano <v> vent <vent> extend <duration\|indefinite>` | Change how long a guided eruption runs. |
| `/volcano <v> vent <vent> goto [summit] [player]` | Teleport to the vent or its summit. |
| `/volcano <v> vent <vent> cool` | Freeze this vent's lava. |
| `/volcano <v> campaign start [vent] <goal> [phases...]` | A [campaign](./campaign.md) at the vent. |

All commands are listed in [Commands](../commands.md).
