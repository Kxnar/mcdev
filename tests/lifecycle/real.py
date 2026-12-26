#!/usr/bin/env python3
"""Starts, looks at and stops a real Minecraft through nothing but stdio MCP.

Needs MCDEV_HOME, a toolkit built with build.sh, and the Java that tests/fixture needs as JAVA_HOME. Games are
headless and their worlds go to a new directory under ~/.cache, or into MCDEV_DIR if set. KEEP=1 leaves it there.
Each check starts up to four games, one after the other. Names select checks.
"""
import os, shutil, struct, subprocess, sys, tempfile, time, zlib

from mcp import HERE, Server

FIXTURE = os.environ.get("FIXTURE", os.path.join(HERE, "../fixture"))
HOME = os.path.abspath(os.environ["MCDEV_HOME"])
BASE = os.environ.get("MCDEV_DIR") or tempfile.mkdtemp(prefix="mcdev-lr-", dir=os.path.expanduser("~/.cache"))
ENV = {"MCDEV_HOME": HOME, "MCDEV_DIR": BASE, "MCDEV_RUN": "unused"}
PLACE = [2, 65, 2]


def processes():
    """Gradle, its daemon, the worker and the game, but not the MCP server."""
    found = {}
    for pid in filter(str.isdigit, os.listdir("/proc")):
        try:
            if f"MCDEV_DIR={BASE}".encode() in open(f"/proc/{pid}/environ", "rb").read().split(b"\0"):
                command = open(f"/proc/{pid}/cmdline", "rb").read().split(b"\0")
                if b"mcp" not in command and command != [b""] and int(pid) != os.getpid():
                    found[int(pid)] = command[-4:]
        except OSError:
            pass
    return found


def gone(seconds=90):
    end = time.monotonic() + seconds
    while left := processes():
        assert time.monotonic() < end, left
        time.sleep(0.2)


def colours(png):
    """How many different pixels an ordinary 8-bit PNG without interlacing has."""
    assert png[:8] == b"\x89PNG\r\n\x1a\n"
    width, height, depth, kind = struct.unpack(">IIBB", png[16:26])
    size = {2: 3, 6: 4}[kind]
    data, at = b"", 8
    while at < len(png):
        length = struct.unpack(">I", png[at:at + 4])[0]
        if png[at + 4:at + 8] == b"IDAT":
            data += png[at + 8:at + 8 + length]
        at += 12 + length
    raw = zlib.decompress(data)
    assert depth == 8 and len(raw) == height * (1 + width * size)
    row = 1 + width * size
    # Filtered bytes are fine for telling a scene from an empty picture.
    return width, height, len({raw[y * row + x:y * row + x + size] for y in range(0, height, 7) for x in range(1, row, size)})


def ready(server):
    begun = time.monotonic()
    while True:
        try:
            result = server.call("mc_wait", **{"for": "ready"})
            print(f"      ready after {time.monotonic() - begun:.0f} s", flush=True)
            return result
        except Exception as e:
            if getattr(e, "code", None) != "timeout" or time.monotonic() - begun > 900:
                raise


def block(server):
    return server.call("mc_state", target="block", pos=PLACE)


def start_look_and_stop():
    server = Server(FIXTURE, **ENV)
    server.refused("not_running", "mc_state")
    began = server.call("mc_run", action="start", name="real")
    assert began["started"] and began["state"] == "building", began
    ready(server)
    assert server.call("mc_run", action="status")["state"] == "ready"
    assert not server.call("mc_run", action="start", name="real")["started"]
    server.call("mc_world", action="setblock", pos=PLACE, block="minecraft:gold_block")
    assert "gold_block" in str(block(server))
    png = server.picture()
    with open(os.path.join(BASE, "shot.png"), "wb") as file:
        file.write(png)
    width, height, different = colours(png)
    print(f"      screenshot {width}x{height}, {different} colours", flush=True)
    assert width > 300 and height > 200 and different > 50
    displays = [k for p in processes() for k in open(f"/proc/{p}/environ", "rb").read().split(b"\0") if k.startswith((b"DISPLAY=", b"WAYLAND_DISPLAY=")) and b"KnotClient" in open(f"/proc/{p}/cmdline", "rb").read()]
    assert not displays, displays
    begun = time.monotonic()
    ended = server.call("mc_run", action="stop")
    print(f"      stopped after {time.monotonic() - begun:.0f} s: {ended}", flush=True)
    assert ended["state"] == "stopped" and ended["exit_code"] == 0 and "forced" not in ended, ended
    assert not processes(), processes()
    server.disconnect()


