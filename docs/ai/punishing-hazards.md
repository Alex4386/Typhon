> This note may be out of date. The source comes first: read the code before acting on anything here.

# Punishing hazards (option layer)

Status: design only, 2026-12-11. None of this is built.

## Purpose

- The owner wants an option layer, off by default, that makes it hard to live and build near an active volcano.
- It sits beside the realism defaults and does not replace them. With the layer off, Typhon runs pure physics.
- The main example is v0.9.x "sentient bombs". The owner has overruled `docs/ai/v0-parity.md` line 140 ("drop candidate"). That line should change to "option layer, tilted sampling".
- The layer must stay believable. Every single event must be something the volcano could have done anyway.
- Owner rule (2026-12-11): the tilt is only a slight preference toward player builds, not "much more often". The eruption as a whole must still look natural: the bomb field, the deposit pattern and the statistics must not look skewed. With players as the only target (decisions below), the default gives at most 1.1 times the natural hit rate on an exposed player.

## Owner decisions of 2026-12-11

These override the rest of this note where they disagree.

- **Players are the target, not buildings.**
  - Bases need no targeting. Pyroclastic flows and ordinary eruptions near the vent should wreck them anyway. That is the goal of the build damage rules.
  - So only the player tilt stays (`punishing.bombs.playerOdds`, slight).
  - All build tilts are removed: `punishing.bombs.structureOdds`, the ground, lava, lahar, fissure and PDC odds, the build score `Tb`, the patch rule and `hitMemoryDays`.
  - The placed-block record and `BlockKind.BUILT` stay. They are needed to apply build damage, not to aim.
- **Damage scale: player-built blocks count as 1 m.**
  - Damage thresholds for player-built blocks use the block's apparent size of 1 m, not the 10 m world scale.
  - One bomb that beats a block's threshold breaks that block.
- **Damage to buildings is plain physics, not part of this layer.**
  - Buildings caught by an eruption are at least buried, or destroyed and carried off in the pyroclastic flow with the rest of its load. That is the baseline, always on, with or without this layer.
  - So `punishing.buildDamage` is removed. The damage rules under "Impact damage" and "Pure physics on player blocks" move to the eruption products stage as ordinary behaviour.
  - Debris from wrecked buildings joins the flow's load and ends up in its deposit.
  - This layer is left with slight player tilts only: bombs and pyroclastic flows.
- **Pyroclastic flows also lean slightly toward players.**
  - Candidates are only the directions the physics already allows. Where the column collapses, the low points of the crater rim, the oversteepened sides of a dome, and how the mass splits where a divide can be overtopped by every lobe.
  - The flow's volume, speed, temperature and runout are never tilted. Neither are the plume and the wind.
  - The same rejection rule and the same player score `Tp` as for bombs. A player out of every lobe's reach is never a target.
  - Setting `punishing.pdc.playerOdds`, default 0.1, gated by `punishing.enabled`.
  - A flow crosses about 10 blocks per tick, so nobody outruns it. The warning is the unrest and an unstable column before it; the counter is distance, ridges and staying out of valleys that lead from the vent.

## Gating

- `punishing.enabled` is a WORLD toggle and is off by default. It is the only gate.
- While it is off, every odds setting counts as 0.
- Each setting has one built-in default (`Setting.number` and `Setting.toggle` take one value). There is no default that depends on another key. Each description says that `punishing.enabled` gates it.
- Every key needs a row in `.github/docs/settings.md` (a test keeps the table in step with `Settings.java`). It also needs a "Gameplay value" label in its Javadoc.

## Principle

1. **Physically possible outcomes only.** A tilt can only reweight outcomes the physics already allows. It never creates one. If the natural probability is zero, the tilted probability is zero.
2. **Biased sampling, not steering.** No trajectory is bent, solved backwards or guided. The choice among natural candidates is weighted.
3. **Odds tilt, not "a share aimed".**
   - The weight is `w(x) = 1 + k·T(x)`, where `T` in [0, 1] is a target score and `k` is a named setting.
   - The tilted density is `q = p·w / E_p[w]`.
   - The gain at a target is at most `1+k`. The density everywhere else drops by `1/(1+k·P_S)`, which is about 1.
4. **Named, tunable settings.** A tilt of 0 means pure physics. No hidden constants and no hidden escalation curves (no-arbitrary-switches).
5. **Deterministic.** No `java.util.Random` and no `Math.random`. Every draw comes from a seeded state hash.
6. **Every punishment has a visible cause, a warning, and a counter the player can build.**

