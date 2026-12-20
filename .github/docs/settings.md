[<  Return to Typhon Docs](/DOCS.md)

# Settings and scales
<p align="right">Last Updated: <b>v1</b></p>

Typhon simulates in real units (metres, seconds, m³) and converts to blocks and ticks only where it touches the world. The settings on this page say how that conversion is done and how fast the slow processes run. The plugin and the Fabric mod share them.

## Reading and changing settings
| Layer | Command (Paper plugin and Fabric mod) | Stored in |
|---|---|---|
| global | `/typhon settings global [key] [value\|inherit]` | Paper: the `settings:` section of `plugins/Typhon/config.yml`. Fabric: `config/typhon-server.json`. |
| world | `/typhon settings world [world] [key] [value\|inherit]` (without a world: the one you are in) | `typhon/world.json` in the world's save folder |
| volcano | `/typhon settings volcano <v> [key] [value\|inherit]`, or `/volcano <v> set [key] [value\|inherit]` | `volcano.json` of the volcano |

Without a key the command lists every setting of that layer with where its value comes from; with a key it shows that one; with a value it sets it. A setting with named values (`deep.province`) takes the name, also in `config.yml`. `inherit` (or `-1`) follows the layer above again. The commands need the permission `typhon.settings` (`typhon.volcano.set` for `/volcano <v> set`). A file with a setting Typhon does not know is not loaded: it is set aside under another name and reported in the log.

## Layers
Every setting is looked up through four layers:

**built-in default → global (server config) → world → volcano**

- A world or a volcano stores only the values you changed there. Everything else follows the layer above **live**: change the global value and every world and volcano that did not override it uses the new value on its next step. Nothing is copied when a world or volcano is created (except pinned values, below).
- Setting a value to `inherit` (or `-1`) removes the override, so the value follows the layer above again.
- Asking for a setting always tells you where the value comes from, for example `scale.time = 3.6 s/tick (inherited from global "global")` or `speed.hydrothermal = 2 × (set on this volcano; parent says 1)`.
- The *scope* of a setting is the lowest layer that may override it. `world.biomeChanges` cannot be set on a single volcano.

### Live and pinned settings
- **Live** settings (time scale, lava display thickness, the speed multipliers, toggles) take effect at once, everywhere they are inherited.
- **Pinned** settings (lengths, datum, volume) define the geometry a volcano's lava and other stored state are measured in. A volcano keeps the values it was created with: they are pinned to it. Changing a pinned setting on the global or world layer is applied, warns you with the list of volcanoes that keep their value, and is used by **new volcanoes only**. A query on a pinned volcano shows both, e.g. `scale.horizontal = 10 m/block (pinned on this volcano; parent says 20)`.
- Changing a pinned setting on a volcano itself re-scales that volcano: its molten lava is frozen first. `-1` re-pins it to the current value of its world.

