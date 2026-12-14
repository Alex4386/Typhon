> This note may be out of date. The source comes first: read the code (ours, Minecraft's, the
> libraries') before acting on anything here.

# Eruption column and ash cloud at true scale with post effects

Research of 2026-12-14 for owner decision 2 of the products stage (`products-research.md`,
"Owner decisions of 2026-12-12"): physics and fallout at true height, the column and ash cloud
shown at true scale with post effects; display compression only if that fails.

Target: Minecraft 26.3 (Paper 26.3 build 273, Fabric API rendering-v1 27.3.4, the versions in
our Gradle cache). 26.4 is mentioned where it differs.

Markers:
- **verified**: checked in a primary source (our 26.3 jars, official notes, library source).
- **verify**: from a secondary source, or an inference; test it before building on it.

## Summary

- Vanilla: true scale is possible. 26.3 added `/posteffect` and a clientbound packet, so the
  server can switch a resource-pack post effect on per player. A post pass can read scene depth
  and knows the camera position, so it can raymarch a column of any height. It does not need
  chunks or entities out to that distance.
- The hard part on vanilla is data. A post pass gets only constant uniforms from its JSON. Plume
  numbers and the camera rotation must reach it through pixels written by core shaders (marker
  entities). This is a known community technique, but unsupported, and Mojang changes the
  shader format almost every version.
- Mod: our own volumetric pass on Fabric API `LevelRenderEvents`, raymarching a density volume
  filled from the plume and `ASH_FIELD` messages. Veil and Satin have no 26.x build; Iris keeps
  an unassigned custom pipeline's own shader.
- Display-compression impostors are not needed as the main path. Keep them as the fallback for
  clients that refuse the pack or whose shaders fail.

## Vanilla: what a 26.3 resource pack can do

### Post effects

- Files: `assets/<ns>/post_effect/<name>.json`, shaders in `assets/<ns>/shaders/post/`
  (verified: 26.3 client jar).
- Built-in effects in 26.3: `blur`, `creeper`, `entity_outline`, `invert`, `spider`
  (verified: 26.3 client jar). `end_of_frame` runs after the world and before the GUI if a pack
  defines it (verified: field `GameRenderer.END_OF_FRAME_POST_EFFECT`; wiki "Shader").
- `transparency` (Fabulous) is gone: replaced by order-independent transparency in 26.3
  snapshot 2 (verified: wiki; no `transparency.json` in the 26.3 jar). Packs that hooked it,
  like ShaderSelector, broke.
- Format (verified: `PostChainConfig` records in the 26.3 jar):
  - pass: `vertex_shader`, `fragment_shader`, `inputs`, `output`, `uniforms` (uniform blocks
    with constant values only);
  - target input: `sampler_name`, `target`, `use_depth_buffer`, `bilinear`;
  - texture input: a static texture from the pack (`location`, `width`, `height`, `bilinear`);
  - internal target: optional fixed `width`/`height`, `persistent`, `clear_color`.
- Default uniform blocks bound to every post pass: `Projection` (orthographic during post),
  `Fog`, `Globals`, `Lighting` (verified: `RenderSystem.bindDefaultUniforms`). `Globals` holds
  `CameraBlockPos`, `CameraOffset`, `GameTime`, `ScreenSize` (verified: `globals.glsl`).
  `Fog` holds fog colour and the environmental and render-distance fog ranges.
- Not bound: the view rotation and the perspective projection. A post pass cannot turn a pixel
  into a world ray by itself (verified: the bound blocks above).
- Readable targets: only `minecraft:main` (colour and depth) and `minecraft:entity_outline`
  (verified: `LevelTargetBundle`). Depth is reversed since 26.2 snapshot 1 (wiki, verify on use).
- Several effects stack: the client keeps a list (`requestedPostEffects`,
  `appliedPostEffects`) and applies them after the world, before the GUI (verified:
  `GameRenderer`).

### Triggering a post effect from the server

- `/posteffect add|remove|clear|list` added in 26.3 snapshot 3, in the 26.3 release
  (verified: wiki "Commands/posteffect", wiki "Java Edition 26.3"; `PostEffectCommand` in the
  26.3 jar). Permission level 2.
- Packet: `ClientboundPostEffectsPacket(List<Identifier>)`, in the common protocol, so it
  replaces the whole list (verified: 26.3 jar).
- Paper API: `io.papermc.paper.entity.PlayerPostEffects` with `values`, `set`, `add`,
  `remove`, `clear`, `update` (verified: paper-api 26.3 build 273). Reaching it from `Player`
  is not checked (verify).
- Fabric server: send the packet or call the command source; no API needed.
- The server cannot know if the effect applied: the shader lives in the client's pack (verified:
  wiki 26.3 page). Mojang's notes say shaders stay subject to change (verify: quoted in search
  results of the official snapshot article, which did not load here).