### Why a fraction aimed is not used

- v0 aimed a share β of bombs at a target. The hit rate then rises by `β/P_S`, where `P_S` is the natural chance of landing on the target.
- For a far target `P_S` is tiny, so the rate explodes. That reads as guidance.
- v0 could also hit anything within the lava flow length, beyond any ballistic reach.

## Clock and fairness

- At 3.6 s per tick, 1 real second is about 72 s of simulated time at 20 TPS, and 1 MC day is 1 physical day.
- A bomb flight of about 20–30 s lasts 6–8 ticks, about 0.3–0.4 s of real time. Single bombs cannot be dodged.
- A PDC at 30 m/s crosses about 10 blocks per tick, which is effectively instant.
- A lahar arriving 2 h after an eruption (Armero; USGS) takes about 2,000 ticks, about 100 real seconds.
- So the warning has to come at the unrest scale (MC days), and the counter is where and how players build.
- The air blast is a cue, not a warning.
  - Sound travels about 122 blocks per tick (340 m/s × 3.6 s).
  - At 2 km the blast arrives about 2 ticks after launch and about 6 ticks before the bombs, which is about 0.3 s of real time.
- Phreatic blasts give little warning in reality (Te Maari 2012 and Ontake 2014 were both hydrothermal). There, fairness comes from the hazard zone being known, not from a countdown.

## Sentient bombs

### What v0 did

- `VolcanoExplosion.explodeQueued`, lines 157–176 (still present in the v1 Paper tree):
  - For each player in `vent.getPlayersInRange()` who was not flying and not in the crater, it rolled `(int)(bombCount · 0.1 · Math.random())` extra bombs.
  - It called `vent.bombs.launchBombToDestination(player.getLocation())`.
- It had no config key and no docs. The 0.1 was a hidden constant and the dice were `Math.random`. It ignored buildings and was not capped by ballistic reach.
- It worked in 2021–22. Commit d7f3186 added it.
- Since 2022-09-09 (a9099c8, then b97e4fe) it has been a no-op.
  - `VolcanoBombs.java:449` builds a bomb with the player's position as the launch origin and never launches it.
  - Only the log line remains. No player has depended on its balance for about four years.
- The bombs were added on top of the batch, which would break the `EruptionDriver` `Placed()` accounting today.
- Side effect to drop: `VolcanoBomb.land()` (around line 448) only exploded bombs in chunks with `InhabitedTime > 0`. So v0 punished bases by accident, and its physics depended on where players had spent time. v1 removes that gate.

### Natural launch distribution p

This needs a core bomb launcher, which does not exist yet. Today `Conduit` computes `bombSpeedMPerS` and `bombDiameterM`, but `EruptionDriver.Feed` passes only an integer bomb count.

For each bomb in a burst, draw from hash streams:

- **Size d.** Clasts coarser than the coupling size `d* = 3·Cd·ρg·uj² / (4·ρp·g)`, and at least 64 mm, from the size distribution `Conduit` implies.
- **Launch speed v.** Centred on `Conduit.bombSpeedMPerS`. Larger clasts are slower because they couple less to the gas.
- **Elevation θ.** Inside the vent's ejection cone.
- **Azimuth φ.** Includes the vent's real asymmetry (crater-wall shadowing, a directed vent). Real fields are often lopsided; Te Maari's was.

The flight is integrated with gravity and drag to the first terrain hit, as in Mastin 2001 (USGS OFR 01-45, "Eject!"). Use Cd of about 0.7–1 for blocks, with a reduced-drag zone near the vent. The integration gives:

- the landing point;
- the impact speed (not the launch speed);
- the kinetic energy `E = ½·m·v_impact²`;
- the surface and interior temperature after cooling in flight.

Reach is whatever the integration gives. It is never a quoted number.

- Te Maari 2012: about 13,200 projectiles. 200 m/s is a model-calibrated mean initial speed, not a measurement (Fitzgerald et al. 2014, JVGR, abstract).
- Confirmed impacts at about 1.4 km (Ketetahi Hut; DOC NZ). The often quoted 2.3 km is still to check against the Breard et al. 2014 / Fitzgerald et al. 2014 full texts. 2.5 km is the surge runout, not ballistic reach.
- Vacuum bound, used only as a loose cap: `R_max = (v/g)·sqrt(v² + 2·g·h)`, where h is vent height minus target height.
  - At 200 m/s and h = 0 that is about 4.1 km, or 408 blocks.
  - At h = 1 km it is about 5.0 km.
  - Plain `v²/g` is not an upper bound for targets below the vent.

