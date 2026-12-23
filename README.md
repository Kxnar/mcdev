# mcdev

Hands and eyes for a coding agent inside a running Minecraft, for developing ordinary Fabric mods.

- a development-only Fabric mod, the *bridge*, loaded into the game Loom starts
- `mcdev`, a small executable with a CLI and a stdio MCP server that share one set of requests
- `dev.gradle`, an init script that adds the bridge to a run you start with `-I`

Your project is not changed. Without `-I`, Gradle runs and the built JAR contain nothing of this. The design and its limits are in [IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md).

Built for Linux, Java 25, Minecraft 26.4.1, Fabric Loader 0.20.1, Loom 1.19.7 and Gradle 9.8.0. Other versions are untested.

## Build

Needs Rust, and Java 25 as `JAVA_HOME`.

```sh
./build.sh
export MCDEV_HOME="$PWD/dist" PATH="$PWD/dist/bin:$PATH"
```

## Use

In a Fabric project you trust, start a client and leave it running:

```sh
./gradlew -I "$MCDEV_HOME/dev.gradle" runClient
```

From another shell in the same project:

```sh
mcdev wait ready
mcdev setblock 0 65 2 minecraft:chest
mcdev teleport 0.5 65 0.5
mcdev interact 0 65 2
mcdev wait screen minecraft:generic_9x3
mcdev tree
mcdev shot > chest.png
mcdev stop
```

The first start creates a flat test world with grass at Y=64. Later starts reopen it. `MCDEV_RUN=name`, set for both Gradle and `mcdev`, gives a separate run with its own world. Fresh clients still show Minecraft's own tutorial hints.

Results are JSON on stdout. Errors are JSON on stderr with a nonzero exit. `mcdev --help` lists every verb.

### MCP

Have the agent host start `mcdev mcp` over stdio with the project as its working directory, for example:

```json
{ "mcpServers": { "mcdev": { "command": "/path/to/dist/bin/mcdev", "args": ["mcp"] } } }
```

If the host starts it elsewhere, set `MCDEV_PROJECT` to the project. The tools are `mc_state`, `mc_tree`, `mc_act`, `mc_world`, `mc_wait`, `mc_screenshot` and `mc_reload`. The server can start before the game and answers `not_running` until there is one.

### Things worth knowing

- Positions in `state`, `setblock` and `interact` are blocks. `teleport` takes exact coordinates.
- Clicks need the `revision` from `tree`. A changed screen refuses them, so read `tree` again. They can name a slot, a widget, a part your mod names, or a point: `mcdev click slot 3 --revision 7`.
- An action's reply says that input was sent. Read the state to see what it did.
- One change runs at a time. Others get `busy`. Reads and waits always run.
- `wait ready` reports `screen_waiting` when the game asks something first, such as Fabric's warning about removed content. Use `tree` and `click` to answer it.
- `reload assets ID` and `reload data ID` apply an edited texture, model, language file, recipe or tag from your source tree. New files, files the build changes and startup data answer `restart_required`. For Java changes, `mcdev stop` and run Gradle again.
- `pause`, `step N` and `resume` control server ticks exactly. `tick rate 200 --for 400` runs ticks quickly and restores the rate.

### Exposing values to `tweak`

A mod can offer settings under the entrypoint `mcdev:tweaks`, without depending on mcdev. See [DevTweaks.java](example/src/main/java/example/DevTweaks.java).

```sh
mcdev tweak list
mcdev tweak example:crusher.speed 40
mcdev tweak reset
```

### Naming what a screen draws itself

`tree` lists slots and widgets. A gauge or button that a mod paints itself is only visible in a picture, unless the mod names it. Under the entrypoint `mcdev:tree`, a mod can offer a `Function` from the open screen, or `null` for the HUD, to a list of maps. It needs only Java's own types. See [DevTree.java](showcase/src/client/java/heliograph/client/DevTree.java).

| Key | |
|---|---|
| `id` | Required, such as `mymod:energy` |
| `role`, `text` | What it is, and what it says |
| `value`, `max`, `active` | Numbers and state |
| `bounds` | `int[] {x, y, width, height}` in GUI coordinates |

They appear as `parts`. One with bounds can be clicked, hovered or scrolled:

```sh
mcdev click part heliograph:kiln.mode.powered --revision 7
```

A source that fails is listed under `part_errors`, and the rest still appear.

### Dedicated server, without a display

```sh
export MCDEV_RUN=server
./gradlew -I "$MCDEV_HOME/dev.gradle" runServer
```

The first start stops and names the `eula.txt` to edit if you accept Minecraft's EULA. The server is configured for 127.0.0.1 only. Anything that needs a screen answers `client_required`.

### On a workstation

To keep the game off your desktop, start it on a disposable display. `MCDEV_DIR` must be the same private directory for Gradle, `mcdev` and the MCP host:

```sh
export MCDEV_DIR="$HOME/.cache/mcdev"
mkdir -p -m 700 "$MCDEV_DIR"
agent-gui env MCDEV_DIR="$MCDEV_DIR" MCDEV_HOME="$MCDEV_HOME" JAVA_HOME="$JAVA_HOME" \
  GRADLE_USER_HOME="$MCDEV_DIR/gradle" ALSOFT_DRIVERS=null \
  ./gradlew -I "$MCDEV_HOME/dev.gradle" runClient
```

## Showcase

With a client running in `showcase/`, `scene.sh` builds the machines and `capture.sh` takes every picture and number on the landing page. It takes about 80 seconds and needs Python 3 and ffmpeg.

## Safety

The bridge only acts in a development launch that `dev.gradle` started. It listens on a Unix socket in a directory only you can enter, never on the network. It opens only its own test world, and disables Microsoft sign-in and LAN publishing for the run. It offers no shell, file access or code evaluation, but Minecraft commands can change that test world freely.

## Layout

| Path | |
|---|---|
| `bridge/` | The Fabric mod |
| `cli/` | The CLI and MCP server |
| `dev.gradle` | The init script |
| `example/` | A small ordinary mod to try it on |
| `showcase/` | Heliograph, a larger one: machines, beams, a 3×3×3 structure and its own screen |
| `site/` | A landing page. Open `index.html` in a browser |
| `experiments/java-reload/` | Swapping one method body in a running game. Separate, and not installed |
