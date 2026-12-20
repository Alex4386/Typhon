[<  Return to Typhon Docs](/DOCS.md)

# Commands
<p align="right">Last Updated: <b>v1</b></p>

`/typhon` is the server's, `/volcano` (or `/vol`) a volcano's. Both work the same on the Paper plugin
and the Fabric mod, from the console, and from the [web app](/.github/docs/web.md).

- `<v>` is a volcano's name, `<vent>` a vent's (a volcano's first vent is `main`).
- `[at …]` is `at <x> <y> <z> [world]`. A player may leave it out; the console and the web must give it.
- `<duration>` is time on the world's physical clock: `90m`, `6h`, `3d`, `2y`, or world ticks such as `12000t`.
  At the default `scale.time` of 3.6 s per tick, `1d` is one Minecraft day.
- `inherit` makes a setting or a node follow the layer above again.
- Without arguments, a command that has subcommands lists them.

## Modes
| Mode | Supply | Who starts an eruption | How it ends |
|---|---|---|---|
| `dynamics` | applied | physics | physics |
| `guided` | applied | you, by naming a style: `start [vent] <style> [kg/s] [for <duration>\|indefinite]` | physics, or `stop` |
| `manual` | none | you: `start [vent]` holds the body under the vent so that it erupts `lava.supply` | only `stop` |

A volcano you create is `guided`; one that Gaia creates is `dynamics`. In `guided` and `manual`
mode no body erupts by itself: dikes do not leave the bodies, and the deep source stops taking
supply when it is full.

A manual start draws on the reservoir under the vent, or on the deep source where there is none.
That body is held at the pressure that gives `lava.supply`, and as much of the site's magma comes
in from below as erupts. What erupts is the body's own magma. `stop` ends it at once; the body
keeps its state. With the setting `manual.hold` at `supply`, `lava.supply` comes in from below
instead and the body's pressure follows physics (see [settings](settings.md)).

A guided start without `kg/s` stays inside the range of mass rates observed for that style, as
close as the conduit allows.

The duration counts the time the vent shows the style you asked for: a Hawaiian eruption's is its
fountain's. After that the vent may still wane for a while before physics ends it.
A campaign's `duration` goal counts a guided eruption's time the same way.

## Forecast
`/volcano <v> forecast [vent]` says what the volcano is expected to do. It changes nothing.

- Erupting: time and volume left, the styles on the way, the highest column, how far the lava runs,
  and what ends it.
- Not erupting: when the next eruption comes, where (the main vent or a flank), its style and size,
  or why none is expected.
- Where a collapse is expected: how far its density currents run from the vent, by the energy line.
  The inspect tool's forecast line shows it too.
- The parts of the rock closest to breaking.

It is an estimate from the reduced model of `sprint`. Every figure is a range. The model runs in the
background over the next ticks; until it is done the reply says so, and you ask again.

## All commands
<!-- commands: generated from the command tree, do not edit by hand -->
| Command | What it does | Permission |
|---|---|---|
| `/typhon` | Typhon: version and the commands you may use. | `typhon` |
| `/typhon help [path]` | usage of any command path. | `typhon` |
| `/typhon create <name> [dynamics\|guided\|manual] [at <x> <y> <z> [world]]` | a volcano with a site and a main vent. | `typhon.create` |
| `/typhon list [world]` | volcanoes: mode, alert, erupting, distance. | `typhon.list` (everyone) |
| `/typhon near [at <x> <y> <z> [world]]` | volcanoes and vents near a position, and the hazards there. | `typhon.near` (everyone) |
| `/typhon inspect [on\|off]` | the inspect tool: live values of the block you look at. | `typhon.inspect` |
| `/typhon inspect layer <overview\|heat\|water\|gas\|lava\|magma\|stress\|ground\|plants\|wind\|ash\|airborne_ash>` | what the tool shows. | `typhon.inspect` |
| `/typhon inspect depth <blocks\|off>` | probe that far below the block you look at. | `typhon.inspect` |
| `/typhon inspect overlay [on\|off]` | colour the cells around the block you look at (clients with the mod). | `typhon.inspect` |
| `/typhon inspect pin [label] [at <x> <y> <z> [world]]` | pin the block you look at, or a position (at most 8). | `typhon.inspect` |
| `/typhon inspect unpin <n\|all>` | remove a pin, or all. | `typhon.inspect` |
| `/typhon inspect pins` | table of the pinned points and their values. | `typhon.inspect` |
| `/typhon inspect watch [seconds]` | how the pins changed over a window (default 60 s). | `typhon.inspect` |
| `/typhon settings global [key] [value\|inherit]` | list / show / set a server-wide setting. | `typhon.settings` |
| `/typhon settings world [world] [key] [value\|inherit]` | list / show / set a setting of a world (yours without one). | `typhon.settings` |
| `/typhon settings volcano <volcano> [key] [value\|inherit]` | list / show / set a setting or node of this volcano. | `typhon.settings` |
| `/typhon gaia` | Gaia, which places new volcanoes: enabled worlds and quotas. | `typhon.gaia` |
| `/typhon gaia enable <world>` | let Gaia place volcanoes in a world. Paper plugin only. | `typhon.gaia.worlds` |
| `/typhon gaia disable <world>` | stop Gaia placing volcanoes in a world. Paper plugin only. | `typhon.gaia.worlds` |
| `/typhon gaia spawn [here\|<world>] [at <x> <y> <z> [world]]` | here: a site at the position; else survey a world and pick. Paper plugin only. | `typhon.gaia.spawn` |
| `/typhon gaia candidates [world]` | lava pockets seen in loaded chunks, with their scores. | `typhon.gaia` |
| `/typhon gaia spacing [blocks]` | get or set the least distance between two volcanoes. Paper plugin only. | `typhon.gaia` |
| `/typhon sprint <years> [world]` | run the history of every dynamics volcano of a world ahead (coarse). | `typhon.sprint` |
| `/typhon recover [on\|off]` | the recovery tool. Paper plugin only. | `typhon.recover` |
| `/typhon web [offer]` | connect the web app: run the command its page shows. | `typhon.web` |
| `/typhon web list` | your web sessions; every one from the console. | `typhon.web` |
| `/typhon web revoke <id>` | end a web session, or all of them. | `typhon.web` |
| `/typhon palette vanilla [world]` | write the mod's own blocks of a world as their vanilla stand-ins, before the mod is removed. Fabric mod only. | `typhon.palette` |
| `/typhon debug engines [reset] [world]` | per-engine tick cost, active and quiet cells, lag, writes. | `typhon.debug` |
| `/typhon debug budget <heat\|water\|gas\|magma> [volcano] [world]` | energy, water, gas or magma books and their imbalance. | `typhon.debug` |
| `/typhon debug section <heat\|water\|gas\|magma> <x1> <z1> <x2> <z2> [world] [file]` | cross-section of a layer along a line, written to a file. | `typhon.debug` |
| `/typhon debug dump <volcano> [file]` | a volcano's whole plumbing as JSON, written to a file. | `typhon.debug` |
| `/typhon debug cell [at <x> <y> <z> [world]]` | everything the fields hold for one block (default: the one you look at). | `typhon.debug` |
| `/typhon debug displays [test\|stop] [count] [seconds] [world]` | display entities: players, bytes each is sent; a test load of bombs where you stand. | `typhon.debug` |
| `/typhon debug map <volcano>` | re-render a volcano on the web map. Paper plugin only. | `typhon.debug` |
| `/volcano` | volcanoes; same as /typhon list. | `typhon.list` (everyone) |
| `/volcano <volcano>` | a volcano: mode, alert, vents, reservoirs, holds, sprint. | `typhon.volcano.info` (everyone) |
| `/volcano <volcano> help` | what can be done with this volcano. | `typhon.volcano.info` (everyone) |
| `/volcano <volcano> start [vent] [manual\|reservoir\|<style>] [kg/s] [for <duration>\|indefinite]` | open a conduit: held until stop (manual), the reservoir, or a style (guided). | `typhon.volcano.start` |
| `/volcano <volcano> stop [vent]` | plug the conduit (every vent's without one given). | `typhon.volcano.stop` |
| `/volcano <volcano> pause` | halt this volcano's physics. | `typhon.volcano.pause` |
| `/volcano <volcano> resume` | continue this volcano's physics. | `typhon.volcano.pause` |
| `/volcano <volcano> mode [dynamics\|guided\|manual]` | dynamics, guided or manual. | `typhon.volcano.mode` |
| `/volcano <volcano> set [key] [value\|inherit]` | volcano settings and nodes, with what each inherits. | `typhon.volcano.set` |
| `/volcano <volcano> vent` | the vents of the volcano. | `typhon.volcano.vent` |
| `/volcano <volcano> vent add <name> [crater\|fissure] [degrees\|auto] [at <x> <y> <z> [world]]` | a vent at your position. | `typhon.volcano.vent.add` |
| `/volcano <volcano> vent <vent>` | a vent: alert, styles asked and observed, genesis, lava, summit. | `typhon.volcano.info` (everyone) |
| `/volcano <volcano> vent <vent> help` | what can be done with this vent. | `typhon.volcano.info` (everyone) |
| `/volcano <volcano> vent <vent> set [key] [value\|inherit]` | vent nodes, with what each inherits. | `typhon.volcano.vent.set` |
| `/volcano <volcano> vent <vent> style <style> [apply]` | solve the conditions for a style on the reservoir under the vent. | `typhon.volcano.vent.style` |
| `/volcano <volcano> vent <vent> extend <duration\|indefinite>` | change how long a guided eruption runs, counted from now. | `typhon.volcano.vent.extend` |
| `/volcano <volcano> vent <vent> main` | make it the main vent. | `typhon.volcano.vent.main` |
| `/volcano <volcano> vent <vent> goto [summit] [player]` | teleport yourself or a player to it or its summit. | `typhon.volcano.goto` |
| `/volcano <volcano> vent <vent> cool` | freeze this vent's lava. | `typhon.volcano.cool` |
| `/volcano <volcano> vent <vent> remove` | remove this vent. | `typhon.volcano.vent.remove` |
| `/volcano <volcano> vent <vent> erupt dome <start\|stop>` | lava dome: start or stop it. Paper plugin only. | `typhon.volcano.vent.erupt` |
| `/volcano <volcano> vent <vent> erupt collapse <start\|status\|cancel> [radius] [depth]` | caldera collapse: start, status, cancel. Paper plugin only. | `typhon.volcano.vent.erupt` |
| `/volcano <volcano> vent <vent> erupt slide <start\|status\|cancel> [degrees\|auto]` | landslide or lateral blast: start, status, cancel. Paper plugin only. | `typhon.volcano.vent.erupt` |
| `/volcano <volcano> vent <vent> erupt quake [magnitude]` | a felt earthquake at the vent. Paper plugin only. | `typhon.volcano.vent.erupt` |
| `/volcano <volcano> plumbing` | supply, source, reservoirs, dikes, conduits, unrest. | `typhon.volcano.plumbing` |
| `/volcano <volcano> plumbing chamber [id]` | pressure, volume, depth, composition, crystals, gas of a reservoir. | `typhon.volcano.plumbing` |
| `/volcano <volcano> plumbing dikes` | dikes and sills: state, depth, opening, speed, arrest. | `typhon.volcano.plumbing` |
| `/volcano <volcano> plumbing conduit` | per vent: feed, length, radius, openness, ascent, flux needed to stay open. | `typhon.volcano.plumbing` |
| `/volcano <volcano> plumbing gas` | what the volcano's gas did. | `typhon.volcano.plumbing` |
| `/volcano <volcano> plumbing unrest` | quakes, tremor, uplift, gas flux, alert. | `typhon.volcano.plumbing` |
| `/volcano <volcano> plumbing freeze` | turn all magma of this volcano to rock. | `typhon.volcano.plumbing.freeze` |
| `/volcano <volcano> sprint <years> [through] [exact]` | run the slow system ahead (coarse unless exact); stops at the first eruption unless through. | `typhon.volcano.sprint` |
| `/volcano <volcano> sprint status` | how far the sprint is. | `typhon.volcano.sprint` |
| `/volcano <volcano> sprint cancel` | stop the sprint. | `typhon.volcano.sprint` |
| `/volcano <volcano> campaign` | a goal and a plan of eruptions and reposes at a vent; alone: its progress. | `typhon.volcano.campaign` |
| `/volcano <volcano> campaign start [vent] <goal> [phases]` | start a campaign: a goal, and phases (default: one until the goal). | `typhon.volcano.campaign` |
| `/volcano <volcano> campaign status` | the goal, the phase it is in, and how far it got. | `typhon.volcano.campaign` |
| `/volcano <volcano> campaign preview [vent] [goal] [phases]` | what a plan (or the running campaign's) would erupt, without changing the volcano. | `typhon.volcano.campaign` |
| `/volcano <volcano> campaign retarget <goal> [phases]` | a new goal, and new phases from now if any are given. | `typhon.volcano.campaign` |
| `/volcano <volcano> campaign cancel` | stop the campaign; a running eruption goes on. | `typhon.volcano.campaign` |
| `/volcano <volcano> forecast [vent]` | what the volcano is expected to do: an estimate of the reduced model, every figure a range. | `typhon.volcano.forecast` |
| `/volcano <volcano> hold` | constraints you impose on the plumbing; alone: the list. | `typhon.volcano.hold` |
| `/volcano <volcano> hold dikes [on\|off]` | no new dike leaves the volcano's bodies. | `typhon.volcano.hold` |
| `/volcano <volcano> hold conduit <vent> [on\|off]` | a vent's conduit cannot close. | `typhon.volcano.hold` |
| `/volcano <volcano> hold pressure <reservoir> <MPa\|off>` | a reservoir is held at an overpressure. | `typhon.volcano.hold` |
| `/volcano <volcano> hold state <reservoir> [on\|off]` | a reservoir's temperature, crystals and composition stay as they are. | `typhon.volcano.hold` |
| `/volcano <volcano> hold clear` | remove every hold. | `typhon.volcano.hold` |
| `/volcano <volcano> intrude dike [m3]` | a dike under the main vent. | `typhon.volcano.intrude` |
| `/volcano <volcano> intrude sill <depth m> [m3]` | a sill at a depth under the main vent. | `typhon.volcano.intrude` |
| `/volcano <volcano> recover [here] [at <x> <y> <z> [world]]` | recovery status, or one run at a position. Paper plugin only. | `typhon.volcano.recover` |
| `/volcano <volcano> goto [summit] [player]` | teleport to the main vent or the summit. | `typhon.volcano.goto` |
| `/volcano <volcano> cool` | freeze all lava of the volcano. | `typhon.volcano.cool` |
| `/volcano <volcano> rename <name>` | give the volcano another name. | `typhon.volcano.rename` |
| `/volcano <volcano> delete` | freeze its magma and lava and delete it. | `typhon.volcano.delete` |
<!-- end of commands -->

`typhon.web.view` guards no command: it lets a web session see the scene (for now, the volcano list).
Commands run from the web app keep their own permissions.
