#!/usr/bin/env python3
"""Starts, looks at and stops a real Minecraft, through stdio MCP and the command line.

Needs MCDEV_HOME, a toolkit built with build.sh, and the Java that tests/fixture needs as JAVA_HOME. Games are
headless and their worlds go to a new directory under ~/.cache, or into MCDEV_DIR if set. KEEP=1 leaves it there.
Each check starts up to four games, one after the other. Names select checks.
"""
import json, os, shutil, struct, subprocess, sys, tempfile, time, zlib

from mcp import HERE, Server
from processes import WINDOWS, find, kill

FIXTURE = os.environ.get("FIXTURE", os.path.join(HERE, "../fixture"))
HOME = os.path.abspath(os.environ["MCDEV_HOME"])
BASE = os.environ.get("MCDEV_DIR") or tempfile.mkdtemp(prefix="mcdev-lr-", dir=os.path.expanduser("~/.cache"))
ENV = {"MCDEV_HOME": HOME, "MCDEV_DIR": BASE, "MCDEV_RUN": "unused"}
PLACE = [2, 65, 2]


def processes():
    """Gradle, its daemon, the worker and the game, but not the MCP server."""
    return find("MCDEV_DIR", BASE)


def gone(seconds=90):
    end = time.monotonic() + seconds
    while left := processes():
        assert time.monotonic() < end, {pid: command[-4:] for pid, (_, command) in left.items()}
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
    displays = [k for environment, command in processes().values() for k in environment if k.startswith(("DISPLAY=", "WAYLAND_DISPLAY=")) and "KnotClient" in " ".join(command)]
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
    command = [os.path.join(FIXTURE, "gradlew.bat" if WINDOWS else "gradlew"), "--no-daemon", "-I", os.path.join(HOME, "dev.gradle"), "runClient"]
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
        said = subprocess.run([os.path.join(HOME, "bin/mcdev"), "wait", "ready", "--timeout", "30s"], cwd=FIXTURE, env={**os.environ, **ENV, "MCDEV_RUN": "broken"}, capture_output=True, encoding="utf-8")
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


def cli(run, *args, code=0):
    done = subprocess.run([os.path.join(HOME, "bin/mcdev"), *map(str, args)], cwd=FIXTURE, env={**os.environ, **ENV, "MCDEV_RUN": run}, capture_output=True, encoding="utf-8")
    assert done.returncode == code, (args, done.stdout[-3000:], done.stderr[-3000:])
    return json.loads(done.stderr)["error"] if code else json.loads(done.stdout)


def the_command_line_chooses_the_world():
    slow = ("--wait", "--timeout", "15m")
    state = cli("world", "start", *slow, "--terrain", "normal", "--seed", 42, "--size", "1280x720")["ready"]
    assert state["terrain"] == "normal, seed 42", state
    assert cli("world", "command", "seed")["feedback"] == ["Seed: [42]"]
    picture = cli("world", "shot", "--out", os.path.join(BASE, "normal.png"))
    assert (picture["width"], picture["height"]) == (1280, 720), picture
    ground = cli("world", "state", "region", 0, -64, 0, 0, -50, 0)["palette"]
    assert any(b.startswith("minecraft:deepslate") for b in ground), ground
    reset = cli("world", "reset", "--timeout", "3m")
    assert reset["terrain"] == "normal, seed 42" and reset["server"]["tick"] < 400, reset
    cli("world", "stop")
    # The same world without options, and no silent change of terrain.
    assert cli("world", "start", *slow)["ready"]["terrain"] == "normal, seed 42"
    cli("world", "stop")
    error = cli("world", "start", *slow, "--terrain", "flat", code=1)
    assert error["code"] == "startup_failed" and "--fresh" in str(error["detail"]["output"]), error
    assert cli("world", "start", *slow, "--terrain", "flat", "--fresh")["ready"]["terrain"] == "flat"
    cli("world", "stop")
    gone()