### Tilt

The method is exact rejection sampling over the untilted launcher's own draws.

- Weight: `w(x) = 1 + kB·Tb(x) + kP·Tp(x)`, with maximum `W = 1 + kB + kP`.
  - `kB` = `punishing.bombs.structureOdds`.
  - `kP` = `punishing.bombs.playerOdds`.
  - `Tb` and `Tp` are the target scores (see "Detecting player structures and players").
- For t = 0 … `maxTries` − 1:
  - take the natural candidate `x_t` from try stream t (the same draw the untilted launcher makes) and fly it;
  - accept it if `u_accept(t) · W < w(x_t)`.
- If no try is accepted, use `x_0`. This only weakens the tilt; it never creates an impossible bomb.

Properties:

- Accepted landings have density `p·w / E_p[w]`. Support is kept, so a base beyond reach gets nothing and distance is a hard defence.
- The gain at a target is at most `1 + kB + kP` (1.1 at the defaults, since kB is removed and only kP = 0.1 remains).
- Bomb count, mass and size distribution per burst do not change. Only landing points move, so `Placed()` accounting is unaffected.
- Expected tries per bomb are at most W, about 1.35 at the defaults. The fallback chance is at most `(1 − 1/W)^maxTries`, about 1e-5 for 8 tries.
- With k = 0, try 0 is always accepted, so the result is bit-identical to the untilted launcher. A test should assert this.
- Bias grows with eruption strength only because reach grows. Nothing else escalates.

M-candidate importance resampling was considered instead. It is approximate for finite M, and at k = 0 it is not identical to the natural launcher.

### Staying believable

- Hits are Poisson. A base that naturally expects λ hits gets at most (1+k)λ.
- If an owner wants the tilt to stay statistically invisible, keep k ≤ 1/√λ. This is documentation guidance, not an automatic curve.
- Repeated hits on one house are what give a tilt away. `punishing.bombs.hitMemoryDays` lowers `Tb` for recently hit cells. It is named, persisted with the region store, and 0 (off) by default.
- The tilt rides on real asymmetries: a field lopsided toward a town is something real vents produce.

### Impact damage (baseline physics, products stage)

**Penetration.** Compare `E` from the drag-limited impact speed against a threshold for each material class.

| Material class | Threshold | Source |
|---|---|---|
| Glass | 8–20 J | Spence et al. 2007, NHESS 7:219 |
| Sheet-like roofs | ~0.4–1 kJ | Williams et al. 2017, JVGR 343:171; secondary summaries, to check |
| Reinforced concrete | ~4–12 kJ | Williams et al. 2017; secondary summaries, to check |

- Block mapping: wood, wool and glass are weak; stone and brick are medium; concrete, deepslate and obsidian are strong.
- Worked example: a dense 10 cm clast is about 1.3 kg. Near terminal speed (about 50–70 m/s) it carries about 1.6–3 kJ, so concrete stops it. Even at 100 m/s it carries about 6.5 kJ, inside the concrete range.
- So strong roofs stop most 10–20 cm bombs, and shelter stays useful. Williams' cannon tests also found that rebar stopped the rock even where the slab was holed (RNZ 2017).
- Lapilli under about 3 cm (a few J at terminal speed) do no block damage. Larger lapilli and small bombs break glass. The per-clast energy comparison decides, not a size label.

**Ash cushioning.** Williams, G.T. et al. 2019, JVGR 388:106711 (not Osman): 5 cm of tephra about triples the penetration threshold of clay tile and reinforced concrete.

- Use a saturating curve anchored only at 0 cm (×1) and 5 cm (×3).
- Do not compound it per 5 cm.
- Apply it only to tile-like and concrete-like classes until the 0–20 cm data in the full text has been read.

**Ignition.** Base it on the bomb's heat content and contact time, not on one temperature.

- Piloted flaming ignition of wood needs a surface temperature of about 300–365 °C (Babrauskas 2002).
- Large bombs keep interiors at several hundred to about 1000 °C for minutes, so they ignite wood almost regardless of surface temperature.
- Small clasts cool too fast to ignite wood.
- Spence 2007's 250 °C is PDC air entering a room. Use it only for PDC interior fire.
- Heimaey 1973: incandescent bombs set houses alight, and 60 houses were lost on one day after a wind shift (USGS OF 97-724).

**Crater and removal.** Size comes from E. There is no `world.createExplosion`. The legacy path ignores `canModifyBlock` and is not logged as `#typhon`.

