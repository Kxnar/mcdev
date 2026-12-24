![mcdev — Simple headless testing for agent-driven Minecraft mod development](site/media/mcdev.svg)

mcdev is a lightweight CLI and MCP server for testing Fabric mods on Linux. Your coding agent can launch Minecraft in a private world, reproduce a bug and show you the fix without opening a window.

No changes to your Gradle files. Turn on [rendering on demand](docs/render.md) to save CPU while the agent edits code.

[Agent setup prompt](GUIDE.md#give-this-to-your-agent) · [MCP tools](GUIDE.md#mcp) · [Example mod](showcase/)

[![A beam passes through a lens and powers a kiln in Heliograph. Click to watch the recording.](site/media/loop.webp)](site/media/loop.mp4)

*Captured in [Heliograph](showcase/), the Fabric mod we built to test mcdev. [Watch the clip ↗](site/media/loop.mp4)*

## One command, two views

Each `mcdev step 20` advances the world and the kiln screen together. Watch the beams above and the progress bars below. Amber adds **20** points per step, Cyan **40** and Violet **80**.

[![Three kilns run for 60 ticks. The amber kiln then appears beside the JSON for slot 3, the progress bar and the redstone button.](site/media/kiln.gif)](site/media/kiln.mp4)

After 60 ticks, Violet has smelted one ingot and started the next. The agent then inspects the amber kiln.

The right panel shows the JSON that `mcdev tree` returns for each highlighted element. Slot 3 holds 12 amethyst shards, and the progress bar reads 60 of 200. When the agent clicks `heliograph:kiln.mode.powered` by name, the button’s `value` changes from `0` to `1`.

[Watch in full resolution](site/media/kiln.mp4) · [How Heliograph exposes custom controls](GUIDE.md#naming-what-a-screen-draws-itself)

## From bug report to regression test

Your agent can replay the steps that triggered a bug, reload code or assets in the same world and compare screenshots before and after the fix. If the test fails again, it gets a screenshot and recent log warnings to investigate.

## Check the release

The bridge stays out of your mod JAR. The optional [HeadlessMc smoke test](docs/release.md) launches the packaged JAR outside Loom and checks that your mod loads and the client enters a world.

[`mcdev clean`](GUIDE.md#removing-mcdev-from-a-project) previews the optional hooks, test files and snapshots you can remove before rebuilding. It flags other references for review and leaves Git history and published JARs untouched.
