> This note may be out of date. The source comes first: read the code before acting on anything here.

# Mod experience ideas

Status: idea list, 2026-12-11. None of this is built or decided.

## Purpose

- A pool of ideas for the owner to pick from, beyond the items already planned.
- Planned items are not repeated here. An idea that goes deeper into a planned item says so on its "Extends" line.
- Every idea names the simulated quantity behind it. Nothing here is meant as a switch or a timer.
- Two judges scored each idea from 1 to 5:
  - **Realism**: is it driven by physics, and does the player feel it?
  - **Feasibility**: cost and risk in core, Paper, Fabric 26.x, Sodium and Iris.
- "Combined" is the sum of both scores.

## Strongest candidates

Ranked by combined score. Ties are broken by how much the player feels it.

1. **Radiant heat exposure** (9). Heat from lava drives you back and sets wood on fire before the flow arrives. Same on vanilla.
2. **CO₂ pools in hollows** (9). Torches go out at knee height, and a crouching player suffocates. Same on vanilla.
3. **Live and seasonal weather drive groundwater, lahars and snowmelt** (9). Replaces static biome downfall with real rain.
4. **Fountains and curtains of fire at real scale** (8). Replaces the FLAME-particle cylinder with a real fountain.
5. **Vog and ash fog** (8). Visibility and daylight follow the real airborne load.
6. **Volcanic lightning driven by the plume** (8). Plinian columns storm, fountains never do.
7. **Ground cracks before a dike breaks out** (8). Cracks follow the strain field and line up with the dike.
8. **Crust bearing on cooling lava** (8). A young crust breaks under you; a week later it holds a horse.
9. **Client-side seismic shaking** (8). Smooth camera shake with a per-player slider, instead of the teleport jitter.
10. **Fighting the flow** (8). Berms, seawater cooling and levee breaches, as at Heimaey and Etna.
11. **Seismometer stations** (8). Helicorder drum, RSAM, audification and hypocentre location.
12. **Steam versus ash plume colour** (8). Whiteness, condensation and pileus from water content and weather.
13. **Rain, snow and the sea meeting hot rock** (8). Steam, hiss and laze at ocean entries.
14. **Stratospheric sulfate veil** (8). Red sunsets and hazy skies for months after a big eruption.
15. **Sculk sensors hear the quakes** (8). Redstone early-warning nets, fully vanilla.

Left out of the list on experience value:

- At 9: the public Typhon API. Players feel it only through other mods.
- At 8: hazard map product, minimap and web-map layers, eruption chronicle, accessibility, data-driven rock mapping, smell cues.

## Ideas per area

| Area | Ideas |
|---|---|
| Light, sky and air | 8 |
| Eruption and lava visuals | 6 |
| Sound | 7 |
| Ground motion | 4 |
| Hazards to the body | 9 |
| Instruments and observatory | 10 |
| Lava and geothermal fields | 5 |
| Weather, land and life over time | 5 |
| Water, ice and the sea | 5 |
| Network, performance and operators | 3 |
| Mod integrations and API | 6 |
| Records, replay and play modes | 6 |
| Accessibility | 1 |
| Total | 75 |

## Light, sky and air

### One blackbody palette, and lava light that reaches the clouds

Extends: mod lava rendering (temperature glow) and the mod-rendered ash plume.

- **Player:** Everything hot glows in its real colour: lava, fountains, bombs, PDC fronts, dome cracks, fresh deposits.
  - 1150 °C basalt is yellow-orange, 800 °C cherry red, and below about 550 °C nothing glows in daylight.
  - At night a flow lights the ground around it.
  - Plume, steam and vog undersides turn orange over a lava lake or flow field, as over Halema'uma'u.
- **Driven by:** `temperatureC` on LavaCell, Fountain, Bomb and PdcFront.
  - Radiated power = crust-free area × emissivity × σT⁴, so a crusted flow glows only through its cracks.
  - Cloud underside light = summed radiance of emitter clusters, attenuated by distance and plume optical depth.
- **Mod:** Client only, no new server data.
  - One Planck-to-sRGB lookup table, shared by every renderer.
  - Each frame, cluster lava cells into 16-32 emitters weighted by σT⁴·area.
  - Feed them to the lava, plume and bomb shaders as point lights, and to LambDynamicLights if present.
- **Vanilla:** Unchanged (lava blocks emit light 15).
- **Scores:** realism 4, feasibility 3 (7).
  - Realism: grounded and strong at night; the new part is the shared table and plume under-lighting.
  - Feasibility: the table is easy, but cloud lighting needs a plume renderer that does not exist yet (TyphonClient draws vanilla particles). LambDynamicLights needs a 26.x port.

### Volcanic lightning driven by the plume

- **Player:** Ash-rich columns carry lightning.
  - Early in an explosive phase: small sparks and vent discharges above the crater.
  - Once the column passes the freezing level: long bolts through the plume and umbrella, some to the flanks, and violet-white flicker at night.
  - A lava fountain never makes lightning.
  - References: Redoubt 2009, Eyjafjallajökull 2010, Calbuco 2015, Hunga Tonga 2022.
- **Driven by:**
  - Vent discharges scale with near-vent fragmentation (`ashKgPerS`, `burstsPerS`).
  - Plume lightning rises steeply with column height and needs `plumeHeightM` above the 0 °C to −20 °C level (McNutt & Williams 2010; Cimarelli et al. 2016).
  - Plume water (`h2oKgPerS`, `wetKgPerS`, water/magma ratio) boosts charging.
  - Strike points are picked inside AshPuff volumes weighted by mass.
- **Mod:**
  - Core: a `PlumeElectrics` helper turns VentOutput into flash rates and seeded positions. Events go in EffectsState so every client sees the same bolt.
  - Client: a branching bolt mesh from the seed, the plume lit from inside for 2-3 frames, a sky flash, thunder through the acoustic layer.
  - A client-side vanilla lightning-bolt entity gives Iris packs their sky flash for free.
  - Real ground strikes (fire) only if the owner enables world effects.
- **Vanilla:** Paper `strikeLightningEffect` at ground strike points, vanilla thunder.
- **Clock:** At 3.6 s/tick, sound crosses about 2,500 blocks per real second, so thunder delay is short unless `scale.time` is near real time.
- **Scores:** realism 5, feasibility 3 (8).
  - Realism: emerges from plume height, fragmentation and water.
  - Feasibility: the cheap flash paths are easy; the bolt mesh and internal lighting wait for the plume renderer.

### Stratospheric sulfate veil

- **Player:** After a large SO₂-rich eruption, the whole world's sky changes for weeks to months.
  - Milky white-blue daytime sky, a slightly dimmed sun.
  - Deep red sunsets with a purple afterglow (Krakatau 1883-84, Pinatubo 1991), a faint Bishop's ring.
  - Builds over about a month, decays over about a year.
  - Option, off by default: slight cooling (snow line drops, crops slower), as in 1816.
- **Driven by:**
  - Per-world SO₂ budget injected above the scaled tropopause (`so2KgPerS` while `plumeHeightM` is above it).
  - SO₂ → sulfate with τ ≈ 35 days; sulfate removed with τ ≈ 12 months.
  - AOD = sulfate mass × specific extinction / world area. Calibrated on Pinatubo (15-20 Mt SO₂ → AOD ≈ 0.15).
  - Cooling about −0.1 K per 0.01 AOD.
- **Mod:**
  - Core: a `StratosphereBudget` per world next to GasBudget, saved with the world runtime, sent as a tiny message.
  - Client: mixins on sky, sunrise and fog colour. Iris packs pick up skyColor and fogColor.
  - Cooling through the existing BiomeMixin.
- **Vanilla:** None (vanilla clients cannot change sky colour).
- **Scores:** realism 4, feasibility 4 (8).
  - Realism: real budget and time constants; only large eruptions trigger it.
  - Feasibility: one scalar and small mixins; sky mixin targets move between 26.x releases.

### Vog and ash fog

Extends: products-stage ash fall (its visibility side) and the gas field.

- **Player:**
  - Downwind of a degassing vent, bluish-grey vog near the ground, an orange sun, washed-out distance (Hawaii 2018, Laki 1783).
  - Under an ash plume, brown-grey fog, daylight dimming to dark at noon, visibility from 30 blocks down to 5 (Pinatubo 1991, Chaitén 2008).
  - Clears indoors or upwind.
- **Driven by:**
  - Ground-level SO₂ from GasState plus a new sulfate tracer (1-10% per hour conversion, humidity dependent).
  - Airborne ash concentration from products-stage ash transport.
  - Extinction β = concentration × mass extinction efficiency (ash 0.5-1 m²/g, sulfate 3-8 m²/g). Visibility V = 3.912/β (Koschmieder).
  - Ground daylight by Beer-Lambert on the overhead ash column.