- Older triggers are now unnecessary: spectating a creeper, spider or enderman sets one fixed
  effect (verified: `GameRenderer.checkEntityPostEffect`); the glowing effect drives
  `entity_outline`.
- Biome and timeline fog and sky colours (datapack environment attributes) reach the `Fog`
  block. They are a coarse channel and already planned for the sulfate veil
  (`docs/ai/community-frameworks.md`). They also tint everything, so they cannot carry raw data.

### Core shader overrides

- A pack may replace any `shaders/core/*` program (entity, text, particle, block, terrain,
  sky, clouds, ...). The wiki calls this "not an intended or supported feature" (verified:
  wiki "Shader").
- Renames happen nearly every version: `text*` merged into `text` in 26.2, `world_border` in
  26.3, `blit_depth` added in 26.3-pre1 and replaced in 26.4 (verified: wiki "Shader"). Expect
  to fix the pack for each Minecraft version.
- Core programs see `ProjMat` and `ModelViewMat` (verified: `projection.glsl`,
  `dynamictransforms.glsl`).

### Getting simulation data into the post pass

The known technique (ShaderSelector, MIT, written for 1.21.2; verified: its README):
1. Draw a marker with a reserved colour.
2. A core shader spots the colour, moves the marker's vertices to a fixed screen pixel block,
   and writes data there (values, or the matrices it can see).
3. The post pass reads those pixels from `minecraft:main`, decodes them, and copies them into a
   persistent internal target so they survive frames without a marker.

