[<  Return to Typhon Docs](/DOCS.md)  
[<< Return to Campaign Docs](../campaign.md)  

# Stratovolcano to the Sky
## Building the shield basin of the volcano
The world of Minecraft ends at `y=320`. Suppose you want a volcano that reaches it: `256` blocks
high from `y=64`.

As in [Build a Stratovolcano](build_stratovolcano.md), the basin is about `2/3` of the height:
`256 * 2/3 = 170`, so up to `y=234`.

1. `/volcano <name> mode guided`
2. `/volcano <name> vent main set vent.shape crater`
3. `/volcano <name> campaign start height:234 hawaiian/indefinite`

## Building the andesite top of the volcano
1. `/volcano <name> campaign start height:320 vulcanian/indefinite`

A Vulcanian eruption with no end repeats until the goal is reached.

# Other Tips
- [Build a Stratovolcano](./build_stratovolcano.md)