- **Mod:**
  - Core: a sulfate species in GasField and a sulfate byte in GasState; an AshAir message per region cell (log-coded bytes).
  - Client: sample cells around the camera, smooth over about 1 s, set fog start, end and colour through a fog-environment mixin. Sodium and Iris follow vanilla fog.
- **Vanilla:** None for vog. Darkness effect only at the heaviest ash loads, plus products-stage ash particles.
- **Scores:** realism 5, feasibility 3 (8).
  - Realism: visibility comes straight from simulated concentrations.
  - Feasibility: the fog mixin is simple; the sulfate species and airborne ash are new work.

### Heat shimmer above hot ground and lava

- **Player:** Air over fresh lava, fountains, fumarole fields, hot deposits or sun-baked scoria wobbles. Strong over a 1100 °C flow, faint over 60 °C ground. Hot flat flows can show inferior mirages.
- **Driven by:** Surface minus air temperature from LavaCell, HeatSlice and Fountain. Amplitude follows dn/dz ∝ −ΔT/T²; shimmer height about ΔT^(1/3).
- **Mod:** A low-resolution 2D shimmer map, then a screen-space refraction pass after translucent geometry. Under Iris, thin view-facing quads instead, and the strength map exposed for pack authors.
- **Vanilla:** None.
- **Scores:** realism 3, feasibility 2 (5).
  - Realism: temperature-driven but cosmetic.
  - Feasibility: a custom post pass in the 26.x render API that conflicts with Iris composites.

### Steam versus ash: plume colour, condensation and pileus

Extends: mod-rendered ash plume.

- **Player:**
  - A phreatic burst is white, a magmatic column grey to black, a phreatomagmatic one dirty white with a dark core.
  - On a cold humid morning a fumarole field shows a big white plume; in dry afternoon sun it almost vanishes.
  - A strong column through moist air wears a pileus cap (Sarychev 2009), and the top spreads as an umbrella.
- **Driven by:** Plume water fraction (`h2oKgPerS`, `wetKgPerS` against `ashKgPerS`). Dew point from biome temperature, rain and time of day. Pileus when the updraft lifts a moist layer to saturation. Umbrella height from the existing MTT model.
- **Mod:** Server adds water fraction and updraft speed to Plume. Client computes dew point, albedo from the ash/water ratio, a thin pileus disc, and fumarole steam visibility. No new pass.
- **Vanilla:** CLOUD versus CAMPFIRE_SIGNAL_SMOKE particles chosen by water fraction.
- **Scores:** realism 4, feasibility 4 (8).
  - Realism: whiteness and condensation both from physics.
  - Feasibility: two floats on Plume; cheap once a plume renderer exists.

### Shader-pack bridge for Iris packs

- **Player:** Complementary, BSL and similar packs show volcano effects in their own style: lava light on the pack's clouds, aerosol sunsets, ash fog, lightning.
- **Driven by:** Presentation only; the values (AOD, emitters, fog extinction, lightning) are all simulated.
- **Mod:**
  - Tier 1: use vanilla channels Iris already turns into uniforms (fog colour and range, sky colour, sun brightness, lightning-bolt entity). No pack changes.
  - Tier 2: an optional Iris compat module publishing a data texture, documented names, a sample patch for one pack.
  - Test the emissive lava, plume and fountain render types under Iris; fall back to vanilla-equivalent types if needed.
- **Vanilla:** Not applicable.
- **Scores:** realism 4, feasibility 2 (6).
  - Realism: Tier 1 is cheap and matters, since many players use packs.
  - Feasibility: Tier 1 falls out of other ideas; Tier 2 has no stable Iris API, and pack patches are upkeep outside the project's control.

### Steam devils and gustnadoes over hot ground

- **Player:** Small whirlwinds over fresh lava, hot deposits or ocean entries on sunny or windy days. White over wet ground, grey over hot tephra, lifting ash and Pele's hair.
- **Driven by:** Surface heat flux (instability), ambient wind (shear), moisture (steam versus dust).
- **Mod:** A spawn rule from heat flux above a convective-instability estimate; client-side rotating particle columns that lift loose items.
- **Vanilla:** Spiral particle packets and a small lift on entities.
- **Scores:** realism 2, feasibility 4 (6).
  - Realism: the spawn rule is close to a fake chance, and it adds little.
  - Feasibility: cheap.

## Eruption and lava visuals

### Fountains and curtains of fire at real scale

- **Player:** A Hawaiian fountain looks like one.
  - A dense glowing core rising hundreds of blocks (Kilauea Iki 1959: 580 m; Etna paroxysms over 1 km).
  - Redder and darker towards the top as clots cool, falling back as glowing rain that builds a spatter cone, leaning with the wind.
  - On a fissure, a curtain of fire whose segments brighten and fade as flow focuses.
  - Today the client draws only FLAME particles in a cylinder.
- **Driven by:** Fountain height, mass rate and temperature; exit speed √(2gH); clast size from `bombDiameterM`; radiative cooling per trajectory; core optical thickness from mass flux. Fissure segments from dike and conduit state.
- **Mod:**
  - Server adds fissure segment geometry (endpoints, flux) to VentVisual.
  - Client: a few thousand instanced additive billboards seeded locally (no per-particle packets), a volumetric core whose opacity follows optical thickness, wind lean. Landed clots fade to scoria colour.
- **Vanilla:** The current FLAME/LAVA column and the planned block-display bombs.
- **Scores:** realism 5, feasibility 3 (8).
  - Realism: covers a main eruption style; fissure segments are needed anyway.
  - Feasibility: CPU billboards are fine; GPU ballistics, custom vertex buffers and the Iris emissive type are riskier.

### Rain, snow and the sea meeting hot rock

- **Player:**
  - Rain on hot ground turns splashes into steam puffs with a soft hiss.
  - Rain on an active flow or hot deposit sends up white steam sheets.
  - Snow on a warming flank steams before it melts.
  - Lava entering the sea makes a laze plume (Kilauea 2018), violent hissing, littoral explosions and limu o Pele flakes.
- **Driven by:** Precipitation (rain state × biome downfall, as Groundwater uses) × surface temperature above 100 °C. Steam capped by available heat. Ocean entry: lava mass flux into water × (cp ΔT + latent heat) / L_vap; WaterBudget already books `boiledKg`. Littoral explosions when water is trapped under a collapsing delta. HCl in laze as a gas hook.
- **Mod:** A mixin on rain-splash and snow particles checks cached lava cells and HeatSlice. Ocean entry needs per-cell steam flux (GasState steam or a FeaturesState kind); the mod renders a buoyant plume.
- **Vanilla:** Server-side CLOUD particles at contact cells (STEAM effects already exist).
- **Scores:** realism 4, feasibility 4 (8).
  - Realism: heat-capped steam reusing WaterBudget; common and believable.
  - Feasibility: easy client swap; small server field for the ocean entry.

### Pele's hair and Pele's tears

- **Player:** Downwind of a basalt fountain, golden glass threads drift and settle as a shiny mat on ground, fences and roofs. Black glass droplets land closer. Collectable. Andesite never makes them.
- **Driven by:** Fountain exit speed and low `exitViscosityPaS`; fibre production rises with speed and falls with viscosity. Drift by products-stage wind, settling by fibre diameter.
- **Mod:** Hair flux per fountain and a footprint from the ash-fall kernel; golden ribbon particles with glints; a decal or thin `pele_hair` mod block that rain compacts. In vanilla-compat mode the side channel tells the mod where the mat is.
- **Vanilla:** Yellow dust particles in the drift.
- **Scores:** realism 3, feasibility 3 (6).
  - Realism: physical but niche.
  - Feasibility: waits on the ash kernel and the deposit protocol.

### PDC as a two-layer current with phoenix clouds, gust and roar

Extends: products-stage PDCs (rendering and felt arrival).

- **Player:** Looks like Unzen 1991 or Merapi 2010.
  - A fast dark underflow hugging the valley floor, a billowing ash cloud boiling forward.
  - Where it slows or crosses water, the cloud lifts off as a phoenix plume.
  - A hot steaming deposit that glows faintly at night when fresh.
  - A hot gust pushes you before arrival; a roar rises in pitch as it comes. Inside: whiteout.
- **Driven by:** PdcFront radius, temperature, speed; underflow thickness against the dilute cloud; lofting rate from buoyancy reversal. Push = ½ρv². Doppler c/(c−v) for pitch.
- **Mod:** Extend PdcFront with underflow and lofting values; lofted plumes reuse the Plume record. Terrain-following ribbon mesh, instanced puffs, deposit glow from the blackbody table, Doppler roar.
- **Vanilla:** Existing ash entities and particles, the velocity push, a pitched-up wind sound.
- **Scores:** realism 4, feasibility 2 (6).
  - Realism: underflow and lofting add real behaviour; do it with the products stage.
  - Feasibility: needs the unbuilt PDC model, and the rendering is heavy.