For Typhon this would be:
- one virtual `text_display` per player near the camera, with `width`/`height` 0 so it is never
  frustum-culled (verified: wiki "Display" says the cull box defaults to 0; that 0 means "never
  culled" is verify);
- each character coloured `#RRGGBB` carries 24 bits; a line of N characters is N pixels
  (verify: that text in 26.3 is drawn opaque and not through OIT);
- the core `text` shader writes `ModelViewMat` and `ProjMat` (the camera rotation) and the
  data pixels; the post pass rebuilds the world ray per pixel from them and `Globals`
  camera position;
- the plume block: per active column a few dozen floats (vent position, centreline samples,
  neutral height, umbrella radius and thickness, wind, ash and water mass fluxes). A coarse
  column-integrated ash map from `ASH_FIELD` fits in a few hundred characters more.
- Updates are entity metadata packets sent only when values change (small; measure).

Raymarch in the post pass:
- Density from the plume model on the GPU (integral-plume centreline plus umbrella), and from
  the ash map below; extinction from ash concentration and grain size, colour from the ash and
  water ratio (see "Steam versus ash" in `docs/ai/mod-experience-ideas.md`).
- Stop each ray at scene depth, so terrain and blocks occlude the column. Sky pixels have no
  geometry, so the column shows at any height and distance, beyond render distance.
- Fixed-size internal targets give a low-resolution march; a persistent target allows temporal
  reprojection. Cost is GPU-only; nothing on the server tick.

Limits:
- Unsupported and fragile: core shaders and post formats changed in 25w07a, 25w16a, 25w31a,
  26.2 and 26.3 (verified: wiki "Shader"). Each Minecraft update needs pack work.
- Pack conflicts: another server pack or a client pack that overrides `text` breaks the data
  channel. Iris disables vanilla core shaders while a shader pack is on (verify).
- Clients may decline the pack. Then they get the fallback.
- Translucent geometry (water, glass, particles) goes through OIT; how depth from OIT surfaces
  shows in `minecraft:main` depth is not checked (verify).
- Distant Horizons draws far terrain with its own depth (verify): far LOD terrain may not
  occlude the column.

## Mod (Fabric)

### Libraries

| Library | 26.x build | License | Use |
| --- | --- | --- | --- |
| Iris (API v0) | yes, 26.1 to 26.4 | LGPL-3.0 | compileOnly; `isShaderPackInUse`, `assignPipeline` |
| Veil (FoundryMC) | no, 1.21.1 only | LGPL-3.0 | no |
| Satin (Ladysnake) | no, up to 1.21.4 | LGPL-3.0 | no |
| Fabric API rendering-v1 | yes | Apache-2.0 | yes, `LevelRenderEvents` |

Versions verified on the Modrinth API on 2026-12-14. Veil has a JSON post pipeline and
framebuffers, the closest fit, but no port; check again later.

Fabric API 26.3 `LevelRenderEvents` has `AFTER_OPAQUE_TERRAIN`, `COLLECT_SUBMITS`,
`AFTER_SOLID_FEATURES`, `AFTER_TRANSLUCENT_FEATURES`, `AFTER_TRANSLUCENT_TERRAIN`,
`AFTER_RENDER_PASS`, `END_MAIN` and more (verified: fabric-rendering-v1 27.3.4). No sky, fog or
cloud hook.

### Iris

- `assignPipeline(RenderPipeline, IrisProgram)` maps a mod pipeline to a pack program; then the
  pack's shader replaces ours (verified: Iris `26.3-new` source, `IrisApi`, `IrisPipelines`).
- An unassigned pipeline keeps its own compiled shader under a pack (verified:
  `MixinShaderManager_Overrides` only overrides when a key is found).
- Iris has no API to add our own composite pass. What our shader writes into Iris's targets,
  and which depth it sees, is not checked (verify in a dev client with Complementary and BSL).
- No Iris code references vanilla `PostChain` or post effects on its default branch (GitHub code
  search); so `/posteffect` likely still runs under Iris (verify).

### Volumetric pass

Built 2026-12-15 as a first version (`ColumnRenderer`; products P1 "Mod display"): an analytic
column from the plume record, not a density texture; no `ASH_FIELD` yet, no temporal
accumulation, and particles under Iris instead of the proxy box. The plan below is the target.

- Data: the plume record and `ASH_FIELD` from visual protocol v5. Upload a coarse 3D density
  texture (ash concentration, water fraction) around the volcano, plus the plume parameters as
  a uniform block. Rebuild the texture off the render thread when a message arrives.
- Pass: a fullscreen draw in a custom `RenderPipeline` at `END_MAIN` (or after translucent
  features), reading the depth of the main target. March from the camera to scene depth or to
  the volume exit.
- Under Iris: draw a proxy box around the volume with the raymarch in its fragment shader, left
  unassigned, so hardware depth test does the occlusion. Fall back to impostors if a pack
  breaks it (verify).
- Cost: GPU only. Plan for a half or quarter resolution march with blue-noise jitter, temporal
  accumulation and depth-aware upsampling; 32 to 64 steps per ray with early exit at
  transmittance near zero. Measure frame time on the dev client; no numbers yet.
- The vanilla pack's shader code can be shared with the mod's pass, so both show the same
  column.

## Fallback: display-compression impostors

Only for clients without the pack, or when the post effect fails:
- virtual `block_display` or `text_display` quads, as in `docs/ai/community-frameworks.md`
  ("Vanilla fallbacks");
- entity view range and render distance (at most 32 chunks) cap what can be shown, so a
  2000-block column needs a display compression factor; this is a presentation setting with its
  own toggle (owner decision 2), not physics.

## Recommendations

Vanilla:
1. Ship `typhon:eruption_column` as a post effect in the optional server pack. Turn it on per
   player with `PlayerPostEffects` (Paper) or `ClientboundPostEffectsPacket` (Fabric) while a
   column is in range, off otherwise.
2. Feed it through one per-player virtual `text_display` and a core `text` override, as above.
3. Build a test first: a pack that draws a fixed analytic column from marker data on 26.3, on a
   vanilla client against the Paper test server. If the data channel cannot be made reliable,
   switch to the impostor fallback with display compression.
4. Pin the pack to one Minecraft version; budget pack fixes for every update.

Mod:
1. Our own raymarch pass on `LevelRenderEvents` with a custom `RenderPipeline`; no Veil or Satin.
2. Iris: proxy-box geometry, unassigned; test with two popular packs.
3. Share the density and lighting GLSL with the vanilla pack.

## Sources

- Minecraft Wiki, Shader: https://minecraft.wiki/w/Shader
- Minecraft Wiki, Commands/posteffect: https://minecraft.wiki/w/Commands/posteffect
- Minecraft Wiki, Java Edition 26.3: https://minecraft.wiki/w/Java_Edition_26.3
- Minecraft Wiki, Display: https://minecraft.wiki/w/Display
- Minecraft 26.3 Snapshot 3 (official): https://www.minecraft.net/en-us/article/minecraft-26-3-snapshot-3
- Local jars: `minecraft-clientonly-deobf-26.3.jar`, `minecraft-common-deobf-26.3.jar`,
  `paper-api-26.3.build.273-stable.jar`, `fabric-rendering-v1-27.3.4` (Gradle cache)
- ShaderSelectorV3: https://github.com/HalbFettKaese/ShaderSelectorV3
- Iris source (`26.3-new`): https://github.com/IrisShaders/Iris
- Iris on Modrinth: https://api.modrinth.com/v2/project/iris
- Veil: https://github.com/FoundryMC/Veil, https://api.modrinth.com/v2/project/veil
- Satin: https://github.com/Ladysnake/Satin, https://api.modrinth.com/v2/project/satin-api