**Players.** A bomb that lands on a roofed player hits the roof first.

- Damage to the player goes through vanilla damage with armour applied, so armour and roofs count.
- There are no raw energy kills and no setting of HP.

### Scale problem (decided: 1 m)

The owner chose the 1 m scale for player-built blocks. The text below is the reasoning that was open.


- A bomb hole is about 1 m, while a block is 10 m × 10 m of roof.
- Either player-built blocks use their apparent 1 m scale for thresholds, or each block keeps a damage state that builds up as hits per 100 m².
- Without a decision, either every hit deletes a 10 m roof or none does.

### Telegraph

- Precursors at the MC-day scale: felt swarms, inflation, rising SO2 flux and fumarole heat. Early small bursts land short of the base.
- With `punishing.disclose` on, the inspect tool shows:
  - the current drag-based reach ring;
  - that the tilt is on, with the active odds;
  - the cell's target score.
- The vent blast sound and glowing bombs follow. The client should draw the flight at visual speed.

### Counterplay

- Distance beyond the reach ring. Watch the ring, because it grows with eruption strength.
- Strong roof materials. A thick stone or concrete bunker always stops small bombs.
- Leave a few centimetres of ash on tile- or concrete-like roofs during bomb phases (cushioning), but not so much that roof load becomes the problem.
- Non-flammable roofs and shuttered windows facing the vent.
- Stay under cover: player odds aim at your column, so the roof takes the hit.

### Interim Paper path

Use this until the core launcher exists.

- Delete the `Math.random` block at `VolcanoExplosion.java:157-176` and the no-op `launchBombToDestination` (`VolcanoBombs.java:449`).
- Do not add bombs. Choose which of the batch's own launch targets gets tilted, using the same rejection rule over hashed candidates from the legacy target generator. The count stays the same.
- Clip candidates to the vacuum cap above, or to a drag table if one is available. Launch through `generateBombToDestination` + `launchSpecifiedBomb`.
- Limits to state plainly:
  - Legacy flight is a vanilla FallingBlock (gravity 0.115, free apex height). It is not the core drag ODE and not at the physical clock.
  - A speed check against `bombSpeedMPerS` compares two different models.
  - Full believability waits for the core launcher.
- Fabric has no bombs yet (`FabricVolcano` sends an empty list), so the interim path is Paper-only.

## Other behaviours

They are ranked from pure physics (no tilt) to the strongest tilt. The user docs should show the same ladder, so a server owner knows what each setting does.

### Pure physics on player blocks (baseline, products stage)

#### Ash load on roofs

- **Physical basis.** Load = ρ·g·h. Mean collapse loads (Spence et al. 2005, NHESS 5:477, Table 5):
  - weak 2.0 kPa;
  - medium-weak 3.0 kPa;
  - medium-strong 4.5 kPa;
  - strong 7.0 kPa.
- Densities: dry ash about 1200–1600 kg/m³, wet up to 2000 kg/m³. 2 kPa is about 15 cm dry or 10 cm wet; 7 kPa is about 50 cm dry. At Rabaul, 47% of timber-frame buildings failed at 2.5–5 kPa (Blong 2003, in Spence 2005).
- **Roof shedding** (Osman et al. 2023, J Appl Volc, doi 10.1186/s13617-023-00137-2):
  - ash sheds mainly at ≥32° on metal and ≥35° on tile or fibre-cement;
  - nothing slides at ≤12–15°;
  - thin wet ash stays put up to 30°.
  - 45° stair roofs shed in both cases.
- **Bias.** None.
- **Telegraph.**
  - The deposit thickness field is shown below one block (thin layers).
  - The inspect tool reads roof load in kPa against the roof class.
  - Rain on fresh ash is visible.
- **Counterplay.**
  - Stair roofs.
  - Strong roof materials (concrete = strong class).
  - Shovelling ash off roofs (Heimaey 1973).
- **Hooks.**
  - Per-cell real deposit thickness and wetness.
  - Roof class from material.
  - A new `COLLAPSE` Alteration through `HostWorld.alter`.

#### Lava burial and fire

- **Physical basis.** Kilauea 2018: 1,839 structures destroyed and 90 damaged (Meredith et al. 2022, Bull Volc, doi 10.1007/s00445-022-01568-2).
  - Every building under ≥2 m of lava was destroyed.
  - Below 2 m, damage along margins varied.
  - Fire reached about 600 m through dry vegetation.
