[<  Return to Typhon Docs](/DOCS.md)  
[<< Return to Volcano Docs](../index.md)  

# Create a Volcano with Multiple Vents
A volcano can have several vents, each erupting on its own.

## Add a vent
1. Create a volcano. Its first vent is `main`.
   Refer to [Create and Erupt a Volcano](./volcano-quickstart.md) for more information.
2. Go where the new vent should be.
3. Add it:
   ```
   /volcano <volcano_name> vent add <vent_name> [crater|fissure] [degrees|auto]
   ```
   - The angle is the direction of a fissure; `auto` takes the direction you look in.
4. Erupt it:
   ```
   /volcano <volcano_name> start <vent_name> <style>
   ```
5. Stop it:
   ```
   /volcano <volcano_name> stop <vent_name>
   ```

## Make it the main vent
```
/volcano <volcano_name> vent <vent_name> main
```
The old main vent stays as an ordinary vent under its name. Refer to [Eruption Vents](../vents.md#several-vents) for more information.
