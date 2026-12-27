![mcdev — Simple, lightweight tooling for agent-driven Minecraft mod development](site/media/mcdev.svg)

This is meant to be a simple and lightweight alternative to HeadlessMc and HeadlessMc MCP for Fabric mod development on Linux and [Windows](GUIDE.md#on-windows). The CLI gives agents access to a real Minecraft client so **they** can actually test, develop, and debug your mod.

It is simplistic and minimal by design. My philosophy is that as agents get better, they'll need less and less steering to be competent (in fact, they already are competent). By giving them a simple set of primitive CLI commands, they perform at their best.

Your agent can use the MCP to launch Minecraft in a private test world without opening a window or editing your Gradle files. 
We also have a [rendering on demand](docs/render.md) option to save CPU usage while the agent writes code, for accessibility reasons.

[Agent setup prompt](GUIDE.md#give-this-to-your-agent) · [MCP tools](GUIDE.md#mcp) · [Example mod](showcase/)

[![A beam passes through a lens and powers a kiln in Heliograph. Click to watch the recording.](site/media/loop.webp)](https://kxnar.github.io/mcdev/#film)

*Captured in [Heliograph](showcase/), the Fabric mod we built to test mcdev. [Watch the clip ↗](https://kxnar.github.io/mcdev/#film)*

## Agent's "View"

[![A display of mcdev's capabilities when used by an agent.](site/media/kiln.gif)](https://kxnar.github.io/mcdev/#screen)

The right panel shows the JSON that `mcdev tree` returns for each highlighted element.
When the agent clicks `heliograph:kiln.mode.powered` by name, the button’s `value` changes from `0` to `1`.

[Try the screen inspector](https://kxnar.github.io/mcdev/#screen) · [Watch in full resolution](https://kxnar.github.io/mcdev/media/kiln.mp4) · [How Heliograph exposes custom controls](GUIDE.md#naming-what-a-screen-draws-itself)

## From bug report to regression test

Your agent can replay the steps that triggered a bug, reload code or assets in the same world and compare screenshots before and after the fix. If the test fails again, it gets a screenshot and recent log warnings to investigate.

## Clean up before release

The mcdev bridge stays out of your mod JAR. If you added optional hooks to your mod, those do ship unless you remove them.

[`mcdev clean`](GUIDE.md#removing-mcdev-from-a-project) previews the optional hooks, test files and snapshots you can remove before rebuilding. It flags other references for review and leaves Git history and published JARs untouched.

You can also [test the JAR you're about to publish](docs/release.md). This optional check uses HeadlessMc to launch Minecraft outside Loom and verify that your mod loads and the client enters a world.
