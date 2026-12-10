[<  Return to Typhon Docs](/DOCS.md)  
[<< Return to Volcano Docs](./index.md)  

# Volcanic Status

Volcanoes exist in a spectrum of activity states that indicate their internal pressure and potential for eruption.

Typhon simulates this spectrum of volcanic activity.

## Volcanic Activity States

Each vent can exist in one of five distinct states:

| Extinct | Dormant |  Minor Activity  |  Major Activity  | Erupting |
|:-------:|:-------:|:----------------:|:----------------:|:--------:|
| ![Extinct](/server-bukkit/src/main/resources/icons/[footage]/extinct.svg) | ![Dormant](/server-bukkit/src/main/resources/icons/[footage]/dormant.svg) | ![Minor Activity](/server-bukkit/src/main/resources/icons/[footage]/minor-activity.svg) | ![Major Activity](/server-bukkit/src/main/resources/icons/[footage]/major-activity.svg) | ![Erupting](/server-bukkit/src/main/resources/icons/[footage]/erupting.svg) |

### Extinct
<img src="/.github/docs/volcano/assets/status/extinct.png" alt="Extinct volcano Image" width="300" height="200"/>

Volcanoes with no magmatic system capable of future eruptions.

**Characteristics**:
- No heat signatures or geothermal activity
- Complete ecological [succession](./succession.md) throughout
- Automatic eruption triggers have no effect
- Plants and trees grow freely, even within crater

### Dormant
<img src="/.github/docs/volcano/assets/status/dormant.png" alt="Dormant volcano Image" width="300" height="200"/>

Volcanoes that maintain the potential to erupt, with active magma chambers but no current activity.

**Characteristics**:
- Occasional mild heat signatures in crater
- Minor geothermal features intermittently
- [Ecological succession](./succession.md) progresses except within crater
- Faint steam wisps occasionally from crater

### Minor Activity
<img src="/.github/docs/volcano/assets/status/minor-activity.png" alt="Minor Activity volcano Image" width="300" height="200"/>

Consistent, low-level signs of volcanic unrest with elevated activity.

**Characteristics**:
- Sustained [geothermal activity](./geothermal.md) in and near crater
- Occasional [volcanic gases](./geothermal.md#volcanic-gases) emission
- Minor heat signatures on upper flanks
- Ecological succession slowed but not halted
- More numerous and consistent steam vents
- Heat damage near vents
- Upper flank vegetation shows stress signs

### Major Activity
<img src="/.github/docs/volcano/assets/status/major-activity.png" alt="Major Activity volcano Image" width="300" height="200"/>

Intense signs of unrest indicating potential eruption is near.

**Characteristics**:
- Intense [geothermal activity](./geothermal.md) throughout edifice
- Rapid water evaporation in crater
- Upper flank vegetation dies from volcanic gases
- Lower flank vegetation shows stress signs
- Sustained fumarole activity with significant gas, steam, heat
- Significantly increased fumarole activity
- Widespread burning hotspots
- [Ecological succession](./succession.md) halted

### Eruption Imminent
<img src="/.github/docs/volcano/assets/status/eruption-imminent.png" alt="Eruption Imminent volcano Image" width="300" height="200"/>

Volcano on the verge of erupting with magma about to breach the surface. (In Typhon, this is internal state as having eruption's state without lava/bombs/ash actually emerging yet.)

**Characteristics**:
- All `Major Activity` effects present
- Maximal [geothermal activity](./geothermal.md) throughout
- Crater filled with intense heat, activity, and volcanic gas
- Heat damage throughout volcanic area
- Complete cessation of ecological processes
- Even more fumarole activity
- Incandescent glow may be visible in crater

### Erupting
<img src="/.github/docs/volcano/assets/status/erupting.png" alt="Eruption Imminent volcano Image" width="300" height="200"/>

Active eruption with magma, gas, and ash discharge.

**Characteristics**:
- All `Eruption Imminent` effects present
- Eruption in progress
- [Lava](./lava.md), [volcanic bombs](./bombs.md), and [ash](./ash.md) emerge from vent (depending on style)
- Intense geothermal activity and heat signatures throughout


## Monitoring Your Volcano

The status is derived from the volcano's unrest (earthquakes, uplift, gas) and is not set by hand.
`/volcano <v>` shows it for the volcano, `/volcano <v> vent <vent>` for a vent, and
`/volcano <v> plumbing unrest` the numbers behind it. A restless volcano that does not erupt is a
real shallow body: make one with `/volcano <v> intrude sill <depth m>`, or let a dynamics volcano
grow one.

## The Living Volcano

In Typhon, a volcano's status isn't just a label - it fundamentally affects how the volcano interacts with its environment:

- Higher activity levels increase [geothermal phenomena](./geothermal.md) like fumaroles
- The status influences how quickly [ecological succession](./succession.md) reclaims volcanic terrain
- Animal and plant life respond realistically to changing volcanic conditions
- Water bodies near the volcano are affected by heat levels
- The landscape gradually transforms based on the volcano's status

