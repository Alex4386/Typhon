[<  Return to Typhon Docs](/DOCS.md)  
[<< Return to Builder Docs](../builder.md)  

# Stratovolcano to the Sky
## Building the shield basin of the volcano
The world of Minecraft is limited to `320` blocks in height. So, let's suppose that you want to create a volcano that reaches that limit, by creating a volcano with a height of `256` (`y=320`) from the `y=64`.

By utilizing calculation from [Build a Stratovolcano](build_stratovolcano.md), the height of the basin should be `256 * 2/3 = 170`, so the y-level of the basin should be `170 + 64 = 234`.

### Using builder to build basin of the volcano
1. `/volcano <name> vent main set vent.shape crater`  
   A crater vent for the basin.
2. `/volcano <name> vent main set eruption.style hawaiian`
   Ask for Hawaiian eruptions for the basin (guided mode).
3. `/volcano <name> vent main build height 234`  
   Build up to Y `234` for the basin.
4. `/volcano <name> start`
   Start the eruption.

The volcano will automatically stop erupting when the y-level of the volcano reaches the threshold., Now you can build the cone on top of the basin.

## Building the andesite top of the volcano
For the andesite top, the y_threshold should be `320`.

1. `/volcano <name> vent main set eruption.style vulcanian`  
   Ask for Vulcanian eruptions for the andesite top.
2. `/volcano <name> vent main build height 320`
    Build up to Y `320` for the andesite top.
3. `/volcano <name> start`
    Start the eruption.


## Disabling the builder
To disable the builder, you need to run the following command:
```
/volcano <name> vent main build off
```

# Other Tips
- [Build a Stratovolcano](./build_stratovolcano.md)