### Vulcanian blast wave

Extends: quake camera shake (as an air-pressure impulse).

- **Player:**
  - A refracting shell races down the slopes from a dome or plugged vent.
  - In humid air a white condensation shell flashes around it (Sakurajima, Tavurvur).
  - On arrival: a sharp boom, a camera punch, a brief whitening of the screen edges.
  - Glass panes and blocks break above the breaking overpressure, doors rattle.
  - Far away only a thump; huge events push a slow pressure pulse across the world.
- **Driven by:** E ≈ p·V/(γ−1) from `drivingPressurePa` and plug volume, or ½·burstKg·v². Overpressure from Hopkinson-Cranz scaled distance. Condensation where the negative phase cools air below dew point. Glass breaks at about 0.5-1 kPa. Arrival r/c, converted with `scale.time` (sub-tick at default).
- **Mod:** A BlastEvent message. Server breaks glass (vanilla blocks, so allowed on Paper). Client: refracting sphere in the translucent pass, condensation torus, camera impulse.
- **Vanilla:** An expanding ring of EXPLOSION/CLOUD particles at sound-speed steps, a delayed low boom, the same glass breakage.
- **Scores:** realism 4, feasibility 3 (7).
  - Realism: real overpressure; the delay is sub-tick at the default clock.
  - Feasibility: glass and boom are easy; the refracting shell has Iris risk; water ripples are not feasible under Sodium.

### Lava lake gas pistoning and spattering

Extends: mod lava rendering.

- **Player:** A lava lake breathes. Its surface rises for minutes as gas collects under a foam layer, then drops with a roaring gas jet and spatter from the rim. Crust plates drift and sink at the edges.
- **Driven by:** Gas accumulation in a foam layer against its stability; period from conduit gas flux and lake geometry.
- **Mod:** Core keeps a per-lake gas reservoir and sends the lake level. Client animates the surface, advects crust plates, spatters at plate edges.
- **Vanilla:** Coarse level change through blocks, spatter particles.
- **Scores:** realism 4, feasibility 3 (7).
  - Realism: the cycle comes from gas flux.
  - Feasibility: small physics; the plates need the planned lava renderer.

## Sound

### Acoustic propagation: delay, distance filtering, terrain and wind

Extends: real eruption sounds (the layer under any sample or synthesis choice).

- **Player:** Loud events have real positions. Far sounds lose treble: a burst 3 km away thuds, at the rim it cracks. A ridge muffles it. Downwind you hear more; upwind there is a shadow zone (St Helens 1980). The bang follows the flash.
- **Driven by:** Delay = distance / c, c = 331 + 0.6·T. At 3.6 s/tick, 5 km is about 4 ticks, so the order is right but the delay short. Spherical spreading plus ISO 9613-1 absorption. Fresnel diffraction from the heightmap. Wind refraction from the ash-model wind.
- **Mod:**
  - Core: an AcousticEvent message (kind, position, physical time, power, corner frequency) through VisualFeed. Range goes beyond vanilla sound, so it pairs with the LOD tiers.
  - Client: a delay queue, custom SoundInstances, an OpenAL low-pass per source (as Sound Physics Remastered does). If SPR is present, hand occlusion to it.
- **Vanilla:** Per-player `playSound` with the computed delay, volume from level, pitch lowered with distance.
- **Scores:** realism 4, feasibility 3 (7).
  - Realism: the shared layer the other sound ideas need; filtering and shadowing matter more than delay.
  - Feasibility: the OpenAL mixin is brittle and may clash with SPR; far terrain data is needed.

### Eruption audio for Simple Voice Chat players

Extends: real eruption sounds (a third delivery path).

- **Player:** On Paper, players with only Simple Voice Chat hear the real rumble, booms and roar, positional from the vent.
- **Driven by:** Same source model as jet roar and acoustic propagation.
- **Mod:** A locational SVC channel per vent fed with synthesised or sampled PCM.
- **Vanilla:** Vanilla sounds for players with neither SVC nor the mod.
- **Scores:** realism 2, feasibility 3 (5).
  - Realism: misuses voice chat as a sound system, for little gain.
  - Feasibility: stable API, but server PCM synthesis costs CPU and upload.

### Harmonic tremor that glides in pitch

Extends: quake shake and tremor (from discrete quakes to continuous tremor).

- **Player:** Near a restless volcano, a steady low hum. Before an explosive event its pitch rises (Redoubt 2009, up to about 30 Hz). It stops when the vent clears; afterwards a slow chugging pulse. The glide becomes a warning players learn.
- **Driven by:** Organ-pipe resonance f = (2n−1)·c_mix/(4L); L is conduit length, c_mix from Wood's equation on gas fraction. Amplitude from drain rate and gas flux. Glide from stick-slip as `drivingPressurePa` rises (Hellweg 2000; Hotovec et al. 2013).
- **Mod:** Core sends `tremorHz`, amplitude and position. Client synthesises a harmonic series shifted into hearing by a fixed audification factor shown in the UI, gain falling as 1/r^1.5, a subtle camera sway.
- **Vanilla:** A looping low ambient or heartbeat whose interval tracks the glide.
- **Scores:** realism 4, feasibility 3 (7).
  - Realism: a precursor players can read; the audification factor must be shown.
  - Feasibility: a custom AudioStream is low-level; inputs need checking against the Conduit model.

### Jet roar from the column as a line source

Extends: real eruption sounds (how the plume is heard).

- **Player:** A Plinian column roars like a mountain-sized jet engine, from the whole lower column. Gas-rich fountains hiss higher, weak ash vents rumble low, pulsing columns surge.
- **Driven by:** Lighthill W ≈ K·ρ·u⁸·D²/c⁵, peak frequency f ≈ 0.2·u/D (Matoza et al. 2009).
- **Mod:** `exitSpeedMPerS` and `acousticPowerW` on Plume and Fountain; 3-5 band-noise emitters along the lower plume.
- **Vanilla:** A looped pitched-down wind sound above the vent.
- **Scores:** realism 3, feasibility 3 (6).
  - Realism: sound scaling, but a refinement of the planned sounds.
  - Feasibility: shares the AudioStream work with tremor.

### Lava that sounds like what it is doing

Extends: real eruption sounds (state-driven emitters per flow).

- **Player:** ʻAʻā fronts clink like breaking porcelain; pāhoehoe toes creak and pop; cooling crust tinkles; lava meeting water hisses and bangs.
- **Driven by:** LavaCell thickness change (front advance), crust share and temperature. High crust plus high strain is ʻaʻā. Cracking rate ∝ thermal-stress rate.
- **Mod:** Cluster cached cells into 8×8 groups, classify the regime from deltas, keep the N loudest groups as looping sound grains.
- **Vanilla:** Quiet BASALT_BREAK / GLASS_BREAK on advancing fronts, LAVA_EXTINGUISH at water, rate-limited.
- **Scores:** realism 3, feasibility 4 (7).
  - Realism: nice, modest payoff.
  - Feasibility: client only; needs recorded samples.

### Hearing dose: temporary deafness and tinnitus

- **Player:** Standing at the rim through bangs or jet roar dulls all sound and adds a faint ringing, recovering over minutes. A close blast causes instant loss. Ear defenders help.
- **Driven by:** Level at the player from the propagation model; dose by NIOSH rules (85 dBA for 8 h, 3 dB exchange); impulse peaks above about 140 dB.
- **Mod:** Client-side dose, master low-pass and gain, a quiet 4 kHz tone, a toggle and volume cap. Ear defenders as a mod item or tagged leather helmet.
- **Vanilla:** None.
- **Scores:** realism 2, feasibility 3 (5).
  - Realism: annoys more than it adds; accessibility risk.
  - Feasibility: depends on the OpenAL mixin.

### Living under ash fall

Extends: products-stage ash fall (sound and first-person feel).

- **Player:** Under falling ash the world goes quiet with a soft hiss. Lapilli tick on helmet, leaves and roof. Thick ash swallows footsteps; wet ash squelches. A grey film builds at the screen edges, rain turns it to mud streaks. Gear gains an ash coat and wears faster.
- **Driven by:** Airborne concentration, grain size, deposition rate and deposit thickness from the ash model. Muffling falls with mass loading. Impact rate = grain flux / grain mass.
- **Mod:** An AshFallState message (can share AshAir cells). Low-pass from concentration, tick sounds by roof material, ash step sounds, a HUD film, tinted armour. Server tracks wear.
- **Vanilla:** Sparse quiet SAND/GRAVEL sounds; ash layer blocks give their own steps.
- **Scores:** realism 3, feasibility 3 (6).
  - Realism: muffling and ticks are good; film and wear lean toward gamification.
  - Feasibility: needs the unbuilt ash model and the EFX mixin.