# Counts the answers until 20 in a row say that the game crashed, or for a minute.
ASK = """
import collections, json, subprocess, sys, time
told, row, end = collections.Counter(), 0, time.monotonic() + 60
while row < 20 and time.monotonic() < end:
    done = subprocess.run([sys.argv[1], "setblock", "0", "65", "2", "stone"], capture_output=True)
    code = "ok" if done.returncode == 0 else json.loads(done.stdout or done.stderr)["error"]["code"]
    told[code] += 1
    row = row + 1 if code == "crashed" else 0
print(json.dumps(told))
"""


def a_crash_after_a_reload_is_explained():
    cli("crash", "start", "--wait", "--timeout", "15m")
    source = os.path.join(FIXTURE, "src/main/java/fixture/mixin/MinecraftServerMixin.java")
    before = open(source, encoding="utf-8", newline="").read()
    line = "Fixture.counted += 1;"
    assert line in before
    try:
        with open(source, "w", encoding="utf-8", newline="") as file:
            file.write(before.replace(line, line + ' if (Fixture.counted > 0) throw new IllegalStateException("fixture crashes on purpose");'))
        # Someone who goes on asking, also while the crashed server still saves its world.
        asking = subprocess.Popen([sys.executable, "-c", ASK, os.path.join(HOME, "bin/mcdev")], cwd=FIXTURE, env={**os.environ, **ENV, "MCDEV_RUN": "crash"}, stdout=subprocess.PIPE, text=True)
        subprocess.run([os.path.join(HOME, "bin/mcdev"), "reload", "java"], cwd=FIXTURE, env={**os.environ, **ENV, "MCDEV_RUN": "crash"}, capture_output=True)
        time.sleep(1)
        error = cli("crash", "setblock", 0, 65, 2, "stone", code=1)
        assert error["code"] == "crashed" and "fixture crashes on purpose" in error["message"], error
        assert "MinecraftServerMixin" in error["detail"]["last_java_reload"]["replaced"] and os.path.exists(error["detail"]["crash_report"]), error
        gone()
        told = json.loads(asking.communicate(timeout=60)[0])
        print(f"      told {told}", flush=True)
        assert told.get("crashed") and not {"not_test_world", "world_closed", "not_ready"} & set(told), told
        assert cli("crash", "state", code=1)["code"] == "crashed"
    finally:
        with open(source, "w", encoding="utf-8", newline="") as file:
            file.write(before)
    assert cli("crash", "start", "--wait", "--timeout", "15m")["ready"]["client"]["ready"]
    cli("crash", "stop")
    gone()


def a_server_waits_for_its_licence():
    """Only the user can accept Minecraft's EULA, so this ends where that is needed."""
    error = cli("server", "start", "--server", "--wait", "--timeout", "15m", "--terrain", "normal", "--seed", -5, code=1)
    assert error["code"] == "startup_failed" and "aka.ms/MinecraftEULA" in str(error["detail"]["output"]), error
    run = next(os.path.join(BASE, "runs", d) for d in os.listdir(os.path.join(BASE, "runs")) if d.startswith("server-"))
    settings = open(os.path.join(run, "server/server.properties")).read()
    assert "level-seed=-5" in settings and "minecraft\\:normal" in settings and "generate-structures=true" in settings, settings
    gone()


CHECKS = [start_look_and_stop, killing_the_server_saves_the_world, a_game_from_a_shell_survives, a_broken_mod_is_named_and_leaves_no_trap, the_command_line_chooses_the_world, a_crash_after_a_reload_is_explained, a_server_waits_for_its_licence]
try:
    for body in CHECKS:
        if len(sys.argv) < 2 or any(n in body.__name__ for n in sys.argv[1:]):
            print("      " + body.__name__, flush=True)
            body()
            gone()
            print("ok    " + body.__name__, flush=True)
finally:
    for pid in processes():
        kill(pid)
    if os.environ.get("KEEP") or "MCDEV_DIR" in os.environ:
        print("      kept " + BASE)
    else:
        time.sleep(2)
        shutil.rmtree(BASE, ignore_errors=True)
