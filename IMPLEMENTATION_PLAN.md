# mcdev · drive Minecraft from a Fabric project

Give a coding agent hands and eyes inside a running game. The agent already has an editor, a shell and Gradle. **Add a command only when it needs access inside Minecraft or the running JVM.**

This is a proposed implementation. The reference is [Marrow’s small driver and MCP surface](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/cli/cmd_drive_mcp_dev_install.blood#L3098). Keep the direct verbs, virtual input and quick feedback. Fabric Loader loads the mod, Loom launches it, and players receive the same ordinary Fabric JAR. The [historical source audit](MARROW_COVERAGE.md) is background research only.

## What it should feel like

In an existing, trusted Fabric checkout, start a disposable client with the project's wrapper. Assume the toolkit is unpacked at `$MCDEV_HOME` and its `bin` directory is on PATH. The init script is the entire project integration.

```sh
./gradlew -I "$MCDEV_HOME/dev.gradle" runClient
```

Leave that task running. From another shell in the same checkout, ask about the game or change something directly. For example, on a fresh run put a chest in the test world and look inside it.

```sh
mcdev wait ready
mcdev setblock 0 65 2 minecraft:chest
mcdev teleport 0.5 65 0.5
mcdev interact 0 65 2
mcdev wait screen minecraft:generic_9x3
mcdev tree
mcdev shot > chest.png
```

Start with a flat test world, top solid layer at Y=64, air above and empty hands. Spawn near the origin. `setblock` places the chest and `teleport` moves the player within reach. `interact` aims at a reachable face and uses the player’s hand. `wait screen` waits for the menu to open. The agent can then click a slot, inspect the server inventory, take a picture or stop. These are ordinary calls that can be combined in any script.

For MCP, configure the agent host to start `mcdev mcp` over stdio with the checkout as its working directory. The same game accepts either interface. For example, `mc_state({"target":"block","pos":[0,65,2]})` and `mcdev state block 0 65 2` read the same block. MCP can start before Minecraft and report `not_running` until the game is available.

## What ships

- **One development-only Fabric mod**, written in Java. It reads live game objects, applies actions on the correct thread and captures frames. Start with the integrated server and client in one JVM. Keep client hooks in the client entrypoint so a dedicated development server can load the same JAR.
- **One small Rust `mcdev` executable** with CLI and stdio MCP entry points. Both use one set of request types and talk directly to the mod. CLI invocations exit after their reply. MCP exits with its host. Neither owns a game process.
- **One opt-in Gradle init script** distributed beside the mod. It configures existing Loom runs for that invocation. No permanent project edits, custom loader, launcher, always-on daemon, database or global installation.

Start with Linux, Java 25 and one Java project on Minecraft 26.4.1. Try the [Fabric 26.4 toolchain](https://fabricmc.net/2026/12/08/264.html) with Loader 0.20.1, Loom 1.19.7 and Gradle 9.8.0 on a reference checkout. Prove that combination before claiming support. Never rewrite a consumer's versions. Use one code path for this target. Add another only when an actual project needs it.

## Seven tools

The CLI prints JSON by default. `shot` writes a PNG to stdout and `events --follow` prints JSON lines. Errors go to stderr and exit nonzero. MCP returns the same values or PNG image content. Describe the verbs and arguments in `--help` and the matching MCP schemas. For example, `mc_act({"action":"interact","pos":[0,65,2]})` uses the same handler as the CLI above.

| MCP tool | CLI examples | What Minecraft supplies |
|---|---|---|
| `mc_state` | `state`, `state player`, `state block 0 65 2`, `state inventory 0 65 2`, `state entity <uuid>`, `events` | Readiness, dimension, tick, player, inventory, world, registry, timings and events. Use authoritative server state by default. Offer client observations explicitly. |
| `mc_tree` | `tree`, `tree tooltip` | Screen, menu type, labels, slot IDs, stacks, hover target, tooltip, bounds, GUI scale and revision. A mod can name what it draws itself through the optional `mcdev:tree` entrypoint, listed as `parts` that can be clicked by ID. Other custom pixels remain visible in the screenshot. |
| `mc_act` | `look`, `move`, `use`, `attack`, `place`, `interact`, `key`, `click`, `type`, `hover`, `drag`, `scroll`, `dig` | In-game player and screen input. Movement and held keys have a finite duration. A slot click uses the menu’s normal click path. |
| `mc_world` | `command "time set day"`, `teleport`, `setblock`, `give`, `save`, `stop` | Run Minecraft commands, including mod commands, and manage the test world. Use `mc_act` to exercise actual player interactions. |
| `mc_wait` | `wait ready`, `wait screen <type-or-none>`, `wait block <x> <y> <z> <id>`, `wait event`, `pause`, `step 20`, `resume`, `tick rate` | A game-side condition or a controlled number of server simulation ticks. For custom screens also accept an exact title or class from `tree`. All waits have deadlines. |
| `mc_screenshot` | `shot`, `shot --crop 0 0 320 180` | The next completed game frame, optionally cropped in framebuffer pixels. The agent can compare or save it itself. |
| `mc_reload` | `reload assets <id>`, `reload data <id>` | Reload supported client resources or server data in the live game and report when the new content is in use. |

Use the server’s Minecraft command dispatcher in the owned test world. Return status and command feedback. Enable commands only in the private test save. Use the local test player as the source, or the dedicated test server console for playerless commands. Keep common setup verbs as shortcuts. Place a loaded structure with `mcdev command "place template example:factory 0 65 0"`. Leave file conversion to existing tools. Expose no shell, JVM expression evaluator or filesystem API. Read logs through Gradle or the run directory.

## Implementation

### Joining a development run

The init script configures the selected [Loom run](https://maven.fabricmc.net/net/fabricmc/fabric-loom/1.19.7/fabric-loom-1.19.7-sources.jar). Set a private `runDirectory`, turn off Microsoft authentication and append the absolute bridge JAR path to [Fabric Loader’s `fabric.addMods`](https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1-sources.jar), preserving existing entries. Require both the development environment and an explicit JVM flag. Check that the mod loads once. Leave normal Gradle runs, dependencies and published artifacts alone.

- **Find the run.** Use the canonical Gradle root and `MCDEV_RUN` (default `dev`, a short path-free name). The CLI and MCP walk up to the project settings or wrapper. Use `MCDEV_PROJECT` for an ambiguous root. Both ends hash the canonical root and run name to derive the same short directory name. Under `MCDEV_DIR` (default `~/.cache/mcdev`) keep a private directory per run with its Unix socket, lock and separate client/server game directories. Print the resolved paths. Reject insecure directories and overlong socket paths.
- **Own the run.** One game per name. For pre-boot file setup Gradle briefly takes the lock and releases it in `finally`. The game JVM takes it before world access and holds it until exit. Fail on contention. Replace a stale socket only under lock after checking that no listener answers. Bind before world load. Only `wait ready` retries startup connection. It waits for loaded test chunks and, on a client, a player and rendered frame.
- **Enter the world.** Seed only the private client’s options with `onboardAccessibility:false` and `pauseOnLostFocus:false`. Suppress cursor capture and use Minecraft’s own world flow to create the flat save or reopen it on the next run. Verify an unfocused first boot. A fresh name gives a clean save. Disable external joining and LAN publication. Never load personal saves. On leaving the owned world release input, discard pending actions and reject world operations.
- **Stop.** `mcdev stop` requests a normal save and shutdown. The mod confirms save completion before closing the connection. The driver waits for that confirmation, exit of the game process and release of the lock before reporting success. On timeout or missing confirmation, report what remains unknown. Never kill a process by name.

### Inside the game

Send one length-prefixed JSON request per local connection. Reply with JSON or a PNG. For optional frame sequences send a finite stream of length-prefixed PNGs with frame numbers and timestamps. Include the operation and typed arguments. Validate lengths, dimensions, coordinates, counts and deadlines before dispatch. Keep socket I/O off game threads. A bounded queue and one active mutation suffice. Waiting for a condition must leave the next action free to run. Return `busy` on contention. Require an owner-only socket directory. The bridge has no network listener. Treat mod-supplied text as data.

- Read and change world state on the server thread. Resolve a position in the stated dimension, defaulting to the local player's dimension. Return the observed tick, side and value. Report an unloaded chunk or unavailable field explicitly. Avoid implicit chunk generation on reads.
- Keep pending teleport and block changes in the mod across calls. Before using the player, wait for the teleport acknowledgement and the relevant client block update to agree with the server. On timeout report the mismatch without firing the action.
- Schedule player input and screen access on the client thread. Use Minecraft input paths, never desktop input or the clipboard. Resolve a held action only after releasing the input, including on cancellation. For placement and interaction check reach and the aimed face. Return whether input was dispatched. The agent can inspect its effect separately.
- Give screen actions the revision returned by `tree`. Increment it on screen, menu or layout replacement. Refuse stale clicks. For example, `mcdev click slot 3 --revision 7` targets slot 3 in the observed menu. For custom drawing allow a revision-checked GUI coordinate click.
- Capture the game framebuffer on the render thread after the next frame completes. Encode away from the render thread. Reject an invalid crop or unavailable frame. A client disconnect or world change invalidates pending requests.
- Check waits at the relevant tick or frame boundary. Never block one game thread waiting for another. Cancel unstarted actions on timeout, release held inputs on disconnect and report an uncertain outcome if input may already have fired. Never retry a click automatically.

### Inspect what the game sees

- **Target.** `state target` reads the client crosshair hit. Return a miss, block position and face, or entity UUID, with hit point and distance. Keep physical interactions tied to the player even when the camera is detached.
- **Surroundings.** `state environment [x y z]` reports biome, block and sky light, sky exposure, weather, redstone power and chunk status. `state region 0 64 0 10 74 10` reads an inclusive box of block states and block entity locations in one tick. Start with a 4,096-block limit. Mark unloaded portions without generating them. `state nearby 8` lists loaded entities within eight blocks of the player.
- **Stored data.** `state nbt 0 65 2` and `state nbt entity <uuid>` return serializable block entity or entity data as SNBT. `state components hand` and `state components slot 3 --revision 7` read effective item components. Indicate the side and unavailable fields. Keep these reads independent of custom mod adapters.
- **Loaded content.** `state registry item --namespace example`, `state tag minecraft:item example:ores` and `state recipe example:lamp` query live IDs, tag members and effective recipes. `state resource example:textures/block/lamp.png` identifies the winning client pack. These answer what Minecraft actually loaded when multiple mods supply the same data.
- **Game timings.** `state performance` reads available client FPS, frame time, actual server ticks per second and average milliseconds processing a tick. Include the measurement window and pause state. Reuse game counters where possible. No persistent profiling.

### Catch short-lived changes

A screen can open and close between two screenshots. Keep a small in-memory ring of screen changes, block changes, pickups, damage and deaths. Each event carries a sequence number, side, tick and relevant IDs. Clear on world change.

- `mcdev events` maps to `mc_state` with target `events`. Return recent entries and a cursor. Include a world-session identifier in the cursor so restarts invalidate old positions.
- `mcdev wait event pickup --after <cursor> --timeout 5s` maps to `mc_wait`. Check retained entries before waiting for the next match. Report dropped entries or stale cursors explicitly.
- `mcdev events --follow` repeats bounded reads and prints one JSON object per line until interrupted. Keep the same local connection protocol. No separate event service.

### Mouse and movement

`hover slot 3 --revision 7` moves the virtual pointer. Read `tree tooltip` after the next frame for visible tooltip text. Use a screenshot for custom graphics. Support scrolling, modifier keys, hotbar selection and dragging between slots with press, movement and release. Check the screen revision throughout and always release the buttons. `dig` holds normal mining input until the block changes, the target is lost or the deadline expires.

### Time and headless use

Use vanilla server freeze and step where available. Service the request queue while frozen. Count actual completed world ticks, since the outer server loop can run while gameplay is paused. `step N` requires a paused simulation. Return the before/after counts and stay paused. Test with a ticking block in a loaded chunk, including one extra idle interval to catch overshoot. If exact stepping fails, report `unsupported`. Client frames remain independent. Resume releases the pause.

For long-running machines, `mcdev tick rate 200 --for 400` requests 400 server simulation ticks at up to 200 TPS through the game’s tick manager. Start only while unpaused. Report actual ticks and elapsed time. Restore the previous rate on completion, cancellation, timeout or disconnect. Reject concurrent clock changes. Use `step` when the exact count matters.

For display-free work, support `./gradlew -I "$MCDEV_HOME/dev.gradle" runServer` in a separate named run. Set `server-ip=127.0.0.1` and `server-port=0` before first boot, check the effective bind and abort on exposure. Require the user's own server terms decision. Set `pause-when-empty-seconds=0` in the test server directory and verify ticking without a player. Use the overworld by default and keep only the small test area loaded. Expose server observations, world operations without a player, time controls, data reload and shutdown. Report `client_required` for UI, input and images, and `player_required` for operations needing a missing player. No simulated player or fake rendering.

### Changing a mod while it runs

**Resources.** Accept a namespaced file ID, for example `mcdev reload assets example:textures/block/lamp.png` or `mcdev reload data example:recipe/lamp.json`. Start with an existing plain texture and recipe.

1. Pass the project’s actual resource roots from Loom. Resolve the ID inside the proper `assets` or `data` directory. Refuse traversal, links, transformed files, missing entries and ambiguous sources.
2. Substitute only the requested bytes in the target mod’s existing resource provider at its original priority. Keep prior successful substitutions in memory until restart. Never mount a whole mutable source tree. Check that the intended resource wins. Trigger Minecraft’s normal refresh, await application and return the effective source. For textures wait for a new frame. For recipes check the effective ingredients and result against the requested JSON.
3. If precedence or application is uncertain, a file was deleted or the change requires startup, return `restart_required` with the reason. After a failed apply require a clean restart before more edits. The comparison against a fresh start below is a development check, never part of each reload.

**Java.** Use `mcdev stop` and repeat the original Gradle command to rebuild and reopen the test save. Use a fresh run for an incompatible save. The agent decides which actions to repeat. Keep live Java redefinition a separate experiment.

## Optional controls

These extend the same seven tools independently. Keep them out of the basic loop.

- **Camera and overlays** (`mc_screenshot`). `camera orbit 0 65 2` moves the view around a block without moving the player. Support a fixed pose and `camera reset`. Reuse client debug rendering for `hitboxes on`, `chunk-borders on` and temporary block or entity highlights. Restore the view and flags on reset, timeout or world exit.
- **Frame sequences** (`mc_screenshot`). `capture --frames 60` requests consecutive rendered frames. The local driver writes numbered PNGs to a fresh directory under the run cache and returns its path, timestamps, frame numbers and any drops. Bound the frame count and pending readbacks. Keep encoding off the render thread. Leave video assembly to FFmpeg.
- **Live values** (`mc_reload`). `tweak list`, `tweak example:crusher.speed 40` and `tweak reset` operate only on settings exposed by a mod’s optional development integration. Each declares a type, range, owning thread, getter and setter. Validate changes, read them back and restore originals on reset or world exit. No arbitrary field access, source edits or player dependency.
- **Short walks** (`mc_act`). `goto 10 65 4` and `follow <uuid>` steer with normal player input over clear terrain. Stop on arrival, obstruction, lost target, cancellation or timeout and report the final position. Leave route planning to the caller.

## Build in this order

| Slice | Implement | Stop and check |
|---|---|---|
| 1. Get eyes on the game | Loom opt-in, private world, socket, CLI and MCP `state`, `wait ready`, `shot`, `stop` | In a normal Fabric checkout get a real position and frame without touching the desktop. Stop, reopen and confirm the same test save. Run without the script and check the bridge is absent from the game and built JAR. |
| 2. Change something | Player input, world setup, screen tree, live inspection, events and waits | Run the chest example across CLI and MCP with an item supplied by `give` before opening. Check the target, surroundings and region. Hover and drag it into the chest, inspect its components and the chest’s NBT, then close the screen and reject a stale click. Check both screen events. |
| 3. Iterate | Registry, tag and resource reads, live asset and data reload, Java restart | Inspect a registered item, change its texture and recipe live, then confirm the winning resource and crafted result against a fresh start. Change a registration and confirm a restart loads it. |
| 4. Control time | Pause, step, resume, fast-forward, game timings and the dedicated server path | Step a working block, interrupt a fast-forward and check rate restoration. Read server timings without a display. Client-only calls fail clearly. |
| 5. Add optional controls individually | Camera, overlays, frame capture, exposed settings and short walks | Orbit a block while capturing frames, verify the player stayed put, reset a changed value and stop a walk at an obstacle. |
| 6. Try Java reload separately | Try an optional [JVM agent](https://docs.oracle.com/en/java/javase/25/docs/api/java.instrument/java/lang/instrument/Instrumentation.html) for one already loaded, untransformed server helper method with unchanged class structure and isolated compiler output. | At a tick boundary, prove the new behavior in the same JVM and again after restart. If uncertain, restart. Keep it outside the base install. |

Use a small example mod and ordinary shell commands. On this workstation launch the client on a disposable display. Pass the same absolute, private, disk-backed `MCDEV_DIR` to both shells and the MCP host because `agent-gui` replaces the home and runtime directories.

```sh
export MCDEV_DIR="$HOME/.cache/mcdev"
mkdir -p -m 700 "$MCDEV_DIR"
agent-gui env MCDEV_DIR="$MCDEV_DIR" MCDEV_HOME="$MCDEV_HOME" \
  GRADLE_USER_HOME="$MCDEV_DIR/gradle" ALSOFT_DRIVERS=null \
  ./gradlew -I "$MCDEV_HOME/dev.gradle" runClient
```

## Scope boundary

The agent edits files, finds source, runs Gradle, reads logs, decides what to test and interprets results. It can compose the calls above in its own scripts. There is no project index, test framework, baseline workflow, debugger, productivity measurement, context management, or release certification service to build. Keep new ideas out until a concrete interaction with the running game requires them.