## Ground motion

### Client-side seismic shaking with P, S and surface-wave phases

Extends: quake camera shake (FabricTremor); substantially deeper.

- **Player:** Smooth camera shake on mod clients, instead of the server teleport jitter that fights movement and cannot be turned down. A sharp jolt and underground bang (P), the strong shake (S), a long sway for big events. Lanterns swing, ceilings drop dust, items hop.
- **Driven by:** SeismicEvent hypocentre and magnitude, `feltAt(r)`, arrivals at Vp and Vs, Brune corner frequency. A 10 km hypocentre gives an S-P gap of about 1.2 s, a third of a tick at default, so separate phases are felt only at slow clocks.
- **Mod:** A QUAKE message; a Camera.setup mixin with a P/S envelope; ceiling dust, lantern sway; an intensity slider. FabricTremor's teleport shake runs only for non-mod players.
- **Vanilla:** Paper keeps its existing shake, with a short thump at P arrival.
- **Scores:** realism 4, feasibility 4 (8).
  - Realism: fixes the jitter and adds per-player control.
  - Feasibility: small mixin and message; sway and dust are polish with some risk.

### Sculk sensors hear the quakes

- **Player:** Quakes and tremor trigger sculk sensors at the right distance and order. Players build redstone early-warning nets; comparator strength follows felt amplitude.
- **Driven by:** Hypocentre, magnitude and the falloff in FabricTremor and `EffectRules.FELT_AMPLITUDE`; arrival by distance at Vp/Vs (often within one tick).
- **Mod:** Not needed. Server emits game-event vibrations at sensors in the felt radius, mapping amplitude onto a frequency that does not collide with step vibrations.
- **Vanilla:** Fully vanilla on both hosts.
- **Scores:** realism 4, feasibility 4 (8).
  - Realism: cheap, real amplitude into redstone.
  - Feasibility: limit lookup cost to sensors in range.

### Ground cracks and tilt before a dike breaks out

- **Player:** Before a flank fissure opens, hairline cracks appear in a band along the future line, widen, puff dust and steam. Fences and paths across the band offset (Leilani 2018, Grindavík 2023).
- **Driven by:** Horizontal strain from the gradient of the Deformation field. A dike gives paired extension bands and a graben. Crack density above about 1e-4 strain; orientation perpendicular to the most-tensile strain, so cracks line up with the dike without being preselected. Steam from Hydrothermal flux.
- **Mod:** A DeformState message (coarse 16×16 grid near the player); client strain, crack decals drawn after terrain, dust and steam.
- **Vanilla:** Falling-dust and cloud particles over cells above the threshold. No blocks change until the products stage moves terrain.
- **Scores:** realism 5, feasibility 3 (8).
  - Realism: a strong precursor that emerges from strain.
  - Feasibility: data is cheap; decals need a world-render hook checked under Sodium and Iris.

### Controller and haptic rumble

Extends: quake camera shake.

- **Player:** A gamepad buzzes with tremor, kicks at P and S, and double-pulses as a blast passes. Bass shakers feel the infrasound.
- **Driven by:** Ground velocity for the low motor, overpressure for the high motor.
- **Mod:** Optional Controlify integration fed from the shake controller and acoustic queue.
- **Vanilla:** None.
- **Scores:** realism 2, feasibility 3 (5).
  - Realism: small audience, extra dependency.
  - Feasibility: Controlify's 26.x port is uncertain.

## Hazards to the body

### Radiant heat exposure

- **Player:** Near an open channel, lava lake or tall fountain you are driven back before you touch lava.
  - Screen edges warm to orange, a felt-heat readout climbs, held wooden items char.
  - Crusted lobes barely register; a fresh toe is bearable for a few seconds.
  - Turning your back, or a ridge or wall, cuts the heat at once.
  - Trees and wooden builds next to a flow catch fire before the lava arrives (Kilauea 2018).
  - An aluminised proximity suit cuts the flux.
- **Driven by:** q = Σ εσ(Ts⁴ − Ta⁴)·A·cosθ/(πr²) over visible cells; crusted surfaces radiate at about 300-500 °C. Thresholds: 1.7 kW/m² tolerable, 2.5-5 kW/m² pain within 15 s, 10 kW/m² burns, 12.5 kW/m² wood ignition. Damage from a q^(4/3)·t dose.
- **Mod:** Core `RadiantExposure` samples about 64 cells with occlusion rays. Server on both hosts applies damage and ignition. Client: orange vignette, shimmer bias toward the source, crackle. Suit as a mod armour set.
- **Vanilla:** The same damage and ignition, an action-bar readout in kW/m², a tagged leather suit on Paper.
- **Scores:** realism 5, feasibility 4 (9).
  - Realism: real thresholds and occlusion; works on vanilla servers.
  - Feasibility: inputs exist; raycasts are affordable every few ticks.

### CO₂ pools in hollows

Extends: player gas effects (vertical layer, flame-out, posture).

- **Player:** Hollows, craters and cellars downhill of a degassing flank fill with invisible CO₂.
  - A carried torch dims and goes out at knee height while it still burns at head height (the Grotta del Cane test).
  - Placed candles, torches and campfires go out.
  - Dead animals lie in the hollow; a crouching player gasps until standing.
  - Lethal on a calm night, clears in wind (Mammoth Mountain, Dieng 1979, Nyos 1986).
- **Driven by:** GasState CO₂ (GasField and GasLayer already pond dense gas) plus a pool depth. Head and feet sample separately. Flames out near 25% CO₂, hyperventilation 3-5%, unconsciousness about 10%; `GasHazard.CO2_DAMAGE_PPM` stays the damage line.
- **Mod:** A pool depth byte in GasState. Server snuffs lights and applies damage by sample. Client: shrinking held flame, breathing sounds, dark vignette.
- **Vanilla:** Same block changes and damage, an action-bar "breathing is hard".
- **Scores:** realism 5, feasibility 4 (9).
  - Realism: a real lethal hazard on existing ponding.
  - Feasibility: small additions on both hosts.

### Respirators and SCBA

Extends: player gas effects (equipment with consumable capacity).

- **Player:** An acid-gas cartridge stops SO₂ and H₂S but wears out, with a bar warning of breakthrough. It does nothing against CO₂; only an SCBA tank with limited air helps there.
- **Driven by:** GasField ppm per species. Cartridge use = Σ ppm × breathing rate (about 20 L/min active, 8 at rest) × time. SCBA air time follows the same rate.
- **Mod:** A protection mask in `GasHazard.effect`; mod items, mask vignette, breathing sound, filter HUD.
- **Vanilla:** Tagged vanilla items with custom model data on Paper.
- **Scores:** realism 3, feasibility 4 (7).
  - Realism: honest gas-specific protection, but gear rather than simulation.
  - Feasibility: simple bookkeeping.

### Smell cues with olfactory fatigue

- **Player:** Near fumaroles, subtitle-style cues: "rotten eggs (faint)", "sharp burning-match smell". Past about 100 ppm H₂S the rotten-egg cue fades, because the nose is paralysed when it gets dangerous; only a stinging-eyes blur is left.
- **Driven by:** SO₂ and H₂S at the player. H₂S detected at 0.01 ppm, fatigue near 100, paralysis above 150. SO₂ detected at 0.5-1 ppm, eye irritation about 5 ppm.
- **Mod:** Subtitle pseudo-sounds and a "senses" HUD line; fatigue from ppm-time history.
- **Vanilla:** An action-bar smell line.
- **Scores:** realism 3, feasibility 5 (8).
  - Realism: the fatigue lesson is real; small scope.
  - Feasibility: trivial.

### Scalding pools, collapsing sinter crusts and steam-vent thrust

Extends: geothermal features (felt water temperature, crust collapse, vent thrust).

- **Player:** Hot-spring areas become dangerous to cross. Water shows its temperature (clear blue when cool, milky and bubbling near boiling). Near-boiling water scalds. Thin crust over boiling mud gives way under you (Yellowstone, Rotorua). Strong vents blast you upward.
- **Driven by:** Hydrothermal steam flux, `boilingM`, `topC`, boiling point per column. Scald about 50 °C in minutes, 60 °C in seconds, 70 °C at once. Crust thins as `boilingM` nears the surface, against the player's load. Thrust = steam flux × exit speed.
- **Mod:** FeaturesState gets water temperature and crust strength. Server on both hosts: damage, collapse as a real block change, upward push. Client: bubbles, steam, faint cracking.
- **Vanilla:** Same damage and collapse with existing STEAM and FUMAROLE effects.
- **Scores:** realism 4, feasibility 3 (7).
  - Realism: real field hazards on existing Hydrothermal state.
  - Feasibility: per-block water tint is hard under Sodium; use particles.

