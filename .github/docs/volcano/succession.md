[<  Return to Typhon Docs](/DOCS.md)  
[<< Return to Volcano Docs](./index.md)  

# Ecological Succession

Ecological succession is the process of landscapes recovering after volcanic devastation, where life gradually reclaims volcanic wastelands through predictable patterns.

Typhon simulates this natural recovery process.

<img src="/.github/docs/volcano/assets/succession.png" width="400" />

## Recovery Stages

Volcanic landscapes recover through ecological succession stages:

### Primary Succession

Pioneer species colonize barren volcanic rock:
- Lichens and mosses create initial soil
- Hardy plants with wind-dispersed seeds follow
- Each plant generation contributes to soil building

Typhon simulates this gradual recovery by some of the volcanic rocks are turning into cobbled variants. and then into grass blocks over time.

**Implementation**:
- Grass blocks gradually appearing on weathered materials
- Initial vegetation in natural succession patterns
- Soil formation building upon previous generations

### Secondary Succession

More complex communities develop as soil improves:
- Shrubs and small trees replace initial colonizers
- Larger tree species establish
- Animal life returns as habitat develops

**Implementation**:
- Transition from grass to diverse vegetation
- Tree growth in progressed succession areas
- Return to natural-looking landscape over time

## Volcanic Activity Impact

Succession processes are influenced by volcanic activity:

- **Active Zones Resist Recovery**: Areas with high [heat values](./status.md) and intense [geothermal activity](./geothermal.md) resist succession

- **Activity Pauses Recovery**: Succession halts during `major activity` or `eruption imminent/erupting` states

- **Zoned Recovery**: Succession advances faster at greater distances from heat sources, progressing from edges inward

## Managing Succession in Your World

Recovery is the Paper plugin's. Its one switch is the node `recovery.enabled`.

### For a whole volcano
```
/volcano <v> set recovery.enabled <on|off>
```
`/volcano <v> recover` shows whether it is on.

### For one vent
A vent follows its volcano until set:
```
/volcano <v> vent <vent> set recovery.enabled <on|off|inherit>
```

### By hand
- At a position: `/volcano <v> recover here [at <x> <y> <z> [world]]`.
- With the recovery tool: `/typhon recover on` gives it to you; use it on volcanic ground. `/typhon recover off` takes it back.
