# Testing a built JAR

Loom's `runClient` starts your classes from the build directory. What you publish is a JAR, and it can fail where the development run did not: a file left out, a dependency not declared, a mixin or name that was not remapped. `release-smoke/release_smoke.py` starts the JAR itself in an ordinary Fabric installation, with no Gradle or Loom and without the mcdev bridge.

It is optional. No build runs it or needs it.

## Use

```sh
cd example && ./gradlew build && cd ..
release-smoke/release_smoke.py example/build/libs/example-1.0.0.jar \
    --minecraft 26.4.1 --fabric-api 0.170.1+26.4.1
```

It passes if all of this is true:

- Fabric loaded your mod from that file, with the version in its `fabric.mod.json`
- the client finished loading, opened a new survival world and the player lived in it for 100 ticks
- there was no crash report, and the game then quit by itself with exit code 0
- it was done within `--timeout`, 600 seconds by default

The answer is JSON on stdout. Progress goes to stderr, with the end of the game's log after a failure.

| Exit | |
|---|---|
| 0 | It passed |
| 1 | It did not. `error.code` is `bad_jar`, `missing_mod`, `other_jar`, `other_version`, `crashed`, `exited` or `timeout` |
| 2 | It could not be tried, for example because a download failed. This says nothing about your mod |

After a failure, `run` names the directory with `game.log`, `install.log` and the game's own files. It is yours to delete. After a pass it is deleted, unless you give `--keep`.

| Option | |
|---|---|
| `--fabric-api VERSION` | Downloads that Fabric API. Leave it out if your mod does not need it |
| `--mod JAR` | Another mod yours needs. Can be repeated |
| `--loader VERSION` | Fabric Loader, 0.20.1 by default. Try the oldest one you declare |
| `--java HOME` | A JDK. Can be repeated |
| `--cache DIR` | Where downloads are kept, `~/.cache/mcdev-release` by default |

Dependencies are not found for you. A missing one fails with `exited`, and the log names it.

## What it needs

- Linux or Windows, and Python 3.9 or later. No display, graphics driver or Xvfb. On Windows, start it with `python release-smoke\release_smoke.py`.
- JDK 25 as `JAVA_HOME` or `--java`, for HeadlessMc and to compile the probe below.
- The Java that the game asks for, if that is not 25: `--java` with a Java 17 for Minecraft 1.20.1, a Java 21 for 1.21.x. None is downloaded.
- About 300 MB of downloads for the first version and room for the game's heap, 2 GB unless `--memory` says otherwise. One test runs at a time, others wait.
- Internet access, also later. The game itself tries to reach Mojang's services, and goes on without them.

## How it works

[HeadlessMc](https://github.com/headlesshq/headlessmc) installs and launches the game. The version is pinned to 3.0.0-RC9, the one that HeadlessMc's own [MC-Runtime-Test](https://github.com/headlesshq/mc-runtime-test) action uses, and its checksum is checked. It is a release candidate, but the last 2.x release is older than Minecraft 26.4.1.

A small mod, the *probe*, is compiled for each run and put next to yours. It opens the world and reports each step. Without it a failure can look like success: Minecraft exits with 0 when it cannot create a window. MC-Runtime-Test has a mod for the same purpose, but not for 26.4.1. The probe finds Minecraft's classes by name, so a new version can break it. That is reported as exit 2.

Every run gets its own game directory, home, XDG directories and temporary directory, and no variables from your shell. It does not see your Minecraft profiles, HeadlessMc settings or accounts. It uses HeadlessMc's offline account, which is meant for tests like this one and does not let anyone play.

Tried with Minecraft 1.20.1, 1.21.1, 1.21.11, 26.2 and 26.4.1, on x86-64.

## What it does not tell you

- **Nothing is drawn.** HeadlessMc puts a stand-in in the place of LWJGL. Shaders are not compiled, and broken rendering, sound or input goes unnoticed. Mods that call native graphics libraries themselves may fail here and work for players. Use mcdev with `MCDEV_HEADLESS=1` to see pictures. Its `lwjgl-pre` stand-in is a preview, and the only one that starts 26.4.1.
- Minecraft's own sounds and other downloaded assets are empty files.
- Only a new world in single player is tried, not a dedicated server, an old world or your mod's features.
- A mod that opens its own window or question before the title screen can hold it up until the time is over.

## Tests

```sh
tests/test_release_smoke.py          # the script, with stand-ins for Java and the game
tests/release_smoke_real.py          # the built example, and three broken copies, in real games
```
