#!/usr/bin/env python3
"""Checks rendering on demand (docs/render.md) in a running fixture game.

Start it with MCDEV_HEADLESS=1 MCDEV_RENDER=demand, then: tests/render.py [NAME...]
Or: tests/render.py --idle SECONDS, which only measures an idle game, however it was started.
Needs ffmpeg. Pictures are kept if a check fails or KEEP is set.
"""
import json, os, shutil, statistics, subprocess, sys, tempfile, time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "lifecycle"))
from processes import WINDOWS, find, seconds_used
FIXTURE = os.environ.get("FIXTURE", os.path.join(HERE, "fixture"))
MCDEV = os.environ.get("MCDEV", os.path.join(HERE, "../dist/bin/mcdev"))
CHECKS = []


def raw(*args, timeout=45):
    done = subprocess.run([MCDEV, *map(str, args)], cwd=FIXTURE, capture_output=True, timeout=timeout)
    assert done.returncode == 0, f"{args}: " + (done.stdout + done.stderr).decode()[:400]
    return done.stdout


def mc(*args, **more):
    return json.loads(raw(*args, **more) or b"{}")


def check(body):
    CHECKS.append(body)
    return body


def frame():
    return mc("state")["client"]["frame"]


def settle():
    """Long enough for the client to stop drawing."""
    time.sleep(1.5)


def fresh():
    while mc("tree")["screen"]["class"] != "none":
        mc("key", "escape")
    mc("resume")
    for command in ("gamemode creative @s", "time set noon", "weather clear", "kill @e[type=!player]", "fill -12 65 -4 12 75 20 air"):
        try:
            mc("command", command)
        except AssertionError:
            pass  # Nothing to clear.
    mc("teleport", 0.5, 65, 0.5, "--yaw", 0, "--pitch", 0)
    settle()


def pixels(path):
    return subprocess.run(["ffmpeg", "-loglevel", "error", "-i", path, "-f", "rawvideo", "-pix_fmt", "rgb24", "-"], capture_output=True, check=True).stdout


def shot(name, *args):
    path = os.path.join(TMP, name)
    mc("shot", "--out", path, *args)
    return pixels(path)


def differing(a, b):
    """The share of pixels that differ visibly."""
    assert len(a) == len(b)
    return sum(max(abs(a[i + c] - b[i + c]) for c in range(3)) > 24 for i in range(0, len(a), 3)) / (len(a) / 3)


def game():
    """The process that owns this run, by its lock on the run's directory."""
    run = os.environ.get("MCDEV_RUN", "dev")
    if WINDOWS:
        return next(pid for pid, (_, command) in find("MCDEV_RUN", run).items() if any(word.startswith("-Dmcdev.run=") or "KnotClient" in word or "devlaunchinjector" in word for word in command))
    for pid in filter(str.isdigit, os.listdir("/proc")):
        try:
            with open(f"/proc/{pid}/cmdline", "rb") as f:
                line = f.read().split(b"\0")
            where = os.readlink(f"/proc/{pid}/cwd")
        except OSError:
            continue
        if line[0].endswith(b"java") and f"/runs/{run}-" in where and where.endswith("/client"):
            return pid
    raise AssertionError("the game's process was not found")


def usage(pid):
    """Seconds of CPU so far, for the process and, on Linux, by thread name."""
    if WINDOWS:
        return seconds_used(pid), {}
    def spent(path):
        with open(path) as f:
            name, rest = f.read().split("(", 1)[1].rsplit(")", 1)
        fields = rest.split()
        return name, (int(fields[11]) + int(fields[12])) / os.sysconf("SC_CLK_TCK")
    threads = {}
    for thread in os.listdir(f"/proc/{pid}/task"):
        try:
            name, seconds = spent(f"/proc/{pid}/task/{thread}/stat")
        except OSError:
            continue
        threads[name] = threads.get(name, 0) + seconds
    return spent(f"/proc/{pid}/stat")[1], threads


def idle(seconds):
    pid = game()
    before, first = mc("state"), usage(pid)
    begun = time.time()
    time.sleep(seconds)
    last, took = usage(pid), time.time() - begun
    after = mc("state")
    busiest = sorted(((last[1][name] - first[1].get(name, 0)) / took * 100, name) for name in last[1])[:-4:-1]
    return {
        "minecraft": before["minecraft"],
        "rendering": before["client"].get("rendering", "always"),
        "seconds": round(took, 1),
        "cpu_percent_of_a_core": round((last[0] - first[0]) / took * 100, 1),
        "frames_per_second": round((after["client"]["frame"] - before["client"]["frame"]) / took, 1),
        "server_ticks_per_second": round((after["server"]["tick"] - before["server"]["tick"]) / took, 1),
        "busiest_threads": {name: round(share, 1) for share, name in busiest},
    }