- Fogo 2014–15: round masonry buildings resisted the margins (Jenkins et al. 2017, J Appl Volc).
- **Rule.**
  - Destroy built blocks where the modelled flow thickness is ≥2 m.
  - Below that, a margin damage chance by material and shape class, from a hash.
  - Ignite flammable blocks at contact, and downwind through vegetation out to about 60 blocks.
- **Counterplay.**
  - Ridges.
  - Solid stone.
  - Firebreaks.
  - Diversion walls. They work but can be overtopped (Etna 1992) or outflanked (Grindavík 2024–25).

#### Lahar pressure

- **Physical basis.** `P = ½ρv²`.
  - Weak masonry fails at about 3 m/s and 5 kPa; strong rubble-stone holds to about 6 m/s and 20 kPa (Jenkins et al. 2015, Bull Volc, abstract).
  - Exposure matters more than strength (Mead et al. 2017, NHESS 17:703).
- **Runoff.** Fresh fine tephra (thickness and grain size) controls runoff. Player logging is at most a minor term and needs a cited coefficient; drop it otherwise.
- **Counterplay.**
  - High ground above the channel. Houses above the peak flow at Armero survived.
  - Raised floors are a sub-block property: a slab or stair floor counts as a raised floor that keeps out flow up to about 0.3 m (Rabaul code, Spence 2005).
  - A one-block plinth (10 m) is not a raised floor. It is "building on high ground".

#### PDC pressure and heat

- **Physical basis.** Spence et al. 2007:
  - Dilute currents at 3–5 kg/m³ give 0.3–5 kPa at 15–45 m/s.
  - Glazing fails at about 1.5–3 kPa.
  - Indoor fire is likely above 250 °C.
  - Heat tolerance: `t_fatal = 10⁸·T^-3.11` minutes.
- Valentine 1998 pressure thresholds are quoted from secondary sources and need checking.
- **Counterplay.**
  - High ridges.
  - Solid walls with few windows facing the vent, and shutters.
  - A closed, non-flammable room is a partial refuge.

#### Acid corrosion of metal, gear and crops

- **Physical basis.** Masaya SO2 flux: published values span about 120–2680 t/d, with a long-term mean of about 1,100 t/d for 1972–2007 (J Appl Volc 2014).
  - Crater-rim rain reaches pH 2–3.
  - Corrosion destroyed local sensors.
  - Spence 2005 lists faster corrosion of roof sheets.
- v0 meant to wear gear down (`doSOxDamage`), but that code could never run.
- **Bias.** None. It is driven by dose (`GasField.acidDosePpmS`).
- **Counterplay.**
  - Waxed copper (already exempt).
  - Stone roofs.
  - Armour kept in chests.
  - Farms upwind.
- **Hooks.**
  - Widen the existing dose → Alteration path (`AlterationTable.oxidize`, `WorldEffect.COPPER`) from geothermal feature cells to the whole gas field.
  - Item wear on the host side (`TyphonEffects`, `FabricEffects`).

#### CO2 in cellars and tunnels

- **Physical basis** (USGS volcanic gases page; Mammoth Mountain 2006):
  - CO2 is denser than air and pools, with a sharp edge between safe and lethal air.
  - Above 3% it causes headache and laboured breathing.
  - Above about 15% it causes rapid unconsciousness.
  - House cases at Furnas and Cava dei Selci are to check.
- **Bias.** None. Players dig the trap themselves.
- **Telegraph.**
  - Dead grass, trees and mobs nearby.
  - The inspect-tool gas reading.
  - A symptom ladder on the player (breathing difficulty and headache from about 3–5%).
  - Not flames going out. A flame survives until about 15% O2 or about 19% CO2, after the air is already lethal.
- **Counterplay.**
  - Ventilated, above-ground sleeping rooms.
  - Open shafts to the surface.
  - No cellars on degassing ground.
- **Hooks.** This needs a room-aware or 3D gas pool. `GasField` is one 2D 10 m layer whose `blockChanged` is a no-op. This is the main missing piece. The vertical scale of near-surface player spaces is open.

#### Strain damage to long rigid builds

- **Physical basis.**
  - Leilani 2018: roads cracked by a few inches on May 2, and the first fissure opened in the subdivision on May 3 (USGS chronology).
  - Etna 26 Dec 2018: Mw 4.9 at under 1 km depth ruptured the Fiandaca fault for about 8 km and damaged Fleri (INGV).
- **Rule.** Blocks that span a strain or tilt gradient crack. This is harsh on long walls, rails and bridges.
- **Counterplay.** Short, separate buildings, kept off the mapped strain zone.
- **Hooks.** Strain from the stress field, and a per-block damage state for built blocks.

