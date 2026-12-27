# Starting and stopping the game over MCP

This is about agents that have only MCP. With a shell, `mcdev start`, `mcdev wait ready` and `mcdev stop` do the same, and a game started that way goes on until `mcdev stop`.

An agent that has only MCP can start the project's own client, use it and stop it. Configure `mcdev mcp` as described in the [guide](../GUIDE.md#mcp), then:

```
mc_run        {"action": "start", "name": "agent"}   returns at once
mc_wait       {"for": "ready"}                       returns when the world can be used, or says why it cannot
mc_screenshot {}
mc_run        {"action": "stop"}                     saves the world and ends the game
```

The client always runs [without a display](../GUIDE.md#without-a-display), or on [Windows](../GUIDE.md#on-windows) with a window that never shows. Nothing is heard.

## Actions

| `action` | |
|---|---|
| `start` | Starts the client. If this server already started it, `started` is `false` and nothing else happens |
| `status` | How far a run is, and who owns it |
| `stop` | Saves, stops the game and waits until Gradle and everything it started is gone. Only for games this server started |
| `select` | Makes the other tools use a run that is already there, such as one started from a shell |

`name` is a run, like `MCDEV_RUN`: 1 to 24 letters, digits, `-` or `_`, with a test world, log and options of its own. Starting a name again later reopens its world. Without `name`, `mc_run` uses the run in use. That is the one last started or selected here, or else `MCDEV_RUN` or `dev`. A server can start several runs, and `also_started` lists the others.

`start` also takes `size`, `terrain`, `seed`, `fresh` and `server`, which are the [options of `mcdev start`](../GUIDE.md#use).

`timeout_ms` limits how long `stop` waits, 2 minutes by default. After a timeout the game is still being stopped, and calling `stop` again waits for it.

## Status

| `state` | |
|---|---|
| `building` | Gradle is at work and the game does not run yet |
| `starting` | The game runs but is not ready |
| `ready` | The world is loaded and drawn |
| `stopping` | |
| `stopped` | After `stop` |
| `exited` | The game ended by itself without an error, for example after `mc_world` `stop` |
| `failed` | Gradle or the game ended with an error. `output` has its last lines and `log` the whole file |
| `not_running` | |

`owner` is `this_server`, `another_server` for a game that another MCP server started, `external` for one that `mc_run` did not start, or `none`.

`mc_wait` `ready` answers `startup_failed` with the same details as soon as a launch has failed. It answers `timeout` if the game is still starting, which a first start with its downloads can take minutes to do. The launch goes on, so wait again. It answers `world_failed` with the error from the log if the game started but its test world did not load. That game goes on running, so `stop` it, fix the error and start again. After a crash, every tool answers `crashed` with the exception, and `mc_state` `{"target": "logs"}` still reads the game's log and crash report.

A stopped launch has the game's own reply under `game`. If the game did not react, it is ended without saving, with `forced` and `stop_error`.

## What is run

Always this, in the project's root:

```sh
MCDEV_HEADLESS=1 ./gradlew --no-daemon --no-configuration-cache --console=plain -I "$MCDEV_HOME/dev.gradle" runClient
```

On Windows it is `gradlew.bat`, so the project needs that part of the Gradle wrapper.

With `server` it is `runServer`. The other options become `MCDEV_SIZE`, `MCDEV_TERRAIN` and `MCDEV_FRESH`, which `dev.gradle` checks again. A request cannot add tasks, arguments, JVM options or environment variables, and unknown fields are refused. It does run the project's own build, so use it only on projects you trust.

`MCDEV_HOME` and `JAVA_HOME` come from the MCP server's environment. Set them in the host's configuration if needed. Without `MCDEV_HOME`, the directory above the executable's `bin/` is used. If a project has several modules with `runClient`, Gradle would start them all, and only the first gets the run.

## Who stops what

- A run has one game. `start` answers `already_running` if anyone else has it.
- `stop` answers `not_owner` for a game that this server did not start. `mc_world` `{"action": "stop"}` stops any game, so use that only if the user wants it.
- When the server ends, the games it started are saved and stopped, also if the host killed it. A small worker process per launch sees to that. It is in a session of its own and notices when the server is gone. On Windows it leaves the server's process tree, which `taskkill /T` ends, and keeps Gradle and the game in a job object that ends with it.
- Games started from a shell or by another server go on running.
- While Gradle works for a run, it holds a lock on `build.lock` in the run's directory. That is how `mcdev wait ready` and `status` notice a `./gradlew` that was started by hand. On Windows they notice it only once Gradle has read `dev.gradle`, so a failure is reported after 5 seconds there.
- A new server does not take over a game from an earlier one, because that game is already ending. Wait until `status` says `not_running`, then start it again. Its world is still there.

## Tests

```sh
tests/lifecycle/fake.py   # who may start and stop what, with stand-ins for Gradle and Minecraft
tests/lifecycle/real.py   # a real Minecraft from tests/fixture, with a screenshot
tests/build_lock.py       # build.lock with a real Gradle, with and without its configuration cache, but no game
```

The first two talk to a real `mcdev mcp` over stdio, and to the command line. The last two need `MCDEV_HOME` and `JAVA_HOME`.
