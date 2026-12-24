![mcdev — Simple headless testing for agent-driven Minecraft mod development](site/media/mcdev.svg)

This is meant to be a simple and lightweight alternative to HeadlessMC and HeadlessMC MCP. With the CLI, agents have access to your game, allowing **them** to actually test, develop, and debug your Minecraft mod. 

It is simplistic and minimal by design. My philosophy is as agents get better, they'll need less and less steering to be competent (in fact, they already are competent). By giving them a simple set of primitive CLI commands, they perform at their best.

[Agent setup prompt](GUIDE.md#give-this-to-your-agent) · [MCP tools](GUIDE.md#mcp) · [Example mod](showcase/)

[![A beam passes through a lens and powers a kiln in Heliograph. Click to watch the recording.](site/media/loop.webp)](site/media/loop.mp4)

*Captured in [Heliograph](showcase/), the Fabric mod we built to test mcdev. [Watch the clip ↗](site/media/loop.mp4)*

## Agent's "View"

[![A display of mcdev's capabilities when used by an agent.](site/media/kiln.gif)](site/media/kiln.mp4)

The right panel shows the JSON that `mcdev tree` returns for each highlighted element. 
When the agent clicks `heliograph:kiln.mode.powered` by name, the button’s `value` changes from `0` to `1`.

[Watch in full resolution](site/media/kiln.mp4) · [How Heliograph exposes custom controls](GUIDE.md#naming-what-a-screen-draws-itself)

## From bug report to regression test

Your agent can replay the steps that triggered a bug, reload code or assets in the same world and compare screenshots before and after the fix. If the test fails again, it gets a screenshot and recent log warnings to investigate.

## Clean up before release

mcdev stays out of your mod JAR, in case you're concerned about this tool being traced inside your mod repo. 

[`mcdev clean`](GUIDE.md#removing-mcdev-from-a-project) previews the optional hooks, test files and snapshots you can remove before rebuilding. It flags other references for review and leaves Git history and published JARs untouched.
