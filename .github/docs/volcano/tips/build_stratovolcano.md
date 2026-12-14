[<  Return to Typhon Docs](/DOCS.md)  
[<< Return to Campaign Docs](../campaign.md)  

# Build a Stratovolcano
A stratovolcano is built of alternating layers of lava flows, ash and other volcanic debris.

In Typhon you can build one with a [campaign](../campaign.md): it erupts until the summit reaches
a height, then lets the eruption end.

## Building the shield basin of the volcano
Suppose you want a volcano `200` blocks high (`y=264`) from `y=64`.

Hawaiian lava is fluid and builds gentle slopes. Most of the basin is hidden later under the cone,
so make the basin about `2/3` of the total height: `200 * 2/3 = 133`, so up to `y=197`.

1. `/volcano <name> mode guided`
2. `/volcano <name> vent main set vent.shape crater`  
   A crater vent for the basin.
3. `/volcano <name> campaign start height:197 hawaiian/indefinite`  
   Hawaiian eruptions until the summit is at Y `197`.

## Building the andesite top of the volcano
For the top, erupt Vulcanian eruptions until `y=264`, with reposes between them:

1. `/volcano <name> campaign start height:264 vulcanian/2h repose/1d vulcanian/2h repose/1d vulcanian/indefinite`

`/volcano <name> campaign` shows how far it got; `/volcano <name> campaign cancel` stops planning.

# Other Tips
- [Building a Stratovolcano that reaches the sky](./build_stratovolcano_sky.md)
