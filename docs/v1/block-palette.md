> This note may be out of date. The source comes first: read the code before acting on anything here.

# Block palette and magmatic ore

Status: steps 1 to 13 are built (see "As built"); the rest is design. Written 2026-12-11 for owner review, revised the same day after a geology and a feasibility review.
Numbers marked "verify" come from memory or secondary sources. Check them against the primary paper before they become defaults.

Two owner requests of 2026-12-11 are covered here:

1. Magma brings iron and other metals up with it. Where they cluster, ore forms. Place it, and pick the host variant (stone, deepslate, ...) on its own.
2. Blocks were often picked only to match a colour. Make them geologically sensible. Where vanilla has no honest match, vanilla shows a substitute and the mod shows its own block.

Related notes:
- `docs/ai/ore-genesis.md`: the ore families, the `ore.cells` ledger and the `reward.ores` option.
- `docs/ai/subsurface-design.md`: plumbing, heat field, block expression.

## What the audit found

Paths below are short forms:
- core: `core/src/main/java/me/alex4386/typhon/core/`;
- Paper: `server-bukkit/src/main/java/me/alex4386/plugin/typhon/`;
- Fabric: `fabric/src/main/java/me/alex4386/typhon/fabric/`.

Line numbers are from 2026-12-11 and will shift.

### Picks made by colour

| Product | Placed as | Where | Problem |
|---|---|---|---|
| Rhyolite lava | `granite` | `TyphonHost:40`, `FabricWorld:43` | Granite is plutonic. Same block as GRANITE, so it reads back as RHYOLITE. |
| Scoria | `blackstone` | `TyphonHost:41`, `FabricWorld:44` | Colour only. Core never places SCORIA anyway. |
| Ash | `tuff` | `TyphonHost:42`, `FabricWorld:45` | One kind for loose ash and for hardened tuff. Core uses it for hyaloclastite (`LavaRheology:60`). |
| Gabbro | `smooth_basalt` | `TyphonHost:45`, `FabricWorld:48` | Fine, even texture for a coarse rock. |
| Hornfels (CONTACT) | `deepslate` | `AlterationTable:66` | Colour. Reads back as DENSE_ROCK, so the rock takes the lower-crust silica. |
| Baked soil, gravel, cobble | `stone` | `AlterationTable:82,88` | No geological basis. |
| Geyser plug without heat | BASALT | `Geothermal:624` | Ignores local silica. |
| Frozen sheet of unknown silica | DIORITE (58 wt%) | `BlockExpression:956` | Magic default. |
| Every flow block | `basalt`, axis Y | `HostWorld.place` | Columns only form in thick, ponded flows. Step 15 gives the axis. |

The v0 palette on Paper is worse (`volcano/VolcanoComposition.java`):
- `getExtrusiveRock` gives deepslate and blackstone below 41 % SiO2, stone, cobblestone, crying obsidian and quartz block for dacite, amethyst and quartz above 77 %.
- `getBombRock` gives cobbled deepslate, netherrack, nether quartz ore, tuff and amethyst.
- The `Router` (`TyphonWorlds:170-180`) throws away the core's BASALT, ANDESITE and RHYOLITE and puts `getExtrusiveRock` in their place.
- `VolcanoSuccession.removeOre` (`:346-357`) turns every ore, vanilla ones included, into random silica rock.
- `VolcanoSuccession.erodeBlock` turns dark rock into cobbled deepslate and light rock into cobblestone.
- `VolcanoMetamorphism:284` turns burnt trunks into `coal_block`.

### Read-back collisions

Each host builds its read map from its placement map, first entry wins (`FabricWorld:85-90`, `TyphonHost:141`).
- Natural granite reads as RHYOLITE. Harmless for silica.
- Natural tuff reads as ASH: loose-ash density and porosity for solid rock.
- Natural blackstone reads as SCORIA, smooth basalt as GABBRO. In vanilla, smooth basalt is the amethyst-geode shell, not gabbro.
- Deepslate made by CONTACT reads as DENSE_ROCK.

### Choices that hold up

- `basalt`, `andesite`, `diorite`, `granite` (as plutonic rock), `obsidian`, `magma_block` for crust.
- `tuff` for pyroclastic-flow deposits and caldera fill.
- The 26.x `sulfur`, `potent_sulfur`, `sulfur_spike` and `cinnabar` blocks.

### What is missing

- No ore is ever placed. `BlockKind.ORE` is read only, with no metal and no host variant.
- Magma has no Fe, Mg or metal content (`physics/Magma.java`: SiO2, T, H2O, CO2, S, crystals).
- No product kinds for dacite, granodiorite, medium-grained rock, pumice, loose ash, pillow lava, glass on dry land, hornfels, quartzite, sinter, travertine, acid clay or residual silica.

## The palette

### Where it lives

- `BlockKind` stays the vocabulary of the simulation. New kinds go where they read best; ordinals are not persisted (`CrustColumn` saves names).
- A new table in core, `platform/Palette`, holds one **entry** per placeable product:
  - the kind;
  - a silica class (mafic, intermediate, felsic) for kinds whose composition varies: ASH, HYALOCLASTITE, OBSIDIAN;
  - the vanilla id;
  - the mod id, or none where vanilla is honest.
- An entry is a **stand-in** where its kind is not the natural meaning of its vanilla id.
- Every stand-in entry has a mod block. So native Fabric never places a stand-in.
- Both hosts build their placement and read maps from this table. The id literals leave `TyphonHost` and `FabricWorld`.
- Every new kind needs an explicit `RockTable` row with sources. The static switch has no default, so a missing row gives density, conductivity and permeability 0. A test checks that every non-void kind has density > 0.

### Read-back rule

