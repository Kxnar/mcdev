# mcdev

Hands and eyes for a coding agent inside a running Minecraft, for developing ordinary Fabric mods.

- a development-only Fabric mod, the *bridge*, loaded into the game Loom starts
- `mcdev`, a small executable with a CLI and a stdio MCP server that share one set of requests
- `dev.gradle`, an init script that adds the bridge to a run you start with `-I`

Your project is not changed. Without `-I`, Gradle runs and the built JAR contain nothing of this. The design and its limits are in [IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md).

Runs on Linux and [Windows](#on-windows) with Minecraft 1.20.1, 1.21.1, 1.21.11, 26.2 and 26.4.1. `dev.gradle` picks the bridge for your project's version and stops with a message for any other. The 1.x versions need Fabric Loader 0.16 or later, the 26.x versions 0.20.1.

## Give this to your agent

An agent with shell access can build and use the CLI directly. Open your Fabric project and give it a task like this one.

> Read https://github.com/Kxnar/mcdev/blob/main/GUIDE.md and set up mcdev outside this project if needed. Launch this mod headlessly in a separate test world. Reproduce the bug, fix it, then rerun the same check. Show me the before and after screenshots and what you verified.

Include the bug and what you expected to happen. The agent needs access to the project, the build tools and the game. For an agent that uses [MCP](#mcp), configure the server once in its host. The server advertises its tools and startup instructions when it connects. It can also [start and stop the game](docs/lifecycle.md) itself, so no shell is needed.

## Build

Needs Rust, and Java 25 as `JAVA_HOME`. The game runs on whichever Java your project uses.

```sh
./build.sh
export MCDEV_HOME="$PWD/dist" PATH="$PWD/dist/bin:$PATH"
```

### On Windows

Needs Windows 10 1809 or later, Rust with Microsoft's C++ build tools, and [Git for Windows](https://gitforwindows.org), whose Git Bash runs `build.sh` and `get-jbr.sh`. In Git Bash every command in this guide works as it is written. After `./build.sh` there, PowerShell works too:

```powershell
$env:MCDEV_HOME = "C:\path\to\mcdev\dist"
$env:PATH = "$env:MCDEV_HOME\bin;$env:PATH"
$env:MCDEV_HEADLESS = "1"
.\gradlew.bat -I "$env:MCDEV_HOME\dev.gradle" runClient
```

- `MCDEV_HEADLESS=1` starts an ordinary client whose window never shows. It is silent and draws with your graphics driver, so the PC needs one for OpenGL or Vulkan.
- It does not use your desktop, so it is meant to work over SSH and in services and scheduled tasks too. All tests pass on a non-interactive desktop like the one those get. It has not been tried yet with nobody signed in. Start Gradle with `--no-daemon` there, or the game may end up in a daemon from your own session, which ends when you sign out.
- Start the Python scripts, such as the [tests](#tests), with `python` in front.
- Save pictures with `--out`. Windows PowerShell changes the bytes of `mcdev shot > file.png`.
- If `build.sh` or `gradlew` fails on `\r`, the checkout is from before Windows was supported. Clone it again.

## Try the example headlessly

From the repository root, build with Rust and JDK 25. Set `JAVA_HOME` to the JDK. Headless rendering uses Mesa on Linux.

```sh
./build.sh
export MCDEV_HOME="$PWD/dist"
cd example
MCDEV_HEADLESS=1 ./gradlew -I "$MCDEV_HOME/dev.gradle" runClient
```

In a second terminal, from the repository root, run the lamp test.

```sh
export PATH="$PWD/dist/bin:$PATH"
cd example
mcdev wait ready
mcdev test checks/lamp.mcdev
mcdev stop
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
mcdev shot --out chest.png
mcdev stop
```

The first start creates a flat test world with grass at Y=64. Later starts reopen it. `MCDEV_RUN=name`, set for both Gradle and `mcdev`, gives a separate run with its own world. Fresh clients still show Minecraft's own tutorial hints.

Results are JSON on stdout. Errors are JSON on stderr with a nonzero exit. `mcdev --help` lists every verb.

### MCP

Have the agent host start `mcdev mcp` over stdio with the project as its working directory, for example:

```json
{ "mcpServers": { "mcdev": { "command": "/path/to/dist/bin/mcdev", "args": ["mcp"] } } }
```

On Windows the command is `C:\\path\\to\\dist\\bin\\mcdev.exe`.

If the host starts it elsewhere, set `MCDEV_PROJECT` to the project. The tools are `mc_run`, `mc_state`, `mc_tree`, `mc_act`, `mc_world`, `mc_wait`, `mc_screenshot`, `mc_record`, `mc_trace` and `mc_reload`. The server can start before the game and answers `not_running` until there is one. `mc_run` starts one without a window and stops it again. See [Starting and stopping the game over MCP](docs/lifecycle.md).

### Things worth knowing

- Positions in `state`, `setblock` and `interact` are blocks. `teleport` takes exact coordinates.
- Clicks need the `revision` from `tree`. A changed screen refuses them, so read `tree` again. They can name a slot, a widget, a part your mod names, or a point: `mcdev click slot 3 --revision 7`.
- An action's reply says that input was sent. Read the state to see what it did.
- One change runs at a time. Others get `busy`. Reads and waits always run.
- `wait ready` reports `screen_waiting` when the game asks something first, such as Fabric's warning about removed content. Use `tree` and `click` to answer it.
- `reload assets ID` and `reload data ID` apply an edited texture, model, language file, recipe or tag from your source tree. New files, files the build changes and startup data answer `restart_required`.
- `goto` finds its way around obstacles, up steps and down short drops, through what the client has loaded. `--via X Y Z` adds stops. `follow` walks straight.
- [`logs`](docs/logs.md) reads the game's log and newest crash report from disk, so it also answers after a crash. Pass its `cursor` to `--after` for only what is new.
- `events` include messages: chat, the action bar and titles.
- `pause`, `step N` and `resume` control server ticks exactly. `tick rate 200 --for 400` runs ticks quickly and restores the rate.

### Changing Java while it runs

```sh
mcdev reload java   # every source you edited since it was compiled
mcdev watch         # Java, resources and data, whenever a file changes
```

All changed classes are replaced together between two ticks, or none is. Changed mixins are applied to their targets again. The compiled classes also go to your build directory, so the next start has them.

New classes that existing code starts to use are always fine. For the rest it depends on the Java the game runs on, and `mcdev state` says which under `java_reload`:

- **An ordinary Java** (`method bodies`) can only replace the bodies of existing methods. A new method, field or lambda, or a new mixin, answers `restart_required` with the reason, and nothing changes.
- **JetBrains' Java** (`any change`) can also add and remove methods, fields, lambdas and mixins, and add interfaces. `"$MCDEV_HOME/get-jbr.sh" 21` fetches it if your game runs on Java 21 or older, and `get-jbr.sh 25` if on a later one, as Minecraft 26 does. Each is about 250 MB. From then on `dev.gradle` starts games with it. `MCDEV_JBR=0` goes back to your project's own Java for one run.

With JetBrains' Java, a new static field gets its initial value, but a new field in objects that already exist is 0, `false` or `null`. The answer lists these under `not_applied`. A new mixin must be listed in its `mixins.json` first. A removed interface stays until the next start. New enum constants and another superclass still need a restart. Each reload stops the game for a quarter of a second, or a few seconds when a class with many subclasses such as `Entity` changes shape. On Java 25 it also turns off an optimisation of the virtual machine that is not safe with reloads yet, so measure final performance with `MCDEV_JBR=0`.

Code that already ran, such as `onInitialize` or a static initialiser, does not run again on either. That includes registering blocks and items. Kotlin and annotation processors need `./gradlew classes` first, then `mcdev reload java` loads the result.

### Pictures and video

```sh
mcdev shot --no-hud --out world.png        # without the HUD and screens
mcdev shot --stage ui --out ui.png         # only those, on a transparent background
mcdev record out.mp4 --seconds 5           # or: record start out.mp4 … record stop
mcdev record out.mp4 --seconds 5 --fixed   # exactly 1/60 s of game per frame
mcdev sheet out.mp4 sheet.png              # evenly spaced frames in one picture
mcdev diff before.png after.png --out changed.png
mcdev snapshot kiln --update               # keep snapshots/kiln.png, then compare with it
```

Video needs ffmpeg. `--fixed` moves the server and the client by the same step before each frame, so a slow computer still gives smooth video. `--stage ui` draws the interface over black and then over white to find what is transparent, so something that moves between those two frames leaves a trace.

To get the same film twice, add a seed, and start from the same scene:

```sh
mcdev record out.mp4 --seconds 5 --fixed --seed 7
mcdev seed 7                               # the same for whatever comes next, without a film
```

Mobs, particles, drops, sounds, texture animations and everything else that uses Minecraft's random numbers then repeat, down to identical frames. It clears the particles in view and moves the game time on by a few seconds. A mod's own `new Random()`, `ThreadLocalRandom` and work on other threads stay random, clouds move with the game time, and background music starts when it likes.

### Sounds

mcdev reports sounds the way subtitles do, also when the game is silent:

```sh
mcdev state sounds                                       # playing now, and the last 20 that played
mcdev state sounds minecraft:block.chest.open --after CURSOR
mcdev wait sound minecraft:block.chest.open --after CURSOR
```

Each has its ID, category, subtitle, position, volume, pitch and distance. Minecraft picks one of a sound's files at random, so waits and filters go by the ID. `file` is the one it picked and `choices` how many there are. After `mcdev seed 7` it picks the same ones again.

A sound that the player cannot hear has a `problem`: it is not in any `sounds.json`, its files are missing, it is too far away or its volume is 0. A wait does not accept those, and names the problem when its time is up. What counts is the client, so a sound the server never sent does not appear. `events` leaves sounds out, because there are so many.

### Performance

`mcdev state performance` has percentiles for the time between frames, on the CPU and on the GPU, and for server ticks. `mcdev wait frames 300` measures just the next 300 frames. GPU times need OpenGL and are left out with Vulkan.

`mcdev trace start` and `mcdev trace stop` record the game's own profiler sections. The reply lists the most expensive ones, and sums entities and block entities by type and namespace. The file opens in [Perfetto](https://ui.perfetto.dev).

### Repeatable checks

A file of commands with expectations, one a line:

```sh
# opening the chest
setblock 0 65 2 minecraft:chest
interact 0 65 2
wait screen minecraft:generic_9x3
tree
expect slots.0.id == 0
click slot 0 --revision {revision}
fails not_found state recipe example:none
```

`mcdev test checks/*.mcdev` runs each file to its first failure and exits nonzero if there was one. A failure comes with a screenshot and the log's recent warnings.

- `expect PATH` looks into the last result, with `==`, `!=`, `<`, `<=`, `>`, `>=` or `contains` and a value. `expect no PATH` wants nothing there.
- `{path}` puts a value from the last result into a command. `{revision}` is always the newest one, and `let NAME = PATH` remembers any other.
- `fails CODE command` wants that error. `try command` accepts any refusal, for example from clearing an empty area.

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

### Removing mcdev from a project

The bridge is never in your JAR, but the entrypoints above and their classes are, because they are part of your mod. `clean` finds them, and the `*.mcdev` checks and `snapshots/*.png` in the project:

```sh
mcdev clean                  # only lists
mcdev clean --apply          # removes what it listed
mcdev clean --apply --runs   # also this project's test worlds, logs and recordings
./gradlew clean build        # a JAR without them
```

- What it removes from the project is first copied to `removed/` in the mcdev directory, `~/.cache/mcdev` by default. Runs are deleted for good, and only while no game uses them.
- A class that other code still names stays, and is listed under `kept` with the reason.
- `mentions` lists other files that say `mcdev`, such as `.mcp.json` or a build script, and comments that name a removed class. Those are yours to edit.
- Pictures you saved elsewhere with `--out`, Git history and JARs you already published are not touched.

### Without a display

On Linux the client also runs on a machine with no screen, such as a build server or over SSH. With neither `DISPLAY` nor `WAYLAND_DISPLAY` set this happens by itself. On a desktop, ask for it:

```sh
MCDEV_HEADLESS=1 ./gradlew -I "$MCDEV_HOME/dev.gradle" runClient
```

Everything works as with a window, including pictures and input. Nothing is heard, but `mcdev state sounds` still tells what plays. It draws on the graphics card if there is one and needs Mesa's drivers. Others have not been tried.

`MCDEV_HIDDEN=1` instead connects to your display and keeps the window hidden. On [Windows](#on-windows) both do that.

`MCDEV_RENDER=demand`, together with headless, draws only when something needs a frame and so uses less of the processor. See [docs/render.md](docs/render.md).

### Dedicated server

```sh
export MCDEV_RUN=server
./gradlew -I "$MCDEV_HOME/dev.gradle" runServer
```

The first start stops and names the `eula.txt` to edit if you accept Minecraft's EULA. The server is configured for 127.0.0.1 only. Anything that needs a screen answers `client_required`.

### Testing the built JAR

`release-smoke/release_smoke.py` starts the JAR you would publish in a real client without Loom or mcdev, and checks that it gets into a world. It is optional and separate from the build. See [docs/release.md](docs/release.md).

## Tests

`cargo test` in `cli/` needs no game. `tests/smoke.py` drives a small mod in `tests/fixture` through everything above. Start it with the version to test, then run the script from another shell:

```sh
cd tests/fixture
MCDEV_HEADLESS=1 MCDEV_RUN=v1_20_1 ./gradlew -I "$MCDEV_HOME/dev.gradle" -Pminecraft_version=1.20.1 runClient
MCDEV_RUN=v1_20_1 ../smoke.py
```

On Windows, `python tests/off_desktop.py COMMAND` runs a command away from your desktop, the way a service does. Put it in front of `./gradlew.bat --no-daemon ...` to test that.

## Showcase

With a client running in `showcase/`, `scene.sh` builds the machines and `capture.sh` takes every picture and number on the landing page. It takes about 80 seconds and needs Python 3 and ffmpeg.

## Safety

The bridge only acts in a development launch that `dev.gradle` started. It listens on a Unix socket in a directory only you can enter, never on the network. Windows has such sockets too, and there the directory's access rules name only you. It opens only its own test world, and disables Microsoft sign-in and LAN publishing for the run. It offers no shell or file access, and the only code it loads is your project's own, but Minecraft commands can change that test world freely.

## Layout

| Path | |
|---|---|
| `bridge/` | The Fabric mod |
| `cli/` | The CLI and MCP server |
| `dev.gradle` | The init script |
| `example/` | A small ordinary mod to try it on |
| `showcase/` | Heliograph, a larger one: machines, beams, a 3×3×3 structure and its own screen |
| `release-smoke/` | An optional test of built JARs with HeadlessMc |
| `tests/` | The smoke test and its mod |
| `site/` | A landing page. Open `index.html` in a browser |