### Crust bearing: walking on cooling lava

- **Player:** A fresh flow is a trap. Black crust can be centimetres thick over melt. Walking on young pāhoehoe can break through; the next day it holds a person, a week later a horse. A heavy mob or cart breaks through where a player does not. A sheen and creak warn of thin crust.
- **Driven by:** Crust thickness from conductive cooling (√t, about 0.8 m after a day for basalt) against load per footprint.
- **Mod:** Core exposes crust thickness per cell. Server checks standing entities. Client: creaks and a crack overlay under the player.
- **Vanilla:** Same server logic, with crack particles and sound.
- **Scores:** realism 4, feasibility 4 (8).
  - Realism: a real trap; works on vanilla.
  - Feasibility: cells already carry crust; the check is cheap.

### Bomb impact shadows and whistles

Extends: volcanic bombs (impact prediction and warning, not models or ballistics).

- **Player:** A bomb overhead casts a predicted landing ellipse that tightens as it falls; a whistle rises in pitch. Big bombs leave a crater and a hot, hissing block. With long flights, you can watch and step aside, as Stromboli fieldworkers are taught. At the default scale the shadow appears with the vent flash.
- **Driven by:** Bomb records with the products-stage drag law; ellipse widened by shape drag uncertainty. Whistle f = St·v/d. Impact energy ½mv² sets the crater.
- **Mod:** A shared drag integrator in core; landing projection, decal ellipse, Doppler whistle.
- **Vanilla:** A short block-display shadow disc and a rising note.
- **Scores:** realism 3, feasibility 4 (7).
  - Realism: the whistle is physical; the ellipse is a non-diegetic hint, opt-in only.
  - Feasibility: bomb records already carry what is needed.

### Hazard ETAs, alerts and evacuation guidance

- **Player:** At 3.6 s/tick, a PDC moves about 10 blocks per tick, so fast hazards cannot be seen coming. The mod makes slow precursors readable: a collapsing column sags before a PDC, a lahar's hum starts minutes ahead. A compass shows bearing and ETA of hazards that can reach you, with toasts like "Lava front 420 m upslope, about 3 min" and an arrow out. Player-built sirens sound.
- **Driven by:** PdcFront and column-stability margin, lava front velocity with a downflow path, lahar speed, bomb trajectories, plume and wind for ash, gas at the player. Times through `Clock.ticks`.
- **Mod:** A HazardAdvisor per viewer and a compact ALERT message on change. Compass, toasts, arrow, lahar hum, siren block.
- **Vanilla:** Boss bars with ETAs, title text, clickable `/typhon status`. Optional Discord webhook, off by default.
- **Scores:** realism 3, feasibility 3 (6).
  - Realism: precursor cues are good; compass and arrows lean toward hand-holding, so opt-in. The observatory covers much of it.
  - Feasibility: cheap advisor, but most inputs come from the products stage.

### Flying through ash: elytra and aircraft

- **Player:** Flying into an ash cloud is dangerous: visibility drops, elytra wear fast, fireworks sputter, airship engines lose power (BA 9 over Galunggung, 1982). St Elmo's fire on the airframe is the warning.
- **Driven by:** Ash concentration × flight speed = ingested mass; thresholds around 2-4 mg/m³.
- **Mod:** Ash concentration through the public API; elytra wear and firework damping on the server; an API event for airship mods; wing glow and abrasion sound.
- **Vanilla:** Durability loss and particles.
- **Scores:** realism 3, feasibility 3 (6).
  - Realism: dose-based; small scope.
  - Feasibility: waits on airborne ash.

## Instruments and observatory

### Handheld thermal camera

Extends: inspect tool HEAT layer (calibrated full-screen thermal imaging).

- **Player:** A FLIR-style handheld shows a false-colour image with a scale, a spot reading and the hottest point. Cooled crust hides 1000 °C lava; a shallow dike shows as a warm anomaly; tubes as hot lines. A fixed version can feed an observatory screen.
- **Driven by:** Lava surface and crust temperature, HeatField ground temperature, attenuation by steam and SO₂ along the view.
- **Mod:** Colour from HEAT_SLICE and lava cells already sent, world positions from the depth buffer. Under Iris, tinted overlay quads like inspect.
- **Vanilla:** An action-bar spot reading.
- **Scores:** realism 3, feasibility 3 (6).
  - Realism: mostly overlaps the planned inspect layer; fine as a later item skin on it.
  - Feasibility: depth-buffer pass has Iris risk.

### Seismometer stations

Extends: in-mod UI (an in-world instrument instead of an omniscient screen).

- **Player:** A seismometer on rock, linked to a recorder with a slowly turning paper drum.
  - A 24-hour helicorder: quakes as bursts, tremor as a thickening band, P/S picks.
  - An RSAM tab (Endo & Murray 1991).
  - Sped-up audification: unrest becomes a crackle that grows into a rumble.
  - An infrasound microphone companion.
  - One station gives distance from S-P; three or more locate hypocentres, so players watch a dike swarm climb.
- **Driven by:** SeismicEvent hypocentre and magnitude, `feltAt`, `Unrest.tremorPowerW`, AcousticEvents. Arrivals recorded in sim seconds, so S-P gaps are readable even when sub-tick. Waveform shape is presentation; timing and amplitude are simulated.
- **Mod:** A Station registry per world, ring buffers of picks recorded server-side, a STATION protocol kind, a drum BlockEntityRenderer, a screen, audification playback.
- **Vanilla:** A vanilla substitute block with the trace over the side channel; vanilla players get a map item or a book event list.
- **Scores:** realism 5, feasibility 3 (8).
  - Realism: turns existing quakes into real monitoring; core of the observatory direction.
  - Feasibility: each part is standard, but the total is large.

### Tiltmeter and GNSS stations

- **Player:** A tiltmeter plots microradians, showing Kilauea-style inflation-deflation and sudden deflation when a dike drains the chamber. GNSS plots east, north, up in cm. A plan view draws vectors: away from an inflating chamber, two lobes for a dike.
- **Driven by:** The Deformation field (Mogi and dike sources); tilt as the radial gradient of uplift. GNSS gets real measurement noise (about 2 mm horizontal, 5 mm vertical).
- **Mod:** Stations sample Deformation into ring buffers; TILT/GNSS kinds; plotted series and a vector map.
- **Vanilla:** Map-item plots and a chat bulletin when uplift rate changes sign.
- **Scores:** realism 4, feasibility 3 (7).
  - Realism: reads existing deformation with honest noise.
  - Feasibility: depends on the station registry.

### InSAR interferograms

Extends: inspect and overlay layers (a time-differenced product).

- **Player:** Every 12 sim days a SAR scene is acquired. Two scenes give rainbow fringes, 2.8 cm per fringe. Concentric fringes are inflation, a butterfly is a dike, new lava loses coherence.
- **Driven by:** Deformation snapshots projected on a look vector; coherence loss from surface change.
- **Mod:** Stored patches per pass, wrapped phase, an INSAR message; a screen or map-like item.
- **Vanilla:** A Paper map with nearest palette hues.
- **Scores:** realism 3, feasibility 3 (6).
  - Realism: correct but niche; overlaps GNSS.
  - Feasibility: coherence needs hooks in express and lava.

### MultiGAS handheld and DOAS plume traverse

- **Player:** A handheld shows CO₂, SO₂, H₂S and the CO₂/SO₂ ratio on a strip chart (Aiuppa et al. 2007). A mini-DOAS traverse under the plume gives tonnes per day, and the lab screen compares it with the true budget, showing why real flux numbers carry 20-50% error.
- **Driven by:** GasField ppm and columns, wind, GasBudget as truth. If deep CO₂ release is not modelled yet, the ratio stays flat: flag that as a model gap.
- **Mod:** Server-side sampling reusing inspect GAS; a GAS_TRAVERSE result; HUD charts.
- **Vanilla:** Action-bar readout, result in chat or a book.
- **Scores:** realism 3, feasibility 4 (7).
  - Realism: good, but the precursor may be flat for now.
  - Feasibility: reuses inspect sampling.

### Water-level wells and hot-spring chemistry

- **Player:** A piezometer in a borehole, or a thermometer in a spring. Before an intrusion the well jumps or drops (Usu 2000, Hekla); springs warm, their gas shifts, some boil dry.
- **Driven by:** Groundwater table coupled to volumetric strain (undrained response), spring temperature from HeatField and Hydrothermal, gas from GasField.
- **Mod:** A well station type. If groundwater does not yet respond to strain, add Δp = −B·K_u·Δε_vol (physics, not a switch).
- **Vanilla:** Action-bar readout or map plot.
- **Scores:** realism 3, feasibility 3 (6).
  - Realism: the poroelastic coupling is worth having on its own.
  - Feasibility: new core physics that needs care to stay stable.

