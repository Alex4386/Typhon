[<  Return to Typhon Docs](/DOCS.md)  
[<< Return to Volcano Docs](./index.md)  

# Ecological Succession

Plants come back on ground an eruption killed. How fast depends on the age of the ground, what it
is made of, the climate, and how far it is to plants that survived. Nothing is drawn at random, and
there is nothing to trigger by hand. It works the same under the plugin and under the Fabric mod.

<img src="/.github/docs/volcano/assets/succession.png" width="400" />

## What kills plants

- Lava, debris avalanches and deposits that land hot kill everything they cover.
- Fresh ash kills by its real thickness: 10 cm kills moss and lichens, 30 cm grass and most shrubs,
  70 cm trees. Under thinner ash the plants live on.
- Hot ground, volcanic gas and pyroclastic surges kill plants where they reach.

## What grows back

Each kind of plant comes back on its own, so the order is not fixed. On new lava it usually goes:

1. Moss: a moss carpet, or the mossy form of cobblestone and stone bricks.
2. Soil: volcanic rock and ash turn to coarse dirt.
3. Grass: grass blocks and short grass.
4. Shrubs and trees: the ones the biome grows itself.

Nothing grows on blocks a player placed.

## What makes it faster or slower

- **Climate**: warm, wet biomes are fastest. Cold or dry ones are several times slower; dry ground
  can stay moss for a very long time.
- **Ground**: fine ash and old soil green faster than lava or coarse scoria.
- **Survivors**: ground next to surviving plants greens first. Trees spread over tens of metres,
  shrubs hardly at all.
- **Heat and gas**: hot ground and volcanic gas hold it back. When they are gone, it catches up at
  once.
- **Tree line**: where the growing season is too cold or too short, no new trees grow. Grass and
  shrubs still do.

With the default `speed.succession` (10), grass covers new lava in a warm biome in about a month of
server uptime, and forest takes most of a year. A chunk that was not loaded catches up when it
loads.

## Settings

`speed.succession` is set per world (see [settings](/.github/docs/settings.md)):
```
/typhon settings world [world] speed.succession <speed>
```
0 stops plants coming back. Lowering it never takes plants away again.

The inspect tool's `plants` layer shows what grows at a block and what holds it back (see
[inspect](/.github/docs/inspect.md)).
