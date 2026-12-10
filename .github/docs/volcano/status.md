[<  Return to Typhon Docs](/DOCS.md)  
[<< Return to Volcano Docs](./index.md)  

# Volcanic Status

Volcanoes exist in a spectrum of activity states that indicate their internal pressure and potential for eruption.

Typhon simulates this spectrum of volcanic activity.

## Volcanic Activity States

Each vent is in one of six states:

| Extinct | Dormant |  Minor Activity  |  Major Activity  | Erupting |
|:-------:|:-------:|:----------------:|:----------------:|:--------:|
| ![Extinct](/server-bukkit/src/main/resources/icons/[footage]/extinct.svg) | ![Dormant](/server-bukkit/src/main/resources/icons/[footage]/dormant.svg) | ![Minor Activity](/server-bukkit/src/main/resources/icons/[footage]/minor-activity.svg) | ![Major Activity](/server-bukkit/src/main/resources/icons/[footage]/major-activity.svg) | ![Erupting](/server-bukkit/src/main/resources/icons/[footage]/erupting.svg) |

The status is a readout of the volcano's unrest. It does not make anything happen by itself:
steam, fumaroles, hot ground, dying plants and gas come from the real temperature and gas of the
ground (see [Geothermal Activity](./geothermal.md)), so a volcano whose unrest comes from a deep
dike can be restless while its surface stays cold.

### Extinct
<img src="/.github/docs/volcano/assets/status/extinct.png" alt="Extinct volcano Image" width="300" height="200"/>

No magma under the vent can erupt again: for example a flank vent with no reservoir under it, after
its eruption.

### Dormant
<img src="/.github/docs/volcano/assets/status/dormant.png" alt="Dormant volcano Image" width="300" height="200"/>

Magma is there, but shows no unrest.

### Minor Activity
<img src="/.github/docs/volcano/assets/status/minor-activity.png" alt="Minor Activity volcano Image" width="300" height="200"/>

Low unrest: some earthquakes, uplift or gas above the background.

### Major Activity
<img src="/.github/docs/volcano/assets/status/major-activity.png" alt="Major Activity volcano Image" width="300" height="200"/>

Strong unrest: an eruption may be near.

### Eruption Imminent
<img src="/.github/docs/volcano/assets/status/eruption-imminent.png" alt="Eruption Imminent volcano Image" width="300" height="200"/>

Magma is on its way to the surface, but nothing has come out yet.

### Erupting
<img src="/.github/docs/volcano/assets/status/erupting.png" alt="Eruption Imminent volcano Image" width="300" height="200"/>

[Lava](./lava.md), [volcanic bombs](./bombs.md) and [ash](./ash.md) come out of the vent, depending
on the style.


## Monitoring Your Volcano

The status is derived from the volcano's unrest (earthquakes, uplift, gas) and is not set by hand.
`/volcano <v>` shows it for the volcano, `/volcano <v> vent <vent>` for a vent, and
`/volcano <v> plumbing unrest` the numbers behind it. A restless volcano that does not erupt is a
real shallow body: make one with `/volcano <v> intrude sill <depth m>`, or let a dynamics volcano
grow one.

## Succession

[Ecological succession](./succession.md) still reads the status: it is slower while a vent erupts
or an eruption is imminent, and it skips the crater of an active vent.
