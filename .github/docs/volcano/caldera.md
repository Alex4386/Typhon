[<  Return to Typhon Docs](/DOCS.md)  
[<< Return to Volcano Docs](./index.md)  

# Caldera Formation

Calderas are massive volcanic depressions formed when a volcano empties its magma chamber during an eruption and the unsupported summit collapses inward.

## Formation Process

Calderas form through this sequence:
1. Volcano builds up through repeated eruptions
2. Magma chamber partially empties during a massive eruption
3. Without support, the summit collapses into the emptied chamber
4. The resulting depression can be many times wider than the original crater

Typhon simulates this geological process.

## Caldera Lakes

Many calderas fill with water over time, breaching local water tables to form lakes.

Typhon allows you to configure whether your caldera will form a lake.

## Creating a Caldera

These commands are the Paper plugin's. In dynamics mode a caldera also forms by itself when the roof
of a drained reservoir founders.

### Starting a collapse

1. If the vent had a caldera before, clear it first:  
   `/volcano <v> vent <vent> erupt collapse cancel`

2. Start the collapse with its size:  
   `/volcano <v> vent <vent> erupt collapse start <radius> [depth]`

   - `<radius>`: the radius of the caldera's rim (blocks)
   - `[depth]`: how deep it will be. Without it, Typhon takes a natural depth for the radius.
   The water level of a caldera lake is read from the world.

### Formation Sequence

Once started, the caldera formation process includes:

- Automatic switch to [`plinian` eruption](./eruption.md#plinian-eruptions), the most violent eruption type
- Massive [volcanic bombs](bombs.md) ejected far beyond the volcano's cone
- Extensive [pyroclastic flows](ash.md#pyroclastic-flows) racing down the mountainsides until the caldera collapse completes
- Summit gradually collapsing inward as underlying support disappears

### Monitoring Your Caldera's Progress

You can check the progress of the collapse at any time:
`/volcano <v> vent <vent> erupt collapse status`

## Caldera Aftermath

After formation, your caldera will permanently transform your volcano:

- The summit area will be replaced by a wide, steep-walled depression
- If a water level was specified (or randomly selected), a beautiful caldera lake will form
- Inside of the caldera will have more intensive geothermal activity, just like the inside of the crater
