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

## Building the top of the volcano
A real stratovolcano's top is lava flows with ash and bombs between them. Typhon does not build
ground from ash and bombs yet: only lava raises the summit, so a Vulcanian phase never reaches a
height goal. For now, build the top with lava phases and reposes between them:

1. `/volcano <name> campaign start height:264 hawaiian/12h repose/1d hawaiian/12h repose/1d hawaiian/indefinite`

`/volcano <name> campaign` shows how far it got; `/volcano <name> campaign cancel` stops planning.

# Other Tips
- [Building a Stratovolcano that reaches the sky](./build_stratovolcano_sky.md)