## Defaults
| Key | Default | Unit | Applies | Scope | Why |
|---|---|---|---|---|---|
| `scale.horizontal` | 10 | m/block | pinned | volcano | Real metres per block above ground, horizontally and vertically. A 150-block cone is a 1.5 km stratovolcano and flows of a few km fit in loaded chunks. It does not depend on the build height, so a taller world does not shrink the volcano. |
| `scale.datumY` | auto: the world's sea level | Y | pinned | volcano | The height where the vertical scale changes from `scale.horizontal` to `scale.underground`. Needs an explicit value in a world whose host reports no sea level. |
| `scale.meltSourceDepth` | auto: `scale.underground × (scale.datumY − lava level)` | m | pinned | world | The real depth that the lava at the bottom of the world stands for, measured from the datum: where the deep source of every volcano of the world lies. It follows from the underground scale and the height of the world (a vanilla overworld: 40 × 117 = 4680 m; a height-extended world is deeper). Set it only to give a world a fixed depth instead; `scale.underground` is then derived from it. |
| `scale.underground` | auto: 40, or `scale.meltSourceDepth / (scale.datumY − lava level)` where that depth is set | m/block | pinned | volcano | Real metres per block of depth below the datum. 40 m per block in every world puts the bottom of a vanilla overworld (sea level 63, lava at Y −54) about 4.7 km down, the depth of a shallow crustal reservoir, and keeps one block of rock the same thickness whatever the world's height. |
| `scale.lavaDisplayThickness` | 2.5 | m | live | volcano | The real thickness of molten lava that is shown as one full block. Real basalt flows are 1 to 5 m thick; at 10 m per block they would never be visible without this. It changes what is shown, not how much rock is left behind. |
| `scale.ashDisplayThickness` | 0.1 | m | live | world | Real thickness of fallen ash and lapilli that is shown as one block. The first block shows once the ash is this thick, the next ones each time it grows by a block's length. Thinner ash shows no block, but it is kept and counted. It changes what is shown, not how much ash lies there or what it weighs on roofs. |
| `scale.time` | 3.6 | s/tick | live | volcano | Physical seconds per server tick. 3.6 makes one Minecraft day one real day (72 times real time); 0.05 is real time. |
| `scale.volume` | 1 | × | pinned | volcano | Real m³ per m³ of block space. 1 is physical; above 1 the same eruption builds a smaller edifice. |
| `speed.heatConduction` | 1 | × | live | volcano | Physical. Scales the conductivity of rock in the heat field and nothing else, so on its own it changes how fast intrusions freeze against their supply. |
| `speed.plumbing` | 1 | × | live | volcano | The pace of the slow magmatic system: magma supply, dikes, sills, reservoirs and their slow kinetics, and heat conduction around the volcano, together. 1 is the world's clock: nothing below the ground is sped up by default, and a volcano that is to have a history is given one with a sprint (`gaia.siteAge` for the volcanoes Gaia creates) instead. Raising it speeds everything slow up by the same factor, so the balance between supply and freezing is kept; eruptions always run on the world's clock. |
| `speed.hydrothermal` | 1 | × | live | volcano | Physical, for the same reason: it has to stay in step with the heat it carries. It scales how fast groundwater flows, how fast it is recharged by rain, and how fast water and steam carry heat; the water table it settles at stays the same. |
| `speed.gasDiffusion` | 1 | × | live | volcano | Physical. It scales how fast gas rises through the ground. Gas in the air always moves in real physical time. |
| `speed.succession` | 10 | × | live | world | How fast plants come back on new ground. Forest returns to new lava in 100 to 300 years, on the 72× clock 1.5 to 4 years of server uptime; ×10 brings it down to a few months. Lowering it never takes plants away again. Nothing else in the simulation depends on it, so it is sped up. |
| `speed.weathering` | 1000 | × | live | volcano | Soil forms on basalt in 10³ to 10⁴ years; ×1000 gives days to weeks of uptime. |
| `world.biomeChanges` | 0 (off) | toggle | live | world | Whether volcanoes may change biomes. Biome edits are not undone by anything, so each world has to opt in. |
| `deep.province` | auto: inferred from the terrain at the site | choice | live | volcano | Where on a plate the volcano's mantle source melts: `arc`, `rift`, `hotspot`, `craton` or `ocean` (a mid-ocean ridge). It sets how much of the mantle melts and how oxidised it is, and so the iron, nickel, copper and gold the magma carries. `auto` reads the world generator's terrain around the volcano when it is made: a coast with mountains is an arc, open sea a ridge, a lone island a hotspot, a flat interior far from the sea a craton. Where the world tells nothing (a flat world), `ocean`, the commonest setting on Earth. |
| `reward.ores` | 0 (off) | toggle | live | world | A reward layer, not physics. Ore forms with it off as well. On, the deep magma of every volcano is fertile: the mantle melts far enough to set all its copper, gold and platinum free, and the magma is oxidised enough to carry them up to the bodies where ore forms. So ore is more common. |
| `reward.rockPicks` | 0 (off) | toggle | live | world | A reward layer, not physics. On, a few blocks of cooled lava and of bombs come out as amethyst, quartz, crying obsidian or nether quartz ore, as in Typhon v0. Silica-rich lava and bombs give the most. |
| `reward.geodes` | 0 (off) | toggle | live | world | A reward layer, not physics. On, thick basalt and andesite flows get a few small amethyst geodes in their upper part once that part has cooled below 60 °C. Real geodes take millions of years to fill; that wait is skipped. |
| `reward.geodeMinFlowM` | 5 | m | live | world | With `reward.geodes` on, the thinnest flow that gets geodes. The flow must also be at least 5 blocks thick to hold one. |
| `punishing.enabled` | 0 (off) | toggle | live | world | A gameplay layer, not physics: hazards lean toward players in the open. Off, nothing below `punishing.` is used. |
| `punishing.bombs.playerOdds` | 0.1 | × | live | volcano | With the layer on, how much more often bombs hit a player in the open: 0.1 is at most 10 % more. Bombs still land only where they would land anyway, and the same amount of rock falls. 0 is plain physics. |
| `punishing.targets.respawnGraceSeconds` | 60 | s | live | world | Real seconds after a respawn in which the layer passes a player by. Players in creative or spectator, flying or gliding are always passed by. |
| `punishing.disclose` | 1 (on) | toggle | live | world | With the layer on, the inspect tool says so and shows its odds. |
| `budget.tickMillis` | 2 | ms | live | global | Wall time per server tick that the subsurface engines (caves, plumbing, heat, groundwater and gas) of all worlds may use together. Each world gets a share in proportion to the work it had due, never less than 5 %. Work that does not fit stays due and is reported as lag. |
| `heat.geothermalGradient` | 30 | K/km | live | world | How fast rock gets warmer with depth where no volcano has heated it. 25 to 30 K/km is the continental average. |
| `rock.crustSilica` | 66 | wt% | live | world | SiO2 of ordinary stone: upper continental crust. It sets where stone starts to melt, and whether it holds quartz: from 64.5 it creeps instead of quaking above 300 °C, below that above 450 °C. |
| `rock.deepCrustSilica` | 58 | wt% | live | world | SiO2 of deepslate: a more mafic lower crust. It works as `rock.crustSilica` does. |
| `water.initialDepth` | 20 | m | live | world | How far under the ground the water table lies before it has been simulated. Under permeable ground the table starts near the datum instead, however high the terrain is. |
| `water.rainMax` | 2 | m/yr | live | world | Precipitation of a biome whose downfall is 1. A biome with downfall 0.5 gets half. 2 m/yr is a wet temperate climate. Rain is what refills the groundwater. The year's precipitation falls while it rains in the game, so it also sets how hard it rains then. |
| `water.stormRain` | 16 | mm/h | live | world | How hard it rains in a thunderstorm over a biome whose downfall is 1, once the rain has fully set in. A biome with downfall 0.5 gets half. 16 mm/h is the storm that comes every two years at Mount St. Helens, in a climate of about 2.3 m of rain a year. Fresh ash takes in only 2 to 5 mm/h, so storms make water run off it and start lahars. |
| `water.weatheredDepth` | 50 | m | live | world | Down to this depth the surface block decides how permeable the ground is (sand and gravel let water through, clay does not). Below it the ground is treated as ordinary crust, which gets tighter with depth. Lava flows, rock broken by quakes, old conduits and frozen dikes change this where they are. |
| `water.scanSectionsPerTick` | 4 | sections | live | world | The most 16-block sections Typhon reads from the world per tick to find flooded caves, lava pockets and rock kinds. Once a chunk is being read, the rest of what is asked of it is read in the same tick. One read costs about 0.1 ms. |
| `water.minBodyCells` | 4 | cells | live | world | The smallest patch of surface water that holds the water table at its level, counted in cells of 4 × 4 blocks. A bucket of water or a puddle does not count; a pond does. |
| `gas.layerHeight` | 10 | m | live | world | The height of the layer of air next to the ground that volcanic gas is mixed into. Gas concentrations are the average of this layer. |
| `gas.eddyDiffusivity` | 5 | m²/s | live | world | How fast gas spreads sideways in calm air. |
| `gas.entrainment` | 0.01 | m/s | live | world | How fast the gas layer mixes into the air above it. With the default layer height, gas that is no longer fed thins to a third in about 17 minutes. |
| `gas.scrubLength` | 100 | m | live | world | Sulfur dioxide that rises through this much water-filled rock is reduced to about a third (1/e). The sulfur stays in the ground. |
| `atmosphere.tropopause` | 11000 | m | live | world | Height above the datum where the air stops getting colder (6.5 °C per km below it, as in the ICAO standard atmosphere) and where the wind is strongest. 11 km is the standard atmosphere's; it is about 16 km in the tropics and 8 km near the poles. |
| `atmosphere.windSpeed` | 20 | m/s | live | world | Wind at the tropopause. The wind rises evenly from calm at the datum to this speed and dies away above it. It is stronger while it rains and thunders. 20 m/s is an estimate of an ordinary day at middle latitudes; jet streams reach 50 m/s and more. Nothing reads it yet but the inspect tool; ash clouds and tephra will drift with it. |
| `atmosphere.windDirection` | 270 | deg | live | world | Where the wind comes from, clockwise from north: 0 north, 90 east, 180 south, 270 west. The default is the westerly wind of the middle latitudes. |
| `geo.reservoirDepth` | 10 | m | live | world | The depth of the shallow ground whose wetness the surface shows. The ground counts as half wet when the water table is at this depth. |
| `plumbing.supply` | 0.05 | m³/s | live | volcano | Magma entering the deep source of a volcano in dynamics mode. A boundary condition of the site, like the composition of that magma: 0.01 to 0.3 m³/s covers most arc and hotspot volcanoes, and Gaia gives each site its own value. 0 = no source: nothing new forms and what is there freezes. A volcano in manual mode is never supplied. |
| `manual.hold` | pressure | choice | live | volcano | What a manual start holds on the body under the vent. `pressure`: the body is held at the pressure that gives the vent's `lava.supply`, and as much comes in from below as erupts; the vent erupts that flux from the start. `supply`: `lava.supply` comes in from below and the body is not held; its pressure, the flow and the level of the magma in the conduit follow physics. The flow settles at the same flux, but a body too weak to lift its magma to the vent erupts nothing until the supply has filled it, and its magma stands under the vent until then. A body at its rupture limit takes no more. `pressure` is the default because it gives the asked flux at once; `supply` can take a long time to settle on a large body. Changing it during an eruption switches that eruption at its next step. |
| `guided.water` | free | choice | live | volcano | The water of the magma a guided start erupts. `free`: Typhon chooses it with the rest of the magma, as the style needs. `magma`: it keeps the vent's `magma.water` (the site's `source.water` until set) and chooses only the rest, so a dry magma may not give an explosive style. |
| `plumbing.sourceVolume` | 10000000000 | m³ | live | volcano | Elastic volume of the deep source region. It cannot be observed; with the supply it sets how much magma one pulse carries (volume × compressibility × the pressure the source's wall breaks at) and how long the source takes to fill again. |
| `plumbing.fractureToughness` | 10000000 | Pa·m^0.5 | live | volcano | What the tip of a dike or sill has to overcome to advance. Field-scale values are 10⁷ to 10⁹, far above laboratory ones. |
| `plumbing.maxMoltenDikes` | 8 | dikes | live | volcano | The most dikes a volcano simulates at once. A performance cap, not physics: when it is reached the coldest waiting dike is turned into cells as it is. The number of times this happened is reported. |
| `plumbing.lockUp` | 0.5 | fraction | live | volcano | The crystal fraction at which a magma mush stops flowing: above it magma is no longer part of an eruptible reservoir. |
| `plumbing.crystalSize` | 0.002 | m | live | volcano | The size of the crystals that settle to the floor of a reservoir. Settling goes with its square. |
| `plumbing.meltCompressibility` | 1.0E-10 | 1/Pa | live | volcano | Compressibility of bubble-free magma. Bubbles add to it by themselves. |
| `plumbing.crystalSilicaDeficit` | 6 | wt% | live | volcano | How much poorer in silica the settling crystals are than the melt they leave: this is what makes a reservoir evolve towards silicic magma. |
| `rock.shearModulus` | 3000000000 | Pa | live | volcano | Shear modulus of the crust. With the Poisson ratio it sets how wide a dike opens and how much the ground moves for a given intrusion. |
| `rock.poissonRatio` | 0.25 | ratio | live | volcano | Poisson ratio of the crust. |
| `stress.friction` | 0.6 | ratio | live | volcano | Friction coefficient of the crust in the test for where rock breaks (Byerlee 1978). Rock slips on a plane when the shear stress exceeds the cohesion plus this times the normal stress less the pore pressure. |
| `stress.residualFriction` | 0.5 | ratio | live | volcano | Friction of a plane while it slips. An earthquake drops the shear stress on the plane to this times the normal stress less the pore pressure, so it sets the size of the quakes. It also sets how much of `stress.regionalDifferential` the ground holds near the surface: at 0 it holds none. Above `stress.friction` the friction is used instead. |
| `stress.regionalDifferential` | 1000000 | Pa | live | volcano | How much more compressive the horizontal stress along the site's stress azimuth is than the other directions. On flat ground dikes strike along that azimuth. A boundary condition: regional tectonics are not modelled. Near the surface the ground holds only as much of it as friction on its planes allows, at `stress.residualFriction`. |
| `caldera.rateStateA` | 0.008 | ratio | live | volcano | How much the friction on a caldera's ring fault rises at once when it slips faster (the direct effect a of rate-and-state friction). |
| `caldera.rateStateBMinusA` | 0.0025 | ratio | live | volcano | How much weaker the ring fault gets while it keeps slipping fast (b − a). Above 0 the caldera floor drops in sudden steps with a quake each, as at Kīlauea in 2018; at 0 or below it sinks smoothly. |
| `caldera.slipWeakeningM` | 0.001 | m | live | volcano | Slip over which the ring fault's friction changes (dc). Larger values let the floor sink smoothly instead of in steps. |
| `unrest.seismicEfficiency` | 0.001 | fraction | live | volcano | The share of the conduit flow's mechanical power that is radiated as volcanic tremor. |
| `conduit.friction` | 0.02 | ratio | live | volcano | Darcy friction factor of turbulent magma flow in the conduit (Wilson & Head 1981). |
| `conduit.fragmentationPorosity` | 0.75 | fraction | live | volcano | Gas volume fraction at which rising magma foam breaks into fragments: where an eruption turns explosive. |
| `conduit.permeability` | 1.0E-11 | m² | live | volcano | Permeability of the bubble network gas leaks out through on the way up (Klug & Cashman 1996: 1e-14 to 1e-11). More leakage makes eruptions gentler. |
| `conduit.gasViscosity` | 3.0E-5 | Pa·s | live | volcano | Viscosity of the magmatic gas. |
| `conduit.bubbleDiameter` | 0.03 | m | live | volcano | Size of a bubble that rises through the melt on its own; with the melt viscosity it sets how much gas separates into slugs. |
| `conduit.coalescenceViscosity` | 1000 | Pa·s | live | volcano | Melt viscosity above which bubbles no longer merge into slugs (no Strombolian bursts in stiff magma). |
| `conduit.slugLength` | 4 | radii | live | volcano | Length of a gas slug in conduit radii. |
| `conduit.slugEjectaRatio` | 50 | kg/kg | live | volcano | Magma a bursting slug throws out per kilogram of its gas. |
| `conduit.thermalDiffusivity` | 1.0E-6 | m²/s | live | volcano | Thermal diffusivity of the rising magma: with the critical Graetz number it sets how slowly magma may rise before it freezes in the conduit. |
| `conduit.criticalGraetz` | 10 | ratio | live | volcano | Graetz number below which rising magma freezes in the conduit: the end of an eruption. |
| `conduit.brittleStress` | 100000000 | Pa | live | volcano | Stress at which melt breaks like glass instead of flowing (Papale 1999): brittle fragmentation makes fine ash. |
| `conduit.domeViscosity` | 1000000000 | Pa·s | live | volcano | Lava viscosity that weighs the share of a stiff exit lost to dome collapses (a shortcut until dome stability). |
| `clast.ashMedian` | 5.0E-4 | m | live | volcano | Median size of brittle ash fragments before the gas correction. |
| `clast.fluidMedian` | 0.05 | m | live | volcano | Median size of fluid spatter. Its finest part, under 0.3 mm, goes up as Pele's hair and tears. |
| `clast.sigmaPhi` | 2 | phi | live | volcano | Spread of the log-normal fragment sizes. |
| `clast.bombSize` | 0.064 | m | live | volcano | Size above which a fragment counts as a bomb. |
| `clast.density` | 1500 | kg/m³ | live | volcano | Density of the fragments; also what turns erupted mass into blocks owed to the world. |
| `clast.drag` | 1 | ratio | live | volcano | Drag coefficient of a flying fragment, and of the coarse clasts settling out of a surge. |
| `clast.heatCapacity` | 1200 | J/kg/K | live | volcano | Specific heat of the fragments. |
| `clast.heatTransfer` | 700 | W/m²/K | live | volcano | Heat a flying fragment loses per area and kelvin. |
| `column.windEntrainment` | 0.5 | ratio | live | volcano | How fast the column draws in air from a cross wind, as a share of the wind (Bursik 2001; 0.3 to 1 in the literature). |
| `column.umbrellaShape` | 0.2 | ratio | live | volcano | Shape factor of the umbrella cloud spreading at the column's neutral height (Suzuki & Koyaguchi 2009). |
| `lightning.ventSparks` | 0.007 | 1/kg | live | volcano | Small sparks at the vent per kg of fragments it throws out (Augustine 2006, Thomas et al. 2010). Only shown. |
| `lightning.flashes` | 119 | 1/min | live | volcano | Lightning flashes a minute in the plume of a steady eruption of 1e6 kg/s of ash (fitted to Augustine 2006). Only shown, with thunder. |
| `lightning.flashExponent` | 0.351 | ratio | live | volcano | How the flash rate grows with the ash rate: the rate goes with the ash rate to this power. Under 1, a large plume flashes less per kg of ash (fitted through Hunga 2022). |
| `lightning.ground` | 0.0033 | ratio | live | volcano | Share of the flashes that strike the ground (fitted to Kelud 2014, Hargie et al. 2019). |
| `lightning.iceShare` | 0.01 | ratio | live | volcano | Share of the water a column carries above the −20 °C level that charges the plume as ice crystals, as in thunderstorms (Deierling et al. 2008). |
| `lightning.riseTime` | 87 | s | live | volcano | How long the ash of an explosion takes to rise into the plume and charge it. |
| `lightning.chargeLife` | 228 | s | live | volcano | How long the plume stays charged enough to flash after the vent stops feeding it. |
| `bombs.spreadAngle` | 30 | ° | live | volcano | Half-angle from the vertical of the cone bombs are thrown in. An estimate. |
| `bombs.reposeAngle` | 33 | ° | live | volcano | Steepest slope loose bombs and scoria rest on; steeper, they roll down (cinder cones stand at 30–33°, Wood 1980). |
| `bombs.packing` | 0.6 | fraction | live | volcano | Share of a bomb deposit's volume the clasts fill; the rest is the gaps between them. |
| `pdc.retardingStress` | 5000 | Pa | live | volcano | Stress that holds back the dense base of a pyroclastic density current. Higher, it stops sooner and leaves a thicker deposit. Published values for real flows run from 2 to 54 kPa, higher for larger and thicker flows (Ogburn & Calder 2017); 5 kPa is Tungurahua 2006's, 2.5 kPa Merapi's of 5 November 2010 (Kelfoun et al. 2017). These are fitted for a dense base of 1600 kg/m³; a current of lighter or heavier clasts gets the stress in proportion, so it stops at the same thickness. |
| `bombs.apparentHitArea` | 1 (on) | toggle | live | world | Whether bombs hit a block a player placed as 1 m² and players at their real size. Off: both at the world's scale, where a block's face is the block length squared, so they are hit far more often. |
| `gaia.siteAge` | 10000 | yr | live | world | The years of history a volcano that Gaia creates lives through before players meet it: a sprint in the background, through eruptions, which places no blocks. |
| `world.blockWrites` | 800 | blocks/tick | live | world | The most blocks all of Typhon's engines together write to a world per tick. Lava flows get the most; magma, surface features, rock alteration, deposits and ground that rises or sinks each have a share. A share nobody uses goes to the others. |
| `scale.sheetDisplayThickness` | 1 | m | live | volcano | Real thickness from which a dike, a sill or a conduit is drawn as blocks, one block thick. Thinner sheets exist in the simulation only. |
| `effects.breach` | 1 (on) | toggle | live | world | Whether magma under pressure flows into caves and tunnels that reach it, and breaks thin walls. Off: a body that is dug into stays where it is. |
| `scale.sulfurDisplayThickness` | 0.02 | m | live | volcano | Real thickness of a sulfur crust that is shown as one block of sulfur. A real crust is centimetres thick, so a block stands for much less sulfur than it would hold. |
| `effects.evaporation` | 1 (on) | toggle | live | world | Whether ground hotter than boiling boils away water standing on it and refuses water buckets. Seas and rivers are never boiled away. |
| `effects.burn` | 1 (on) | toggle | live | world | Whether ground above 120 °C sets players and mobs standing on it on fire. |
| `effects.gasDamage` | 1 (on) | toggle | live | world | Whether volcanic gas near the ground makes players and mobs sick (nausea) and hurts them (poison). |
| `effects.spawnSuppression` | 1 (on) | toggle | live | world | Whether mobs stop spawning on ground above 50 °C or in gas that makes them sick. |
| `effects.ashIrritation` | 1 (on) | toggle | live | world | Whether ash in the air irritates players: when what they breathed averages above the WHO's PM10 guideline over the last day (45 µg/m³), or above 100 µg/m³ over the last hour (the level at which volcano ash alerts ask everyone to wear a mask), they get weakness. Ash never does damage. A dust mask or a gas mask cuts what they breathe. |
| `effects.radiantHarm` | 1 (on) | toggle | live | world | Whether heat radiated by lava, lava fountains and hot fresh deposits burns players and mobs. Armour cuts it, Fire Resistance and fire-immune mobs are safe. A player hears a hiss as the heat becomes dangerous. |
| `effects.radiantIgnition` | 1 (on) | toggle | live | world | Whether heat radiated by lava, lava fountains and hot fresh deposits sets wood and plants alight. Wood can catch fire by itself in strong heat, and in weaker heat when a fire or a lit campfire is next to it. Leaves, grass and flowers only catch fire with a flame next to them. It burns what lava would set alight, and only where the fire spread game rule lets fire spread: everywhere at -1, or within its radius of a player. |
| `effects.pdcHarm` | 1 (on) | toggle | live | world | Whether pyroclastic density currents harm players and mobs: their heat and their ash, breathed in, hurt the longer one stays in them, and their flow pushes. A closed room keeps them out for a while; a broken window lets them in. A dust mask or a gas mask cuts the ash breathed. |
| `effects.blastHarm` | 1 (on) | toggle | live | world | Whether the air blasts of volcanic explosions hurt players and mobs near a player and throw them away from the vent. Being thrown against a wall hurts more than the blast itself. |
| `effects.blastGlass` | 1 (on) | toggle | live | world | Whether the air blasts of volcanic explosions break the windows, doors and masonry players placed. Windows facing the vent break first. |
| `effects.treeSize` | real | choice | live | world | How big a tree is when a pyroclastic density current pushes on it: `real` (its species' real height and trunk), `apparent` (its trunk as it looks, 1 m a block) or `world` (its trunk at the world's scale). A felled tree lies along the flow. |
| `ash.fog` | 1 (on) | toggle | live | world | Whether players see the ash in the air as grey fog. The fog is a biome sent to players only; nothing is changed in the world. The thicker the ash, the shorter the fog. |
| `ash.fogForeignBiomes` | 1 (on) | toggle | live | world | Whether biomes from other datapacks and mods, which have no ash-fog version of their own, get the plain grey one. Off: they are left as they are. Single biomes can be listed in the biome tags `#typhon:ash_fog_deny` (never painted) and `#typhon:ash_fog_allow` (painted even with this off). |
| `effects.lightningStrikes` | 1 (on) | toggle | live | world | Whether volcanic lightning strikes the ground for real: it sets fires and hits lightning rods. Off: the strikes are only shown. |
| `effects.copperDose` | 360000 | ppm·s | live | world | Acid gas that weathers copper by one stage: 100 ppm for an hour. A gameplay value. |
| `effects.cookDose` | 3000 | K·s | live | world | Heat above 70 °C that cooks food dropped on hot ground: about what a furnace gives in its 10 seconds. A gameplay value. |
| `effects.warmRock` | 60 | °C | live | world | Rock temperature from which a player nearby sees a heat shimmer and hears a low rumble. Above boiling the rock hisses. |
| `effects.magmaCueRange` | 12 | blocks | live | world | How near magma a player has to be, through rock, to hear it rumble and see dust fall. 0 = never. |
| `inspect.updateTicks` | 5 | ticks | live | global | Server ticks between two updates of the inspect tool. |
| `visual.bytesPerTick` | 4096 | bytes | live | global | Bytes a player is sent per tick, on average: eruption, inspect and underground data with the mod, display entities without it. |
| `display.keyframeTicks` | 4 | ticks | live | global | A player without the mod sees a flying bomb move in straight steps between keyframes. At 4 ticks and the default bomb settings a step misses the arc by about half a block, a few percent of its height. Shorter steps cost more bandwidth. |
| `display.nearBlocks` | 32 | blocks | live | global | Display entities this close are shown in full detail, as are those in view or heading for the player. Others are shown in longer steps, and under the bandwidth limit they wait. |
| `display.bombTimeScale` | 0.1 | s/s | live | global | Slows down how bombs are drawn: screen seconds per physical second of flight. At 0.1 most flights take 0.5 to 3 s on screen. The physics stays on the world clock. 0 draws them at the world clock. |
| `display.bombsPerTick` | 3 | bombs | live | global | Most bombs drawn per vent and tick. A vent that throws more is drawn throwing a representative few. 0 draws none. |
| `display.bombTrueSize` | 0 (off) | toggle | live | global | Off: a bomb is drawn one block per metre of its size, like players. On: at the world's scale, so mostly smaller than a block. |
| `display.bombLandingWait` | 1 (on) | toggle | live | global | Whether the deposit block where a drawn bomb lands waits until the bomb is seen landing. |
| `display.fountainPieces` | 16 | displays | live | global | Most glowing blocks a lava fountain is drawn with for players without the mod. A fissure's curtain of fire gets one per segment; a longer fissure has neighbouring segments merged to fit. 0 draws none. |
| `display.pdcPuffs` | 128 | displays | live | global | Most grey puffs drawn at once for the ash clouds of pyroclastic density currents, for players without the mod. A puff stands where the cloud passes, as high as the cloud, and goes when it has passed. 0 draws none. |
| `display.laharCells` | 512 | displays | live | global | Most mud blocks drawn at once for flowing lahars. A block stands over each 4 by 4 patch the flow runs over, as high as the flow there, until the flow has passed. Everyone sees them, with or without the mod. 0 draws none. |
| `display.pdcTimeScale` | 0 | s/s | live | global | Slows down how pyroclastic density currents are drawn: screen seconds per physical second. Only the drawing is slowed; what a current buries, fells, breaks and burns happens at the world clock. 0 draws them at the world clock. |
| `display.raftFooting` | 1 (on) | toggle | live | global | Whether players can stand on pumice rafts. Under a player over a raft the server keeps invisible shulkers, which do nothing; every client stands on them, with or without the mod. Paper does not save them. A Fabric server may save them with the chunk, and Typhon removes them when the chunk loads again; a world opened without the mod keeps them until `/kill @e[tag=typhon_raft_top]`. Off: rafts are only shown. |
| `display.tubePassages` | 1 (on) | toggle | live | volcano | Whether a drained lava tube lower than a block is drawn as a one-block passage you can walk through. A tube a block or more tall is always drawn as it is. |
| `display.tubePassageMin` | 1 | m | live | volcano | How tall a drained tube has to be to be drawn as a passage. Hawaiian tubes are 1 to 4 m tall, so at 1 m most are. |

There is one physical clock per world, running at `scale.time`. A speed multiplier scales the coefficients of its own process (for `speed.heatConduction`, the conductivity of rock), never the elapsed time, so two multipliers never compound. A multiplier of `0` stops the process. Later versions add more multipliers under `speed.`.

## Gameplay switches
These settings are game choices, not physics. Each one is described in the table above.

- On by default: `effects.radiantHarm`, `effects.radiantIgnition`, `effects.blastHarm`, `effects.blastGlass` and `effects.lightningStrikes`. Off, radiant heat no longer burns or sets things alight, blasts no longer hurt or break windows, and lightning is only shown.
- Off by default: `reward.ores`, `reward.rockPicks` and `reward.geodes` make volcanoes more rewarding.
- Off by default: `punishing.enabled` makes bombs lean a little toward players in the open. Everything under `punishing.` works only while it is on.

## The underground scale and the lava level
Typhon never assumes a world height or a lava level. It reads the world's lowest and highest Y and its sea level, and it **observes** the level of the lava lakes at the bottom of the world in loaded chunks. The observed level is stored with the world.

- Until a lava level has been observed, the bottom of the world is used instead (the value is slightly smaller, and volcanoes created in that time keep it).
- A height-extended world keeps 40 m per block and is deeper for it: sea level 63 with lava at Y −2022 puts the source about 83 km down. Set `scale.meltSourceDepth` (or `scale.underground`) on such a world if that is not what you want.
- A world without a finite vertical range and without an observed lava level has no depth for its melt source, so `scale.underground` stays unresolved (and, if the host reports no sea level, none for `scale.datumY`). Set both on the world; until then no volcano can be created there and a query shows `needs an explicit value`.
- Lava within 8 blocks of sea level is not taken for the lava of the world's bottom. **The Nether** (sea level 32, lava ocean up to Y 31) therefore always uses its bottom: 32 blocks at 40 m, a source 1280 m down, the same for every volcano there.
- At least 8 blocks must lie between the datum and the lava level (or the bottom) to derive a value. **The End** (sea level at the world's bottom) and **superflat** worlds have fewer: `scale.underground` needs an explicit value there, and the message says so (`only 1 blocks lie between the datum ... at least 8 are needed`).
- A derived value outside the limits below is not used either (for example `scale.meltSourceDepth = 1` in the overworld gives 0.0085 m/block): the query shows why, and no volcano is created until one of the two settings is changed.
- `-1` always means "follow the parent" when you set a value. A world whose sea level is Y −1 still works: its volcanoes pin −1 as their datum; only setting `scale.datumY` to −1 by hand is not possible.


## Fabric mod (client)
The mod keeps its own display settings in `config/typhon.json`; Mod Menu opens a screen for them. They change only what your client draws.

| Key | Default | Why |
|---|---|---|
| `render` | true | Draw eruptions from the simulation data the server sends. |
| `columnRaymarch` | true | Draw eruption columns as a volume, at true size and beyond the render distance. Off: particles within the render distance. Particles are also used while an Iris shader pack is on. |
| `columnHalfResolution` | false | Draw the columns at half the screen resolution: cheaper, softer edges. |
| `columnSteps` | 48 | Samples along each column ray (24, 48 or 96). More is smoother and costs more GPU time. |
| `plumeParticlesPerTick` | 16 | Particles a tick for each fountain, and for each column where particles draw it. |
| `debugOverlay` | false | Show the received state as text. |

## Limits
| Key | Accepted values |
|---|---|
| `scale.horizontal` | 0.01 to 10000 |
| `scale.datumY` | whole numbers, −8000000 to 8000000. `-1` always means "follow the parent", so a datum at exactly Y −1 cannot be set. |
| `scale.meltSourceDepth` | 1 to 1000000 |
| `scale.underground` | 0.01 to 100000 |
| `scale.lavaDisplayThickness` | 0.01 to 1000 |
| `scale.ashDisplayThickness` | 0.0001 to 1000 |
| `scale.time` | 0.001 to 1000000 |
| `scale.volume` | 0.000001 to 1000000 |
| `speed.*` | 0 to 1000000000 |
| `world.biomeChanges` | 0 or 1 |
| `deep.province` | `auto`, `arc`, `rift`, `hotspot`, `craton`, `ocean` |
| `reward.ores`, `reward.rockPicks`, `reward.geodes` | 0 or 1 |
| `reward.geodeMinFlowM` | 1 to 60 |
| `punishing.enabled`, `punishing.disclose` | 0 or 1 |
| `punishing.bombs.playerOdds` | 0 to 3 |
| `punishing.targets.respawnGraceSeconds` | 0 to 600 |
| `budget.tickMillis` | 0 to 1000 |
| `heat.geothermalGradient` | 0 to 1000 |
| `rock.crustSilica`, `rock.deepCrustSilica` | 40 to 80 |
| `plumbing.supply` | 0 to 1000000 |
| `manual.hold` | `pressure`, `supply` |
| `guided.water` | `free`, `magma` |
| `plumbing.sourceVolume` | 1000 to 1e15 |
| `plumbing.fractureToughness` | 1 to 1e12 |
| `plumbing.maxMoltenDikes` | 0 to 1024 |
| `plumbing.lockUp` | 0.1 to 0.9 |
| `plumbing.crystalSize` | 0.00001 to 1 |
| `plumbing.meltCompressibility` | 1e-13 to 1e-6 |
| `plumbing.crystalSilicaDeficit` | 0 to 30 |
| `rock.shearModulus` | 1000000 to 1e12 |
| `rock.poissonRatio` | 0 to 0.49 |
| `stress.friction` | 0 to 2 |
| `stress.residualFriction` | 0 to 2 |
| `stress.regionalDifferential` | 0 to 1e9 |
| `caldera.rateStateA` | 0.0001 to 0.1 |
| `caldera.rateStateBMinusA` | -0.05 to 0.05 |
| `caldera.slipWeakeningM` | 0.000001 to 1 |
| `unrest.seismicEfficiency` | 0 to 1 |
| `conduit.*`, `clast.*` | the ranges listed by `/volcano <v> set <key>` |
| `column.windEntrainment` | 0 to 2 |
| `column.umbrellaShape` | 0.01 to 2 |
| `lightning.ventSparks` | 0 to 1 |
| `lightning.flashes` | 0 to 100000 |
| `lightning.flashExponent` | 0 to 2 |
| `lightning.ground`, `lightning.iceShare` | 0 to 1 |
| `lightning.riseTime`, `lightning.chargeLife` | 1 to 100000 |
| `bombs.spreadAngle` | 0 to 89 |
| `bombs.reposeAngle` | 10 to 60 |
| `bombs.packing` | 0.1 to 1 |
| `pdc.retardingStress` | 2000 to 54000 |
| `gaia.siteAge` | 0 to 1e9 |
| `water.initialDepth` | 0 to 10000 |
| `water.rainMax` | 0 to 100 |
| `water.stormRain` | 0 to 500 |
| `water.weatheredDepth` | 0 to 100000 |
| `water.scanSectionsPerTick` | 0 to 4096. `0` stops all bulk reads: rock kinds, flooded caves and lava pockets are then never read. |
| `water.minBodyCells` | 1 to 4096 |
| `gas.layerHeight` | 0.1 to 1000 |
| `gas.eddyDiffusivity` | 0 to 10000 |
| `gas.entrainment` | 0 to 100 |
| `gas.scrubLength` | 0.01 to 1000000 |
| `atmosphere.tropopause` | 1000 to 50000 |
| `atmosphere.windSpeed` | 0 to 200 |
| `atmosphere.windDirection` | 0 to 360 |
| `geo.reservoirDepth` | 0.1 to 1000 |
| `world.blockWrites` | 0 to 1000000. `0` stops every block write: the simulation runs on and the world catches up when it is raised. |
| `scale.sheetDisplayThickness` | 0.001 to 10000 |
| `inspect.updateTicks` | 1 to 1200 |
| `visual.bytesPerTick` | 256 to 1048576 |
| `display.keyframeTicks` | 1 to 59 |
| `display.nearBlocks` | 1 to 1024 |
| `display.bombTimeScale` | 0 to 20 |
| `display.bombsPerTick` | 0 to 64 |
| `display.fountainPieces` | 0 to 64 |
| `display.pdcPuffs` | 0 to 1024 |
| `display.laharCells` | 0 to 4096 |
| `display.pdcTimeScale` | 0 to 20 |
| `display.tubePassageMin` | 0 to 1000 |
| `scale.sulfurDisplayThickness` | 0.0001 to 1000 |
| `effects.treeSize` | `real`, `apparent`, `world` |
| `effects.copperDose` | 1 to 1e12 |
| `effects.cookDose` | 1 to 1000000000 |
| `effects.warmRock` | 0 to 2000 |
| `effects.magmaCueRange` | 0 to 64 |