@check
def rests():
    fresh()
    found = idle(5)
    print("     ", json.dumps(found))
    assert found["frames_per_second"] < 5, found
    assert found["server_ticks_per_second"] > 19, found


@check
def simulates():
    """The client's own half goes on: a thrown player lands, and sounds count from where the player is."""
    fresh()
    drawn = frame()
    mc("command", "gamemode survival @s")
    mc("teleport", 0.5, 69, 0.5)
    time.sleep(1.5)
    height = mc("state", "player", "--side", "client")["pos"][1]
    assert height == 65, height
    mc("teleport", 200.5, 65, 0.5)
    time.sleep(0.5)
    cursor = mc("events")["cursor"]
    mc("command", "playsound minecraft:block.note_block.harp master @s 202 65 0")
    heard = mc("wait", "sound", "minecraft:block.note_block.harp", "--after", cursor)["events"][0]
    assert heard["distance"] < 4 and "problem" not in heard, heard
    assert frame() - drawn < 60, "it was drawing all the time"


@check
def answers():
    """A request wakes the client. Most of the time is spent starting mcdev."""
    fresh()
    took = []
    for _ in range(20):
        begun = time.time()
        mc("state", "player", "--side", "client")
        took.append((time.time() - begun) * 1000)
    print(f"      client read: median {statistics.median(took):.0f} ms, longest {max(took):.0f} ms")
    assert statistics.median(took) < 60, took


@check
def shows_changes():
    """The first picture after a rest has what changed during it."""
    fresh()
    before = shot("empty.png", "--no-hud")
    settle()
    mc("command", "fill -8 65 6 8 73 6 minecraft:gold_block")
    wall = shot("wall.png", "--no-hud")
    mc("wait", "frames", 100)
    later = shot("wall-later.png", "--no-hud")
    assert differing(before, wall) > 0.2, differing(before, wall)
    assert differing(wall, later) < 0.01, differing(wall, later)


