![mcdev — Simple headless testing for agent-driven Minecraft mod development](site/media/mcdev.svg)

Your coding agent can run your Fabric mod in the real Minecraft client, play through a bug and check its fix. It all runs headlessly on Linux, leaving your desktop alone.

[Agent guide](GUIDE.md) · [MCP](GUIDE.md#mcp) · [Example mod](showcase/)

[![A beam passes through a lens and powers a kiln in Heliograph. Click to watch the recording.](site/media/loop.webp)](site/media/loop.mp4)

*Captured in [Heliograph](showcase/), the Fabric mod we built to test mcdev. [Watch the clip ↗](site/media/loop.mp4)*

## How much work does a kiln do in 20 ticks?

Your agent can pause the game and advance it by exactly 20 ticks. We ran [the same test](showcase/capture.sh) with three lenses to see how each one affected the kiln.

| Amber | Cyan | Violet |
| :---: | :---: | :---: |
| ![Amber beam](site/media/lens-amber.webp) | ![Cyan beam](site/media/lens-cyan.webp) | ![Violet beam](site/media/lens-violet.webp) |
| **+20** progress | **+40** progress | **+80** progress |

## Can it read a custom screen?

<img align="right" width="36%" src="site/media/kiln.webp" alt="Light Kiln showing a cyan beam, copper ingots and a partially filled progress bar">

Yes. Alongside the screenshot, your agent can read slots, buttons and any custom controls the mod exposes.

In [this capture](site/media/captures.js), the kiln reports **130 of 200 progress points**. The agent can check that the screen says **65% done** and switch modes by name, even if the button moves.

<br clear="right">

## From bug report to regression test

Your agent can replay the steps that triggered a bug, reload code or assets in the same world and compare screenshots before and after the fix. If the test fails again, it gets a screenshot and recent log warnings to investigate.