#### Volcanic lightning

- **Physical basis.** Plumes charge by particle collision. Most strikes stay inside the plume near the vent. Cloud-to-ground strikes fall mostly under the plume within a few km (Redoubt 2009, Calbuco 2015; numbers to check).
- **Rule.** Strike candidates only under the charged plume. Vanilla highest-point and lightning-rod rules choose within that area.
- **Counterplay.** Lightning rods. Avoid wooden towers under the plume.

#### Player digging and water near hot ground

- **Pits.** The local effect only: a pit that cuts into an existing near-boiling aquifer lowers its confining pressure and may steam or flash.
  - Dropped: dike steering by player pits. Maccaferri et al. 2014 is rift-scale unloading, and a pit tens of metres wide has no effect on km-deep dikes.
  - Dropped: Wairakei-style drawdown, which came from field-wide production over decades.
- **Placed water.** It only feeds recharge in the groundwater model. Blasts happen only where that model already has a sealed, pressurised, near-boiling layer.
  - One water block (about 1000 m³) is small next to aquifer volumes.
  - The Soufrière Hills rain trigger (Matthews et al. 2002) concerns dome collapse and is not cited here.
- **Open.** The vertical scale for player excavation: is a pit dug from the surface at 10 m or 40 m per block?

### Slight tilts (removed by owner decision)

Kept for reference only. Builds are not tilted toward.


Each tilt uses the same rule as the bombs: rejection over natural candidates, weight `1 + k·Tb`, with fallback to try 0.

#### Ground cracks, fumaroles and small collapses

- **Candidates.** Cells already eligible in the damage and permeability field: past the failure criterion, with a permeable path to heat. Nucleation already uses hash noise.
- **Setting.** `punishing.ground.structureOdds`.
- **Telegraph.**
  - Warm ground.
  - Dying grass (succession regresses).
  - Hissing and sulfur.
  - Inspect readings.
- **Counterplay.** Build on fresh, unaltered rock away from the hydrothermal zone.

#### Lava breakouts and near-tied branches

- **Candidates.**
  - Breakout cells where overpressure exceeds the local crust strength and there is a downhill or level outlet (Hon et al. 1994, GSA Bull 106:351).
  - Downhill branches within the flow model's own slope tolerance. Never uphill.
- **Precondition.** `LavaWorld` has no breakout noise today. A hashed crust-strength field with a spread taken from data must come first, as physics. It must not be added only to have something to tilt.
- **Setting.** `punishing.lava.structureOdds`.

#### Lahar avulsion at splits

- **Candidates.** Only splits where the flow head exceeds every branch's sill. The natural weight is proportional to discharge capacity × head excess.
- **Counterplay.** Dredging or a berm that makes the other branch lower changes the physics, so the tilt has nothing to choose.
- **Hooks.** The lahar router is not built yet. It must expose split points as candidate lists.

### Strong tilts (removed by owner decision)

Kept for reference only.


#### Fissure segments along a known dike

- **Rule.** The dike path, azimuth, length and depth follow the stress field and are never tilted. Only the positions of segments along the surface trace are tilted, with natural weight proportional to driving pressure.
- **Physical basis.** Leilani 2018 had 24 fissures along the trace. At Grindavík 2024–25, fissures opened inside and downstream of the barrier.
- **Setting.** `punishing.fissure.structureOdds`. Repeated fissures in towns on one server will look targeted.

#### PDC split at a divide

- **Rule.** Only the mass fraction at a divide that every lobe can overtop is tilted.
- **Setting.** `punishing.pdc.structureOdds`, default 0.
- **Not tilted.** The collapse sector, runout, plume and wind are never tilted. Tilting the plume or wind would distort the whole deposit visibly. Whether to allow a collapse-sector tilt is an open question.

## Detecting player structures and players

### Placed-block record

The host keeps the record. It is the primary source and is accurate.

- **Storage.** A bitset per chunk section (512 B), only for sections that have a placement.
  - Paper: in the chunk PersistentDataContainer.
  - Fabric: in a chunk attachment.
- **Owners.** Each record stores the placer's UUID, at least one owner per patch. This stops griefing by proxy.
- **Not counts.** A count per section cannot be decremented correctly: the host cannot tell whether a broken block was player-placed.
- **Set on placement.**
  - Paper: `BlockPlaceEvent`, `BlockMultiPlaceEvent` and buckets. `TyphonWorlds.java:543` gains an origin bit.
  - Fabric: the player-use path.
