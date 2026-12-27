# Rendering on demand

A headless client normally draws every frame, although nobody sees most of them. With this option it draws only when something needs a frame, and otherwise spends its time on the game itself.

```sh
MCDEV_HEADLESS=1 MCDEV_RENDER=demand ./gradlew -I "$MCDEV_HOME/dev.gradle" runClient
```

It is off by default. `MCDEV_RENDER=always`, or no value, draws every frame as before. `mcdev` itself is used the same way in both. `dev.gradle` passes the choice on as the JVM property `mcdev.render=demand`, which works on its own too if your run configuration sets it.

`mcdev state` then has `"rendering": "on_demand"` under `client`, and the log says `mcdev draws frames on demand`.

The idea is from [hmc-optimizations](https://github.com/headlesshq/hmc-optimizations). The code is not.

## When it draws

| | |
|---|---|
| Pictures, captures, recordings | Every frame while they run. |
| `--fixed` recordings, with or without a seed | Every frame, after a warm-up that ends before the clock is held. |
| `wait frames`, `wait ready`, and actions that wait for a frame | Every frame until they are done. |
| `camera pose --over` | Every frame until the camera is there, after a warm-up that ends before it sets off. |
| `trace start` to `trace stop` | Every frame, so a trace is of a game that draws. |
| `state performance` | Draws for a second and reports that second. |
| A screen or a loading overlay is open, or no world is | Every frame. Screens react to the pointer while they are drawn. |
| Otherwise | One frame a second, so that nothing the game or a mod puts off until the next frame piles up. |

A client that rests still runs client and server ticks, packets, light updates, sounds, texture animation and the camera. Its loop turns up to 100 times a second, and a request wakes it at once.

## Fresh pictures

While it rests, chunks that changed or came into view are not built. A picture, capture, recording, trace or measurement therefore first draws until the terrain in view has stayed the same for 10 frames and 150 ms, and then does what it always does. After a rest a picture so takes a few tenths of a second longer. New terrain in view is shown at once instead of fading in, because it would have done that during the rest. Terrain that never settles, such as a machine that keeps changing blocks, is drawn as it is after 5 seconds, or after half of the request's deadline if that is shorter.

A view that moves, such as `camera orbit`, does not count as terrain that changes. If it keeps coming to terrain that is not built yet, the picture is taken after a second.

Server ticks go on during the warm-up. For a scene that must not move before the first frame, `mcdev pause` first.

## What it saves

Processor use of an idle client in the empty test world, as a share of one core over 20 seconds, about a minute after it became ready:

| Minecraft | Every frame | On demand |
|---|---|---|
| 1.20.1 | 129% at 117 fps | 30% |
| 1.21.1 | 128% at 117 fps | 28% |
| 1.21.11 | 127% at 30 fps | 28% |
| 26.2 | 51% at 30 fps | 17% |
| 26.4.1 | 18% at 30 fps | 14% |

These are single runs on a 16-thread desktop with a graphics card that was also busy with other work, so take them as rough. Most of the difference is the render thread.

Since 1.21.11 Minecraft itself draws only 30 frames a second after a minute without input, and 10 after ten minutes. That is why little is left to save on 26.4.1. Right after the start, at 120 fps, it was 48% against 26% there. Requests that draw on demand lift that limit again, so their frames come at the full rate.

`tests/render.py --idle 20` measures a running game in either mode.

## Limits

- It needs a headless client. With a window, also a hidden one, the client logs a warning and draws every frame. Only on Windows, where headless means a hidden window, does that work.
- It works with all versions mcdev supports: 1.20.1, 1.21.1, 1.21.11, 26.2 and 26.4.1. Up to 1.21.11 it leaves out drawing, the copy to the window and the wait between frames, but still clears the framebuffer. From 26 on it leaves out the whole frame.
- If another mod replaced the calls it hooks into, or the game fails without a frame, the client draws every frame. Renderers such as Sodium have not been tried. Those that keep their own list of chunks only get the 10 frames and 150 ms, and whatever they report as unfinished.
- Mods that do game logic while drawing do it once a second. Draw every frame to test those.
- The game's own profilers, such as the F3 charts and `F3+L`, do not count as a need for frames.
- `frame` in `mcdev state` counts frames that were drawn, so it hardly moves during a rest.

## Tests

`tests/render.py` needs a fixture game started as above, and `tests/smoke.py` passes in this mode too:

```sh
cd tests/fixture
MCDEV_HEADLESS=1 MCDEV_RENDER=demand MCDEV_RUN=render ./gradlew -I "$MCDEV_HOME/dev.gradle" -Pminecraft_version=1.20.1 runClient
MCDEV_RUN=render ../render.py
```
