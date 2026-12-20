> This note may be out of date. The source comes first: read the code in `core/` and the design notes in `docs/ai/` before acting on anything here.

# Ore genesis

Status: written 2026-12-11 from a research run (scouts, three designs, two critiques). Magmatic sulfide and oxide ore are built (palette note, steps 8–12); the rest is design.

Owner decision of 2026-12-11 (block palette, decision 1), which wins over the text below:
- Magmatic ore is normal physics. Sulfide and oxide segregations are always written as ore blocks. Ordinary basalt never becomes ore.
- `reward.ores` does not gate physical ore. On, it adds a reward layer: it makes fertile ("rich") deep magma more likely.
- What is built is described in `docs/v1/block-palette.md` ("Magmatic ore", and step 12 under "As built").
Numbers marked "verify" come from memory or secondary sources. Check them against the primary paper before they become defaults.

## What v0.9.x did

- Ore was chosen by a dice roll for each block when a lava block was registered to cool (`VolcanoLavaFlow.registerLavaCoolData` → `getOre(distance)`).
- There were two tables:
  - a "plug" zone (the crater radius or the first 10–20 % of the longest flow);
  - a "regular" zone beyond it.
- It gave iron, copper, gold, diamond, emerald and ancient debris, scaled by `silicateLevel`.
  - Basalt: about 5 % of cooled blocks became ore in the regular zone, about 15 % in the plug zone.
  - Diamond: about 0.8 % of near-vent blocks.
- The ore texture matched the host rock (deepslate variants, gilded blackstone).
- Three rules limited farming. None of them was physics.
  - Lava that cooled after the vent stopped lost its ore (commit b596a19).
  - On every succession visit, the top ore block of a column became plain rock.
  - Very hot ground stripped ore.
- High-silica lava and bombs also gave quartz, amethyst and nether quartz ore as plain "rock".
- The geode generator was dead code.
- There was no config key for ore.
- The player docs promised only generic "new ores in volcanic rock" and a race against weathering. They never named an ore or mentioned diamonds.

None of this code carries over. What carries over:
- the danger zone pays;
- the yield depends on the magma;
- something is worth coming back for;
- ore textures match the host rock.

## Framing

- The owner's framing: the volcano is hard to survive, and in exchange it can leave valuable ore. The layer is the reward side of that harsh survival game, made as realistic as possible.
- It sat on the option list in `docs/ai/v0-parity.md` ("Gamification"), off by default. Since decision 1 only the reward layer (`reward.ores`, below) is optional; ore that physics makes is always written.
- Every rule reads simulated state. There is no `Random`, and no per-block probability.
  - A deterministic coordinate hash may break ties between blocks inside one cell. That is texture only, and the code must flag it.
- Supply is a mass budget: the metal the magma brings in, times how much of it is deposited.
  - Most volcanoes yield little. A barren pipe is a valid result.
- The only non-physical numbers are display and economy knobs, one per commodity (tonnes or carats per ore block). They are documented like `scale.sulfurDisplayThickness`.
  - As built for magmatic ore there is no knob yet: one ore block is a block of rock at a typical mined grade (`OreTable`, flagged).
- Danger and reward come from the same steep gradients of temperature and pressure, so no danger has to be added:
  - gold sits at the boiling level, under acid ground with H2S and the risk of steam blasts;
  - copper sits over hot intrusive rock;
  - diamonds come from the most violent small eruptions.
- The player can mine hot now, or wait for the heat field to cool the body. Meanwhile the system may overprint or remelt the ore.
- Nothing regenerates on a timer. Each deposit forms once, from one intrusion or one pipe.

## Diamonds

### Which magma: kimberlite, not komatiite

The owner suggested komatiite. That is close, but kimberlite is the right default carrier.

- Diamonds do not crystallise in any of these magmas.
  - They are xenocrysts, torn out of mantle peridotite and eclogite under old, cold cratons.
  - They come from deeper than the graphite–diamond line: about 4.4–4.9 GPa, about 140–150 km (Kennedy & Kennedy 1976, P[kbar] ≈ 19.4 + 0.025·T[°C], verify).
- **Kimberlite** is the main carrier.
  - It is a low-degree carbonated melt from about 150–250+ km.
  - Composition: about 25–35 wt% SiO2, 20–35 wt% MgO, several to more than 10 wt% CO2 (Mitchell 1986, verify).
  - It rises fast: about 4–20 m/s (Sparks et al. 2006, JVGR 155:18). Xenoliths reach the surface within days (Kelley & Wartho 2000, Science 289:609).
  - Olivine lamproite (Argyle) does the same, from metasomatised lithosphere.
- Clifford's rule: economic pipes sit on Archean cratons (Clifford 1966; Janse 1994; verify).
  - About 5,000 kimberlites are known. About 500 carry diamonds and about 50 were mined (Macquarie catalogue, verify).