- **Cleared on any later change to the block.**
  - Fabric: `LevelChunkMixin` sees every change.
  - Paper must hook `BlockBreak`, `BlockExplode`, `EntityExplode`, `BlockBurn`, `BlockFade`, `StructureGrow`, Typhon writes, and `PistonExtend`/`PistonRetract` (which move bits).
  - WorldEdit edits are invisible.
- Destroyed walls stop being targets. Villages and generated structures never count.

### Fallback for older bases

`punishing.targets.legacyMaterials`, default on.

- A block entity check (chests, furnaces, beds, signs), plus a section-palette check for BUILT materials.
- It runs once per chunk at load, on the region thread, only in chunks with `InhabitedTime > 0`. The result is cached in the same index.
- There is no block-state scan per burst.
- Known false positives: villages, ruined portals and trail ruins.

### BUILT block kind

- Append `BlockKind.BUILT` so ordinals stay the same. It covers materials natural terrain does not generate: glass, concrete, bricks, stone bricks, planks, wool, and terracotta outside badlands.
- It also fixes a bug that exists today: `HostWorld.convertible()` lets magma expression replace stone-brick and concrete walls, because those classify as ROCK.
- BUILT blocks are not converted by magma expression or alteration. They take real hazard damage instead: they break, burn, or are buried and carried off.

### Patch rule (removed by owner decision)

Builds are not targets, so patches are not scored. Kept for reference only.


- A patch counts when it has at least `punishing.targets.minBlocks` recorded blocks.
- With `punishing.targets.requireOwnerOnline` on (the default), it also needs its owner, or a player the owner's claim trusts, to be online within `punishing.targets.playerRadius`.
- This is the Valheim rule (no offline raiding), tied to identity. Another player standing at someone's base does not make it a target.
- `Tb(x) = exp(−d² / 2σ²)` to the nearest qualifying patch, with σ = `punishing.targets.kernelRadius`. σ is at least the landing cell size, so tilted hits do not ring the base exactly.
- Offline bases still take natural hits from the physics.

### Players

`Tp` uses the same kernel around eligible players. A player is eligible when they are:

- online, in survival or adventure, and not flying;
- outside the respawn grace window (`punishing.targets.respawnGraceSeconds`);
- for player odds only, outdoors (no solid roof column above).

The kernel aims only at the target player's own column. Respawn points (bed or anchor) are never targets, which avoids spawn-kill loops.

**Viewer cadence.** `TyphonWorlds.tick` pushes viewers only every 16 server ticks (`TyphonWorlds.java:299`, about 0.8 s real). By landing, a position can be about 1.2 s old, which is 6–7 blocks for a sprinting player.

- Either push viewers every tick while a burst is pending,
- or set `punishing.targets.playerKernelRadius` to match the cadence.

Aim at the position at launch, with no lead.

### Protection

- Protected cells score 0, so the tilt is not wasted on them. Natural bombs still land there.
- `TyphonBlocks.canModifyBlock` checks only WorldGuard. A host protection adapter is needed: WorldGuard plus a generic fake `BlockBreakEvent` with no player, or hooks for specific claim plugins (GriefPrevention, Lands, Towny, HuskClaims).
- Fabric has no protection hook (`FabricWorld.open()` treats every loaded block as open). The docs must say so.
- Every damaging write goes through Typhon writes logged as `#typhon`, including `HostWorld.alter` collapse and ignite, so CoreProtect can roll it back.

### Threading and core interface

- Do not pull from the core. On Folia the core steps on the global thread, and chunk data belongs to the region that owns it.
- The host keeps the index, updated by events on the owning region thread and rebuilt from the PDC on `ChunkLoadEvent`.
- The host publishes a lock-free snapshot, like `FieldView`: a list of patches (centre, count, owner, online flag, protected flag).
- The core evaluates the kernel over the patches inside the reach ring, at a cost of O(patches) per candidate. There is no scan per burst.
- `WorldRuntime.viewers` gains: id, game mode, flying, under-roof, respawn grace.

## Deterministic randomness

- Lift `SiteSurvey.unit` (SplitMix64 finaliser with a stream index) into a shared `StateHash.unit`.
- Key: `(serverSalt, worldSeed, volcanoUid, burstSerial, bombSerial, tryIndex, stream)`.
- Stream ids: `BOMB_*`, `BOMB_ACCEPT`, `LAVA_BREAKOUT`, `LAHAR_SPLIT`, `FISSURE_SEGMENT`, `GROUND_NUCLEATE`, `PDC_SPLIT`.
- `serverSalt` is generated once and stored in config. `/seed` and volcano uids are often public, and without the salt players could predict natural landings, including the `x_0` fallback.
- Burst and bomb serials persist with the volcano store, so a restart does not repeat a bomb field.
- Replays match only with the same target snapshot. Tests run against a fixed snapshot.