### Rock and ash sampling with a lab bench

- **Player:** A rock hammer or sample bag takes a sample that remembers where and when. A lab bench plots it on a TAS diagram (Le Bas 1986) with crystals, vesicularity, date, vent and grain size. A sequence shows the magma evolving.
- **Driven by:** `silicaWt`, `crystalFraction`, temperature and gas fraction at vent exit; grain size from fragmentation.
- **Mod:** A sparse provenance layer (eruption id table plus per-column id); item data components; a TAS screen.
- **Vanilla:** Values in item lore.
- **Scores:** realism 3, feasibility 3 (6).
  - Realism: shows magma evolution; provenance costs storage.
  - Feasibility: moderate storage design.

### Observatory with measured-only alert levels and failure forecast

Extends: forecast command and inspect tool (built only from deployed instruments).

- **Player:** An observatory block links stations in range and shows their records to everyone in the room. It shows the USGS alert level and aviation colour code from what the network measures: no stations, no warning. It runs Voight's failure forecast live (inverse rate against time, zero crossing with an error bar). Players can broadcast a VONA-style bulletin and sound sirens.
- **Driven by:** Station records only, compared with a background learned during quiet time, using `Unrest.ALERT_QUAKE_RATIOS`.
- **Mod:** An Observatory aggregating stations, a baseline, the inverse-rate fit; OBSERVATORY and STATION_SERIES messages to players near a screen. Alert levels stay naming only; physics never reads them.
- **Vanilla:** Boss bar, map plots, book bulletins.
- **Scores:** realism 4, feasibility 2 (6).
  - Realism: fits the principles well.
  - Feasibility: depends on all station ideas; integration breadth is the cost.

### Hazard map product

- **Player:** A map refreshed on request: lava inundation likelihood from DOWNFLOW paths (Favalli et al. 2005), a ballistic ring, PDC runout, and an ash isopach forecast. Builders site villages with it and watch it shift when a flank dike stalls.
- **Driven by:** SurfaceModel heights, vents and stalled dikes from Plumbing, bomb exit speed, wind and plume height, PdcFront runout.
- **Mod:** An async HazardMap job (randomised steepest-descent walks), u8 grids, contours by marching squares in core; a Fabric screen.
- **Vanilla:** A Paper map item.
- **Scores:** realism 4, feasibility 4 (8).
  - Realism: real methods on existing data.
  - Feasibility: cheap; ash and PDC parts wait for the products stage.

### Scientific data export

- **Player:** Teachers and creators export time series as CSV, field slices as GeoTIFF in metres, and a QuakeML-like catalogue, to open in QGIS or Python next to real data.
- **Driven by:** Presentation only.
- **Mod:** Core CSV and minimal GeoTIFF writers; a command on both hosts; an export button with chunked download.
- **Vanilla:** The command.
- **Scores:** realism 3, feasibility 4 (7).
  - Realism: useful, not part of the felt experience.
  - Feasibility: bounded work.

## Lava and geothermal fields

### Fighting the flow: barriers, water cooling and diversion

- **Player:** Try what towns tried: berms to divert a front (Etna 1983, 1992), seawater pumped onto a front (Heimaey 1973), a levee breach upstream (Etna 1669, Mauna Loa 1935). Too low a berm gets overtopped; water cooling needs flow over days; a breach can send lava somewhere worse.
- **Driven by:** Lava thickness against barrier height; heat removal from water supply raising viscosity and yield strength; levee strength.
- **Mod:** Loose fill gets yield strength so it can be pushed or overtopped; water on lava cells removes heat by supply (vanilla sources, or Create pumps via the API); steam sheets and hiss.
- **Vanilla:** Works fully, since it is all world blocks.
- **Scores:** realism 4, feasibility 4 (8).
  - Realism: physical agency with history behind it.
  - Feasibility: contained core change; fill rheology is new but bounded.

### Methane blasts at flow fronts in vegetation

- **Player:** Where lava overruns forest, cooked plants make methane that explodes in sharp bangs ahead of the front, lifting slabs (Kilauea 2014, 2018).
- **Driven by:** Pyrolysis of buried organic blocks above about 300 °C, gas build-up in permeable ground, ignition near hot cells.
- **Mod:** Buried organic mass per cell (shared with planned charcoal), a methane source in GasField, a small explosion event; dust, flame and crack sound.
- **Vanilla:** A small explosion limited to the cell, particles and sound.
- **Scores:** realism 3, feasibility 3 (6).
  - Realism: real hazard; tracking biomass adds cost.
  - Feasibility: new species and tracking.

### Phreatic blasts with almost no warning

Extends: geothermal features (hydrothermal explosions).

- **Player:** A quiet summit geothermal field suddenly explodes with steam, mud and old rock. Warnings are subtle: steam flux and ground temperature creeping up, gas ratios shifting, a few small quakes (Ontake 2014, Whakaari 2019).
- **Driven by:** Steam pressure under a low-permeability cap (sealed by mineral deposition) against load and cap strength; energy from flashing superheated water.
- **Mod:** An overpressure term per column in Hydrothermal, a cap-failure check, products machinery at small scale; jet and surge render, mud rain.
- **Vanilla:** Explosion, particles, mud blocks. Only where the sim builds overpressure.
- **Scores:** realism 5, feasibility 2 (7).
  - Realism: covers an important missing eruption type.
  - Feasibility: needs permeability and alteration fields and products machinery.

### Thermophile mats and hot-spring colour bands

- **Player:** Around springs, colour bands by temperature: clear blue centre, then yellow, orange, red and brown mats, with white sinter terraces building over months (Grand Prismatic, Waimangu). Bands retreat when a spring heats; mats fade when it dies.
- **Driven by:** Outflow water temperature from heat and groundwater fields; silica deposition from discharge and cooling.
- **Mod:** A temperature profile along the outflow; mod mat and sinter blocks.
- **Vanilla:** Terracotta-like stand-ins by band; the side channel names the real block in compat mode.
- **Scores:** realism 3, feasibility 4 (7).
  - Realism: temperature-driven, mostly decoration.
  - Feasibility: low risk.

### Lava tube and cave exploration

Extends: planned lava tubes.

- **Player:** Drained tubes become caves: skylights glowing at night, lavacicles, bathtub rings, ropy floors, tube-in-tube levels. An active tube shows a lava river through a skylight. Caves near an intrusion warm, fill with steam or CO₂, grow sulfur crusts.
- **Driven by:** Tube geometry and drainage, roof thickness against span, wall cooling, cave air temperature and gas.
- **Mod:** Decorate walls by high-stand level and cooling rate; mod blocks, glowing skylights, warm air.
- **Vanilla:** Pointed dripstone for lavacicles, basalt and blackstone walls; never magma blocks as fake lava.
- **Scores:** realism 3, feasibility 3 (6).
  - Realism: cave warming and gas is the stronger part.
  - Feasibility: waits for tube physics.

## Weather, land and life over time

### Live and seasonal weather drive groundwater, lahars and snowmelt

Extends: lahars from rain on ash (live weather and snowmelt).

- **Player:** A real storm raises the water table and feeds lahars and phreatic risk. A strong plume brings ash-mud rain downwind. With a seasons mod, summit snow melts into lahars when heat flux rises (Armero 1985: a small eruption, a large lahar).
- **Driven by:** `Groundwater.recharge` now uses biome downfall × `WATER_RAIN_MAX`; feed it live rain. Snowmelt = heat flux × snow area / latent heat of fusion.
- **Mod:** A weather query in the platform interface; optional Serene Seasons or Fabric Seasons reads; ash-mud rain particles.
- **Vanilla:** Normal rain; the physics is the same on Paper (`World#hasStorm`).
- **Scores:** realism 5, feasibility 4 (9).
  - Realism: replaces a static approximation; snowmelt lahars are real.
  - Feasibility: small; snowmelt waits for the lahar engine.

### Ash on crops, livestock, roofs and water

Extends: products-stage ash fall (survival consequences).

- **Player:** About 1 cm of ash slows crops; above 10 cm they die, then the soil turns fertile. Grazing animals on fresh ash sicken. Flat roofs fail under wet ash (about 10 cm wet). Cauldron water turns acidic.
- **Driven by:** Ash thickness and wetness per column, SO₂ for acid rain, roof load against span.
- **Mod:** Random-tick hooks on both hosts; ash-coated crop and roof textures. Fluorine only as an off-by-default option unless composition carries halogens.
- **Vanilla:** All vanilla blocks and entities.
- **Scores:** realism 3, feasibility 3 (6).
  - Realism: roof load and burial are physical; fluorine has no source.
  - Feasibility: needs the deposit; roof span detection is fiddly.