def killing_the_server_saves_the_world():
    for again in (False, True):
        server = Server(FIXTURE, **ENV)
        server.call("mc_run", action="start", name="kill")
        ready(server)
        if again:
            assert "diamond_block" in str(block(server)), block(server)
        else:
            server.call("mc_world", action="setblock", pos=PLACE, block="minecraft:diamond_block")
        server.kill() if not again else server.disconnect()
        gone()


def a_game_from_a_shell_survives():
    command = [os.path.join(FIXTURE, "gradlew"), "--no-daemon", "-I", os.path.join(HOME, "dev.gradle"), "runClient"]
    with open(os.path.join(BASE, "shell.log"), "w") as log:
        shell = subprocess.Popen(command, cwd=FIXTURE, env={**os.environ, **ENV, "MCDEV_RUN": "shell", "MCDEV_HEADLESS": "1"}, stdin=subprocess.DEVNULL, stdout=log, stderr=log)
    server = Server(FIXTURE, **ENV)
    server.call("mc_run", action="select", name="shell")
    ready(server)
    server.refused("already_running", "mc_run", action="start")
    assert server.refused("not_owner", "mc_run", action="stop").detail["owner"] == "external"
    server.disconnect()
    time.sleep(3)
    other = Server(FIXTURE, **ENV)
    assert other.call("mc_run", action="select", name="shell")["state"] == "ready"
    assert shell.poll() is None
    other.call("mc_world", action="stop")
    other.disconnect()
    assert shell.wait(60) == 0


def why_not_ready(server):
    """What waiting answers when the world cannot open. It must not take its whole deadline."""
    begun = time.monotonic()
    error = server.refused("world_failed", "mc_wait", **{"for": "ready", "timeout_ms": 240_000})
    print(f"      refused after {time.monotonic() - begun:.0f} s: {error.detail['screen']['class']}", flush=True)
    assert "fixture breaks on purpose" in str(error), error
    assert "fixture breaks on purpose" in str(error.detail["log"]), error.detail
    return error


def a_broken_mod_is_named_and_leaves_no_trap():
    world = lambda: os.path.join(next(os.path.join(BASE, "runs", d) for d in os.listdir(os.path.join(BASE, "runs")) if d.startswith("broken-")), "client/saves/mcdev")

    def broken():
        server = Server(FIXTURE, **ENV, FIXTURE_BREAK="1")
        server.call("mc_run", action="start", name="broken")
        why_not_ready(server)
        # The CLI says the same.
        said = subprocess.run([os.path.join(HOME, "bin/mcdev"), "wait", "ready", "--timeout", "30s"], cwd=FIXTURE, env={**os.environ, **ENV, "MCDEV_RUN": "broken"}, capture_output=True, text=True)
        assert said.returncode == 1 and "world_failed" in said.stderr and "fixture breaks on purpose" in said.stderr, said
        server.call("mc_run", action="stop")
        server.disconnect()
        gone()

    def works(body):
        server = Server(FIXTURE, **ENV)
        server.call("mc_run", action="start", name="broken")
        ready(server)
        body(server)
        server.call("mc_run", action="stop")
        server.disconnect()
        gone()

    broken()
    # The game leaves a world without its main file, which it cannot open again.
    assert os.path.isdir(world()) and not os.path.exists(os.path.join(world(), "level.dat")), os.listdir(world())
    works(lambda server: server.call("mc_world", action="setblock", pos=PLACE, block="minecraft:diamond_block"))
    options = open(os.path.join(world(), "../../options.txt")).read()
    assert "tutorialStep:none" in options, options
    # A world that was fine before is still there afterwards.
    broken()
    works(lambda server: block(server)["id"] == "minecraft:diamond_block" or sys.exit("the world was lost"))


CHECKS = [start_look_and_stop, killing_the_server_saves_the_world, a_game_from_a_shell_survives, a_broken_mod_is_named_and_leaves_no_trap]
try:
    for body in CHECKS:
        if len(sys.argv) < 2 or any(n in body.__name__ for n in sys.argv[1:]):
            print("      " + body.__name__, flush=True)
            body()
            gone()
            print("ok    " + body.__name__, flush=True)
finally:
    for pid in processes():
        os.kill(pid, 15)
    if os.environ.get("KEEP") or "MCDEV_DIR" in os.environ:
        print("      kept " + BASE)
    else:
        time.sleep(2)
        shutil.rmtree(BASE, ignore_errors=True)
