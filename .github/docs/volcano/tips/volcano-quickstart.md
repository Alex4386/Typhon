[<  Return to Typhon Docs](/DOCS.md)  
[<< Return to Volcano Docs](../index.md)  

# Create and Erupt a Volcano
A volcano takes a few commands to create and erupt.

## Create a Volcano
1. Move to the location where you want the volcano.
2. Create it:
   ```
   /typhon create <volcano_name>
   ```
   It is created in `guided` mode: you start its eruptions by naming a style, and physics runs them.
3. Choose the vent's shape (optional):
   ```
   /volcano <volcano_name> vent main set vent.shape <crater|fissure>
   ```
   See [Vent shape](../vents.md#vent-shape).

## Erupt the Volcano
1. Start an eruption of a style, for as long as you like:
   ```
   /volcano <volcano_name> start hawaiian for 6h
   ```
   Styles: `hawaiian`, `strombolian`, `vulcanian`, `pelean`, `plinian`, `lava_dome`, and
   `surtseyan` for a vent under shallow water. Without
   `for <duration>` it lasts as long as that style typically does. See
   [Eruption](../eruption.md#starting-and-stopping).

## Stop the Eruption
1. Stop it whenever you want:
   ```
   /volcano <volcano_name> stop
   ```