- **Komatiite** has more than 18 wt% MgO.
  - It comes from high-degree (30–50 %) plume melting in a hot Archean–Paleoproterozoic mantle. Gorgona (about 89 Ma) is the young exception.
  - It is almost always barren of diamonds.
  - Its liquidus rises with MgO: about 1450–1550 °C at 18–25 % MgO, about 1600 °C at about 30 % (Arndt et al., verify).
  - The one solid diamond case is Dachine, French Guiana: a volcaniclastic komatiite of about 2.1–2.2 Ga in an island arc (Capdevila et al. 1999, Nature 399:456).
  - Those diamonds are tied to subducted sedimentary carbon at a slab–mantle interface at about 200–250 km (Smith et al. 2016, Lithos; Cartigny 2010, EPSL). They are not cratonic xenocrysts.
  - The Wawa diamonds in Ontario sit in lamprophyres, not komatiite.
- Komatiite's real reward is Ni–Cu–PGE sulfide at the base of lava channels (Kambalda). It is covered under magmatic sulfide below.

The model below covers only cratonic (kimberlite and lamproite type) diamonds. It does **not** reproduce Dachine.
- A Dachine-type case would need its own named source term (a subducting slab in the site's deep state). It is out of scope for now.
- Komatiite and a diamond window cannot coexist in one site. Komatiite needs very high mantle Tp and a thin lid. The window needs a thick, cold lid.

### Conditions

The world reaches only about 4.7 km down, so everything below it is a boundary condition of the site. The code never asks "is this kimberlite". The rock name is estimated afterwards.

1. **Diamond window.**
   - The lithosphere thickness and the surface heat flow give a geotherm. Cratons are about 200–250 km thick at about 40 mW/m² (Pollack & Chapman 1977, verify).
   - The window runs from where the geotherm crosses the Kennedy line down to the base of the lithosphere.
   - Hot, thin arc or hotspot lithosphere gives an empty window, so no diamonds, with no switch.
2. **Source.**
   - Source CO2 and H2O (metasomatism) are explicit site inputs.
   - Melt fraction comes from a carbonated-peridotite solidus (Dasgupta & Hirschmann 2006, Nature 440:659), not from the dry McKenzie & Bickle curve. Dry peridotite under a 200 km lid does not melt.
   - A low-degree, CO2-rich, low-SiO2 melt from inside or below the window is what kimberlite is.
3. **Entry grade.**
   - Entry grade = site mantle grade (ct/t) × the fraction of the source path that lies inside diamond-bearing lithologies.
   - This is a model assumption, not a law. Real grades differ by orders of magnitude between neighbouring pipes over one lithosphere. In the field, G10 garnet chemistry (Gurney) is the proxy.
   - Calibrate it against published grades.
   - It is computed once, analytically, when a dike leaves the deep source.
4. **Survival.**
   - grade_out = grade_in · exp(−∫k dt).
   - k is Arrhenius in T and rises with fO2, fluid fraction and H2O:CO2 (Fedortchouk 2019, Earth-Sci. Rev.; constants not yet extracted).
   - Decay runs only while the cell is above its solidus and holds melt or fluid. Frozen rock does not resorb diamonds.
   - There is **no** air-oxidation term. Crystals in lava are enclosed in melt, so only resorption applies.
   - No placement rule is needed:
     - slow ascent, a batch that pools and sits hot, and a hot komatiite lose grade;
     - a fast batch keeps it.

### The pipe

- A kimberlite site is a maar and diatreme, not a cone:
  - a crater with a low tuff ring (Igwisi Hills: less than 40 m high, days to weeks of eruption; Brown et al. 2012);
  - a carrot-shaped breccia diatreme with walls of about 80–85°;
  - a root zone of dikes and sills about 2 km below the surface (Hawthorne 1975; Sparks et al. 2006).
- In blocks:
  - diameter 100–500 m, so 10–50 blocks;
  - diatreme 1–2 km, so 25–50 underground blocks.
  - The whole pipe fits in the world.
- How diatremes form is debated.
  - Phreatomagmatic coring (Lorenz; Valentine & White) competes with CO2-driven excavation and fluidisation (Sparks et al. 2006; Walters et al.).
  - Class 1 (Kimberley-type) pipes are often explained without external water.
  - Let both fragmentation and water interaction act. Treat the emergence of pipe classes 1, 2 and 3 as a hypothesis.
  - Until diatreme growth exists, the pipe is the conduit column.
- Stalled sheets are valid ore.
  - Snap Lake is a thin hypabyssal kimberlite sheet: 22.8 Mt at 1.65 ct/t (Northern Miner, De Beers estimate, verify).
  - So stalled kimberlite dikes and sills keep their grade once they freeze. Root-zone dikes are ore sites too.
- Each batch has its own ascent history, so pipe phases differ in grade (Diavik).

### Grade and what the player finds

- Grades:
  - Diavik about 2.2–3 ct/t (SEC filing 99.2; GIA G&G Summer 2016);
  - Ekati about 0.43 ct/t (2012);
  - 0.5 ct/t or more counts as high grade (Nature Communications 2023, doi 10.1038/s41467-023-42888-x).
  - 1 ct = 0.2 g.
- One underground block (10 × 10 × 40 m) is about 10.4 kt of rock. At 1 ct/t it holds about 10⁴ ct, about 2 kg.
- So there is one knob, `ores.diamond.caratsPerBlock`, documented as an economy scale and not a probability.
- Worked example, using a cone and not a cylinder:
  - a pipe 300 m across, tapering to a point at about 1 km, holds about 2.4e7 m³, about 6e7 t;
  - at 0.5 ct/t that is about 3e7 ct;
  - 1e6 ct per block gives about 30 diamond ore; 2e5 ct per block gives about 150.
  - The yardstick is "worth tens of vanilla chunks". Vanilla strip mining gives about 6–8 diamonds per 1,000 blocks (secondary source).
- Blocks:
  - `diamond_ore` in stone hosts, `deepslate_diamond_ore` in deepslate, basalt or blackstone hosts;
  - best-grade blocks first: the fastest batch and the root dikes.
- Host stand-ins (owner pick):
  - "blue ground" (serpentinised kimberlite) at depth;
  - "yellow ground" (weathered) near the top.
- Timing: live. The column crosses the world in about 130 ticks at 10 m/s. The eruption is short, with almost no warning (Wilson & Head 2007, Nature). Then there is a crater to dig.
- Prospecting cue:
  - a fresh maar with no cone;
  - later, indicator minerals (pyrope, Cr-diopside, ilmenite) as brushable suspicious gravel downstream. The amount decays with distance from the pipe.

### Engine prerequisites

- An MgO axis.
  - `PhaseModel` clamps SiO2 to 45–77. It needs a liquidus, solidus and viscosity branch for MgO-rich, CO2-rich melts down to about 30 wt% SiO2.
  - Without it, a kimberlite behaves like basalt and its ascent speed and survival are meaningless.
  - Keep diamonds off until this branch exists.
- Dike ascent has no speed cap today. `dh` is limited per inner step, but the loop continues. Keep it that way.
- Cargo must be booked on `ConduitState` as magma freezes or erupts, before the conduit sheet is removed.
  - `MagmaCells.sheet()` clears CONDUIT once `sheetM` is 0, so the flag is gone by `EruptionEnded`.
- `AgedEruption` must store the conduit path or vent position. Otherwise a silent sprint has no pipe geometry to write.

## Ore families

### Magmatic sulfide (iron base, copper and gold top)

- **Real analogue:**
  - Kambalda (komatiite channels);
  - Voisey's Bay (the "Ovoid", where a conduit widens);
  - Norilsk (open-system sills).
- **Process:**
  - Melt S rises above the sulfur content at sulfide saturation (SCSS).
    - SCSS rises with FeO and T, and falls with P, SiO2 and H2O (Fortin et al. 2015, GCA; Smythe, Wood & Kiseeva 2017, Am. Mineral. 102:795).
  - Usual triggers: assimilating S-bearing or carbonaceous rock (Norilsk evaporites and coal; Voisey's Bay sulfidic gneiss), assimilating silica, or cooling.
  - The dense sulfide liquid (about 4000–4500 kg/m³, verify) pulls metals out of the melt.
    - Tenor follows C_sul = C_melt·D·(R+1)/(R+D) (Campbell & Naldrett 1979).
    - D is about 1000 for Cu and 10⁴–10⁶ for Pt, Pd and Au (Mungall & Brenan 2014, verify).
  - On cooling, MSS (Fe, Ni) freezes at the base. The Cu–PGE–Au liquid moves to the top, the margins and footwall veins.
- **Trigger:**
  - S in melt > SCSS(T, P, FeO, SiO2, H2O), checked where composition or T already changes: intrude, assimilation in `evolve`, settle.
  - The melt's Cu and Au are **debited** by C_sul × sulfide mass.
  - R is in kg/kg. It is capped at the silicate mass that actually passed.
  - Early saturation therefore makes a magma infertile for porphyry Cu–Au (Sillitoe 2010), as in nature.
- **Where:**
  - floor lows of bodies, widenings of conduits and sheets (flow speed u = Q/(w·L) below droplet settling speed), and the entry of a feeder into a chamber.
  - Settling uses the existing hindered-Stokes rule, compared with the convective speed and the mush permeability.
  - A disseminated fraction stays trapped in cumulates (Merensky, disseminated Norilsk ore). Not everything reaches the floor.
- **Time scale:**
  - saturation and settling take hours to days in basalt;
  - mafic sills freeze in decades, reservoir floors only on pre-aged sites.
- **Block:**
  - `iron_ore` at the base, with Ni folded into iron (no nickel block);
  - `copper_ore` and `gold_ore` at the top and margins;
  - raw blocks only where massive (see raw blocks below).
  - As built: the variant is the host's (stone or deepslate family), and a block wholly of sulfide is `raw_iron_block`.
- **Prospecting cue:** coal seams that a sill cut through; later, gossans over the lens.

Kambalda-type surface ore needs thermal erosion of the ground under lava in `LavaWorld`. That is deferred.

### Oxide cumulates (magnetite, chromite)

- **Real analogue:**
  - Bushveld magnetite layers (Upper Zone, about 2 m, V-rich, verify);
  - chromitite seams (UG2 about 1 m);
  - Stillwater.
- **Process:**
  - Magnetite saturates late, after about 60–70 % crystallisation of Fe-rich tholeiite. Removing FeO can also trigger sulfide saturation.
  - Chromitite needs the melt pushed into the chromite-only field, by mixing with a primitive batch or by a siliceous contaminant (Irvine 1975, 1977).
- **Trigger:** FeO, Cr and oxide saturation in `PhaseModel`, then the existing settle.
- **Where:** floors of large, long-lived, often replenished bodies.
- **Time scale:** 10³–10⁵ yr of chamber life. Pre-aged sites only.
- **Block:** `iron_ore` or deepslate variant. Chromite has no block, so it is ledger only.
  - Lodestone is geologically apt but gives netherite-tier value. Owner call.
- **Prospecting cue:** none at the surface. Found by deep exploration of old bodies.

Kiruna and El Laco magnetite–apatite has two contested models: an immiscible Fe-oxide melt, or flotation on bubbles (Knipping et al. 2015, Geology). It is left out or flagged.

### Porphyry copper

- **Real analogue:** Cu(-Au-Mo) shells at 0.5–1.5 % Cu around porphyry stocks fed from a parental chamber at 5–15 km (Sillitoe 2010, Econ. Geol. 105:3).
- **Process:**
  - Water-saturated, oxidised, Cl-bearing melt releases brine continuously from the cupola during "second boiling", mostly at intermediate crystallinity.
  - Cu precipitates as the fluid cools through about 450–350 °C.
    - Chalcopyrite solubility is about 1000 ppm at 400 °C and about 25 ppm at 350 °C (Hezarkhani, Williams-Jones & Gammons 1999, Min. Deposita 34:770).
    - That cooling comes mainly from boiling and mixing.
  - The shell sits at a stable front set by fluid advection and a permeability contrast (Weis, Driesner & Heinrich 2012, Science 338:1613).
- **Trigger:**
  - metal leaves with the fluid released in `Plumbing.kinetics` at the reservoir roof, using melt water = bulk H2O/(1−φ);
  - deposition uses the **fluid's own carried temperature and enthalpy**, not the conductive heat field read at an instant;
  - fluid/melt partition depends on Cl (Candela & Holland 1984; Zajacz et al. 2008);
  - the freeze event releases only the small residual fluid.
- **Where:**
  - on and in the cupola, stock and dike cells and the wall rock around them;
  - the deep parental chamber lies mostly below the world and is a boundary condition;
  - the shell position stays uncalibrated until S8 permeability exists.
- **Time scale:**
  - pulses of tens of kyr; systems 10⁵ yr to a few Myr (Chiaradia et al. 2013; Sillitoe 2010);
  - pre-aged sites or long sprints only.
  - A large system averages about 100 t Cu/yr, about one 54 t block (0.5 % Cu) every half year of simulated time, which is about 60 real hours.
- **Block:** `copper_ore` or deepslate variant; `raw_copper_block` in high-grade breccia.
- **Prospecting cue:**
  - alteration halos: green-grey propylitic outside, bleached phyllic and argillic, and a white advanced-argillic lithocap on top;
  - copper surfaces that green under acid dose (existing OXIDIZE).

### Epithermal gold

- **Real analogue:** low- and high-sulfidation Au–Ag: Lihir/Ladolam, McLaughlin, Coromandel.
- **Process:**
  - Au travels as a bisulfide complex and drops out when the fluid boils, at about 160–270 °C, about 50–700 m below the water table (Hedenquist, Arribas & Gonzalez-Urien 2000, Rev. Econ. Geol. 13).
  - Sudden decompression ("flashing") gives bonanza grade.
- **Trigger:**
  - Fluid from the porphyry path reaches a cell at or above `Groundwater.boilingPointC(x,y,z)` with saturation > 0.
  - The steam fraction f_v = c_p·(T − T_boil)/L gives the trapped share.
  - A bonanza step happens on a pressure drop: a breach, a quake, unroofing (S8 stress).
- **Where:** a flat band 1–18 underground blocks below the simulated water table, above or beside a degassing body, inside quartz veins.
- **Time scale:**
  - Lihir's deep fluid carries about 24 kg Au/yr (Simmons & Brown 2006, Science 314:288). That is an **upper bound**, because it assumes full deposition.
  - At Ladolam's bulk grade (a few g/t, verify) one block holds about 30 kg. So at best one block per 1–2 simulated years, about 120–240 real hours.
  - The trap fraction should be calibrated against bulk grade, not bonanza grade.
  - Pre-aged sites or sprints only.
- **Block:** `gold_ore` or deepslate variant; `raw_gold_block` in bonanza shoots. Silver is folded into gold.
- **Prospecting cue:** steaming ground, sulfur, cinnabar and sinter above it. Gold in sinter stays a ledger hint only.

### Cinnabar (mercury)

- **Real analogue:** hot-spring Hg in the steam-heated zone. Sulphur Bank, California is still depositing (USGS). At McLaughlin, Hg sits over Au.
- **Process:** Hg goes into the boiled vapour and deposits where the steam condenses, at roughly 100–200 °C (White 1981, verify).
- **Trigger:** an Hg tracer in boiled vapour, deposited at the condensation cell. This replaces today's cinnabar window rule in `Geothermal` with a mass ledger.
- **Where:** the top few blocks above the boiling level, under fumaroles and pool rims.
- **Time scale:** years to centuries. No Hg flux source found yet.
- **Block:** the vanilla `cinnabar` block (already a BlockKind). Aliasing `redstone_ore` to disseminated cinnabar is a texture choice and an owner call.
- **Prospecting cue:** it is itself the pathfinder for gold below.

### Sulfur and fumarole crusts

- **Real analogue:**
  - native sulfur;
  - realgar and orpiment at cooler rims;
  - specular hematite at hot vents (Vulcano, Etna; primary source still needed).
- **Process:**
  - Sulfur is already mass-conserved: reservoir S → SO2 → scrubbed S → blocks.
  - Hematite: FeCl3 + steam → Fe2O3 above about 400 °C.
- **Trigger:**
  - the existing `GasField` sulfur ledger;
  - hematite and realgar need an Fe-Cl species and an As group on the gas. Deferred.
- **Where:** fumarole fields, crater rim, pool rims.
- **Time scale:** days to years. Live.
- **Block:** existing sulfur kinds. Hematite and realgar stand-ins are an owner pick.
- **Prospecting cue:** the first visible sign of a degassing system.

These are environment, not reward. They stay on regardless of the option.

### Quartz veins and sinter

- **Real analogue:** quartz and chalcedony veins; siliceous sinter (opal-A).
- **Process:** quartz solubility rises steeply up to about 300–350 °C (Fournier & Rowe 1966; Fournier 1985). Silica drops where fluid cools or boils.
- **Trigger:** a silica ledger on the same fluid path. It also feeds the S8 `seal` field.
- **Where:**
  - veins around the Cu and Au cells, so ore sits inside veins;
  - sinter at hot springs.
- **Time scale:**
  - veins 10³–10⁵ yr;
  - sinter about 0.023 mm/day, about 8 mm/yr (Mountain et al. 2003), so about 1,200 yr per above-ground block.
- **Block:**
  - quartz blocks for veins;
  - a white non-carbonate block for sinter.
  - Not calcite: calcite is travertine, from CO2/Ca waters, a separate rule if ever added.
  - Not `nether_quartz_ore` in overworld stone.
- **Prospecting cue:** follow a vein in a tunnel.

### Amethyst geodes

- **Real analogue:** Paraná / Serra Geral basalt geodes. Los Catalanes (Uruguay) geodes filled at
  15–60 °C from meteoric groundwater (Arduin-Rode et al. 2025, full text read); Gilg et al. 2014
  give 40–90 °C in Brazil (not read, requested).
- **Process:**
  - Cavities in the upper third of thick flows are filled much later by silica from groundwater.
  - How the cavities formed is contested: ballooning (Hartmann), magmatic vapour (Proust & Fontaine 2007), or an aquifer model (Gilg; Duarte 2009).
  - Real geodes have a celadonite and agate rim, with calcite late and inside.
- **Trigger:**
  - flow thickness and H2O at freeze;
  - T below about 60 °C (Arduin-Rode et al. 2025);
  - groundwater throughput.
  - The fill takes millions of years (below), so the reward option skips it.
- **Where:** upper part of old, thick, water-saturated basalt flows.
- **Time scale:** millions of years. Celadonite in the geodes is 90–65 Ma old in basalts of about
  135 Ma, and 1 cm³ of quartz needs at least 163 L of water (Arduin-Rode et al. 2025).
  - No clock Typhon runs can fill one, not even a `gaia.siteAge` sprint.
  - So geodes are only a gameplay reward: the `reward.geodes` option (products P27d), off by default.
    Only where they sit follows the source: the upper part of thick basalt to andesite flows, once
    cooled below 60 °C.
- **Block:** the vanilla geode set. The calcite shell is a texture stand-in.
  - At 10 m per block a vanilla geode is a 100–200 m cavity. Flag it as display.
- **Prospecting cue:** exploring old, quiet volcanoes.

### Seafloor massive sulfide

- **Real analogue:**
  - black smokers (chimneys up to 30 cm/day; Tivey, WHOI);
  - the TAG mound (about 2.7 Mt over 5–10 kyr; Hannington et al.).
- **Process:** sulfide precipitates where hot vent fluid meets seawater.
- **Trigger:** this needs a submarine vent model.
  - Vanilla sea floors are about 300–330 m deep at 10 m per block, so vent fluid boils near 240 °C.
  - The honest emergent result is a shallow, Cu-poor, Au/Zn-rich, Kuroko-like system.
- **Where:** around submarine vents.
- **Time scale:** chimneys live; mounds about a block every few simulated years.
- **Block:** dark chimney blocks; iron, copper and gold ore inside.
- **Prospecting cue:** chimneys on the sea floor.

Deferred until submarine vents exist.

### Skarn and lapis

- **Real analogue:**
  - Fe, Cu and W skarns at carbonate contacts (Meinert et al. 2005, verify);
  - lazurite in marble with evaporite sulfate (Sar-e-Sang).
- **Process:** an intrusion's aureole reacts with carbonate rock (prograde about 400–650 °C, verify).
- **Trigger:** a carbonate class in `RockTable` (none exists) plus the sulfur ledger at a felsic contact.
- **Where:** only where the world has carbonate (calcite, dripstone) next to an intrusion.
- **Time scale:** 10⁴–10⁵+ yr.
- **Block:** `iron_ore`, `copper_ore`, `lapis_ore`.
- **Prospecting cue:** a calcite contact with a garnet-like rind.

Effectively absent in vanilla terrain. That is the honest result, and it should not be forced.

### Emerald

- **Real analogue:** schist-type emerald.
  - A highly evolved, peraluminous Be pegmatite intrudes Cr-rich ultramafic rock (thousands of ppm Cr), with a phlogopite blackwall, in mid-crustal orogenic settings (Giuliani et al. 2019, verify).
  - The Colombian shale-and-evaporite type has no vanilla host.
- **Trigger:** a Be tracer in a highly fractionated felsic fluid reaching an *ultramafic* cumulate with tracked Cr.
  - Gabbroic and dioritic arc cumulates do not qualify.
- **Time scale:** 10⁴–10⁵ yr.
- **Block:** `emerald_ore`.

Practically absent. Lowest priority, or drop it.

## Ores that should not come from volcanoes

- **Coal:** buried plant matter. Intrusions coke it.
  - Existing coal is an *input*: a sulfur and carbon source for sulfide saturation.
- **Redstone:** no mineral. Only as an optional texture alias for cinnabar (owner call).
- **Ancient debris:** no real analogue. Off even with the option on.
- **Nether quartz ore, nether gold ore, gilded blackstone in the overworld:** Nether host textures. A Nether volcano could be a separate, labelled game rule.
- **Diamond in basalt or lava:** no diamond window, and lava is the slowest-cooling host.
- **Emerald and quartz/amethyst as plain silicic lava "rock":** silica in a melt does not crystallise as amethyst or emerald. v0's rule is dropped from physics.
  - The quartz, amethyst and crying obsidian picks are back only as the `reward.rockPicks` option (products P27c), off by default. Netherrack is not.
- **Kiruna-type iron lava:** contested science. Leave it out or flag it.
- **Supergene blankets, gossans, laterites, placers:** real, but they need millions of years and erosion that v1 does not simulate (Sillitoe 2005).

## Time compression

- There is one physical clock and no per-ore multiplier.
  - 3.6 s per tick: one real hour is about 3 simulated days, one real day of play is about 72 simulated days.
  - One simulated year is about 120 real hours.
- **Live** (minutes to simulated years):
  - diamond pipes;
  - ore in thin sills and stalled dikes (a 10 m sheet freezes in about h²/κ ≈ 3 simulated years, about two weeks of play);
  - sulfur and cinnabar crusts;
  - sulfide segregation (deep and hard to reach).
- **Sprint or `gaia.siteAge`** (10³–10⁵ yr):
  - porphyry copper, epithermal gold, quartz veins;
  - oxide and sulfide floors, sinter terraces;
  - skarn, emerald.
  - Players meet Gaia volcanoes pre-aged, so `gaia.siteAge` directly sets how rewarding they are. That is a physical knob, not a drop rate.
- **Fossil systems** (Myr), geodes among them:
  - out of scope;
  - later option: at site creation, run an extinct predecessor through the same engine, then strip overburden by age × a denudation rate. Label it as a host-side history step.
- **Today's sprint is silent.**
  - Outgassing, gas transport and vent products are suppressed, and the hydrothermal and gas speeds are not raised.
  - But the freeze branch of `PlumbingWorld.evolve` (lines 395–406) already runs during the sprint. So ore should be **booked at events**:
    - freeze;
    - `handOver`;
    - conduit freeze or eruption;
    - reservoir outgassing.
  - Booking runs even when `silent` suppresses gas injection.
  - Groundwater is not sped up in the sprint, so a pre-aged site deposits against today's water table. This is a flagged approximation.
  - The S8 coarse sprint can later call the same hooks once at write-back.
- **Test before promising porphyry copper on Gaia sites:** count frozen m³ by body type at `siteAge` = 10⁴ yr. If large reservoirs do not freeze within that time, pre-aged sites carry mainly sill and dike ore.
- v0's "no ore after eruption" rule goes. Most hydrothermal ore really forms after the eruption, as the intrusion cools.
- v0's "delete ore on succession" rule goes. Weathering oxidises sulfide and concentrates gold and diamond. It does not delete them.
  - The race is now against the volcano: new intrusions remelt the ore, fluid pulses overprint it, steam blasts scatter it, lava buries it.

## New state and where it hooks into v1

### Magma and plumbing

- `Magma` and `MagmaCells.Section` gain:
  - FeO, MgO, Cl and fO2;
  - real tracers for Cu, Au (with PGE), Ni, Cr and Hg, optionally Be;
  - `cargoCtPerT` on deep-source batches.
- They are carried by the three existing paths:
  - `intrude` mixes them;
  - assimilation adds the wall rock's content;
  - `settle` partitions them: Ni, Cr and PGE to the cumulate; Cu, Au, Hg and Be stay in the pool.
- A single "incompatible index" float is not enough: sulfide removal has to debit the metals.
- The deep supply (`SiteSurvey.supplyMagma`, the plumbing JSON) gains metal contents.
  - Sourced defaults: arc basalt about 50–100 ppm Cu and a few ppb Au (verify).
- Fix second boiling.
  - `Magma.exsolved` should use melt H2O = bulk/(1−φ).
  - This also corrects reservoir overpressure, so it is worth doing on its own.
- `PhaseModel` needs:
  - SCSS (Smythe 2017 or Fortin 2015);
  - magnetite and chromite saturation;
  - an ultramafic and carbonated branch below 45 wt% SiO2;
  - komatiite T from an MgO-dependent liquidus.
- The sulfide phase needs its own state.
  - Pool mean-mixing would erase a per-cell sulfide field.
  - Hold the settled sulfide as a separate floor mass on `Reservoir`, or take sulfide-bearing floor cells out of the mix the way CUMULATE cells leave it.
  - It carries its own metals, cumulative R (kg/kg) and temperature (from the host enthalpy).
- Reservoir and Conduit JSON gain `throughM3`.

### Rock table

- `RockTable` gains a sulfur wt% column and a carbon (reductant) flag.
- **Farm risk:** a player who places a few coal or sulfur blocks next to a sill could saturate a whole intrusion, because one block stands for about 10 kt of rock.
- So take S and C only from natural or worldgen rock, or from a per-column geologic default, not from the block id alone.

### Site deep state

- Lithosphere thickness, surface heat flow, mantle diamond grade, source depth and source CO2/H2O.
- These are a WORLD setting (for example `deep.province` = modern / craton / archean, with sourced defaults) plus a per-site override.
- As built (2026-12-11): `deep.province` exists as a tectonic setting (arc, rift, hotspot, craton, ocean), inferred from the world's terrain by default and overridable per world and per volcano. It sets the melting degree, source fO2 and Cl. See `docs/v1/block-palette.md`, step 9. Lithosphere thickness and diamond grade are not in it yet.
- A seed noise field would be a world-generation draw, not physics. If used, label it like `SiteSurvey.supplyMagma`.

### Ore ledger

- A new sparse persisted layer, `ore.cells`, on the heat-cell index.
  - As built it is kept inside the `magma.cells` sections (`plumbing/OreCell`), not as its own layer.
- Per cell:
  - kg of Fe, Cu, Au, Hg and SiO2, and ct of diamond;
  - a zoning byte (base or top);
  - a state: PENDING or WRITTEN, plus a mark that Typhon wrote the ore.
  - As built for magmatic ore: the sulfide and oxide masses (Fe, Ni, Cr, Cu, Au, Pt + Pd, S) and, per mineral, blocks planned and written. Zoning is by the cells' order, not a byte.
- It is never pruned while it holds anything. It survives `MagmaCells.beforeSave` and block writing.
- It is filled at events in this baseline. The baseline adds no work per Hydrothermal pass, following the perf rule.
  - Per-pass accumulators in `Hydrothermal` (boiled mass, condensed steam, integrated over the patch's real dt) come with S8.

### Fluid path

- Metal released in `Plumbing.kinetics` at the roof travels a path that carries the fluid's enthalpy and deposits on its own temperature, with boiling and mixing.
- Until it is rebuilt on S8 it walks straight up the column, so shells are columns, not focused veins.
- S8 is built. The rebuild comes after the products stage (owner, 2026-12-12, question 8). It uses:
  - the `seal` of the water cells (`water.columns`) is the deposited-mass ledger;
  - `stress.cells` failure planes give vein sites and orientation.
  - Build on S8. Do not build a parallel model.

### Writing ore blocks

- `BlockKind.ORE` is read-only: there is no way yet to place ore.
- So add ore `Alteration` ops (ORE_CU, ORE_AU, ORE_FE, ORE_DIAMOND, ORE_HG) with host-matched ids in `AlterationTable`:
  - stone → `X_ore`;
  - deepslate, basalt or blackstone → `deepslate_X_ore`.
- Write them with `MODE_ALTER` after a `convertible(x, y, z)` check.
- As built: ore is a palette kind per mineral and host (`express/OreTable`), not an alteration op.
  - Dark host: deepslate, tuff, basalt, smooth basalt, blackstone, hornfels and the dark rock Typhon writes. Light host: stone, granite, diorite, andesite and the light rock.
  - Magmatic ore in a frozen body is written by block expression, in the host the body froze to. Wall-rock ore (fluid deposits) is not built.
- Natural vanilla ore melts with its rock, like any other ground (owner, 2026-12-11).
  - Melted ore is not booked and does not come back out later. Ore is not conserved through magma: coal, for one, burns (owner correction, 2026-12-11).
- Raw blocks follow the vanilla drop yield, not a flat 9:
  - a raw iron or raw gold block = 9 ores;
  - a raw copper block ≈ 2.6 copper ores (2–5 drops each);
  - include the Fortune expectation.
- Ranking inside a cell:
  - fill blocks by local grade and distance to the deposition front first;
  - break ties with the flagged hash, as `BlockExpression.grow` does.
- Refusals for budget or unloaded chunks stay PENDING and are retried. Only a receipt saying "not host rock" books the remainder as dispersed.
- Remelting:
  - generated ore is read back as ORE (as built: as its own ore kind, with ORE's rock row) and melts like natural ore;
  - when a cell remelts, the generated ore in it is lost like natural ore: its ledger entry is closed and nothing goes back to the magma;
  - only ledger mass that was never written as blocks stays with the body.
- Ejecta provenance (live samples of ore at depth in the bomb field) waits until bomb ejection reads cells. It must debit the source ledger.

### Option and knobs

- One WORLD option, `reward.ores`, default off. Built (step 12).
- It does **not** gate ore blocks (decision 1). It is a reward layer on the deep source:
  - on, every source melts at least to sulfide exhaustion (F_exh, 0.25) and at least at FMQ +1.5 (`MantleMelting.supply(..., fertile)`);
  - so all of the source's Cu, Au and Pt + Pd enter the melt, and sulfate keeps the S from saturating in the hot zone;
  - the magma that reaches the crust is fertile, and more ore forms. Physics still decides where and how much.
- Indicator loot and a prospecting tool, if they come, are reward too and may hang on the same option.
- Ledgers, tracers and ore blocks run regardless.
- Knobs:
  - `ores.<x>.tonnesPerBlock` and `ores.diamond.caratsPerBlock`, named as display and economy scales;
  - an optional real cutoff grade decides only whether a cell shows anything;
  - an optional per-volcano cap is an admin economy setting, flagged as not physics.
- The inspect tool's ore layer needs a permission, so it is not a survival x-ray.
- An optional survival prospecting item (TerraFirmaCraft-style) reports a grade band.
  - Its error is one-sided: it may miss ore, never invent it. The error comes from distance and grade.

## Open questions for the owner

1. Is kimberlite (with lamproite) acceptable as the diamond carrier, with komatiite giving Ni–Cu sulfide and Dachine-type komatiite diamonds out of scope?
2. Craton state: a WORLD `deep.province` setting with no craton by default (so no diamonds unless chosen), a labelled seed field, or per-site only? Can manual volcanoes be cratonic?
3. Reward size: should the knobs aim at "a deposit is worth tens of vanilla chunks", or at v0's rough sizes (about 5 % ore in fresh basalt)?
4. Is `redstone_ore` as disseminated cinnabar acceptable, or does redstone stay out?
5. Lodestone for magnetite: allowed, given its netherite-tier value?
6. Which blocks stand for blue and yellow ground, sinter, argillic alteration and hematite crust on Paper without the mod?
7. Should v0's quartz, amethyst and nether quartz in silicic lava and bombs become plain rock? (This note says yes.)
8. Build order: metal tracers and the second-boiling fix now, or wait for S8 before any vein and boiling deposition?
   - Decided (owner, 2026-12-12): hydrothermal ore (porphyry and epithermal) comes after the products stage.
   - It is built on S8: the seal's deposited-mass ledger (`water.columns`) and the failure planes in `stress.cells` ("Fluid path" above).
9. Gaia ore depends on what freezes within `siteAge`. Run the frozen-volume sprint test before promising porphyry copper there?
10. Is a survival prospecting item wanted, and indicator gravel with the brush as panning?
11. Should emerald, lapis and skarn stay on the list, knowing they will be practically absent in vanilla terrain?
12. Placers and gossans later, with a weathering engine (`speed.weathering` is registered but unused), or never?
