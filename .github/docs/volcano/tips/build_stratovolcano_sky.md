[<  Return to Typhon Docs](/DOCS.md)  
[<< Return to Campaign Docs](../campaign.md)  

# Stratovolcano to the Sky
## Building the shield basin of the volcano
The world of Minecraft ends at `y=320`, so its highest block is at `y=319`. Suppose you want a
volcano that reaches it: `255` blocks high from `y=64`.

As in [Build a Stratovolcano](build_stratovolcano.md), the basin is about `2/3` of the height:
`255 * 2/3 = 170`, so up to `y=234`.

1. `/volcano <name> mode guided`
2. `/volcano <name> vent main set vent.shape crater`
3. `/volcano <name> campaign start height:234 hawaiian/indefinite`

## Building the top of the volcano
1. `/volcano <name> campaign start height:319 hawaiian/indefinite`

An eruption with no end repeats until the goal is reached. Only lava raises the summit for now
(see [Build a Stratovolcano](build_stratovolcano.md)). A height at or above `y=320` is refused:
no block is ever there.

# Other Tips
- [Build a Stratovolcano](./build_stratovolcano.md)