### Animals and villagers that react to the physics

- **Player:** Animals avoid hot ground and gas, refuse CO₂ hollows, bolt at strong quakes, drift upwind of vog. Villagers stop work under ash, shelter under bombs, and leave a village in a lava path. No "animals predict eruptions" myth.
- **Driven by:** Heat, gas and ground motion at the mob's position.
- **Mod:** Path penalties (Fabric mixin, Paper Pathfinder API) and shelter and evacuate activities.
- **Vanilla:** All server behaviour.
- **Scores:** realism 3, feasibility 2 (5).
  - Realism: path penalties fit; villager relocation is risky.
  - Feasibility: fragile, version-specific pathfinding and brain work.

### Long-term landscape: erosion, gullies and crater lakes filling

- **Player:** Over in-game years, tephra slopes gully, streams cut into lava fields, cones soften from 33° to rounded hills, rims breach, calderas fill to lakes. Ash soils become the best farmland.
- **Driven by:** Runoff over slope, grain size and cohesion; hillslope diffusion; soil formation from time, rain and parent material.
- **Mod:** A low-cadence erosion engine on volcano regions (stream power and diffusion) on the one clock, writing through express. Erosion time scale stays an explicit knob.
- **Vanilla:** Works the same.
- **Scores:** realism 4, feasibility 2 (6).
  - Realism: real ageing for returning players.
  - Feasibility: costly over large regions and hard to keep stable.

### Exposed stratigraphy and tephra layers

- **Player:** Any cut shows history as layers: pale Plinian pumice, dark scoria, baked soil under a flow, a thin far ash band, a PDC bed. Each layer maps to a chronicle entry, so players date their world by digging.
- **Driven by:** Deposits recorded per cell with eruption id, product, thickness and grain size, in burial order.
- **Mod:** A per-column deposit stack; block per layer; a look-at HUD linking to the chronicle.
- **Vanilla:** Tuff, gravel, sand and terracotta stand-ins; real identity on the side channel.
- **Scores:** realism 4, feasibility 3 (7).
  - Realism: real burial order.
  - Feasibility: needs a deposit stack in storage.

## Water, ice and the sea

### Submarine eruptions: depth decides the style

- **Player:** Deep vents erupt quietly: pillow lava, hyaloclastite, and on the surface only discoloured water, bubbles, sulfur slicks and dead fish (El Hierro 2011). Near the surface, Surtseyan cock's-tail jets break through and an island can be born and eroded (Surtsey 1963, Hunga Tonga 2015).
- **Driven by:** Hydrostatic pressure against volatiles and fragmentation; water/magma ratio; seawater quench.
- **Mod:** Vent water depth into the style estimate; seawater as a heat sink; pillow and hyaloclastite palette blocks; underwater fog tint, bubbles, two-colour jets; a discolouration field over LOD.
- **Vanilla:** Particles and dead-fish items.
- **Scores:** realism 4, feasibility 2 (6).
  - Realism: style emerges from pressure.
  - Feasibility: several new physics pieces; water-surface tint is hard under Sodium.

### Subglacial eruptions, ice cauldrons and jökulhlaups

- **Player:** A sagging ice cauldron with concentric crevasses grows over hours to days. Trapped meltwater breaks out as a flood of water and ice blocks (Grímsvötn 1996). If the vent melts through, a plume rises from an ice-walled pit; long eruptions build tuyas. Stranded ice leaves kettle holes.
- **Driven by:** Heat flux into ice, meltwater stored against overburden (flotation breakout), flood routing.
- **Mod:** Ice as a melt reservoir, a subglacial lens per vent, the lahar engine with water rheology; crevasse decals and surface sag.
- **Vanilla:** Progressive ice removal, flowing water, falling blocks.
- **Scores:** realism 4, feasibility 2 (6).
  - Realism: distinct from snowmelt lahars.
  - Feasibility: large scope, needs the lahar engine.

### Volcanic tsunamis and lava-delta collapses

- **Player:** A flank, PDC or caldera collapse into the sea sends a wave that draws the shore back and runs up far coasts (Anak Krakatau 2018). More often, a lava bench collapses with a steam blast and a local wave (Kamokuna 2016-17).
- **Driven by:** Displaced volume and entry speed; wave speed √(gh) from bathymetry; bench stability over loose slope.
- **Mod:** A coarse shallow-water solver around volcanoes; a moving water mesh; entity push.
- **Vanilla:** Temporary water placement and entity velocity on Paper.
- **Scores:** realism 3, feasibility 2 (5).
  - Realism: real but heavy; bench collapse is the cheaper first step.
  - Feasibility: fights Sodium fluid rendering; water placement risks world state.

### Crater lakes: colour, acidity, heating and breakout

- **Player:** Cold lakes are blue; hot acid lakes milky turquoise with sulfur slicks (Ijen, Ruapehu). Before unrest a lake warms and changes colour and level. A rim can fail as a lahar (Tangiwai 1953); a CO₂-rich lake can overturn (Nyos 1986).
- **Driven by:** Lake mass and energy budget from rain, groundwater, heat and acid gas; dissolved CO₂ against saturation; rim strength.
- **Mod:** A per-lake state record; water tint, steam and slicks.
- **Vanilla:** No per-block tint; steam particles and the inspect readout. Breakout uses the lahar engine on both.
- **Scores:** realism 4, feasibility 2 (6).
  - Realism: emerges from existing fields; good precursor.
  - Feasibility: fluid tint does not work under Sodium; needs the lahar engine.

### Pumice rafts

