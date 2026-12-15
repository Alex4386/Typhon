[<  Return to Typhon Docs](/DOCS.md)  
[<< Return to Volcano Docs](./index.md)  

# Volcanic Ash

Volcanic ash is pulverized rock, minerals, and volcanic glass violently ejected during explosive eruptions. It represents one of the most dangerous volcanic phenomena.

The ash rises in the eruption column, drifts with the wind and falls on the ground and on roofs. Near
the ground it hangs in the air as grey fog.

<img alt="pyroclastic flows" src="https://github.com/user-attachments/assets/bed69bbf-0d8b-4830-858a-33b94d8e9af1" width="400" />

## Ash in the air

Where ash is falling, players see grey fog. The more ash, the shorter the fog. Grass, leaves and the
sky turn grey too, and ash flakes drift down. The fog is only sent to players; the world's biomes do
not change. Turn it off with `ash.fog`.

Ash does no damage. Breathing a lot of it for a long time (more than the WHO's daily limit for fine
dust) makes players weak.

Gas masks and dust masks:

| Item | Recipe (shapeless) | Protects against | Wears out |
|---|---|---|---|
| Dust mask | 2 paper, 1 string | ash (cuts it tenfold) | after it has caught 200 mg of ash; then it breaks |
| Gas mask | leather cap, glass pane, 2 charcoal, iron ingot | ash and SO2, H2S (cuts them fiftyfold) | its filter, by the gas it takes; craft the mask again with a new filter |

Wear them on your head. Neither helps against CO2. Without the Fabric mod the masks are a paper and a
leather cap with their own names.

## Pyroclastic Flows

Pyroclastic flows are among the deadliest volcanic hazards - scalding avalanches of gas, ash, and rock that can travel at extreme speeds and reach temperatures of 1,000°C.

In Typhon, pyroclastic flows are simulated as fast-moving clouds of ash (shown as large `BlockDisplay` entities) cascading down the volcano's slopes during major explosive eruptions., in this cloud the following occurs:

**Features**:
- **Devastating Movement**: Flows race down the volcano's flanks, following valleys and topography
- **Heat Damage**: Superheated clouds ignite anything flammable in their path
- **Ash Deposition**: Flows leave behind layers of tuff (volcanic ash deposits)
- **Carbonization**: Trees caught in the flow are converted to coal blocks
- **Lethal to Players**: Players caught in these flows instantly perish due to extreme heat


## Ash Plumes

Ash plumes can rise miles into the atmosphere during major eruptions. These columns are not just visually spectacular - they impact weather and can collapse to form pyroclastic flows.

**Features**:
- **Towering Columns**: Plumes rise dramatically above the volcano, visible from great distances
- **Thermal Properties**: Superheated ash burns entities caught within the column
- **Realistic Dispersal**: Ash spreads outward at high altitudes, creating mushroom cloud appearance
- **Gradual Settling**: Fine ash particles slowly descend from the sky after major eruptions
- **Lethal to Players**: Going in to the ash plume results in instant death due to extreme heat
