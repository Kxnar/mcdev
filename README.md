![mcdev — Simple headless testing for agent-driven Minecraft mod development](site/media/mcdev.svg)

Your coding agent can launch the real Minecraft client headlessly, reproduce a bug in your Fabric mod and check its fix without taking over your screen.

[Agent setup prompt](GUIDE.md#give-this-to-your-agent) · [MCP tools](GUIDE.md#mcp) · [Example mod](showcase/)

[![A beam passes through a lens and powers a kiln in Heliograph. Click to watch the recording.](site/media/loop.webp)](site/media/loop.mp4)

*Captured in [Heliograph](showcase/), the Fabric mod we built to test mcdev. [Watch the clip ↗](site/media/loop.mp4)*

## One command, two views

Each `mcdev step 20` advances the world and the kiln screen together. Watch the beams above and the progress bars below. Amber adds **20** points per step, Cyan **40** and Violet **80**.

[![Three lens tests with matching kiln screens. After 60 ticks the agent inspects slot 3 and switches the amber kiln to redstone mode.](site/media/kiln.gif)](site/media/kiln.mp4)

At 60 ticks, Violet has smelted one ingot and started the next. The agent then inspects slot 3, reads the amber kiln’s progress and clicks its redstone control by name.

[Watch in full resolution](site/media/kiln.mp4) · [How Heliograph exposes custom controls](GUIDE.md#naming-what-a-screen-draws-itself)

## From bug report to regression test

Your agent can replay the steps that triggered a bug, reload code or assets in the same world and compare screenshots before and after the fix. If the test fails again, it gets a screenshot and recent log warnings to investigate.

## Clean up before release

The bridge stays out of your mod JAR. [`mcdev clean`](GUIDE.md#removing-mcdev-from-a-project) previews the optional hooks, test files and snapshots you can remove before rebuilding. It flags other references for review and leaves Git history and published JARs untouched.