- **Player:** Silicic eruptions at sea make drifting rafts that trap boats, wash up on beaches and sink as they waterlog (Late'iki 2019, Fukutoku-Okanoba 2021).
- **Driven by:** Clast density from vesicularity; floats below 1025 kg/m³; waterlogging by clast size; drift by wind.
- **Mod:** A floating-clast budget; instanced raft render and a collidable entity; optional Valkyrien Skies bodies.
- **Vanilla:** Drifting block displays and pumice drops.
- **Scores:** realism 3, feasibility 2 (5).
  - Realism: real but rare.
  - Feasibility: waits on the products stage; VS2 on 26.x is unlikely.

## Network, performance and operators

### Client-side flow integration between server keyframes

Extends: LOD protocol.

- **Player:** Lava fronts creep every frame and bombs fly smooth arcs, instead of jumping every half second (STATE every 10 ticks, up to 2048 cells resent per vent).
- **Driven by:** LavaField thickness, temperature and crust; effusion rate; bomb state.
- **Mod:** The client runs LavaField's step from the last effusion rate (core is already on the classpath). STATE gets sequence numbers and per-section deltas with periodic keyframes. Smoothed correction. Bombs integrate gravity and drag. Needs a protocol version bump.
- **Vanilla:** Unchanged.
- **Scores:** realism 4, feasibility 3 (7).
  - Realism: big smoothness and bandwidth gain.
  - Feasibility: partial cell sets diverge at the edges; bombs are the easy win.

### Adaptive per-viewer bandwidth and resolution

Extends: LOD protocol.

- **Player:** A weak connection sees the whole eruption coarser instead of falling behind; LAN players get full resolution; joining mid-eruption no longer stalls.
- **Driven by:** Presentation only.
- **Mod:** A client STATS message; server AIMD on `visual.bytesPerTick` using Viewer counters; coarser MAGMA_CELLS, HEAT_SLICE and lava caps under pressure; optional deflate for PARTs.
- **Vanilla:** Not applicable.
- **Scores:** realism 3, feasibility 4 (7).
  - Realism: useful, largely overlaps the planned LOD work.
  - Feasibility: server logic, low risk.

### In-mod admin console and profiling overlay

Extends: in-mod UI settings editing.

- **Player:** Operators see sim cost per engine, active cells, express queue depth, bandwidth per player and type, stale viewers, and a warning when the sim lags the physical clock. Pause, sprint, budgets, teleport, resync from one screen.
- **Driven by:** Presentation only.
- **Mod:** Per-engine timers in WorldRuntime, ADMIN_STATS for permitted players, ADMIN_CONTROL through the command layer.
- **Vanilla:** `/typhon debug` and a sim-lag boss bar.
- **Scores:** realism 3, feasibility 4 (7).
  - Realism: helps operators, not the felt experience.
  - Feasibility: counters already exist.

## Mod integrations and API

### Minimap and web-map hazard layers

- **Player:** JourneyMap, Xaero, BlueMap, squaremap and Dynmap show vents by alert level, lava by temperature or age, gas iso-ppm lines, ash isopachs, deposits, features and hazard zones. Vanilla players benefit through the web map.
- **Driven by:** UnrestVisual, LavaCells, GasState, FeaturesState, deposits, HazardMap grids.
- **Mod:** Optional compat. JourneyMap overlays from packets already sent; Xaero waypoints only; server-side web-map markers at a slow cadence.
- **Vanilla:** Web map, or a painted map item.
- **Scores:** realism 4, feasibility 4 (8).
  - Realism: high practical value on SMPs.
  - Feasibility: stable server APIs; depends on 26.x ports.

### Public Typhon API, Fabric events and data-pack predicates

- **Player:** Other mods react: ambience mods play eruption ambience, quest mods get "witness a VEI 3" triggers, advancements use predicates like "within 500 m of an active lava front".
- **Driven by:** Exposes real quantities only.
- **Mod:** Read-only `TyphonApi.fieldAt` over FieldView; Fabric events, criterion triggers and predicates; matching Bukkit events.
- **Vanilla:** Bukkit events on Paper.
- **Scores:** realism 4, feasibility 5 (9).
  - Realism: low cost, enables many integrations.
  - Feasibility: thin wrappers, no rendering cost.
- Note: combined 9, but left out of the top list because players feel it only through other mods.

### Data-driven rock mapping and volcano presets

- **Player:** Stones from Terralith, Tectonic, Create and Quark melt and alter with their own properties. Pack authors ship presets named after real volcanoes that hold only magma inputs; the style still emerges.
- **Driven by:** RockTable properties for third-party blocks; physical inputs only in presets.
- **Mod:** JSON registries under `data/<ns>/typhon/` with reload listeners; defaults active only when the block exists; BlockExpression uses the mapping.
- **Vanilla:** Paper reads the same data-pack JSON.
- **Scores:** realism 4, feasibility 4 (8).
  - Realism: modded stone behaves honestly.
  - Feasibility: standard; Paper needs manual pack scanning.

### Field guide in recipe viewers and block-info HUDs

- **Player:** EMI, JEI or REI pages per rock with silica, density, solidus and cooling paths. In vanilla-compat worlds Jade or WTHIT shows the real rock name from the side channel.
- **Driven by:** RockTable, PhaseModel, AlterationTable and ore rules, generated so they cannot drift.
- **Mod:** Optional entrypoints; a Jade/WTHIT provider.
- **Vanilla:** None.
- **Scores:** realism 3, feasibility 4 (7).
  - Realism: the Jade name is the useful part.
  - Feasibility: check 26.x availability.

### Geothermal power for Create and Tech Reborn

- **Player:** A well into hot rock gives power by real temperature and permeability; over-pumping draws the reservoir down (The Geysers); a well near a dike can hit magma (IDDP-1, 2009).
- **Driven by:** HeatField, Groundwater, Hydrothermal enthalpy; power removed through the HeatSink path, so the field really cools.
- **Mod:** A core extraction API; optional Create and energy-API compat.
- **Vanilla:** A plugin API event on Paper.
- **Scores:** realism 3, feasibility 3 (6).
  - Realism: keep it to an extraction API.
  - Feasibility: third-party ports on 26.x are uncertain.

### Distant Horizons: simulated terrain into LODs

Extends: LOD protocol (concrete DH integration).

- **Player:** A lava field or new cone 3 km away shows in DH far terrain at once; a night flow glows at 20 km; the plume sorts correctly against LOD mountains.
- **Driven by:** LavaCell, cone changes from express, plume size.
- **Mod:** Push changed columns through the DH API with emissive hot cells; draw plumes after DH render with its depth.
- **Vanilla:** None.
- **Scores:** realism 3, feasibility 2 (5).
  - Realism: value depends on DH's API stability.
  - Feasibility: complex, version-specific; DH on 26.x is uncertain.

## Records, replay and play modes

### Eruption chronicle

Extends: in-mod UI history (a durable record).

- **Player:** Each eruption gets a GVP-style entry: start and end, vents and flank breakouts, DRE volume, VEI, peak plume, largest quake, lava area, style per phase. A written bulletin from an observatory lectern; a timeline screen on the mod.
- **Driven by:** PlumbingEvents, integrated mass rates, tephra volume (Newhall & Self 1982), EruptionClassifier.
- **Mod:** An EruptionLog stored with VolcanoRecord; `/typhon history`; a HISTORY message.
- **Vanilla:** A generated written book.
- **Scores:** realism 4, feasibility 4 (8).
  - Realism: gives servers a readable history.
  - Feasibility: built from existing events.
- Note: combined 8, ranked below the top list on experience value.

### Time-lapse replay

- **Player:** Three weeks of fissure growth in 60 s as a ghost overlay, with scrubbing, free camera and cinematic paths, and a before/after toggle.
- **Driven by:** Recorded sim messages only.
- **Mod:** A recorder appending encoded VisualProtocol bytes to a capped file per volcano; a replay screen feeding the same renderers from a separate state. Check Flashback and ReplayMod.
- **Vanilla:** The chronicle book.
- **Scores:** realism 3, feasibility 3 (6).
  - Realism: good for creators.
  - Feasibility: renderers must read from a swappable state; design that in early.

### Eruption director for spectators and streamers

- **Player:** The camera moves to the most significant activity with a lower-third of live values. Clickable notifications to spectate or set a waypoint.
- **Driven by:** An interest score from mass rate, breakouts, quake magnitude, lava fronts near builds, PDCs.
- **Mod:** An EventRanker and DIRECTOR list; a spline camera.
- **Vanilla:** Clickable chat running `/typhon goto`.
- **Scores:** realism 2, feasibility 3 (5).
  - Realism: niche; the chronicle covers most of it.
  - Feasibility: camera mixins are fragile.

### Scenario sandbox for creative mode

- **Player:** Paint a chamber in a 3D view, set depth, supply and composition, place a dike seed, press play. Snapshots roll back to "just before the dike reached the surface" with different wind or water table.
- **Driven by:** Initial and boundary conditions only.
- **Mod:** A creative tool on the cross-section screen; commands underneath; full volcano snapshots plus a region backup.
- **Vanilla:** The commands.
- **Scores:** realism 3, feasibility 2 (5).
  - Realism: fits, since only inputs change.
  - Feasibility: snapshot and restore of everything is heavy.

### Real terrain import

- **Player:** Load a real volcano's DEM (Fuji, St Helens before 1980, Vesuvius, Hallasan) at 10 m/block and run its magma inputs on it.
- **Driven by:** The horizontal scale knob; terrain is just initial conditions.
- **Mod:** A GeoTIFF or SRTM import written through express; an import screen with preview ("Fuji is 377 blocks high").
- **Vanilla:** Admin command on Paper.
- **Scores:** realism 3, feasibility 3 (6).
  - Realism: good for comparing with history; a one-off tool.
  - Feasibility: parsing and safe async writes; the 40 m underground scale needs care.

### Field notebook: onboarding by observation

- **Player:** A notebook fills in as you witness things: first fumarole smelt, first tremor felt, first ʻaʻā front, first ash fall. Each entry explains it briefly, gives a real example and points at the instrument that reads it. Translated, including Korean.
- **Driven by:** Simulated quantities at the player, not timers.
- **Mod:** Data-pack entries; a book screen; client unlocks confirmed by the server.
- **Vanilla:** A written book updated on the same triggers.
- **Scores:** realism 3, feasibility 4 (7).
  - Realism: honest unlocks; onboarding value.
  - Feasibility: standard; translation is upkeep.

## Accessibility

### Perceptual colour maps, directional captions, motion and flash safety

Extends: inspect layers, quake shake, eruption sounds.

- **Player:** Overlays use colour-blind-safe palettes (cividis or viridis by default) with contours and labels. Sounds get directional captions with size: "Explosion, 4.2 km NE", "M2.3 earthquake, 3 km deep". Sliders for shake and flashes; a reduced-motion mode turns shake into a HUD seismograph pulse.
- **Driven by:** HEAT_SLICE, GAS and inspect values; SeismicEvent, EffectsState and mass rates for captions.
- **Mod:** LUT textures, marching-squares contours, subtitle entries, settings in TyphonConfig. Motion control depends on client-side shaking.
- **Vanilla:** None.
- **Scores:** realism 4, feasibility 4 (8).
  - Realism: low cost, important for shake and flashes.
  - Feasibility: client only.

## Dropped duplicates

- None were dropped in this round.
- Close overlaps that were kept, with the judges' notes:
  - Handheld thermal camera overlaps the planned inspect HEAT layer.
  - Adaptive bandwidth overlaps the planned LOD protocol.
  - Hazard ETAs overlap the observatory and should stay opt-in.