## Shared helper

- `Tilt.pick(hashKey, naturalDraw, score, odds, maxTries)` returns the accepted candidate, or try 0.
- Every tilted choice point in the core uses it.

## Settings

Unless noted, each is a "Gameplay value" and is inert while `punishing.enabled` is off.

| Key | Kind, scope | Default | Meaning |
|---|---|---|---|
| `punishing.enabled` | toggle, WORLD | off | Master gate for the layer. |
| `punishing.disclose` | toggle, WORLD | on | Inspect tool shows that the layer is on, the odds, target scores and the reach ring. |
| `punishing.targets.players` | toggle, WORLD | on | Eligible players can be targets. |
| `punishing.targets.playerKernelRadius` | number, VOLCANO, blocks, 0.5–16 | 4 | σ of the player score, matched to the viewer cadence. |
| `punishing.targets.respawnGraceSeconds` | number, WORLD, s (real), 0–600 | 60 | Player not eligible after respawn. |
| `punishing.targets.legacyMaterials` | toggle, WORLD | on | Count block entities and BUILT palettes in inhabited chunks. |
| `punishing.bombs.playerOdds` | number, VOLCANO, 0–3 | 0.1 | kP, only for exposed, eligible players. |
| `punishing.pdc.playerOdds` | number, VOLCANO, 0–3 | 0.1 | Slight lean of collapse sector and lobe split toward exposed, eligible players. |
| `punishing.bombs.maxTries` | number, VOLCANO, 1–64 | 8 | Rejection tries before the natural fallback. |

Dropped from the earlier drafts:

- `exposure.lightWeight`: it has no physical basis and reads as "the volcano sees light".
- `exposure.referenceBlocks`, `homeWeight` and `memoryDays` (occupancy pressure): the owner-online rule is simpler. If they come back, they must be persisted and named.

## Tests

- k = 0 gives output bit-identical to the untilted launcher.
- The landing histogram outside targets matches natural within `1/(1+k·P_S)`.
- The gain on a target is ≤ 1+k.
- There are zero hits beyond physical reach.
- Replay from a fixed seed, salt and target snapshot is identical.
- The bomb count per burst does not change (`Placed()` accounting).
- The `settings.md` table test covers every new key.

## Numbers to verify before docs or defaults

- Williams et al. 2017 penetration energies for sheet and concrete (full text not reached).
- Williams et al. 2019 cushioning data for 0–20 cm.
- Valentine 1998 PDC pressure thresholds (secondary sources, garbled).
- Jenkins 2015 and 2017 (abstracts only).
- The Te Maari 2.3 km ballistic reach, and the "up to 180 m/s" camera value.
- Hot-clast ignition of wood as a function of size and contact time (hot-particle spotting literature).
- House CO2 cases at Furnas and Cava dei Selci.
- Volcanic lightning distances (Redoubt, Calbuco).

## Open questions for the owner

1. Answered: player-built blocks use the 1 m scale.
2. Answered: building damage is baseline physics, always on. `punishing.buildDamage` is removed.
3. Should disclosure in the inspect tool be on by default? It is honest, but it removes the "it just happened" feel.
4. Answered: players are the target; builds are not tilted toward.
5. Should the legacy-material fallback stay on, given that villages and ruins will count as targets ("settlements get hit")?
6. Should a tilt of the PDC collapse sector among oversteepened sectors be allowed (default 0), or should only the split at divides be tilted?
7. Should fissure segment tilt be offered at all, and with what default?
8. Answered: `hitMemoryDays` is removed with the build tilt.
9. What vertical scale applies to player cellars and pits (10 m or 40 m per block)? This affects CO2 pooling and hot-aquifer flashing.
10. Should the layer be allowed on Fabric, where there is no protection hook?
11. Should the interim Paper bomb path ship before the core launcher, knowing it is only range-capped and less believable?
12. Which claim plugins should the protection adapter and the owner/trust lookup support?
13. Is adding crust-strength noise to `LavaWorld`, with its spread taken from data, acceptable as physics, as the precondition for lava tilts?
14. Is it acceptable that offline bases still take natural hits, with no tilt while the owner is away?
