[<  Return to Typhon Docs](/DOCS.md)  
[<< Return to Volcano Docs](./index.md)  

# Campaigns
A campaign is a goal and a plan of eruptions at one vent. Typhon starts each eruption of the plan
in turn, and physics runs it. When the goal is reached, the running eruption is ended: a guided one
loses its recharge and wanes by itself, a manual one is stopped.

Campaigns work in guided and manual mode. In dynamics mode physics decides the eruptions.

## Use
```
/volcano <v> campaign start [vent] <goal> [phases]
/volcano <v> campaign                 progress
/volcano <v> campaign preview [vent] [goal] [phases]
/volcano <v> campaign retarget <goal> [phases]
/volcano <v> campaign cancel
```

Without phases, the campaign is one eruption that runs until the goal: of the vent's
`eruption.style` in guided mode, of its `lava.supply` in manual mode.

Permission: `typhon.volcano.campaign`.

## Goals
| Goal | Reached when |
|------|--------------|
| `height:<y>` | the ground near the vent reaches block Y `<y>` |
| `island` | the ground near the vent is above sea level |
| `radius:<m>` | the vent's lava has run that many metres |
| `caldera[:<m3>]` | the floor of a caldera over the volcano's magma drops in a collapse event (with a volume: the events add up to at least that) |
| `volume:<m3>` | the volcano erupted that dense-rock volume since the start |
| `vei:<n>` | an eruption of the campaign reaches that VEI |
| `duration:<d>` | the campaign's eruptions ran that long |
| `reach:<x>,<z>` | the vent's lava reaches that column |
| `none` | the plan runs to its end |

For now only lava raises the ground: ash and bombs do not build it yet. A `height` or `island`
goal needs eruptions that pour lava. A height at or above the world's top limit is refused.

## Phases
Phases are separated by spaces and run in order.

| Phase | Meaning |
|-------|---------|
| `<style>[:<kg/s>][/<d>]` | a guided eruption of that style (guided mode); without a duration, the style's typical one |
| `<style>/indefinite` | a guided eruption until the goal |
| `manual[:<m3/s>][/<d>]` | a manual eruption (manual mode); without a duration, until the goal |
| `repose/<d>` | a pause; it runs on the volcano's own clock, so a sprint shortens it |

Durations are written as in other commands: `90m`, `6h`, `3d`, `2y`, `12000t`.

Example: Hawaiian episodes a day apart until the summit is at Y 200:
```
/volcano Etna campaign start height:200 hawaiian/12h repose/1d hawaiian/12h repose/1d hawaiian/indefinite
```

## Preview
`preview` works out what a plan would erupt without changing the volcano: the volume and VEI of
each eruption, and what the magma supply does during the reposes. Every eruption is estimated on
the volcano as it is now. Goals that are shapes of the ground (height, island, radius, caldera,
reach) are shown as volumes only.

## Examples
- [Build a Stratovolcano](./tips/build_stratovolcano.md)
- [Building a Stratovolcano that reaches the sky](./tips/build_stratovolcano_sky.md)