@check
def warms_up():
    """Somewhere new, and behind the player, the first picture is as complete as one after many frames."""
    fresh()
    for name, place in (("far", (3000.5 + time.time() % 1000 // 1 * 16, 80, 0.5, "--yaw", 0, "--pitch", 30)), ("turned", None)):
        if place:
            mc("teleport", *place)
            time.sleep(3)  # The server sends the chunks.
        else:
            mc("look", 180, 30)
            settle()
        first = shot(name + ".png", "--no-hud")
        mc("wait", "frames", 200)
        later = shot(name + "-later.png", "--no-hud")
        share = differing(first, later)
        print(f"      {name}: {share:.2%} differ from a later picture")
        # Clouds and fog move on a little.
        assert share < 0.03, share


@check
def moving_view():
    """A view that moves is not terrain that changes. A picture comes at once, and shows what came into view."""
    fresh()
    for x in (-1, 0):
        mc("setblock", x, 65, 8, "minecraft:gold_block")
    mc("camera", "orbit", 0, 65, 0, "--distance", 8, "--speed", 60, "--seconds", 30)
    try:
        settle()
        asked = time.time()
        first = shot("orbit.png", "--no-hud")
        took = time.time() - asked
        settle()
        assert differing(first, shot("orbit-later.png", "--no-hud")) > 0.01, "the camera did not go on"
        mc("camera", "pose", 0.5, 70, -6, 0, 30)
        settle()
        mc("camera", "pose", 0.5, 70, -6, 180, 30, "--over", 3)
        moved = time.time()
        on_the_way = shot("way.png", "--no-hud")
        reached = time.time() - moved
        time.sleep(max(0, 3.5 - reached))
        # It turned to where nothing was drawn before. Now it rests, so this waits for all of it.
        turned = shot("there.png", "--no-hud")
        mc("wait", "frames", 200)
        later = shot("there-later.png", "--no-hud")
        print(f"      a picture took {took * 1000:.0f} ms while in orbit and {reached * 1000:.0f} ms on the way")
        # An orbit over new terrain is given a second. One that counts as change would take five.
        assert took < 2.5 and reached < 1.5, (took, reached)
        assert differing(on_the_way, turned) > 0.01, "the picture on the way shows the end"
        assert differing(turned, later) < 0.03, differing(turned, later)
    finally:
        mc("camera", "reset")
        fresh()


@check
def interface():
    fresh()
    mc("setblock", 0, 65, 2, "minecraft:chest[facing=north]")
    mc("command", "item replace block 0 65 2 container.0 with minecraft:diamond 5")
    mc("interact", 0, 65, 2)
    mc("wait", "screen", "minecraft:generic_9x3")
    begun = frame()
    time.sleep(1)
    assert frame() - begun > 5, "an open screen is drawn all the time"
    tree = mc("tree")
    mc("hover", "slot", 0, "--revision", tree["revision"])
    assert "Diamond" in json.dumps(mc("tree", "tooltip"))
    opened = shot("chest.png")
    mc("key", "escape")
    settle()
    closed = shot("closed.png")
    assert differing(opened, closed) > 0.2
    assert mc("tree", "tooltip")["tooltip"] is None


@check
def captures():
    fresh()
    frames = [f["frame"] for f in mc("capture", "--frames", 10)["frames"]]
    assert frames == list(range(frames[0], frames[0] + 10)), frames
    settle()
    film = mc("record", os.path.join(TMP, "live.mp4"), "--seconds", 1, "--fps", 20)
    assert film["frames"] == 20 and film["drawn"] >= 10, film


@check
def fixed():
    """A seeded fixed recording repeats exactly from the same scene, with frames left out before each."""
    fresh()
    # Grass under the earlier wall can turn to dirt, then regrow between recordings.
    mc("command", "fill -12 64 -4 12 64 20 minecraft:grass_block replace minecraft:dirt")
    mc("command", "setblock 0 64 3 lava")
    for x in (-1, 1):
        mc("setblock", x, 65, 3, "minecraft:campfire")
    mc("teleport", 0.5, 65, 0.5, "--yaw", 0, "--pitch", 35)
    mc("command", "time set midnight")  # No clouds to speak of.
    # On a fresh launch the last chunks on the horizon can still be arriving.
    if mc("state")["server"]["tick"] < 400:
        mc("wait", "frames", 1500, "--timeout", "40s")
    films = []
    for seed in (5, 5, 6):
        settle()
        done = mc("capture", "--frames", 20, "--fixed", "--fps", 20, "--stage", "world", "--seed", seed)
        assert len(done["frames"]) == 20 and done["frames"][-1]["time_ms"] == 950, done
        films.append([pixels(os.path.join(done["dir"], f["file"])) for f in done["frames"]])
    same = sum(a == b for a, b in zip(films[0], films[1]))
    differ = sum(a != b for a, b in zip(films[0], films[2]))
    print(f"      {same} of 20 frames repeat, {differ} differ with another seed")
    mc("setblock", 0, 64, 3, "minecraft:grass_block")
    assert same == 20 and differ > 10 and max(films[0][0]) > 60


@check
def fixed_motion():
    """Something falling is somewhere else in every frame."""
    fresh()
    mc("pause")
    mc("command", "summon minecraft:falling_block 0.5 72 6.5 {BlockState:{Name:\"minecraft:gold_block\"},Time:1}")
    settle()
    mc("resume")
    done = mc("capture", "--frames", 10, "--fixed", "--fps", 20, "--stage", "world")
    films = [pixels(os.path.join(done["dir"], f["file"])) for f in done["frames"]]
    moved = sum(differing(a, b) > 0.0005 for a, b in zip(films, films[1:]))
    print(f"      {moved} of 9 steps moved it")
    assert moved >= 5


@check
def profiles():
    fresh()
    seen = mc("state", "performance")["client"]
    print("     ", json.dumps(seen)[:300])
    assert seen["fps"] > 5 and seen["frame_ms"]["max"] < 900, seen
    settle()
    begun = frame()
    mc("trace", "start")
    time.sleep(1)
    done = mc("trace", "stop")
    assert done["client"]["frames"] > 5, done["client"]
    # It drew all along, so there are as many frames as turns of the loop.
    assert abs(frame() - begun - done["client"]["frames"]) < 60, (frame() - begun, done["client"]["frames"])
    assert "render" in json.dumps(done["client"]["most_self_time"]).lower()
    waited = mc("wait", "frames", 30)
    assert waited["frames"] == 30 and waited["frame_ms"]["max"] < 900, waited
    settle()
    begun = frame()
    time.sleep(3)
    assert frame() - begun < 15, "it did not go back to rest"


def main():
    failed, begun = 0, time.time()
    if mc("state")["client"].get("rendering") != "on_demand":
        sys.exit("this game draws every frame, start it with MCDEV_HEADLESS=1 MCDEV_RENDER=demand")
    for body in CHECKS:
        if sys.argv[1:] and not any(name in body.__name__ for name in sys.argv[1:]):
            continue
        start = time.time()
        try:
            body()
            print(f"ok    {body.__name__} ({time.time() - start:.1f} s)", flush=True)
        except Exception as e:
            failed += 1
            line = e.__traceback__.tb_next.tb_lineno if e.__traceback__.tb_next else 0
            print(f"FAIL  {body.__name__} line {line}: {type(e).__name__} {e}", flush=True)
    keep = failed or os.environ.get("KEEP")
    print(f"{failed} failed, {time.time() - begun:.0f} s" + (f", files in {TMP}" if keep else ""))
    if not keep:
        shutil.rmtree(TMP)
    sys.exit(1 if failed else 0)


if sys.argv[1:2] == ["--idle"]:
    print(json.dumps(idle(float(sys.argv[2])), indent=2))
else:
    TMP = tempfile.mkdtemp(prefix="mcdev-render-", dir=os.path.expanduser("~/.cache"))
    main()
