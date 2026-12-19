[<  Return to Typhon Docs](/DOCS.md)  
[<< Return to Volcano Docs](./index.md)  

# Volcanic Eruptions

Volcanic eruptions occur when molten rock, gas, and ash escape from the magma chamber to the surface. Typhon simulates realistic volcanic behavior based on real-life volcanoes.

## Starting and stopping

Who starts an eruption depends on the volcano's mode (`/volcano <v> mode [dynamics|guided|manual]`):

- **dynamics**: physics. Magma rises from the deep source, collects in reservoirs, and erupts when
  a dike reaches the surface. You can still open a conduit by hand with `/volcano <v> start`, on the
  reservoir under the vent.
- **guided** (the mode of a volcano you create): you name a style, and Typhon works out the magma,
  pressure and conduit under which the physics gives that style. With the setting
  [`guided.water magma`](../settings.md) it keeps the vent's `magma.water` and chooses only the rest.
  `/volcano <v> start [vent] <style> [kg/s] [for <duration>|indefinite]`. Without a duration the
  eruption lasts as long as that style typically does; with `for 6h` it is sized to end after
  about six hours; `indefinite` keeps it going until you stop it (Vulcanian and Plinian eruptions
  repeat instead, since they have no steady state). Physics still ends it, not a timer.
  `/volcano <v> vent <vent> extend <duration|indefinite>` changes that, counted from now.
- **manual**: `/volcano <v> start [vent]` holds the reservoir under the vent (or the deep source)
  at the pressure that gives the vent's [`lava.supply`](./config_nodes.md), and erupts its magma
  until you stop it. With the setting [`manual.hold`](../settings.md) at `supply` the body is fed
  `lava.supply` from below instead, and its pressure follows physics. A manual start works only in manual mode; leaving manual mode stops it.

`/volcano <v> stop [vent]` plugs the conduit in every mode. `pause` and `resume` halt and continue
all of the volcano's physics.

## Eruption Styles

Eruptions are classified into different styles based on their explosivity, lava composition, and eruptive character. Typhon simulates these styles to create realistic volcanic behavior:

| Hawaiian | Strombolian | Vulcanian |
|:--------:|:-----------:|:---------:|
| ![Hawaiian](/.github/docs/volcano/assets/hawaiian.png) | ![Strombolian](/.github/docs/volcano/assets/strombolian.png) | ![Vulcanian](/.github/docs/volcano/assets/vulcanian.png) |

### Hawaiian Eruptions

Characterized by fluid, low-viscosity basaltic lava with minimal explosivity. These eruptions create broad, gently sloping shield volcanoes.

**Features**:
- Fluid lava flows that travel great distances
- Gentle lava fountains from the main vent
- Shield-shaped volcanoes with broad, gently sloping sides
- "Rootless cones" can form in the slopes

### Strombolian Eruptions

Characterized by regular, moderate explosions that send incandescent cinder, bombs, and spatter into the air. These eruptions gradually build steep cinder cones.

**Features**:
- Moderate lava fountains
- Nighttime displays of glowing [volcanic bombs](bombs.md)
- Cone-building eruptions that construct steeper stratovolcanoes
- Cinder and spatter accumulation around the vent

### Vulcanian Eruptions

Characterized by thick, viscous magma that produces powerful explosions. Blasting volcanic bombs, ash, and pumice. 

**Features**:
- Powerful explosions that shoot material high above the volcano
- Significant [ash clouds](ash.md#ash-plumes) and [pyroclastic flows](ash.md#pyroclastic-flows)
- Large [volcanic bombs](bombs.md) that can damage structures
- Steep-sided volcanic cones

## Special Eruption Styles

Certain environmental conditions automatically trigger special eruption styles:

| Surtseyan | Pilinian |
|:--------:|:-----------:|
| ![Surtseyan](/.github/docs/volcano/assets/surtseyan.png) | ![Pilinian](/.github/docs/volcano/assets/pilinian.png) |


### Surtseyan Eruptions

Occur when magma erupts through water, creating distinctive jets of steam, ash, and volcanic fragments through water-magma interaction.

**Named when**:
- Water stands over the vent, and
- most of the erupted magma is broken up by the water and its jet reaches the air.

A jet that falls short of the water's surface collapses under water instead. In deep water no
column reaches the air.

**Features**:
- Steam-driven explosions
- Wet ash deposition via ash cloud formation
- Gradual landform building primarily with ash and lava, building to water surface

### Plinian Eruptions

The most powerful and destructive eruptions, featuring enormous ash plumes that reaches the sky and widespread pyroclastic flows.

**Triggered automatically during**:
- [Caldera formation](./caldera.md) events
- [Lateral blast](./lateral_blast.md) scenarios

**Features**:
- Massive ash plumes
- Even more widespread pyroclastic flows
- Covering extensive areas with ash trails several blocks deep

### Lava Dome Eruptions

Viscous lava oozes from the vent to form a dome structure that grows over time. When the dome reaches a critical size, it can collapse or explode, triggering pyroclastic flows.


## Asking for a style

A style is never forced. In guided mode `start <style>` solves for it; the reply says which magma,
pressure and conduit radius it chose, and how far inside that style they are. Set
`eruption.style` on a vent to make a style the default of its `start`. On a volcano with a real
reservoir, `/volcano <v> vent <vent> style <style>` shows what pressure and conduit the reservoir's
own magma would need; `apply` holds them. What actually erupts is classified as it goes, and
`/volcano <v> vent <vent>` shows the style asked for beside the style observed.

## Bombs

Bombs land where their launch speed, the air's drag and the wind put them, and pile up into a
scoria cone, spatter or, where hot clots land fast enough, lava. Nothing about them is set by
hand. `/volcano <v> vent <vent>` shows how far the vent's bombs reach right now.