- Where Typhon placed a stand-in, the `palette.cells` store (see "Mod blocks") gives the exact entry. The store is **always** kept on Paper, and on Fabric in vanilla-compatibility mode.
- Native Fabric places mod blocks, which read back as their own kind. No store is needed there.
- Read-back by id is the fallback: for natural blocks, and for a store entry that is missing or stale. Each id reads as one kind, its natural meaning (`granite` is GRANITE, `tuff` is TUFF, `smooth_basalt` is BASALT).
- Stand-ins are still chosen to fall back mildly where possible. Where the fallback is wrong, the table says so.
- Two ids not named above, as built: `blackstone` reads as BASALT (the nether's dark lava rock), not SCORIA. The three ash colours of concrete powder read as ASH: no world generates concrete powder, so its meaning is ours to set.
  - Products G3: white concrete powder, pumice's stand-in, reads as ASH too, and `gravel` as GRAVEL.

### Products and blocks

"Own" means the Fabric mod registers a block. "Stand-in" means the vanilla block is not an honest match.

#### Lava rock

| Kind | Product | Vanilla | Mod | Notes |
|---|---|---|---|---|
| BASALT | basalt, < 52 wt% SiO2 | `basalt` | — | The axis is the normal of the block's nearest cooling surface (step 15). |
| PILLOW (new) | coherent lava quenched under water | `basalt` | `typhon:pillow_basalt` | BASALT row. The code already keeps it (`LavaRheology` javadoc); the palette now lists it. |
| ANDESITE | andesite, 52–63 | `andesite` | — | Basaltic andesite (52–57) is folded in. |
| DACITE (new) | dacite, 63 to the TAS line | `andesite`, stand-in | `typhon:dacite` | Fallback reads as ANDESITE. |
| RHYOLITE | rhyolite, above the TAS line | `granite`, stand-in | `typhon:rhyolite` | Fallback reads as GRANITE, same silica class. |
| OBSIDIAN | glass, by silica class | `obsidian` | — | On dry land by cooling rate (below). |
| SCORIA | vesicular mafic clasts; clinker on a'a and flow tops; welded spatter | `blackstone`, stand-in | `typhon:scoria` | Products stage (vesicularity, thickness). Spatter is folded in. |
| RED_SCORIA (new) | oxidised scoria | `blackstone`, stand-in | `typhon:red_scoria` | Not `netherrack`: it burns forever. |
| PUMICE (new) | frothy silicic glass, loose | `white_concrete_powder`, stand-in | `typhon:pumice` | Loose tephra, bulk 400–1000 kg/m³ (verify). Never `calcite` (see below). As built: the row is 700 kg/m³, the middle of that range; its porosity, about 0.70, follows from rhyolitic glass. Fallback reads as ASH. Stays powder in water as ash does. |

TAS limits follow Le Bas et al. 1986 (J. Petrol. 27:745):
- The dacite–rhyolite line runs from (77, 0) to (69, 8) in SiO2 against Na2O + K2O.
- Core does not track alkalis. Estimate them from silica with a sourced calc-alkaline trend (source to find), or take a site input. Typical dacite has 6–7 wt% alkalis, which puts the line near 70–71 wt% (verify).
  - As built: alkalis follow the basalt–rhyolite glass series of Vetere et al. 2015 (compositions in Iezzi et al. 2018, arXiv:1802.10520, Table 1), interpolated. The line falls at 69.4 wt%, between the series' dacite (67.9) and rhyolite (74.0).
- The check is on a volatile-free basis.
- The same line names the coarse rocks (GRANODIORITE against GRANITE), after Middlemost 1994 (verify).

Calcite is never a stand-in for a volcanic product. It reads as carbonate: the protolith of MARBLE and SKARN and a CO2 source. Pumice placed as calcite would become marble at a later contact.

#### Pyroclastic and water-quenched rock

| Kind | Product | Vanilla | Mod | Notes |
|---|---|---|---|---|
| ASH | loose fresh ash, falls | `black_`, `gray_` or `light_gray_concrete_powder` by silica class | `typhon:ash` (layered, falls) | One kind; silica from the deposit. Basaltic ash is black, rhyolitic light grey. Here the colour does follow the composition. Not a stand-in, as these ids read as ASH; the mod block still differs (layers). |
| TUFF (new) | welded or pre-aged ash, ignimbrite | `tuff` | — | Natural tuff reads as TUFF. |
| HYALOCLASTITE (new) | shattered glass quenched in water, any silica | `tuff`, stand-in | `typhon:hyaloclastite` | Takes over `LavaRheology:60`. Silica class per entry. Perlite is folded in. |
| — | lapilli | by clast type | — | Pumice lapilli are PUMICE, scoria lapilli SCORIA, lithic lapilli `gravel` (GRAVEL). As built: `Palette.lapilli`; a juvenile clast is PUMICE where it floats (melt density × (1 − porosity) below water's) and SCORIA where it sinks. A floating basaltic clast (reticulite) is written as pumice too. |
| DEBRIS (new) | the matrix of a debris avalanche; the rubble of a lava tube roof that fell in | `gravel`, stand-in | `typhon:debris` | Products decision 18. Hummocks keep the kinds of the flank they came from. A fallen tube roof's rock becomes DEBRIS in the layers and fills its void (products P18e). Fallback reads as GRAVEL. |
| CHARRED_WOOD (new, reserved) | wood charred where it stood by a pyroclastic flow | `coal_block`, stand-in | `typhon:charred_log` | Owner decision 10. Placed by the products stage; Paper's burnt trunks use its block now. Fallback reads as VEGETATION: it burns. |

Ash to tuff:
- Burial lithification (compaction, zeolites) takes 10³ to 10⁶ years. Within game time, ash falls and cold deposits stay ASH.
- TUFF forms where a pyroclastic flow is emplaced above the welding temperature, the glass transition under load, about 600–750 °C (verify, Quane and Russell 2005). Or it comes from pre-aged deposits.

Concrete powder and read-back:
- Core writes without block updates. The powder hangs until a neighbour changes, then falls as an entity and lands where core did not write. The store entry goes stale and is dropped (lazy check).
- In water it would become concrete. Owner decision 7 blocks that hardening, so concrete is not mapped to TUFF.

#### Intrusive rock

Grain size gives three classes. Each silica range has a kind in each class.

| Silica | Fine | Medium | Coarse |
|---|---|---|---|
| mafic, < 52 | BASALT | DOLERITE (new) | GABBRO |
| intermediate, 52–63 | ANDESITE | MICRODIORITE (new) | DIORITE |
| 63 to the TAS line | DACITE | MICRODIORITE | GRANODIORITE (new) |
| above the TAS line | RHYOLITE | MICROGRANITE (new) | GRANITE |

| Kind | Vanilla | Mod | Notes |
|---|---|---|---|
| DOLERITE | `smooth_basalt`, stand-in | `typhon:dolerite` | Fallback reads as BASALT, same class. |
| GABBRO | `smooth_basalt`, stand-in | `typhon:gabbro` | Same. |
| MICRODIORITE | `andesite`, stand-in | `typhon:microdiorite` | Fallback reads as ANDESITE. Covers microgranodiorite. |
| DIORITE | `diorite` | — | Vanilla diorite is too white, but fair. |
| GRANODIORITE | `diorite`, stand-in | `typhon:granodiorite` | The common arc pluton and the porphyry-copper host. Fallback reads as DIORITE (flag). |
| MICROGRANITE | `granite`, stand-in | `typhon:microgranite` | Fallback reads as GRANITE. |
| GRANITE | `granite` | — | |
| PERIDOTITE (reserved) | to choose with the MgO stage | `typhon:peridotite` | About 40–45 wt% SiO2, about 3300 kg/m³ (verify). `smooth_basalt` fails the class rule. |
| MOLTEN_CRUST | `magma_block` | — | Unchanged. |

- Porphyry (phenocrysts in a fine or medium groundmass) is a texture, not a grain class. It is written as the kind of its groundmass. Flag.
- `PhaseModel.plutonic` keeps its three classes. Its `volcanic` field is the heat-field law (`MagmaCells.law`), and those laws stay as they are. The block a frozen cell is written as comes from a separate naming function of silica and grain class. So the new kinds do not change the heat laws.

#### Contact and hydrothermal rock

| Kind | Product | Vanilla | Mod | Notes |
|---|---|---|---|---|
| HORNFELS (new) | baked fine-grained rock | `deepslate`, stand-in | `typhon:hornfels` | NaN silica: reads as the world's crust silica, like ROCK and ORE. Fallback reads as DENSE_ROCK (owner decision 9). |
| QUARTZITE (new) | sandstone in the inner aureole | `sandstone` stays | `typhon:quartzite` | Not `quartz_block`, which is kept for veins. |
| MARBLE (reserved) | baked limestone or calcite | `calcite` | — | |
| SKARN (reserved) | garnet–pyroxene rock at a carbonate contact | `green_terracotta`, stand-in | `typhon:skarn` | Fallback reads as SEDIMENT (flag). |
| SINTER (reserved) | opal silica at boiling chloride springs | `smooth_quartz`, stand-in | `typhon:sinter` | Not calcite: calcite is carbonate (ore-genesis.md). |
| TRAVERTINE (reserved) | CaCO3 at CO2-rich springs | `dripstone_block` | — | |
| ARGILLIC | kaolinite and alunite clay from acid gas | `clay` where unstained; white, yellow, orange, red `terracotta` where iron-stained or hardened | `typhon:argillic` | One kind. The block follows the iron stain, not appearance. As built (S8 step 5): one stand-in, `white_terracotta`; the stained and `clay` variants wait for an iron-stain input. |
| RESIDUAL_SILICA (reserved) | vuggy silica, core of a high-sulfidation lithocap | stand-in chosen with the acid-gas stage; not `smooth_quartz`, `quartz_block` or `calcite` | `typhon:residual_silica` | Next to ARGILLIC. |
| — | mud pot | `mud` | — | |
| SULFUR, POTENT_SULFUR, SULFUR_SPIKE, CINNABAR | as now | 26.x blocks | — | Unchanged. |

"Reserved" means the kind and its row are added with the stage that produces it, not in the first palette step.

### Rules that pick the entry

#### Lava that freezes (`lava/LavaRheology`, called from `LavaField`)

- Silica gives BASALT, ANDESITE, DACITE or RHYOLITE by the TAS limits above.
- Glass:
  - Glass forms where the cooling rate through the glass transition is above the critical cooling rate Rc of the melt, and the melt is degassed.
  - Rc falls steeply with silica and rises with water. Take Rc(SiO2, H2O) from Vetere et al. 2015, Earth-Science Reviews 150:25–44.
  - As built: Rc is their 9000, 8020, 3020, 620 and 7 °C/h at 48.0, 53.0, 58.0, 62.7 and 67.9 wt%, interpolated in log Rc. Their rhyolite (74.0) gave only a bound, below 1 °C/h; above 67.9 the last slope goes on, 0.04 °C/h at 74 (flag). The glasses held under 0.04 wt% water; the water term is not in yet (no source to hand).
  - The rate is per block, across its whole thickness. Compute it from the block's depth to the nearest cooling surface (conductive t ≈ d²/κ), or store it when the cell crosses Tg.
  - Today `LavaField.cool` zeroes `cell.cooling` each step and returns once a cell is frozen through (`LavaField:666-672`). At the freeze the rate is 0 or stale, and there is one rate per column. So this needs new state.
  - As built: no new state. The rate comes from the depth, in closed form (`LavaRheology.blockCoolingRateKPerS`):
    - each face of the flow cools it as a half-space. A point at distance d passes Tg at t = d²/(4κη²), erf η = (Tg − Ts)/(T0 − Ts);
    - the rate compared with Rc is the mean from the liquidus to Tg, (T0 − Tg)/t, as Rc was measured at one constant rate from above the liquidus;
    - T0 is the liquidus. The top face is at the air or water temperature, the base at the mean of the lava's and the ground's (contact of two half-spaces, equal properties taken, flag);
    - a block must pass at its slowest point. A floor block, mostly the ground under a thin flow, is never glass;
    - Tg is where the core's melt viscosity reaches 1e12 Pa·s: about 670 °C for basalt, 735 °C for degassed rhyolite.
  - Result: dry rhyolite is glass within about 4.5 m of a face. At the default 10 m a block no rhyolite block passes, so obsidian on dry land shows only at finer scales. Basalt glass stays under a centimetre, so no basalt block is glass at any scale the settings allow above 1 cm a block.
  - Basalt glass rinds are millimetres to centimetres thick. Basalt glass never fills a block on dry land.
- A rhyolite flow, from the top down (Fink and Manley 1987, Big Obsidian Flow):
  - a finely vesicular pumice carapace, once vesicularity exists (products stage). Until then the carapace is RHYOLITE;
    - As built: there is no carapace rule. Its thickness comes from vesiculation, which does not exist yet, and pumice is glass too. Until then the top is glass where the rate test passes.
  - obsidian below it, where the rate test passes;
  - a crystalline core, RHYOLITE.
- Under water:
  - Fragmentation (`quenchFragmentationDepthM`) applies at every silica. The shattered share gives HYALOCLASTITE of the lava's silica class.
  - The coherent part: mafic gives PILLOW; silicic gives OBSIDIAN where the rate test passes, otherwise the lava kind.
    - As built: intermediate lava takes the rate test as silicic lava does.
  - Today `LavaRheology.rock` returns OBSIDIAN for silica ≥ 63 before the fragmentation check. That goes.
- Thin flows and flow tops get SCORIA-like clinker once vesicularity or thickness exists. Axis-Y columns only in thick flow cores.
  - As built (step 15): every frozen lava block gets the axis of its nearest cooling surface, see "Column axis". Thin flows come out upright anyway, since their top and base are always nearest. Whether a thin flow should show a columnar block at all is left to the clinker rule above.

#### Column axis (`LavaField.axis`, step 15)

- Columnar joints grow inward from the surfaces a body cools through, at right angles to them (Spry 1962; DeGraff and Aydin 1987, verify). `HostWorld.place` takes an axis per block (`AXIS_Y`, `AXIS_X`, `AXIS_Z`; null is all Y). Hosts set it where the block has one (basalt, logs) and ignore it elsewhere.
- Frozen lava passes the normal of its nearest cooling surface. The surfaces are the ones the glass rule uses, top and base, plus the sides:
  - a side is the first column along x or z that holds none of the lava at the block's height: air or water, or a wall of ground;
  - lava of a field, frozen rock that waits to be written, and lava rock that `lava.ground` still lists are the body, not a side;
  - a side only counts where it is nearer than the top and the base, and where the columns between are cached. A side that is not known leaves the block upright.
- So the middle of a thick pond stands upright, and its blocks beside the walls lie flat, across the wall.
- `lava.ground` entries now keep `baseY`, the floor the listed lava rock stands on (version 3), so a wall with a thin coat of lava on it is still a wall.
- Flags:
  - ties go to Y, then to X before Z. In a corner the columns fan out, which a block cannot show;
  - warm lava rock of an older flow beside the block counts as the body. It drops out of `lava.ground` once it is cold (`coldRockK`), and is a wall from then on;
  - pillow basalt takes the axis too: radial pillow joints are also normal to the cooling surface, but at a scale below a block.
- Intrusions, as built (products G1): a frozen dike or sill passes the normal of its walls.
  - `BlockExpression.sheetAxis`: a dike's walls hold its strike and its rise from base to tip; a
    sill's walls are horizontal. The axis is kept per block with the sheet's silica and grain
    (`MagmaCells.Section.sheetAxis`, saved in `magma.cells` version 6).
  - A conduit cools inward from a cylinder, so its columns are radial: it stays upright (flag), as
    cavity flows do.
  - Only blocks with an axis show it. A fine mafic dike is `basalt` and does; `smooth_basalt` and the
    mod's dolerite and gabbro have none.

#### Intrusions and sheets (`field/PhaseModel`, `express/BlockExpression`)

- The grain class decides fine, medium or coarse, not a fixed body type.
- The class comes from the cooling time of the body, estimated from its half-thickness L as L²/κ (`Reservoir` or `Sheet` geometry). Pre-aged and instantly frozen bodies need this, as they have no history.
- The class limits on cooling time are calibrated on known bodies: the Makaopuhi lava lake (Cashman and Marsh 1988), the Palisades sill, and a gabbro of about 100 m (all verify).
  - As built (`field/IgneousRock`): the class is G·L²/κ against the IUGS names, with G = 1e-12 m/s (the Makaopuhi value, the upper end) and κ = 1e-6 m²/s. Fine below a half-thickness of about 32 m, coarse from about 71 m.
  - These bodies do not agree on one pair of limits: Makaopuhi (83 m) is fine-grained, and the Palisades sill (300 m) is named dolerite but is coarse in its interior. With this G, a 100 m body is medium (2.5 mm), not coarse; Palisades is coarse. Flag: a calibration for the owner.
  - A reservoir's L is half its height or breadth, whichever is less. Its cells keep the class each time the reservoir is refreshed, and freeze with it. A cell that never belonged to a body takes the class of a body as small as the cell.
  - Sheets: half the thickness of a dike, sill or cavity flow; the radius of a conduit.
- Physical basis: crystal growth rates of 1e-12 to 1e-13 m/s (that is, 1e-10 to 1e-11 cm/s; Cashman and Marsh 1988, Cashman 1993). The rate falls as cooling slows (Cashman 1993), so one fixed G × t does not work.
- G × t is only a class decision. For bodies much larger than a cell it gives absurd crystal sizes.
- The IUGS sizes (fine < 1 mm, medium 1–5 mm, coarse > 5 mm) are only names.
- Sheet silica:
  - A sheet block freezes in `sheets()` on `has && !wanted`, after the sheet has stopped rastering there. `owner[local]` no longer points at a live `Sheet`, so `rockAt` has no composition (`BlockExpression:929-957`).
  - Fix: write the sheet's silica per block when it is drawn (a small array next to the sheet bits). Then the default of 58 goes.
  - As built: each block keeps the silica and grain class of the sheet that wants it, refreshed on every pass, and saved with the magma cells. A block without a record (impossible after this step) takes its cell's silica, else the rock's around it, else the crust's, as fine rock.
- CUMULATE cells keep their lowered silica. Olivine cumulates become PERIDOTITE once the MgO axis exists.

#### Geothermal (`geo/Geothermal`)

- If the plug under a hot pool was never drawn, nothing is written.
- If it replaces the feature's own LAVA or MOLTEN_CRUST (`MODE_OWN`), it becomes rock of the local silica through `LavaRheology.rock`: the heating magma's silica, or `heat.silicaWt` of the neighbours.
  - As built: the silica of the heat field's cell at the plug (a magma's law, or the rock), else of the cell under it, else the crust's.
- With heat it stays LAVA or MOLTEN_CRUST as now.

#### Alterations (`express/AlterationTable`)

- Tables are keyed on the read-back kind or a palette group, not only on `minecraft:` ids. Today `AlterationTable.target` returns null for any other namespace, so BAKE and CONTACT would skip all mod rock. Ids stay the fallback for vanilla blocks the palette does not cover.
- CONTACT stays an alteration, with its plant handling. Protoliths:
  - fine-grained rock (stone, deepslate, tuff, andesite and the fine volcanic kinds; mudstone or shale if they ever exist): the palette's HORNFELS id;
  - calcite, dripstone: MARBLE (later SKARN where fluids allow);
  - sandstone in the inner aureole, above about 500 °C at the contact (verify): QUARTZITE;
  - coarse igneous hosts (granite, diorite, granodiorite, gabbro) stay as they are. They already hold a high-temperature assemblage. Next to a hotter magma they partly melt, through the heat field.
- BAKE, corrected:
  - soil, grass and podzol: `coarse_dirt` (organics burnt). Kept.
  - clay: `terracotta`. Kept.
  - coarse dirt to stone, gravel to stone, cobblestone to stone: dropped. Nothing welds these at a contact.
  - sand to sandstone: dropped. Sand needs a cement, not heat. Sand that reaches melting is part of the melt.
- OXIDIZE has no call site in core. Leave it for the acid-gas work.
- As built (step 6):
  - Kind rules live in `AlterationTable.product`; the id rules stay in `target`. `PaletteWorld.alter` reads each block's exact kind, places the product as natural ground and books it. Everything else goes to the host as before.
  - `stone` and `deepslate` are hornfels protoliths by id. Their kinds, ROCK and DENSE_ROCK, also hold cobble, bricks and the like. So the palette now names `stone`, `deepslate` and `sandstone` as read ids, with the kinds they had.
  - The fine kinds that become HORNFELS: BASALT, PILLOW, ANDESITE, DACITE, RHYOLITE, SCORIA, TUFF, HYALOCLASTITE. Medium-grained rock stays, like coarse rock.
  - Deviation: the grade is decided per block, not per contact. A block becomes contact rock only where its far side reaches the grade, as a block is glass only where all of it passed.
    - Peak temperature beside a sheet emplaced at once, by conduction only (Jaeger 1964): T = T_wall + ½[erf((2L + d)/s) − erf(d/s)](T_magma − T_wall), at its peak s² = 4L(L + d)/ln((2L + d)/d). No latent heat and no flow through the sheet, so it is low (flag).
    - Grades: HORNFELS from the aureole grade, `HeatField.AUREOLE_C` (300 °C); QUARTZITE from 500 °C (verify). So the ops are now CONTACT (no rock change), CONTACT_AUREOLE and CONTACT_INNER.
    - Intrusions take L as the least of their grain class (`IgneousRock.leastHalfThicknessM`), at least half a cell, and the heat field's temperatures.
    - Lava takes L as half the lava in the column when the block is first shown, the lava's temperature and the ground's. Why: otherwise every flow would turn the ground and the older flows under it to hornfels, while real baked zones under flows are centimetres to a metre. A 10 m flow at 10 m a block heats no block through. The grade is not raised when the column thickens later (flag).
  - QUARTZITE's silica is the SAND row's 80 wt%, the upper end the phase laws are made for (real quartzite is 90–98).
  - Infested blocks bake to the block the silverfish hid in (stone bricks stay stone bricks), not always to stone.
- Springs (`geo/Geothermal`, later stage):
  - SINTER only at neutral-chloride, boiling springs fed by a reservoir above about 175–200 °C (quartz geothermometer, Fournier 1977, verify).
  - Acid-sulfate, steam-heated springs give ARGILLIC and RESIDUAL_SILICA.
  - The spring type comes from the gas and groundwater state.

### Paper's legacy palette

- Remove the `Router` override. The core's kind stands.
- `VolcanoComposition` callers (`VolcanoVent.cool`, bombs, ash) take entries from the palette until their v1 rebuild.
- `removeOre` must stop. It would delete magmatic ore.
- Non-physical v0 picks are not deleted. They move to the gamification list in `docs/ai/v0-parity.md`:
  - amethyst and quartz in high-silica lava and bombs;
  - crying obsidian, netherrack and nether quartz ore;
  - `coal_block` for burnt trunks (the products stage plans charcoal from pyroclastic flows instead).
    - Owner decision 10 keeps it: it is the vanilla stand-in for charcoal, palette kind CHARRED_WOOD.
- Erosion to cobblestone and the blackstone–netherrack–tuff chain belong to the succession stage. They are flagged here, not fixed here.

As built (step 7):
- `TyphonHost.Writes` lost its `material` hook. Neither the world's `Router` nor a vent's lava flow can swap the core's block any more.
- `VolcanoComposition` takes the palette. Frozen lava of the vent plug is the fine rock of the vent's silica (`IgneousRock.name`). Bombs are SCORIA below 52 wt% and that fine rock above.
  - Not the spec's PUMICE for silicic bombs: pumice is reserved for the products stage, and Paper's ballistic blocks stand for dense clasts (breadcrust bombs).
  - The plugin sets these blocks itself, so they are not booked in `palette.cells`. A scoria bomb reads back as BASALT, the natural kind of `blackstone`: a mild fallback.
- `VolcanoSuccession` no longer touches ore. The blackstone chain it shared a method with stays, flagged for the succession stage.
- The v0 picks are listed under "Gamification" in `docs/ai/v0-parity.md`.
  - Rebuilt in products P27c as the `reward.rockPicks` option, without netherrack: AMETHYST, QUARTZ,
    CRYING_OBSIDIAN and QUARTZ_ORE, vanilla blocks that read back as themselves with the `RockTable` row of
    the rock they stand in (`reward/RockPicks`, docs/v1/products.md).
  - Products P27d adds CALCITE (`calcite`) and BUDDING_AMETHYST (`budding_amethyst`) for the `reward.geodes`
    shells, with AMETHYST. Both read back as themselves and keep the crust's `RockTable` row, as they had
    when they read as ROCK (`reward/Geodes`).
- Burnt trunks take the palette's CHARRED_WOOD block (`coal_block`).
- Paper's legacy `evaporateBlock` turned infested stone into the vent's lava rock; it now uses the bake rule.

## Magmatic ore

### What it is

- Metals travel as part of the magma's composition through the whole plumbing: deep source, reservoirs, dikes and sills, conduit.
- Partial melting of the mantle sets them at the source. Crystallisation, settling, assimilation, mixing and fluid exsolution change them on the way.
- Ore blocks form only where physics concentrates a metal into its own phase: a cumulate layer, a sulfide or oxide liquid, a fluid deposit.
- Plain frozen basalt is about 10 wt% FeO and about 100 ppm Cu. It is not ore and never becomes ore blocks.
- There is **no ledger of melted vanilla ore**. Natural ore melts like any other ground, as crust with background metals, and is not returned (owner, 2026-12-11; ore-genesis.md:480). Coal burns.
  - This also keeps ore-genesis's farm risk away: ORE cannot tell natural ore from player-placed raw blocks.

### What always runs and what the option gates

| Part | Runs |
|---|---|
| Metal tracer in the magma | always |
| Partial melting at the source | always |
| Partition at settling, assimilation, mixing, fluid loss | always |
| Saturation checks, segregated floor masses | always |
| Booking to `ore.cells` | always |
| Writing ore blocks | always (owner decision 1) |
| `reward.ores` | off by default; on, it makes every source fertile (below) |

`reward.ores` is a reward layer, not a gate. On, the source of every volcano in the world melts at least to sulfide exhaustion (F_exh, 0.25) and at least at FMQ +1.5, the fO2 of the oxidised arc magmas that make porphyry copper (Mungall 2002; Richards 2015, verify). So all of the source's Cu, Au and Pt + Pd enter the melt, and sulfate keeps the S from saturating in the hot zone. S is not biased on its own: at exhaustion the melt already takes all the source's S. As built: `MantleMelting.supply(..., fertile)`, read in `Plumbing.sourceMetals`.

### The tracer

`Magma` gains a nested record `Metals`. It defaults to a sourced basalt value, so the 21 `new Magma(` sites keep working.

| Field | Unit | Why |
|---|---|---|
| `feoWt` | wt% FeO (total Fe) | oxide saturation, SCSS, magnetite |
| `mgoWt` | wt% | olivine, chromite, D_Ni; the future MgO axis |
| `niPpm` | ppm | sulfide base (folded into iron blocks) |
| `crPpm` | ppm | chromite |
| `cuPpm` | ppm | sulfide top, porphyry |
| `auPpb` | ppb | sulfide top, epithermal |
| `pgePpb` | ppb | sulfide; ledger only, never gold blocks |
| `clWt` | wt% | metal loss to fluid |
| `fo2Dfmq` | log units relative to FMQ | sulfate vs sulfide, oxide saturation |

Where it lives:
- `Magma.metals()`; JSON as a `metals` object in `Plumbing.magma(JsonObject)`. No compat for old saves.
- `MagmaCells.Section`: float arrays for `feo`, `ni`, `cr`, `cu`, `au` only (5 × 4 B per cell).
  - MgO, Cl and fO2 come from the body's `Magma`.
  - Cells with `body == 0` (sheets, frozen remnants, cells left after a reservoir is removed) have none. They use the site supply's values. Flag; store them per cell if that proves too coarse.
- `Reservoir` and sheets: two segregated floor masses, kept out of the pool mixing:
  - `sulfide`: kg, kg of Fe, Ni, Cu, Au, PGE, the cumulative R factor and T;
  - `oxide`: kg, kg of Fe and Cr.

### The source: partial melting

- The deep supply stays a labelled boundary condition (`MeltSource`, `SiteSurvey.supplyMagma`).
- Two new inputs per site: the degree of melting F and the source fO2. They come from the tectonic setting (decision 2; as built under step 9).
- Batch melting: C_melt = C_source / (D + F(1 − D)).
  - Mantle: Ni about 1960 ppm, Cr about 2625, Cu about 30, S about 250 ppm, Au about 1 ppb (McDonough & Sun 1995, verify).
  - Ni (olivine) and Cr (spinel, cpx) stay with the residue.
  - Cu and Au follow the residual sulfide. While sulfide is left, the melt sits at sulfide saturation and Cu, Au are buffered.
  - The residual sulfide runs out at F_exh ≈ S_mantle / SCSS, about 18–25 % melting (Hamlyn & Keays 1985; Lee et al. 2012, Science 336:64). Above it, Cu, Au and PGE enter the melt fully.
  - So low-degree melts are poor in Au and PGE; high-degree plume melts are fertile (Kambalda, Norilsk).
- Source fO2 is contested:
  - Oxidised melts hold S as sulfate, delay sulfide saturation and keep Cu and Au for porphyry ore (Mungall 2002, Geology 30:915; Jugo 2009).
  - But Lee et al. 2012 use V/Sc to show arc mantle sources are about as oxidised as MORB sources. On that view arc magmas become oxidised later, in the crust.
  - So no high fixed arc source value. Crustal processes change fO2: degassing, magnetite crystallisation (below), assimilation.
- One closed Rayleigh step takes the primary melt to the supply's silica (48–60 wt%), the lower-crust "hot zone" (Annen et al. 2006, J. Petrol.). It runs once per site, not per event. Flagged closure. As built it uses its own silica deficit of 15 wt%, not the plumbing's 6 (step 9).

### Processes along the plumbing

| Process | Code hook | Effect on metals |
|---|---|---|
| Mixing and recharge | `MagmaCells.intrude`, `Reservoir.blend`, dike delivery | Mass-weighted, like silica. A primitive recharge can push a pool into the chromite field (Irvine 1977). |
| Crystallisation and settling | `Plumbing.kinetics` (`settledM3`), `PlumbingWorld.settle` (CUMULATE) | The cumulate is mush at the packing fraction: crystals at D_bulk × C_melt, melt between them. The pool is debited by mass balance. D_bulk from mineral D and modal proportions (as built: `plumbing/Partition`). |
| Assimilation, wall-rock melting | `PlumbingWorld.evolve` | Adds the rock's metals, S and C. Defaults by family: upper crust FeO 5.0 wt%, Cu 28 ppm, Ni 47, Cr 92, Au 1.5 ppb; lower crust FeO 8.6, Cu 26, Ni 88, Cr 215 (Rudnick & Gao 2003, verify). S and C only from natural rock (farm risk, ore-genesis.md). |
| Fluid exsolution | `Plumbing.kinetics`, roof outgassing | Cu and Au leave with the fluid by a Cl-dependent partition (Candela & Holland 1984; Zajacz et al. 2008). This feeds the porphyry and epithermal paths of ore-genesis.md. Degassing also shifts fO2. |
| Freezing in place | freeze branch of `PlumbingWorld.evolve` | Bulk kept, nothing segregates. The floor masses are booked to `ore.cells` (as built: `PlumbingWorld.book`, when the body ends). |
| Remelting generated ore | `PlumbingWorld.remelt` | Returns only ledger mass that is unwritten (ore-genesis.md). Written ore melts as ORE, the crust's row: its metal does not come back (flagged: a remelted magnetite floor still assimilates as crust). |
| Eruption | conduit to lava | Metals leave with the lava. Lava places no ore. |

Partition values (verify, needs tables):
- Ni in olivine: D_Ni ≈ 124/MgO − 0.9, MgO in wt% of the melt (Hart and Davis 1978). The mineral D rises as the melt evolves. Bulk D falls once olivine leaves the crystallising assemblage.
- Cr 5–30; Cu, Au 0.1–0.2; FeO 0.6–0.8 until oxides saturate.
- `evolve` today assimilates the whole cell. Real wall-rock melting is partial and gives a felsic melt plus a residue. That is a later refinement; flag it.

### Concentration triggers and the ore they make

| Trigger | Phase | Where it collects | Blocks | Time |
|---|---|---|---|---|
| Melt S above SCSS(T, P, FeO, SiO2, H2O) | sulfide liquid | reservoir and sill floors; conduit widenings and sill entries, where flow speed drops below the droplet settling speed | base (Fe–Ni MSS): iron; top, margins and footwall cells under the floor mass (Cu-rich liquid): copper; gold where the Au tenor carries a block | live in sills (hours to days to settle) |
| Melt FeO at oxide saturation (T, fO2) | magnetite, ilmenite | floor layers of large, long-lived bodies | iron | centuries to 10⁵ yr: pre-aged sites |
| Melt pushed into the chromite field by mixing or a siliceous contaminant | chromite | floor seams | `typhon:chromite_ore`; on vanilla the host's base block (decision 3) | needs the MgO axis; deferred |
| Fluid exsolution | porphyry Cu, epithermal Au, cinnabar | as in ore-genesis.md | copper, gold, cinnabar | pre-aged |

Details:
- SCSS from Smythe, Wood & Kiseeva 2017 (Am. Mineral. 102:795) or Fortin et al. 2015 (GCA). Above about FMQ+1 add the sulfate capacity.
- Sulfide takes metals by C_sul = D C₀ R/(R + D), the mass-balance form of Campbell & Naldrett 1979 for a sulfide that starts with no metal (the (R + 1) form is for one that does). D about 1000 for Cu, 10⁴ and more for Au (Mungall & Brenan 2014, verify). The melt is debited.
- The magnetite crisis (Jenner et al. 2010, J. Petrol. 51:2445):
  - Magnetite takes Fe3+. By Fe3+ mass balance this lowers `fo2Dfmq` of an oxidised melt.
  - The S6+/S2− ratio is recomputed from fO2 (Jugo 2009). Sulfate turns to sulfide, and the melt reaches sulfide saturation.
  - The crisis emerges; no rule is needed. The drop in FeO, which lowers SCSS, is a secondary effect.
- Early sulfide saturation strips Cu and Au, so the same magma makes poor porphyry ore later (Sillitoe 2010). This emerges; no rule is needed.
- Sulfide density about 4000–4500 kg/m³ against melt about 2700. Settling uses the existing hindered-Stokes rule.
- Olivine cumulates hold Ni inside olivine. That is rock, not ore.
- Kiruna-type magnetite flotation (Knipping et al. 2015) is a contested model. It is left out, as in ore-genesis.md, rather than added behind a switch.
- Native copper in basalt vesicles (Keweenaw) is **not** magmatic. It came from burial-metamorphic fluids tens of Myr after the lavas (USGS PP 144; Bornhorst). It goes to "ores that should not come from volcanoes". This corrects the earlier assistant message.
- Magnetite lava flows (El Laco) need an Fe-oxide melt in `LavaRheology` and `PhaseModel`. Out of scope.

`PhaseModel` gains `scss(...)`, `scas(fO2)`, `oxideSaturationFeO(T, fO2)`, `chromiteCrSolubility(T, fO2)`, the S6+/S2− ratio and a mineral-D table.
As built (steps 10 and 11) the functions differ; see "As built" below.

### How big, and where in the body

- One underground block is 10 × 10 × 40 m, about 10–12 kt of rock.
- A real segregation is thin: a 2 m magnetite layer is 1/20 of a block. So the floor mass is never diluted over the cell.
- Block count = metal mass in the floor mass / `ores.<metal>.tonnesPerBlock`. That knob is a display and economy scale (ore-genesis.md).
  - As built (step 12) there is no knob. One ore block is a block of rock at a typical mined grade: 30 % Fe for magnetite, 1 % Ni for Fe–Ni sulfide, 1 % Cu, 5 g/t Au (`OreTable`, all verify, flagged as the definition of a block). A block wholly of the phase is massive ore. Mass that makes less than a block stays in the body's cells as grains.
- Gold blocks are sized from the Au tracer only. PGE stay in the ledger.
  - As built: Ni, Cu and Au of the disseminated sulfide are in the same rock, so its blocks are counted once, by the metal that fills the most rock at its grade. That count is shared among Fe–Ni sulfide, copper and gold by the blocks each metal alone would fill. Each block then holds its metal at the grade it shows.
- The ore exists only where a segregated phase exists. No grade cutoff is needed to keep plain basalt barren. The optional "real cutoff grade" of ore-genesis.md stays optional.
- Blocks go to the floor cells of the body, lowest first. Sulfide zoning puts iron at the base, copper and gold at the top, the margins and the footwall cells under the floor mass (Sudbury footwall, Noril'sk). Ties inside a level break by the flagged coordinate hash, as `BlockExpression.grow` does.
- Worked example: a 2 m magnetite layer under 100 m² (one block footprint) is 200 m³ × 5150 kg/m³ ≈ 1030 t magnetite ≈ 745 t Fe.

### Host variant

Ore inside a body that core writes itself (pluton, sill floor):
- Core picks the variant from the plutonic kind it is writing: GABBRO, DOLERITE, PERIDOTITE give the dark variant; DIORITE, GRANODIORITE, GRANITE and the medium felsic kinds the light one.
- The ore is placed as a placeable ore entry in the same `put`, in place of the rock. There is no second op.
- Why not an alteration afterwards: `BlockWriter.flush` checks only `open()` for `MODE_ALTER` (`BlockWriter.java:244-260`). The ALTER class has the smallest budget share (0.125) and BAKE and CONTACT fill it. The pluton is written by MAGMA-class `grow()` over many ticks, so an ore op that landed first would read the old wall rock: `iron_ore` in stone inside a gabbro body.

Ore in wall rock and fluid deposits (porphyry, epithermal, footwall veins):
- Alter by host, through `express/OreTable.variant(mineral, host)`, keyed on the read-back kind or palette group, with ids as the fallback.
- The op stays PENDING in `ore.cells` until the host block's receipt arrives.

Groups follow vanilla's own worldgen tags (`stone_ore_replaceables`, `deepslate_ore_replaceables`, verify):

| Host | Vanilla ore | Mod ore |
|---|---|---|
| light: stone, granite, diorite, andesite, and the kinds placed on them (RHYOLITE, DACITE, GRANODIORITE, MICRODIORITE, MICROGRANITE) | `X_ore` | light-host Typhon ore for magnetite, sulfide, chromite; vanilla for copper and gold |
| dark: deepslate, tuff, basalt, smooth basalt, and the kinds GABBRO, DOLERITE, PILLOW, SCORIA, HYALOCLASTITE, HORNFELS | `deepslate_X_ore` | dark-host Typhon ore |

- Never by Y. The vanilla deepslate band is about 2.2–2.5 km deep at 40 m per block, unrelated to an intrusion's host.
- Sandstone, quartzite and calcite hosts get no magmatic ore (skarn is a separate family).

Minerals to blocks:

| Mineral | Vanilla | Mod |
|---|---|---|
| magnetite | `iron_ore` / `deepslate_iron_ore` | `typhon:magnetite_ore`, light and dark host |
| ilmenite | `iron_ore` / `deepslate_iron_ore` (game abstraction: mined for Ti) | `typhon:magnetite_ore` |
| Fe–Ni sulfide (pyrrhotite, pentlandite) | `iron_ore` / `deepslate_iron_ore` (game abstraction: mined for Ni and Cu) | `typhon:sulfide_ore`, light and dark host |
| Cu-rich sulfide (chalcopyrite) | `copper_ore` / `deepslate_copper_ore` | — |
| Au | `gold_ore` / `deepslate_gold_ore`, from the Au tracer only | — |
| PGE | ledger only | — |
| massive magnetite or sulfide | `raw_iron_block` (decision 4) | — |
| chromite | `deepslate` or `stone` by host family (decision 3 asks for the base block of the body's rock; see step 12) | `typhon:chromite_ore`, `typhon:deepslate_chromite_ore` |

Raw blocks follow the vanilla drop yield (ore-genesis.md): a raw iron block is 9 ores.

### Fit with `docs/ai/ore-genesis.md`

This note extends it and needs these changes there:
- the partial-melting source (F, fO2), with source fO2 flagged as contested, and the deep-fractionation closure;
- `settle`: PGE go to the cumulate only through sulfide; Ni by Hart and Davis mineral D and modal bulk D; FeO rises until oxides saturate;
- a separate oxide floor mass, like the sulfide one, and the magnetite crisis by Fe3+ mass balance;
- `ore.cells` additions: kg of Ni and Cr, and a phase byte (oxide, sulfide or fluid), so the ledger can pick `typhon:magnetite_ore` over `typhon:sulfide_ore` and book chromite. PGE as its own mass;
- placeable ore entries per mineral and host group. ore-genesis has only ORE_FE; magnetite, sulfide and chromite need their own;
- host groups gain tuff, the new intrusive kinds and hornfels, and are keyed on kinds;
- ore inside core-written bodies is placed in the same `put`, not by alteration;
- Keweenaw native copper joins the non-volcanic list;
- the option gate is question 1 (answered by decision 1: no gate, a fertile source).

As of step 12, ore-genesis.md follows decision 1 and points here for what is built.

## Mod blocks

### The list

| Block | Replaces stand-in | Notes |
|---|---|---|
| `typhon:rhyolite` | `granite` | flow-banded |
| `typhon:dacite` | `andesite` | |
| `typhon:pillow_basalt` | `basalt` | |
| `typhon:dolerite`, `typhon:gabbro` | `smooth_basalt` | |
| `typhon:microdiorite` | `andesite` | |
| `typhon:granodiorite` | `diorite` | |
| `typhon:microgranite` | `granite` | |
| `typhon:hornfels` | `deepslate` | |
| `typhon:quartzite` | `sandstone` | |
| `typhon:hyaloclastite` | `tuff` | |
| `typhon:ash` | `*_concrete_powder` | layered, falls |
| `typhon:pumice` | `white_concrete_powder` | light, loose |
| `typhon:charred_log` | `coal_block` | reserved, products stage |
| `typhon:scoria`, `typhon:red_scoria` | `blackstone` | |
| `typhon:debris` | `gravel` | loose, falls; products G3 |
| `typhon:magnetite_ore`, `typhon:sulfide_ore` | `iron_ore` / `deepslate_iron_ore` | two host textures each (question 5); the dark one is `typhon:deepslate_X_ore` |
| `typhon:chromite_ore` | `stone` / `deepslate` (decision 3) | two host textures |
| `typhon:argillic` | `white_terracotta` | S8 step 5 |
| reserved: `typhon:peridotite`, `typhon:skarn`, `typhon:sinter`, `typhon:residual_silica` | see the palette | with their stages |

Each block needs:
- registration with a `ResourceKey` on its properties (26.x), and a BlockItem;
- blockstate, model, texture, item model definition, lang entry;
- a loot table;
- tags: `mineable/pickaxe`, `needs_*_tool`, `base_stone_overworld` for rock, `iron_ores` and similar for ore.

As built (step 13), all but the texture come from Fabric API datagen; see "As built" below.

### Vanilla-compatibility mode

The owner decided this on 2026-12-11:
- The Paper plugin never places custom blocks.
- In vanilla-compatibility mode the world holds only vanilla stand-ins. Modded clients are told over the side channel which positions are really which palette entry, and show the mod's block there.
- A Fabric server without the mode places the real mod blocks.

The mode is a mod config read at init (`config/typhon.json` or a system property), not a world setting. Block registration happens at mod init, before any world or settings layer loads, and one JVM registers once for all worlds. So it is per installation. Singleplayer is always native.

A third setup, a Fabric server with real `typhon:` blocks that still lets vanilla clients in (through Polymer), was proposed and skipped by the owner on 2026-12-11.

Registry sync: a Fabric server that registers `typhon:` blocks rejects clients without the mod. So in the mode, no blocks are registered on the server. How a modded client with registered blocks joins such a server must be checked (verify Fabric registry sync with client-only extras).

### The `palette.cells` store

Where it runs:
- Paper: always.
- Fabric: whenever a stand-in is placed, which is only in the mode.
- As built (step 3): the store is part of core's `WorldRuntime`, so it runs on both hosts. Fabric places stand-ins until step 13, so it needs the store too.

What it holds (as built):
- Stand-ins, and entries with a silica class (ash). The block loses both: a stand-in reads as another kind, and concrete powder does not tell the class.
- Other entries are not stored. A core write of one clears the entry at that block.

Layout:
- In the mode and on Paper, most of what a volcano writes is a stand-in. So the store is dense where it exists, not sparse.
- Per section: a presence bit, and for sections with entries a byte per block (palette entry) plus the expected vanilla id of each entry.
  - As built: in memory, a region keeps one table of entries and a byte per block only for sections with entries.
- Saved with the region data: a core `RegionLayer` named `palette.cells`, on both hosts. Not the Paper chunk PDC or a Fabric chunk attachment (owner, 2026-12-11; reasons in `docs/ai/community-frameworks.md`, "Store for `palette.cells`").
- Each region file has a table of entry names, each with its expected vanilla id. No ordinals, so palette changes between versions are safe.
- Per section: a small palette with packed indices, index 0 meaning "no entry", as vanilla does. Most sections need 1 to 2 bits per block.
- `readSection` (Fabric section palette; Paper `ChunkSnapshot`) does one presence check per section, then reads the indices. The per-state fast path stays.
- Listeners (the `BlockFormEvent` ash check) read it through the published view, with no lock. The view is at most one tick old.
  - As built: the view is published per region and section. Each block holds the expected id, so the check matches both place and id.
- The region is loaded when one of its columns loads, and kept while any column is loaded. Until it is loaded, blocks fall back by id.
  - As built: a region that may have a file is also read when one of its blocks is read. Chunks that loaded before the world was opened need this.
  - Not built yet: the read happens on the chunk-load thread, not off-thread.
- Dirty regions of this layer are saved when a column unloads, so a crash does not lose entries for chunks already on disk.
  - Not built yet: the layer is saved with the world's save, like the others.

Keeping it in sync:
- Core writes the entry from the `BlockWriter` receipt, not from host events. Host events miss WorldEdit, other plugins' `setType`, pistons, API explosions and fluid replacement.
  - As built: the entry is written in `palette/PaletteWorld.place`, the world the runtime's engines and writer use. It sees the same blocks as the receipts that report them done, and every place call besides. This keeps the read and the write of the store in one class, with no second receipt slot in `BlockWriter`.
  - The expected id is the palette id of the kind. Paper's `Router` still places other blocks for frozen lava (step 7); their entries do not match and are dropped on the first read.
  - Only blocks the host wrote are booked. `HostWorld.place` has a form with a `refused` array: the host marks each block it left (a protected block, a convert it skipped). Such a block keeps the entry it had, because it is still the block that was there.
- Host events do not write entries, but they drop them. A block changed by anything but core (`WorldRuntime.blockChanged`) loses its entry, even where the new block has the same id: a player who digs out Typhon's granite and puts granite back has ordinary granite.
  - Paper notes a change as the event fires. A change that waits in the Folia queue drops the entry only if its section's entries did not change since (`PaletteCells.stamp`), so it does not take a booking core made in between.
  - A block that falls keeps its entry: the fall handlers move it (below).
  - WorldEdit on Paper fires no event. Its changes are found only by the id check.
- Each entry keeps the expected id. Reconcile on section load, and the check on read and on send, drop an entry whose block no longer has that id.
  - As built: hosts tell the id through `HostWorld.paletteId` and `readPaletteIds`, which answer the palette's id number. These numbers are for one run only and never saved.
- On Fabric, `LevelChunkMixin` also sees core's writes. The `place` path sets `TyphonMod.coreWrites`; the `alter` path (`FabricWorld:270-303`) does not and must.
  - As built (step 14): left as it is. Contact rock goes through `place` since step 6. What `FabricWorld.alter` still writes (plants, alterations by id) is reported as a block change on purpose, and books nothing in the store.

Ash on Paper (owner decision 7, as built):
- `BlockFormEvent` is cancelled where the store has an entry and the block still has its id.
- `EntityChangeBlockEvent` with a `FallingBlock`: when the block starts to fall, its entry moves into the falling block's PDC. On landing, the entry is booked at the new place before the block is set, so the landing form check finds it.
- A fall that never lands takes the entry with it, so `EntityDropItemEvent` and `EntityRemoveEvent` need no handler.
- The fall listener takes the world lock. Falls of stored blocks are rare, so this is not queued like block changes.

Ash on Fabric (owner decision 7, as built in step 14):
- Only matters in the mode: outside it the mod's `typhon:ash` never hardens and has no entry.
- `ConcretePowderBlockMixin` wraps the water checks of `onLand` and `updateShape`: where the store has an entry with the block's id, the powder stays. The water check runs first, so dry powder costs nothing more.
- `FallingBlockEntityMixin`:
  - when a block starts to fall, its entry moves onto the falling entity, as a persistent Fabric data attachment (the Fabric twin of Paper's PDC);
  - a falling block with an entry is not stopped by water as concrete powder is, so ash sinks like sand;
  - the entry is taken off at the head of `fall`, before the block leaves, since the block change of the fall drops it otherwise;
  - on landing the entry is booked before the block is set, and again after it, because the set drops it; if the set fails, the booking is taken back.
- Placing powder by hand is a new block without an entry and hardens as always.

Sending (as built, step 14):
- The store goes on the existing `typhon:visual` channel, per section, only to clients that sent the Hello. Paper has the same channel. Message `PALETTE` (13), protocol version 3:
  - the section key, a list of entries (vanilla id, mod id), and per block an entry index packed as the store packs it (1 bit a block for one entry, 512 bytes a section);
  - only entries with a mod block; entries go unchecked, the client checks the block id itself.
- **Deviation:** not an initial send on `PlayerChunkLoadEvent` plus deltas on writes, as `docs/ai/community-frameworks.md` suggests. The core's visual feed plans it per player, like the other streams, so both hosts share it:
  - every `VisualFeed.PALETTE_TICKS` (5) ticks, each section near the player whose content differs from what they were sent goes out;
  - a section is built once per change (a stamp per section), and shared by all players;
  - a section that lost all its entries goes only to players who had entries there, to clear them;
  - the client keeps what it got until it leaves the world or dimension, so a section is not sent again when the player comes back to it unchanged.
- **Flag:** 5 ticks is a feel, not a measurement. Until a new stand-in's section arrives, the client shows the vanilla block.

Showing the mod block on the client (as built, step 14):
- The client puts the mod block into its own level in place of the stand-in (`ClientPalette`), with the properties both share (a pillar's axis). Collision is identical for full cubes. Mining and drops stay with the server.
- It swaps when a section's message arrives, when a chunk arrives (Fabric `ClientChunkEvents.CHUNK_LOAD`, before it is drawn), and for each block the server sends (`ClientLevelMixin` on `setServerVerifiedBlockState`, which block and section updates and the answers to the player's own breaking and placing pass through).
- A block whose entry went, or changed to another vanilla block, goes back to the vanilla block the server holds.
- An entry whose blocks the client does not have (an older mod) is ignored.
- The section is redrawn through `ClientLevel.setSectionRangeDirty`, the hook vanilla and Sodium both follow. Nothing is mixed into meshing, so Sodium and Embeddium replacing the compiler does not matter.
- Drawing a different model without changing the client level was not chosen: it needs a mixin into section compilation, which clashes with Sodium, and data arriving after meshing causes flicker.
- Not tested: a live client, with or without Sodium. The client mixin only runs in a client; the game tests are server-only.

### Removing the mod

- Without the mode, the save holds `typhon:` blocks. When a chunk loads without the mod, unknown block states are dropped and become air.
  - Checked on 26.3 (step 13, game test `aBlockOfAnAbsentModLoadsAsAir`): the chunk codec logs "Recoverable errors when loading section" and loads the unknown palette entry as air, so every block of that state in the section.
  - Rock turns into holes, ore disappears, flows get air pockets.
  - This hits singleplayer worlds and Fabric servers that drop the mod.
- With the mode, nothing is at risk: the world is vanilla.
- Mitigation without the mode:
  - `palette.cells` is not used for this.
  - Find `typhon:` ids through the section palettes. A section whose palette lacks every `typhon:` id is skipped.
  - A command, for example `/typhon palette vanilla`, goes region by region over those sections and rewrites the blocks to their stand-ins. An offline region rewriter is the alternative for worlds that are too large to load.
- Core's own stores keep kind names (`CrustColumn`), so the simulation's state survives either way.
- Recommendation: the mode is on for dedicated servers; singleplayer is always native. Open question 6.

## Implementation steps

### As built

Steps 1 and 2, 2026-12-11:
- `core/.../platform/Palette`: entries (kind, silica class, vanilla id, mod id) and the natural read map. `TyphonHost` and `FabricWorld` build their maps from it.
- Hosts still place by kind only: `HostWorld.place` carries no silica class yet. TUFF, HYALOCLASTITE and OBSIDIAN have the same block in every class, so nothing is lost. ASH is not placeable by kind until the place call carries the class (step 3, or the ash-fall stage). Nothing in core places ASH now.
- `RockTable` rows for TUFF (silica NaN: the crust's) and HYALOCLASTITE (basaltic glass). Numbers flagged "verify" in the source.
- Water quench: fragmentation first, at every silica, gives HYALOCLASTITE. The coherent rest stays OBSIDIAN if silicic, until the rate test of step 4.

Step 3, 2026-12-11:
- `core/.../palette/PaletteCells` (the layer, the store and its published view) and `PaletteWorld` (the runtime's world: exact reads, booking on place). Details in "The `palette.cells` store" above.
- `HostWorld.paletteId` and `readPaletteIds`, built on Paper and Fabric.
- Paper: the ash form check and the falling-block move.
- The silica class still does not pass through `HostWorld.place`, so core books no class yet. Ash booked by a host (a landing) keeps its class.

Steps 4 and 5, 2026-12-11:
- New kinds DACITE, PILLOW, DOLERITE, MICRODIORITE, GRANODIORITE, MICROGRANITE, with palette entries and `RockTable` rows (between their neighbours, flagged "verify"; PILLOW has the BASALT row).
- `field/IgneousRock`: the TAS line from estimated alkalis, the naming function of silica and grain, the grain class, and Rc.
- `LavaRheology.rock` takes the block's cooling rate. Under water: shatter, then PILLOW if mafic, then the glass test.
- `PhaseModel.PlutonicRock` keeps only the heat law; the block a frozen cell is written as comes from `IgneousRock.name`.
- Magma cells keep a grain class per cell and the silica and grain of each sheet block (`magma.cells` version 3; older region files are set aside, as for any layer change).
- Geyser plugs freeze to rock of the local silica.
- Behaviour changes: a pocket of magma that never belonged to a body now freezes fine (basalt, not gabbro). So does a body less than about 63 m thick: the Fabric game test's 50 m body is now basalt.

Steps 6 and 7, 2026-12-11:
- New kinds HORNFELS, QUARTZITE and CHARRED_WOOD (reserved), with palette entries; `RockTable` rows for the first two, flagged "verify". Charred wood is void to the fields, as plants are.
- `AlterationTable`: kind rules for contact rock, contact grades from the peak temperature through a block, corrected BAKE. Details under "Alterations".
- `PaletteWorld.alter` places and books contact rock.
- Paper legacy: details under "Paper's legacy palette".
- Behaviour change: frozen basalt beside a live body can now be hornfels. A core test counts both.

Step 8, 2026-12-11:
- `Magma.Metals` with the nine fields of "The tracer", in volcano.json as a `metals` object. `pgePpb` is Pt + Pd.
- The default is the all-MORB mean (Gale et al. 2013, verify): FeO 10.4, MgO 7.6 wt%, Ni 100, Cr 250, Cu 80 ppm, Au and Pt + Pd 1 ppb, Cl 0.01 wt%, FMQ +0.1.
- `MagmaCells.Section` keeps `feo`, `ni`, `cr`, `cu`, `au` per cell (`magma.cells` version 4). Mixed by volume wherever silica is: intrusion, recharge, sheets, the pool refresh.
- A new body takes MgO, Cl, Pt + Pd and fO2 from its site's supply; cells outside a body read them from the supply too.
- fO2 mixes linearly in log units. (Assimilation and settling became physics in steps 10 and 11.)

Step 9, 2026-12-11:
- `plumbing/MantleMelting`: batch melting of the primitive mantle (McDonough & Sun 1995) with residual sulfide, and the hot-zone closure. Numbers, each with its source, are in the class.
  - Sulfide in the residue: (S_source − F · SCSS) / ((1 − F) · S of FeS). D of Cu, Au and Pt + Pd is the mass-weighted mean of sulfide and silicate D.
  - The SCSS of a primary melt is a constant 1000 ppm (verify). That puts F_exh at 0.25. Step 11 kept it (the SCSS function is a low-pressure fit).
  - Ni: olivine D by Hart and Davis at the melt's MgO, times the olivine share of the residue (0.6). The pyroxenes' Ni is left out.
  - FeO and MgO have flagged calibrated D (0.8 and 3.4), set so a 10 % melt is a primary MORB.
  - Cl is incompatible; arc sources carry slab Cl (200 ppm, so 0.1 wt% at F 0.2; Wallace 2005).
  - The S the melting gives is not yet applied: the supply keeps the S that `SiteSurvey` draws.
- The closure: one Rayleigh step from 48 wt% to the supply's silica, f = exp(−ΔSiO2 / 15).
  - **Deviation:** not `plumbing.crystalSilicaDeficit` (6). With 6, andesite would be 13 % melt left, which strips Ni and Cr to nothing. Experiments reach andesite at about half crystallised (Sisson et al. 2005, verify), which is 15.
  - No sulfide saturated in the hot zone and no oxide crystallised, so a 60 wt% supply had about 12 wt% FeO and 125–190 ppm Cu. Step 11 changed that (below).
  - fO2 is carried unchanged (held, as of step 11).
- `plumbing/TectonicSetting`: ARC, RIFT, HOTSPOT, CRATON, OCEAN, each with F, source fO2 and source Cl. Arc source fO2 is MORB's, as Lee et al. 2012 argue; no high fixed arc value.
- The setting is the setting `deep.province` (a new CHOICE type of setting: auto, arc, rift, hotspot, craton, ocean). It is live and may be set globally, per world and per volcano.
- Precedence: the volcano's value, its world's, the global one, then what was inferred at the site, then OCEAN (most of the Earth's magma, Crisp 1984).
- The supply's metals are derived again when the setting or `source.silica` changes. Magma already in the plumbing keeps what it has.
- `plumbing/TectonicClassifier` infers the setting once, when a volcano is made, and volcano.json keeps it (`site.tectonic`).
  - Input: continentalness, erosion and weirdness at the vent and at 8 points 512 blocks out. 512 is a quarter of the wavelength of vanilla's continentalness noise (flagged calibration).
  - Bands are vanilla's own (OverworldBiomeBuilder). The rule is in the class's comment: a mountainous coast is an arc, a low coast a rift, a lone island a hotspot, open sea a ridge; inland, a valley between mountains is a rift, a flat far interior a craton, mountains a hotspot, anything else a rift.
  - Host interface: `HostWorld.terrain(x, z)`. Fabric reads the world's noise router through `RandomState.sampleBlockValueUncached`; Paper does the same through a small reflective adapter (`TyphonTerrain`).
  - Without a noise generator both use the biome source's biome tags, mapped to the middle of the bands. A world that only says "land" (superflat) infers nothing.
  - Not yet tested against the terrain mods (Tectonic, Terralith, Lithostitched) or on a live server.

Steps 10 and 11, 2026-12-11:
- `plumbing/Partition`: the D table (silicate cumulate, sulfide, magnetite, fluid). `MantleMelting` takes its values from it.
- `plumbing/Segregation`: the melt of a pool, and per kg of melt the fluid, Ti-magnetite and sulfide that leave it. `plumbing/MetalPhase` holds what left, in kg.
- `PhaseModel`: `scssWt`, `sulfateFraction`, `ferricRatio`, `magnetiteProduct`.
- Settling (`PlumbingWorld.settle`): partition as in the table above.
  - Olivine's share of the cumulate falls from 0.2 at 52 wt% SiO2 to 0 at 57 (the TAS basalt and basaltic andesite limits; flagged).
  - Pt + Pd and Cl stay in the pool: the cells do not keep them. MgO leaves the pool by its D but no cell keeps it.
- Assimilation (`PlumbingWorld.assimilate`): the rock brings the metals and S of the crust of its silica, linear between the lower and upper crust of Rudnick & Gao 2003, held at the ends.
  - Every rock does, frozen magma too (flagged). Vanilla ore melts the same way. CO2 is still only diluted.
  - The rock's Pt + Pd, Cl and MgO are not kept (the cells do not store them).
- Fluid loss: water that leaves a pool at its roof takes Cl (D 10) and Cu and Au (D = 9.1 × the fluid's Cl in mol/kg, Candela & Holland 1984). Booked as the pool's `fluid`.
- Redox is one budget per 100 g of melt, n(Fe3+) + 8 n(S6+). **Deviation:** the note says Fe3+ mass balance. Sulfate reduced to sulfide takes its electrons from Fe2+, and leaving that out overstated the fall in fO2. Left out: SO2 degassing and H2 loss.
- **Deviation: the oxide is Ti-magnetite,** not pure magnetite. Its ulvöspinel share comes from the melt's Fe3+/Fe2+, calibrated so it is half ulvöspinel at FMQ (flagged). Pure magnetite took Fe3+ two to one and drove a cooling basalt to FMQ − 4. Ti is not tracked.
- Magnetite saturates at FeO · Fe2O3 = K(T), calibrated on two anchors near 1100 °C (flagged; see `magnetiteProduct`).
  - Fixed 2026-12-11: K is compared with the bulk product as it is. It had been multiplied by (1 − u) as well, but the anchors are melts saturated in natural Ti-magnetite, so the ulvöspinel is already in K. With the extra factor a plain MORB grew oxide 60 °C below its liquidus. Now the ferrobasalt anchor saturates near 1120 °C at FMQ, and MORB only after it is enriched in Fe (`SegregationTest`).
  - The oxide books keep u: it is read back from the phase's mass and Fe (`Segregation.oxideFormula`). Oxide that dissolves again, floating or remelted from a floor, gives back the Fe3+ it took, 2 (1 − u) per formula.
- **Deviation: SCSS is Li & Ripley 2005,** not Smythe et al. 2017 or Fortin et al. 2015. Those need a full analysis; TiO2, Al2O3 and CaO are estimated from silica. About 1350 ppm for MORB at 1200 °C, 400 ppm for a wet andesite.
  - No `scas` (no anhydrite phase), no chromite (deferred, as before).
  - The primary melt's SCSS stays 1000 ppm: the fit is for low pressure.
- The pool step (`Plumbing.kinetics` → `Segregation.step`): fluid, then Ti-magnetite, then sulfide. What separated floats, settles by hindered Stokes (`plumbing.crystalSize` for droplets too, flagged) and becomes the floor masses `sulfide` and `oxide` of the `Reservoir`.
  - What floats dissolves again where the melt is undersaturated. The pool's mass is not reduced by the phases (flagged).
- The magnetite crisis emerges: an andesite at FMQ + 1.5 grows magnetite near 1110 °C, falls to FMQ + 1.1 and saturates in sulfide near 1030 °C, which strips Cu.
- Eruption: a reservoir books what leaves with the lava (`erupted`), the floating phases' share included. Sheets (`Dike`, `Sill`) have no floor masses yet.
- A body that ends: a merged body's phases go to its heir. Otherwise what floats is spread into its cells (disseminated, not ore). Its floor masses stay at its floor cell as `FrozenFloor` in the volcano's `floors`. (Replaced by `ore.cells` in step 12.)
  - Until step 12 books `ore.cells`, that list is the ledger. A body that melts the floor cell again takes the masses back into its melt ("remelting of ledger ore").
- The hot-zone closure now saturates sulfide and Ti-magnetite too. **Deviation:** its fO2 is held at the primary melt's (an open, long-lived system; flagged), since closed it fell below FMQ − 4.
  - FeO now falls after oxides saturate: about 6.7 wt% at 60 wt% SiO2 (step 9 had 12).
  - Sulfide saturates near 52 wt% SiO2 and strips the chalcophiles: at 60 wt% Cu is about 10 ppm, Au and Pt + Pd near 0. Real arc andesite has 30–60 ppm Cu and about 1 ppb Au. Arc sources have MORB's fO2 here and nothing in the crust oxidises them, so arc magma saturates early. Flagged.

Step 12, 2026-12-11:
- Kinds and palette entries for magmatic ore, by mineral and host: magnetite, Fe–Ni sulfide, chromite, copper and gold, each light and dark, and MASSIVE_ORE (`raw_iron_block`). All rock to the fields with the ORE row; massive ore has its own row (flagged).
  - Natural `copper_ore`, `gold_ore`, their deepslate variants and `raw_iron_block` now read back as those kinds, not ORE. Vanilla iron ore stays ORE: it is no one mineral.
- `express/OreTable`: the host family by kind, with ids read as their natural kind. Dark: deepslate, tuff, basalt, smooth basalt, blackstone, hornfels and the dark rock Typhon writes. Light: stone, granite, diorite, andesite and the light rock. Sandstone and quartzite take none. Also the block counts (see "How big").
- `ore.cells` (`plumbing/OreCell`): per cell the sulfide and oxide its blocks stand for (kg of Fe, Ni, Cr, Cu, Au, Pt + Pd, S) and, per mineral, the blocks planned and written.
  - **Deviation:** it is kept inside the `magma.cells` sections (layer version 5), not as its own region layer. The ore sits on the magma cell index, and block expression already has those sections open where it writes the pluton. A section with ore is never pruned.
- Booking: when a body ends without an heir, `PlumbingWorld.book` lays its floor masses' blocks in its cells, lowest first and nearest the floor cell first, as many to a cell as the cell writes as rock. Order from the floor up: massive sulfide, Fe–Ni sulfide, copper, gold, massive oxide, magnetite (flagged: the sulfide liquid drains through the crystal pile).
  - `FrozenFloor` and the `floors` list in volcano.json are gone.
- Writing: block expression writes the booked ore once its cell is rock, in a pass of its own after the rock's receipts are in. The variant is that of the rock the cell froze to, so ore in a gabbro body is the deepslate variant where the wall was stone.
  - **Deviation:** not in the same `put` as the rock. The section pass writes the rock first and the ore after it, both in the MAGMA class (natural ground only), so the ALTER budget problem above does not arise.
- Remelting returns the unwritten share by block count (flagged: a massive block holds more than a block at a grade).
- Chromite: entries exist, with `stone` and `deepslate` as stand-ins and mod blocks for the mod. No chromite phase forms yet, so no chromite block is planned; the oxide's Cr is booked.
  - **Deviation from decision 3:** the stand-in is always `stone` or `deepslate`, not the base block of the body's rock. A palette entry has one vanilla id, so chromite in granite shows as stone. One chromite kind per host block would do it. Open for the owner; it shows only once a chromite phase exists.
- Not built: ore in wall rock (`OreTable` by id is ready for it, with the PENDING state), fluid deposits, floor masses of sheets, the `ores.*` knobs.

Step 13, 2026-12-11:
- `fabric/.../TyphonBlocks`: one block and BlockItem per mod id of the palette (20), registered with their `ResourceKey`, in the creative tab of natural blocks.
  - Properties are those of the vanilla stand-in, so mining costs the same in both setups. Exceptions: charred wood is an oak log (axe, burns), chromite ore is iron ore of its host.
  - These three do not mine as their stand-ins (`coal_block`, `stone`, `deepslate`), so a client could not predict the server's mining. A modded client of a server in the mode, or of Paper, shows them as the stand-in (`TyphonBlocks.minesAsStandIn`).
  - `typhon:ash` is a falling full block that does not harden in water. Not layered yet (the ash-fall stage).
  - **Deviation:** the reserved blocks (pumice, red scoria, peridotite, skarn, sinter, argillic, residual silica) are not registered. They have no kind or palette entry yet, and their look depends on their stage.
- Assets and data come from Fabric API datagen (`TyphonDataGenerator` in the client source set, `./gradlew :fabric:runDatagen`). The output in `fabric/src/main/generated` is committed. The hand-written `en_us.json` went into the generator.
  - Models are plain cubes; the charred log is a log (side and end texture). Ore has one full texture per host, not an overlay `ModelTemplate`.
  - Loot: each block drops itself, magnetite and sulfide ore drop raw iron as vanilla iron ore does.
  - Tags: a tool tag each, `needs_stone_tool` for ore, `base_stone_overworld` for rock, `iron_ores` for magnetite and sulfide ore, and the `c:` ore tags.
  - **Needed for the mode:** tag entries are optional and each loot table has a `fabric:registry_contains` load condition. The data files load in the mode while the blocks do not exist; a required entry would void the whole tag, and a loot table naming an unknown item fails the load.
- Textures: `tools/textures/placeholders.py` draws 16 × 16 placeholders from a short description of each rock (colour, grain, banding, vesicles, minerals). Each PNG carries a "PLACEHOLDER" text chunk. To be replaced by drawn art.
- The mode is `"vanillaCompatibility"` in `config/typhon.json`, or the system property `typhon.vanillaCompatibility`. The client (single-player) is always native; a dedicated server is in the mode unless the file says false.
  - In the mode no `typhon:` block is registered. Core writes the stand-ins and books them in `palette.cells`.
  - Outside it `FabricWorld` writes the mod block of a kind (`Palette.modPlaced`), which reads back as its kind. `HostWorld.placesStandIns` tells `PaletteWorld` to book nothing then.
- `/typhon palette vanilla [world]` (`FabricPaletteConversion`, Fabric only):
  - loaded chunks at once: sections whose palette lacks every mod block are skipped (`maybeHas`);
  - saved chunks in the background, within the tick budget: the region headers list them, the saved section palettes are read off-thread, and only full chunks that name a `typhon:` id are loaded and written;
  - each block becomes `Palette.vanillaOf` its mod id and is booked in the store, so it still reads back as its kind;
  - **Flag:** the mod's ash keeps no silica class, so it goes back as the intermediate (grey) entry.
  - It does not stop later writes of mod blocks: remove the mod or turn the mode on after it. The reply says so.
  - The Paper plugin does not offer it: it never places mod blocks.
- Game tests (13 per run, two runs):
  - `runGameTest` registers the blocks (`-Dtyphon.vanillaCompatibility=false`) and checks blocks, items, loot and tool tags; what the mode writes, by switching core's writes to the stand-ins (no `typhon:` id in the area, each block reads back exactly, contact hornfels is deepslate); and that the conversion leaves no `typhon:` id.
  - `runGameTestVanillaCompat` runs the same tests in the mode: no `typhon:` block is registered and the server starts with the generated data.
  - Owner question 7: a saved chunk whose palette names an unknown id loads that entry as air.
- Not tested:
  - Removing the mod from a whole world, with Fabric's own registry handling. By hand: in single-player, `/setblock ~ ~ ~ typhon:dacite`, save and quit, remove the Typhon jar, open the world. Expect air there and "Recoverable errors when loading section" in the log. Again with `/typhon palette vanilla` run first: expect andesite.
  - A modded client (blocks registered) joining a server in the mode (D3 in `docs/ai/community-frameworks.md`).

Step 14, 2026-12-11:
- Core: `visual/PaletteSection` (the message), `PaletteCells.sectionsNear` and `clientSection`, the feed's `palette` pass, and `visual/PaletteOverlay`, the client's bookkeeping (what a block is shown as, and what to set when a section's entries change). Details under "Sending" and "Showing the mod block on the client".
- Fabric client: `ClientPalette` and `ClientLevelMixin` (in `typhon.client.mixins.json`).
- Fabric server: `FabricAsh`, `ConcretePowderBlockMixin`, `FallingBlockEntityMixin`. Details under "Ash on Fabric". Paper needed no change: the feed sends on its channel too.
- Tests:
  - core `PaletteSectionTest`: the wire at every index width and broken messages; what the store gives a client (two ash classes are two vanilla blocks with one mod block); the feed sends a section once per change, clears an emptied one, and sends vanilla clients nothing; the swap bookkeeping (show, swap in, revert, a block the client lacks).
  - game tests (15 per run): a stand-in near a player who said hello goes out as `PALETTE`, a vanilla client gets nothing; our powder stays powder when water comes next to it, and sinks through water to the bottom with its entry, while powder that is not ours sets.
- Not tested: a live client, Sodium, and D3 (as above).

Step 15, 2026-12-11:
- Core: the axis argument on `HostWorld.place` and `BlockWriter.place`, `LavaField.axis` and `side`, `baseY` in `lava.ground`. Details under "Column axis".
- Paper: `TyphonHost` sets an `Orientable` block's axis through `TyphonBlocks.setBlockDataFromCore`. Fabric: `FabricWorld.oriented`.
- Tests: `LavaFieldTest.columnsStandAtRightAnglesToTheNearestCoolingSurface` (a pond in a walled pit: upright in the middle, flat beside each wall, upright at the top and base), `aThinFlowStandsUpright`, `BlockWriterTest.aBlocksAxisReachesTheHostWithIt`, and a game test step: basalt placed along x lies along x, water ignores the axis.

Review fixes, 2026-12-11:
- Ti-magnetite saturation without the second (1 − u), and Fe3+ booked by u when oxide dissolves (see steps 10 and 11).
- Disseminated sulfide counted once (see "How big").
- `palette.cells`: refused blocks are not booked, and a block changed by anything but core loses its entry (see "Keeping it in sync").
- Fabric client: `ClientPalette` keeps the level its overlay is for, and clears it when a chunk or block of another level arrives, before the client's next tick.
- Tests: `SegregationTest.magnetiteSaturatesAtItsAnchorsAndNotNearTheLiquidusOfPlainBasalt`, `tiMagnetiteDissolvesAsItGrew`; `OreTableTest.disseminatedSulfideIsCountedOnce`; `PaletteCellsTest.aBlockTheHostRefusedKeepsWhatItWas`, `aBlockChangedByAPlayerLosesItsEntryEvenWithTheSameId`, `aLateChangeLeavesANewerBooking`; game test `powderPlacedWhereOurAshWasHardens`.

Products G1, 2026-12-14:
- `HostWorld.place` takes a silica class per block (`Palette.SilicaClass` ordinal; null is all
  `NONE`). `BlockWriter.place(..., axis, silica)` carries it; `PaletteWorld` books the class.
- `Palette.placedId(kind, class)` is the vanilla id; Paper `TyphonHost` and Fabric `FabricWorld` build
  their block tables from it by kind and class. A classed kind given `NONE` where its classes differ
  (ash) is refused with an error, as before.
- So core can place `ASH` by composition. In the mode each class is its own powder and the store
  keeps the class. Outside it the mod's `typhon:ash` still drops the class (flag stays, see
  `Palette.vanillaOf`).
- Lava does not pass a class: its obsidian is one block for every class, and booking it would grow
  the store for nothing.
- Tests: `PaletteCellsTest.ashOfEachClassReadsBackWithItsClass`, game test
  `ashIsPlacedByItsSilicaClass`; for the dike axis `BlockExpressionTest.aFrozenDikesColumnsStandNormalToItsWalls`
  and `theSheetAxisIsNormalToTheWalls`.

Each step is small and leaves the build green.

1. Core `Palette` table for today's kinds. Both hosts build their maps from it. No change in placed blocks. Test: every non-void kind has density > 0.
2. Read-back rule and the ASH split: add TUFF and HYALOCLASTITE (silica class) with `RockTable` rows; one natural kind per id (granite to GRANITE, tuff to TUFF, smooth basalt to BASALT); hyaloclastite takes over the water quench at every silica.
3. `palette.cells` store on Paper with the receipt write and lazy id check. Read-back becomes exact for stand-ins.
4. DACITE, PILLOW, the TAS line with estimated alkalis, and the per-block glass rule in `LavaRheology` and `LavaField`.
5. Grain classes for intrusions and sheets; the naming function; DOLERITE, MICRODIORITE, GRANODIORITE, MICROGRANITE; per-block sheet silica, dropping the default of 58; the geyser plug.
6. Alterations keyed on kinds; HORNFELS (NaN silica) and QUARTZITE through CONTACT; corrected BAKE rules.
7. Paper legacy: remove the Router override; route `VolcanoComposition` to the palette; stop `removeOre`; move the gamey picks to the gamification list.
8. `Magma.Metals` and the `Section` arrays, with JSON. Carried by mixing only; no behaviour change.
9. Source partial melting and the deep-fractionation closure.
10. Partition in `settle`, metals in assimilation, metal loss to fluid, remelting of ledger ore.
11. `PhaseModel` saturation functions and the S6+/S2− ratio; Fe3+ mass balance at magnetite; sulfide floor mass with settling; then oxide floor mass.
12. `ore.cells` additions and booking at freeze; ore entries placed in the pluton `put`; `OreTable` for wall rock; the write behind the gate decided in question 1.
13. Fabric blocks and assets; the mode as an install config; the conversion command over section palettes.
14. Fabric side of the store, side channel, and client-side block replacement (after 13, with its own compatibility check).
15. An axis argument on `HostWorld.place`, so basalt columns stand at right angles to the cooling surface. Without it they stay axis Y. Done for lava, and for dikes and sills in products G1; see "Column axis".
16. Reserved kinds (pumice, scoria and clinker, ash fall, ash welding, sinter, argillic, residual silica, skarn, peridotite) come with the stages that produce them.

Steps 1–7 and 8–12 are independent tracks. Steps 13–14 depend on 1 and 3. Step 14 depends on 13.

## Tests

- Every placeable entry has a vanilla id that resolves on both hosts (`Material.matchMaterial`, `BuiltInRegistries.BLOCK`), and every stand-in entry has a mod id.
- Every non-void kind has a `RockTable` row with density > 0.
- Read-back: with the store, each placed entry reads back exactly; with the store cleared, each id reads as its natural kind.
- Store: an entry whose block was changed by a non-core write is dropped on read.
- TAS: 51, 53, 64 and 73 wt% freeze to BASALT, ANDESITE, DACITE and RHYOLITE.
- Glass: the interior of a degassed rhyolite flow below the carapace is OBSIDIAN where the rate passes; a basalt block on dry land is never OBSIDIAN.
- Under water: silicic lava with high fragmentation gives felsic HYALOCLASTITE; coherent basalt gives PILLOW.
- Grain: a 10 m sill freezes fine or medium, a 100 m body coarse, with the calibration bodies in their known classes.
  - As built: a 100 m body is medium (see the grain rules); the 300 m Palisades sill is coarse.
- CONTACT: stone becomes hornfels, sandstone in the inner aureole quartzite, granite and gabbro stay.
  - As built: `PaletteCellsTest.contactRockIsPlacedByKindAndReadsBackExactly`, and the grades in `AlterationTableTest`.
- Batch melting reproduces the source numbers: Ni stays, Cu and Au jump at F_exh.
- Mass balance: metals summed over pool, cumulate, floor masses, fluid and lava stay constant through `settle`, saturation and eruption.
- Magnetite crisis: an oxidised melt that crystallises magnetite drops in fO2 and reaches sulfide saturation.
- Barren case: frozen basalt with no saturation writes no ore.
- Sulfide case: assimilating S-bearing rock in a sill makes a sulfide floor mass: iron at the base, copper at the top, margins and footwall.
- Host variant: ore inside a gabbro body is `deepslate_X_ore` even where the wall was stone; ore in a stone wall is `X_ore`.
- Gate: with writing off, `ore.cells` fills and no ore block appears; turning it on writes the booked ore.
  - Replaced by decision 1: ore is written with `reward.ores` off, and on it makes the supply fertile (`BlockExpressionTest`, `TectonicClassifierTest.theRewardLayerMakesTheSupplyFertile`).
- Fabric gametest: in the mode, the world holds no `typhon:` ids and the store lists the stand-ins; the conversion command leaves no `typhon:` ids.

## Owner decisions of 2026-12-11

These answer the open questions. Where the text above differs, this section wins.

1. **Magmatic ore is normal physics.** Sulfide and oxide segregations are always written as ore blocks. Ordinary basalt never becomes ore (the old implementation's limit). `reward.ores` no longer gates physical ore: when it is on, it adds a reward layer on top, by making deep plumbing of "rich" (fertile) magma more likely. `docs/ai/ore-genesis.md` must follow this.
2. **Source melting degree F and fO2 come from `deep.province`.** Better still, infer the tectonic setting (arc, rift, hotspot, craton...) from the Minecraft world where possible, and implement one inference. The setting stays overridable per world and per volcano.
3. **Chromite:** recorded in the ledger. On vanilla it is filled in with `deepslate` or the base block of that body's rock, not an ore block. The mod shows `typhon:chromite_ore`.
4. `raw_iron_block` for massive magnetite or sulfide: accepted.
5. Mod ore blocks: two host textures each (light and dark): accepted.
6. Vanilla-compatibility mode on for dedicated servers, singleplayer always native: accepted.
7. **Loose ash on vanilla: concrete powder by silica class.** Our ash must not turn into concrete in water: block the vanilla hardening for ash we placed (Paper: cancel the form event for positions in `palette.cells`; Fabric: the same through a mixin or the store).
8. Pumice on vanilla: `white_concrete_powder`.
9. Hornfels on vanilla: `deepslate`.
10. The v0 picks go to the gamification list, **except** the coal block for burnt trees: that was the vanilla representation of trees charred by pyroclastic flows, and stays as the vanilla stand-in for charcoal (charred wood). The mod gets its own charred-log block.
11. Medium-grained kinds: three mod blocks (dolerite, microdiorite, microgranite).
12. **Do not reinvent the wheel.** Where a datapack, Fabric API or an existing vanilla-compatibility framework (for example Polymer on Fabric) does a part of this, use it instead of our own mechanism.

## Sources

- Le Bas et al. 1986, J. Petrol. 27:745 (TAS); Middlemost 1994, Earth-Sci. Rev. 37:215 (plutonic names, verify).
- McDonough & Sun 1995, Chem. Geol. 120:223 (primitive mantle).
- Hamlyn & Keays 1985; Lee et al. 2012, Science 336:64 (sulfide exhaustion, arc Cu, V/Sc source fO2).
- Mungall 2002, Geology 30:915 (oxidised melts and Cu–Au).
- Mungall & Brenan 2014, GCA (sulfide partition).
- Campbell & Naldrett 1979, Econ. Geol. (R factor).
- Hart & Davis 1978, EPSL 40:203 (Ni in olivine).
- Smythe, Wood & Kiseeva 2017, Am. Mineral. 102:795; Fortin et al. 2015, GCA (SCSS).
- Jugo 2009, Geology (sulfate); Jenner et al. 2010, J. Petrol. 51:2445 (magnetite crisis).
- Irvine 1975, 1977 (chromitite).
- Knipping et al. 2015, Geology 43:591 (Kiruna flotation, not used).
- Rudnick & Gao 2003, Treatise on Geochemistry (crust).
- Candela & Holland 1984; Zajacz et al. 2008 (fluid partition).
- Sillitoe 2010, Econ. Geol. 105:3 (porphyry).
- Annen et al. 2006, J. Petrol. (hot zone).
- Source melting as built (step 9; all verify): Gale et al. 2013, G-cubed 14:489 (MORB mean); Klein & Langmuir 1987, JGR 92:8089; Kelley et al. 2010, J. Petrol. 51:1711; Herzberg & Gazel 2009, Nature 458:619; Frost & McCammon 2008, Annu. Rev. Earth Planet. Sci. 36:389; Cottrell & Kelley 2011, EPSL 305:270; Wallace 2005, JVGR 140:217; Crisp 1984, JVGR 20:177; Mavrogenes & O'Neill 1999, GCA 63:1173; Kiseeva & Wood 2013, EPSL 383:68; Sisson et al. 2005, Contrib. Mineral. Petrol. 148:635; Hirose & Kushiro 1993, EPSL 114:477.
- Steps 10 and 11 (verify): Li & Ripley 2005, Mineral. Deposita 40:218 (SCSS); Jugo et al. 2010, GCA 74:5926 (S6+/ΣS); Kress & Carmichael 1991, Contrib. Mineral. Petrol. 108:82 (Fe3+/Fe2+); Toplis & Carroll 1995, J. Petrol. 36:1137 (magnetite saturation); Buddington & Lindsley 1964, J. Petrol. 5:310 (Ti-magnetite); Naldrett 2004 (sulfide S); Webster 1992, Shinohara 1989 (Cl fluid/melt).
- Cashman & Marsh 1988, Contrib. Mineral. Petrol. 99:292; Cashman 1993, Contrib. Mineral. Petrol. 113:126 (crystal growth, verify).
- Vetere et al. 2015, Earth-Sci. Rev. 150:25–44 (glass-forming ability, critical cooling rate).
- Fink & Manley 1987, GSA Spec. Pap. 212 (rhyolite flow structure).
- Quane & Russell 2005, Bull. Volcanol. (welding, verify).
- Fournier 1977, Geothermics (quartz geothermometer, verify).
- Keweenaw copper: [USGS age study](https://pubs.usgs.gov/publication/70206764); [MDPI Minerals 12:474](https://www.mdpi.com/2075-163X/12/4/474).
- Scoria and tephra: [USGS glossary](https://www.usgs.gov/volcanoes/glossary); [SDSU tephra](https://volcanoes.sdsu.edu/Tephra.html).
- Palagonite: [sideromelane alteration, Clays and Clay Minerals](https://cambridge.org/core/journals/clays-and-clay-minerals/article/very-lowtemperature-alteration-of-sideromelane-in-hyaloclastites-and-hyalotuffs-from-kilauea-and-mauna-kea-volcanoes-implications-for-the-mechanism-of-palagonite-formation/DB502EB19B01DC9CDB78198A0EA58928).

Most of these are cited from memory (verify) and were not fetched for this note.
