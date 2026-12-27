#!/usr/bin/env python3
"""Drives a running fixture game through what mcdev offers and checks the answers.

Start the game first (see README), then: tests/smoke.py [NAME...]
Names select checks whose name contains one of them. Needs ffmpeg. All of them take about a minute.
Pictures and videos are kept if a check fails or KEEP is set.
"""
import json, os, shutil, signal, struct, subprocess, sys, tempfile, threading, time

HERE = os.path.dirname(os.path.abspath(__file__))
FIXTURE = os.environ.get("FIXTURE", os.path.join(HERE, "fixture"))
MCDEV = os.environ.get("MCDEV", os.path.join(HERE, "../dist/bin/mcdev"))
TMP = tempfile.mkdtemp(prefix="mcdev-smoke-", dir=os.path.expanduser("~/.cache"))
CHECKS = []
# Some checks edit the fixture. This lets them put it back if someone stops the test.
signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))


class Refused(Exception):
    def __init__(self, error):
        super().__init__(json.dumps(error)[:600])
        self.code = error.get("code")


def raw(*args, timeout=30):
    done = subprocess.run([MCDEV, *map(str, args)], cwd=FIXTURE, capture_output=True, timeout=timeout)
    if done.returncode:
        text = done.stdout or done.stderr
        try:
            raise Refused(json.loads(text)["error"])
        except (ValueError, KeyError):
            raise AssertionError((done.stdout + done.stderr).decode()[:400])
    return done.stdout


def mc(*args, **more):
    return json.loads(raw(*args, **more) or b"{}")


def refused(code, *args):
    try:
        mc(*args)
    except Refused as e:
        assert e.code == code, f"expected {code}, got {e}"
        return str(e)
    raise AssertionError(f"{args} was accepted, expected {code}")


def check(body):
    CHECKS.append(body)
    return body


def size(png):
    assert png[:8] == b"\x89PNG\r\n\x1a\n", png[:40]
    return struct.unpack(">II", png[16:24])


def equal(a, b):
    assert a == b, f"{a!r} is not {b!r}"


def fresh():
    """A known place to stand, with nothing around."""
    mc("close")
    mc("resume")
    # They succeed too if there is nothing to clear.
    for command in ("gamemode survival @s", "clear @s", "fill -8 65 -8 12 70 12 air", "kill @e[type=!player]"):
        mc("command", command)
    mc("teleport", 0.5, 65, 0.5, "--yaw", 0, "--pitch", 0)
    mc("hotbar", 1)


VERSION = mc("state")["minecraft"]
OLD = VERSION in ("1.20.1",)


@check
def reads():
    fresh()
    player = mc("state", "player")
    equal(player["game_mode"], "survival")
    equal(player["block_pos"], [0, 65, 0])
    equal(mc("state", "player", "--side", "client")["game_mode"], "survival")
    equal(mc("state", "block", 0, 64, 0)["id"], "minecraft:grass_block")
    equal(mc("state", "environment")["biome"], "minecraft:plains")
    equal(len(mc("state", "region", 0, 63, 0, 1, 65, 1)["blocks"]), 12)
    assert "minecraft:stone" in mc("state", "registry", "block", "--limit", 5000)["ids"]
    assert mc("state", "registry", "item", "minecraft:stick")["raw_id"] > 0
    assert "minecraft:oak_log" in mc("state", "tag", "block", "minecraft:logs")["ids"]
    assert "diamond" in json.dumps(mc("state", "recipe", "fixture:gem"))
    assert mc("state", "performance")["server"]["target_ticks_per_second"] == 20


@check
def refuses():
    refused("not_found", "state", "recipe", "fixture:none")
    refused("out_of_world", "state", "block", 0, 5000, 0)
    refused("not_loaded", "state", "block", 100000, 64, 0)
    refused("no_screen", "type", "x")
    refused("command_failed", "command", "nonsense")


@check
def mistakes():
    """Every mistake is JSON, also one that never reaches the game, and says what to do instead."""
    for args, text in ((["bogus"], "bogus"), (["key", "e", "--hold", "1500ms"], "--ticks"), (["click", "slot", "0"], "--revision")):
        done = subprocess.run([MCDEV, *args], cwd=FIXTURE, capture_output=True)
        error = json.loads(done.stderr)["error"]
        assert (done.returncode, error["code"]) == (2, "bad_request") and text in error["message"], (args, error)


@check
def outcomes():
    """A command with nothing to do is no error, and a function that ran is none either."""
    fresh()
    for command in ("fill 0 80 0 1 81 1 air", "setblock 0 80 0 air", "kill @e[type=minecraft:cow]", "clear @s", "effect clear @s"):
        result = mc("command", command)
        assert result["changed"] is False and result["feedback"], (command, result)
    assert "changed" not in mc("command", "setblock 0 80 0 stone")
    mc("command", "setblock 0 80 0 air")
    for command in ("nonsense", "setblock 0 80 0 nothing_like_it", "execute if block 0 80 0 stone", "give @s", "setblock 0 80 0 stone strange"):
        refused("command_failed", "command", command)
    mc("command", "function fixture:works")
    mc("tweak", "used", 0)
    mc("command", "--client", "fixtureclient")
    equal(tweak("used"), 100)


def tweak(id):
    return next(t for t in mc("tweak", "list")["tweaks"] if t["id"] == id)["value"]


@check
def clicks():
    """A mod that takes a click for itself in whatever way still gets one, and the answer says that it did."""
    fresh()
    mc("setblock", 0, 65, 2, "minecraft:chest[facing=north]")
    opened = mc("interact", 0, 65, 2)
    equal(opened["changed"]["screen"]["to"]["type"], "minecraft:generic_9x3")
    assert "handled_by" not in opened, opened
    mc("close")
    try:
        for mode in ("clicks", "without delay", "keys"):
            mc("tweak", "take", mode)
            for id in ("used", "attacked"):
                mc("tweak", id, 0)
            for verb, id in (("interact", "used"), ("attack", "attacked")):
                result = mc(verb, 0, 65, 2)
                equal((result["dispatched"], result["changed"], result["handled_by"]), (True, False, "a mod"))
                taken = tweak(id)
                # A held button acts again after a tick unless the mod sets the delay, for a person too.
                assert taken == 1 or taken == 2 and (mode == "keys" or result["times"] == 2), (mode, verb, taken, result)
    finally:
        mc("tweak", "take", "nothing")


@check
def effects():
    """Input says what it did."""
    fresh()
    mc("give", "minecraft:stone", 3)
    placed = mc("place", 0, 65, 2)["changed"]
    count = "Count" if OLD else "count"
    equal(placed["inventory"], [{"slot": 0, "from": {"id": "minecraft:stone", count: 3}, "to": {"id": "minecraft:stone", count: 2}}])
    assert any(e["type"] == "block" for e in placed["events"]), placed
    equal(mc("hotbar", 5)["changed"]["selected_slot"], {"from": 0, "to": 4})
    equal(mc("key", "key.jump")["changed"], False)
    mc("setblock", 0, 65, 2, "minecraft:chest[facing=north]")
    mc("hotbar", 1)
    mc("interact", 0, 65, 2)
    tree = mc("tree")
    source = next(s for s in tree["slots"] if s.get("item"))
    taken = mc("click", "slot", source["id"], "--revision", tree["revision"])["changed"]
    equal(taken["carried"]["to"]["id"], "minecraft:stone")
    mc("close")


@check
def waits():
    fresh()
    equal(mc("wait", "ticks", 10)["ran"] >= 10, True)
    mc("pause")
    passed = mc("wait", "ticks", 5)
    equal((passed["ran"], passed["frozen"]), (5, True))
    # Nothing could make it true.
    refused("paused", "wait", "until", "if block 0 65 2 stone")
    mc("resume")
    mc("command", "summon minecraft:pig 0.5 69 5.5 {NoAI:0b}")
    landed = mc("wait", "until", "if entity @e[type=pig,x=-3,y=65,z=2,dx=7,dy=0,dz=7,nbt={OnGround:1b}]", "--ticks", 100)
    assert 2 < landed["ran"] <= 100, landed
    refused("not_met", "wait", "until", "if block 0 65 2 stone", "--ticks", 3)
    # A typo is not a condition that is never met.
    begun = time.time()
    refused("command_failed", "wait", "until", "if blok 0 65 2 stone")
    refused("command_failed", "wait", "until", "if block 0 65 2 nothing_like_it")
    assert time.time() - begun < 2
    now = mc("command", "time query gametime")["result"]
    begun = time.time()
    later = mc("wait", "until", "time query gametime", "--result", f"{now + 400}..", "--rate", 1000)
    assert later["result"] >= now + 400 and time.time() - begun < 10, later
    equal(mc("state", "performance")["server"]["target_ticks_per_second"], 20)


@check
def entities():
    fresh()
    # What was killed takes a second to go and may drop something.
    mc("wait", "ticks", 25)
    mc("command", "kill @e[type=!player]")
    cursor = mc("events")["cursor"]
    mc("command", "summon minecraft:pig 5.5 65 5.5")
    mc("command", "summon minecraft:cow -4.5 65 -4.5")
    kinds = lambda *more: sorted(e["type"] for e in mc("state", "nearby", *more)["entities"])
    equal(kinds(10), ["minecraft:cow", "minecraft:pig"])
    equal(kinds(10, "--type", "minecraft:pig"), ["minecraft:pig"])
    equal(kinds(3, "--at", -4, 65, -4), ["minecraft:cow"])
    equal([e["type"] for e in mc("state", "entities", 10, "--type", "pig")["entities"]], ["minecraft:pig"])
    mc("command", "say something")
    mc("wait", "event", "chat", "--after", cursor)
    mc("setblock", 0, 65, 2, "minecraft:stone")
    equal({e["type"] for e in mc("events", "chat", "--after", cursor)["events"]}, {"chat"})
    equal({e["type"] for e in mc("events", "chat,block", "--after", cursor)["events"]}, {"chat", "block"})
    refused("bad_request", "events", "chatt")
    kill_mobs()


@check
def starting_over():
    """A new world in the same game, as if it had just started."""
    fresh()
    mc("give", "minecraft:diamond", 5)
    mc("setblock", 0, 65, 2, "minecraft:gold_block")
    mc("command", "gamerule keepInventory true" if VERSION < "1.21.11" else "gamerule keep_inventory true")
    pid = mc("state")["pid"] if "pid" in mc("state") else None
    mc("camera", "pose", 0.5, 70, -6, 0, 30)
    mc("pause")
    begun = time.time()
    state = mc("reset", timeout=120)
    print(f"       {time.time() - begun:.1f} s")
    equal((state["client"]["ready"], state["client"]["screen"]["class"], state["terrain"]), (True, "none", "flat"))
    equal(mc("state", "block", 0, 65, 2)["id"], "minecraft:air")
    equal(mc("state", "inventory")["items"], [])
    assert state["server"]["tick"] < 200 and state.get("pid") == pid and not state["server"]["frozen"], state
    assert "camera" not in mc("shot", "--out", os.path.join(TMP, "reset.png"))
    # The bridge goes on with the new world.
    mc("wait", "ticks", 5)
    mc("setblock", 0, 65, 2, "minecraft:chest[facing=north]")
    mc("teleport", 0.5, 65, 0.5)
    mc("interact", 0, 65, 2)
    mc("wait", "screen", "minecraft:generic_9x3")
    mc("close")
    # Another dimension, which made the game ask about experimental settings, and a place nobody has been to.
    there = mc("teleport", 300.5, -63, 300.5, "--dimension", "fixture:slab")
    assert "warning" not in there, there
    equal(mc("state", "block", 300, -64, 300, "--side", "client")["id"], "minecraft:sandstone")
    mc("teleport", 0.5, 65, 0.5, "--dimension", "minecraft:overworld")
    # Behind the pause menu no terrain arrives, so nothing waits for it.
    mc("key", "escape")
    begun = time.time()
    assert "warning" in mc("teleport", 2000.5, 65, 2000.5) and time.time() - begun < 5
    mc("close")
    mc("teleport", 0.5, 65, 0.5)


@check
def chest():
    fresh()
    mc("setblock", 0, 65, 2, "minecraft:chest[facing=north]")
    cursor = mc("events")["cursor"]
    mc("give", "minecraft:diamond", 5)
    mc("interact", 0, 65, 2)
    opened = mc("wait", "screen", "minecraft:generic_9x3")
    tree = mc("tree")
    equal(len(tree["slots"]), 63)
    source = next(s for s in tree["slots"] if s.get("item"))
    equal(source["section"], "hotbar")
    mc("drag", "slot", source["id"], "slot", 0, "--revision", tree["revision"])
    equal(mc("state", "inventory", 0, 65, 2)["items"][0]["slot"], 0)
    tree = mc("tree")
    mc("hover", "slot", 0, "--revision", tree["revision"])
    assert "Diamond" in json.dumps(mc("tree", "tooltip")), mc("tree", "tooltip")
    refused("stale_revision", "click", "slot", 0, "--revision", 1)
    # A shift-click moves the stack back at once.
    mc("click", "slot", 0, "--revision", tree["revision"], "--hold", "shift")
    equal(mc("state", "inventory", 0, 65, 2)["items"], [])
    mc("key", "escape")
    kinds = {e["type"] for e in mc("events", "--after", cursor)["events"]}
    assert "screen" in kinds, kinds
    mc("state", "nbt", 0, 65, 2)
    mc("state", "components")


@check
def closing():
    fresh()
    # Escape alone would open the pause menu here.
    nothing = mc("close")
    equal((nothing["closed"], nothing["dispatched"], nothing["screen"]["class"]), ([], False, "none"))
    mc("key", "escape")
    assert "PauseScreen" in mc("tree")["screen"]["class"]
    refused("screen_open", "use")
    refused("game_paused", "tick", "rate", 100, "--for", 5)
    options = next(w for w in mc("tree")["widgets"] if w.get("label") == "Options...")
    mc("click", "widget", options["id"], "--revision", mc("tree")["revision"])
    # Back through the options and, except where Escape skips it, the pause menu.
    equal(len(mc("close")["closed"]), 1 if OLD else 2)
    equal(mc("tree")["screen"]["class"], "none")
    mc("tick", "rate", 100, "--for", 5)
    # Chat closes even while it suggests commands.
    mc("key", "key.chat")
    mc("type", "/gamem")
    mc("close")
    equal(mc("tree")["screen"]["class"], "none")
    # Nobody may skip this one with Escape.
    mc("command", "kill @s")
    mc("wait", "screen", "DeathScreen")
    refused("screen_open", "close")
    tree = mc("tree")
    time.sleep(1.5)  # Its buttons wait for a second.
    tree = mc("tree")
    mc("click", "widget", next(w["id"] for w in tree["widgets"] if w.get("active", True)), "--revision", tree["revision"])
    mc("wait", "screen", "none")


@check
def rules():
    # What GUIDE.md says to turn on. The world holds still without them.
    new = VERSION not in ("1.20.1", "1.21.1")
    for rule in ("advance_time", "advance_weather", "spawn_mobs") if new else ("doDaylightCycle", "doWeatherCycle", "doMobSpawning"):
        mc("command", f"gamerule {rule} true")
        mc("command", f"gamerule {rule} false")


@check
def looking():
    fresh()
    equal(mc("look", "--at", 0, 64, 3)["target"]["pos"], [0, 64, 3])
    # The eyes are at 0.5 66.62 0.5, so this is 45 degrees up and straight ahead.
    ahead = mc("look", "--at", 0.5, 67.62, 1.5)
    assert abs(ahead["pitch"] + 45) < 0.1 and abs(ahead["yaw"]) < 0.1, ahead


@check
def typing():
    fresh()
    mc("key", "key.chat")
    mc("type", "/time set 1234")
    tree = mc("tree")
    assert any(w.get("value") == "/time set 1234" for w in tree["widgets"]), tree
    said = mc("type", "/time set 4321", "--replace")["changed"]
    equal(said["widgets"][0]["to"]["value"], "/time set 4321")
    mc("type", "", "--replace")
    assert not any(w.get("value") for w in mc("tree")["widgets"]), mc("tree")
    mc("type", "/time set 1234")
    mc("key", "enter")
    equal(mc("tree")["screen"]["class"], "none")


@check
def building():
    fresh()
    mc("give", "minecraft:stone", 3)
    mc("place", 0, 65, 2)
    equal(mc("wait", "block", 0, 65, 2, "minecraft:stone")["id"], "minecraft:stone")
    mc("command", "gamemode creative @s")
    assert mc("dig", 0, 65, 2)["broken"]
    equal(mc("state", "block", 0, 65, 2)["id"], "minecraft:air")
    refused("occupied", "place", 0, 64, 2)


@check
def fighting():
    fresh()
    mc("command", "summon minecraft:pig 0.5 65 2.5 {NoAI:1b}")
    pig = next(e for e in mc("state", "nearby")["entities"] if e["type"] == "minecraft:pig")
    cursor = mc("events")["cursor"]
    mc("attack", "--entity", pig["uuid"])
    hit = mc("wait", "event", "damage", "--after", cursor)["events"][0]
    equal(hit["entity"], pig["uuid"])
    equal(mc("look", "--entity", pig["uuid"])["target"]["hit"], "entity")
    mc("state", "nbt", "entity", pig["uuid"])
    mc("command", "kill @e[type=pig]")


@check
def walking():
    fresh()
    equal(mc("goto", 0, 65, 4)["outcome"], "arrived")
    assert mc("move", "back", "--ticks", 5)["position"][2] < 4.5
    mc("setblock", 0, 65, 7, "minecraft:stone")
    equal(mc("hotbar", 3).get("dispatched"), True)
    equal(mc("state", "inventory")["selected_slot"], 2)


@check
def clock():
    fresh()
    frozen = mc("pause")["tick"]
    time.sleep(0.3)
    equal(mc("state")["server"]["tick"], frozen)
    # A frozen world still answers, and a cow in it does not fall.
    mc("command", "summon minecraft:cow 3.5 69 3.5")
    cow = next(e for e in mc("state", "nearby")["entities"] if e["type"] == "minecraft:cow")
    time.sleep(0.3)
    equal(mc("state", "entity", cow["uuid"])["pos"][1], 69.0)
    equal(mc("step", 7)["ran"], 7)
    assert mc("state", "entity", cow["uuid"])["pos"][1] < 69
    refused("paused", "tick", "rate", 100, "--for", 5)
    mc("resume")
    fast = mc("tick", "rate", 500, "--for", 300)
    assert fast["ran"] >= 300 and fast["ticks_per_second"] > 60, fast
    equal(fast["restored_rate"], 20.0)


@check
def pictures():
    fresh()
    whole = size(raw("shot"))
    equal(size(raw("shot", "--crop", 10, 10, 50, 40)), (50, 40))
    mc("highlight", 0, 64, 4)
    mc("hitboxes", "on")
    mc("chunk-borders", "on")
    mc("camera", "orbit", 0, 65, 4)
    with open(os.path.join(TMP, "debug.png"), "wb") as out:
        out.write(raw("shot"))
    mc("camera", "reset")
    mc("highlight", "--clear")
    mc("hitboxes", "off")
    mc("chunk-borders", "off")
    print("     ", mc("capture", "--frames", 5))
    assert whole[0] > 300


@check
def menus_in_pictures():
    fresh()
    png, film = os.path.join(TMP, "menu.png"), os.path.join(TMP, "menu.mp4")
    clear = mc("shot", "--out", png)
    assert "screen" not in clear and "warning" not in clear, clear
    clear = mc("record", film, "--seconds", 0.3)
    assert "screen" not in clear and "warning" not in clear, clear
    # An open screen that lets the game go on is only named.
    mc("key", "key.inventory")
    seen = mc("shot", "--out", png)
    assert "InventoryScreen" in seen["screen"]["class"] and "warning" not in seen, seen
    mc("close")
    mc("key", "escape")
    for seen in (mc("shot", "--out", png), mc("record", film, "--seconds", 0.3), mc("capture", "--frames", 3)):
        assert "PauseScreen" in seen["screen"]["class"] and "close" in seen["warning"], seen
    equal(seen["paused_frames"], 3)
    mc("close")


@check
def sheets():
    paths = [os.path.join(TMP, f"tile{n}.png") for n in range(3)]
    mc("shot", "--out", paths[0])
    mc("shot", "--crop", 0, 0, 100, 300, "--out", paths[1])
    shutil.copy(paths[0], paths[2])
    last, out = open(paths[2], "rb").read(), os.path.join(TMP, "tiles.png")
    refused("bad_request", "sheet", *paths)
    equal(open(paths[2], "rb").read(), last)
    equal(mc("sheet", *paths, "--out", out, "--width", 200)["tiles"], [2, 2])
    width, height = size(open(paths[0], "rb").read())
    equal(size(open(out, "rb").read()), (404, 2 * (200 * height // width) + 4))
    refused("bad_request", "sheet", *paths, "--out", out, "--tiles", "2x1")
    refused("bad_request", "sheet", *paths, "--out", paths[1])


@check
def tweaks():
    equal(mc("tweak", "speed", 7)["value"], 7)
    equal(mc("tree")["parts"][0]["value"], 7)
    refused("bad_request", "tweak", "speed", 70)
    mc("tweak", "reset", "speed")


def edited(path, *changes):
    """Changes a fixture source for the length of a with block."""
    class Edit:
        def __enter__(self):
            self.before = open(path, encoding="utf-8", newline="").read()
            after = self.before
            for old, new in zip(changes[::2], changes[1::2]):
                assert old in after, (path, old)
                after = after.replace(old, new)
            with open(path, "w", encoding="utf-8", newline="") as f:
                f.write(after)

        def __exit__(self, *_):
            with open(path, "w", encoding="utf-8", newline="") as f:
                f.write(self.before)
    return Edit()


@check
def reloads():
    lang = os.path.join(FIXTURE, "src/main/resources/assets/fixture/lang/en_us.json")
    with edited(lang, "Hello", "Goodbye"):
        mc("reload", "assets", "fixture:lang/en_us.json")
        assert mc("state", "resource", "fixture:lang/en_us.json")["reloaded"]
        equal(mc("reload", "assets")["changed"], False)
        assert "Did you mean fixture:lang/en_us.json" in refused("not_found", "reload", "assets", "fixture:en_us")
    # One that runs out of time must not be in the way of the next.
    refused("timeout", "reload", "assets", "fixture:lang/en_us.json", "--timeout", "20ms")
    mc("reload", "assets", "fixture:lang/en_us.json")
    era, folder = ("1.20", "recipes") if VERSION == "1.20.1" else ("1.21", "recipe") if VERSION == "1.21.1" else ("current", "recipe")
    gem = os.path.join(FIXTURE, f"src/recipes/{era}/data/fixture/{folder}/gem.json")
    with edited(gem, "minecraft:diamond", "minecraft:emerald"):
        mc("reload", "data", f"fixture:{folder}/gem.json")
        assert "emerald" in json.dumps(mc("state", "recipe", "fixture:gem"))
    # Without an ID, whatever was edited.
    equal(mc("reload", "data")["id"], f"fixture:{folder}/gem.json")
    assert "diamond" in json.dumps(mc("state", "recipe", "fixture:gem"))
    with edited(lang, "Hello", "Goodbye"), edited(gem, "minecraft:diamond", "minecraft:emerald"):
        both = mc("reload", timeout=60)
        assert both["data"]["id"].endswith("gem.json") and both["assets"]["id"] == "fixture:lang/en_us.json" and "java" in both, both
    mc("reload", timeout=60)
    with edited(gem, "minecraft:diamond", "minecraft:nothing_like_it"):
        refused("invalid_resource", "reload", "data", f"fixture:{folder}/gem.json")
    mc("reload", "data", f"fixture:{folder}/gem.json")


@check
def bundled_packs():
    assets = os.path.join(FIXTURE, "src/main/resources")
    extra = os.path.join(assets, "resourcepacks/extra/assets/fixture")
    pack = mc("state", "resource", "fixture:only.txt")["pack"]
    assert pack.endswith(":extra"), pack
    with edited(f"{extra}/only.txt", "extra", "changed"), edited(f"{extra}/second.txt", "extra", "changed"), edited(f"{extra}/shared.txt", "extra", "changed"):
        # Nothing else has the first, so its pack need not be named.
        equal(mc("reload", "assets", "fixture:only.txt")["pack"], pack)
        assert mc("state", "resource", "fixture:only.txt")["reloaded"]
        refused("restart_required", "reload", "assets", "fixture:shared.txt")
        both = mc("reload", "assets", "fixture:shared.txt", "fixture:second.txt", "--pack", "extra")
        equal([f["pack"] for f in both["files"]], [pack, pack])
        assert mc("state", "resource", "fixture:shared.txt")["reloaded"]
    refused("not_found", "reload", "assets", "fixture:only.txt", "--pack", "missing")
    refused("not_loaded", "reload", "assets", "fixture:unused.txt")
    # One that cannot be reloaded leaves all of them alone.
    refused("not_found", "reload", "assets", "fixture:second.txt", "fixture:none.txt")
    mc("reload", "assets", "fixture:only.txt", "fixture:second.txt", "fixture:shared.txt", "--pack", "extra")


@check
def watching():
    extra = os.path.join(FIXTURE, "src/main/resources/resourcepacks/extra/assets/fixture")
    lang = os.path.join(FIXTURE, "src/main/resources/assets/fixture/lang/en_us.json")
    watcher = subprocess.Popen([MCDEV, "watch"], cwd=FIXTURE, stdout=subprocess.PIPE)
    # A line that never comes ends the watcher, and with it the reading.
    deadline = threading.Timer(60, watcher.kill)
    deadline.start()
    try:
        assert "watching" in json.loads(watcher.stdout.readline())
        with edited(f"{extra}/only.txt", "extra", "watched"), edited(f"{extra}/second.txt", "extra", "watched"), edited(lang, "Hello", "Watched"):
            found = {line.get("pack"): line for line in (json.loads(watcher.stdout.readline()) for _ in range(2))}
            equal(found["extra"]["ids"], ["fixture:only.txt", "fixture:second.txt"])
            equal(len(found["extra"]["result"]["files"]), 2)
            equal(found[None]["id"], "fixture:lang/en_us.json")
            assert "result" in found[None], found
        for _ in range(2):
            assert "result" in json.loads(watcher.stdout.readline())
    finally:
        deadline.cancel()
        watcher.terminate()
        watcher.wait(5)


@check
def timings():
    result = mc("wait", "frames", 20)
    equal(result["frame_ms"]["count"], 20)
    assert 0 < result["cpu_ms"]["p50"] <= result["frame_ms"]["max"] * 1.5, result
    whole = mc("state", "performance")
    assert whole["server"]["tick_ms"]["p99"] > 0
    print("       GPU times:", "gpu_ms" in whole["client"])


@check
def messages():
    fresh()
    cursor = mc("events")["cursor"]
    mc("command", "tellraw @s {\"text\":\"good morning\"}")
    mc("command", "title @s actionbar {\"text\":\"look down\"}")
    mc("command", "title @s title {\"text\":\"BIG\"}")
    mc("wait", "frames", 3)
    seen = {(e["place"], e["text"]) for e in mc("events", "--after", cursor)["events"] if e["type"] == "chat"}
    for wanted in (("chat", "good morning"), ("action_bar", "look down"), ("title", "BIG")):
        assert wanted in seen, seen
    mc("command", "title @s clear")


@check
def sounds():
    fresh()
    heard = lambda sound, after: mc("state", "sounds", sound, "--after", after)["recent"]
    cursor = mc("state", "sounds")["cursor"]
    mc("setblock", 0, 65, 2, "minecraft:chest")
    mc("interact", 0, 65, 2)
    # The wait goes by the name, whichever file the game picks.
    found = mc("wait", "sound", "minecraft:block.chest.open", "--after", cursor)["events"][0]
    assert found["file"].startswith("minecraft:sounds/block/chest/open"), found
    equal((found["category"], found["subtitle"], "problem" in found), ("block", "Chest opens", False))
    mc("key", "escape")
    assert not [e for e in mc("events")["events"] if e["type"] == "sound"]

    # Of a sound with several files, the one that was picked.
    cursor = mc("state", "sounds")["cursor"]
    for _ in range(12):
        mc("command", "playsound minecraft:block.stone.step block @s")
    time.sleep(0.3)
    steps = heard("minecraft:block.stone.step", cursor)
    equal(len(steps), 12)
    assert steps[0]["choices"] > 1 and len({e["file"] for e in steps}) > 1, steps

    # What nobody can hear says why, and does not satisfy a wait.
    x, y, z = mc("state", "player")["pos"]
    for sound, at, why in (("fixture:nothing", x, "no sounds.json"), ("fixture:broken", x, "none of the files"), ("fixture:near", x + 8, "too far away")):
        cursor = mc("state", "sounds")["cursor"]
        mc("command", f"playsound {sound} master @s {at} {y} {z}")
        try:
            mc("wait", "sound", sound, "--after", cursor, "--timeout", "1s")
            raise AssertionError(f"{sound} was heard")
        except Refused as e:
            assert e.code == "timeout" and why in str(e), e
    mc("command", f"playsound fixture:near master @s {x} {y} {z}")
    time.sleep(0.2)
    near = mc("state", "sounds", "fixture:near")["recent"][-1]
    equal((near["subtitle"], "problem" in near), ("Something near", False))

    # Something long is playing until it is stopped, at the pace of real time even though nobody hears it.
    playing = lambda: [s["id"] for s in mc("state", "sounds", "minecraft:music_disc.13")["playing"]]
    equal(playing(), [])
    mc("command", "playsound minecraft:music_disc.13 record @s")
    time.sleep(1)
    equal(playing(), ["minecraft:music_disc.13"])
    mc("command", "stopsound @s")
    time.sleep(0.5)
    equal(playing(), [])


@check
def log():
    first = mc("logs", "--limit", 3)
    equal(len(first["entries"]), 3)
    assert mc("logs", "--contains", "mcdev is listening")["entries"]
    mc("command", "say something to find later")
    # The game writes its log in the background.
    for _ in range(20):
        later = mc("logs", "--after", first["cursor"], "--contains", "something to find")
        if later["entries"]:
            break
        time.sleep(0.1)
    # Once from the server and maybe once more from the client's chat.
    assert 1 <= len(later["entries"]) <= 2, later


def pixels(path, *more):
    """The image as raw RGBA."""
    return subprocess.run(["ffmpeg", "-loglevel", "error", "-i", path, *more, "-f", "rawvideo", "-pix_fmt", "rgba", "-"], capture_output=True, check=True).stdout


def shot(name, *args):
    path = os.path.join(TMP, name)
    mc("shot", "--out", path, *args)
    return path


@check
def stages():
    fresh()
    mc("give", "minecraft:diamond", 5)
    time.sleep(1)  # The picked up item is still moving into the hand.
    whole, world, ui = shot("final.png"), shot("world.png", "--no-hud"), shot("ui.png", "--stage", "ui")
    with open(whole, "rb") as f:
        width, height = size(f.read(24))
    a, b, c = pixels(whole), pixels(world), pixels(ui)
    alpha = c[3::4]
    # The HUD darkens the edges of the view a little, so what is behind it is not quite clear.
    clear, solid = sum(value < 80 for value in alpha) / len(alpha), alpha.count(255) / len(alpha)
    assert clear > 0.8 and solid > 0.001, (clear, solid)
    # Where the interface is opaque the whole frame shows it, and the world behind it does not.
    opaque = [i * 4 for i, value in enumerate(alpha) if value == 255 and i // width > height * 0.9]
    assert opaque
    same = sum(a[i:i + 3] == c[i:i + 3] for i in opaque) / len(opaque)
    behind = sum(a[i:i + 3] == b[i:i + 3] for i in opaque) / len(opaque)
    assert same > 0.9 and behind < 0.2, (same, behind)
    mc("key", "e")
    screen = pixels(shot("ui-screen.png", "--stage", "ui"))[3::4]
    assert screen.count(255) / len(screen) > solid
    mc("key", "escape")


@check
def comparing():
    fresh()
    mc("pause")
    name = "smoke-" + VERSION
    game = mc("state")["client"]
    width, height = game["framebuffer_width"], game["framebuffer_height"]
    # The ground ahead. Clouds move even while the server is paused.
    ground = ("--no-hud", "--crop", width // 3, height * 11 // 20, width // 3, height // 5)
    kept = os.path.join(FIXTURE, "snapshots", name + ".png")
    try:
        refused("no_snapshot", "snapshot", name)
        mc("snapshot", name, "--update", *ground)
        mc("snapshot", name, *ground)
        mc("setblock", 0, 65, 2, "minecraft:gold_block")
        mc("wait", "frames", 5)
        refused("snapshot_differs", "snapshot", name, *ground)
    finally:
        mc("resume")
        if os.path.exists(kept):
            os.remove(kept)
            os.rmdir(os.path.dirname(kept))


def video(path):
    out = subprocess.run(["ffprobe", "-v", "error", "-count_packets", "-select_streams", "v:0", "-show_entries", "stream=nb_read_packets,r_frame_rate,width", "-of", "json", path], capture_output=True, check=True)
    return json.loads(out.stdout)["streams"][0]


@check
def filming():
    fresh()
    path = os.path.join(TMP, "live.mp4")
    result = raw_json("record", path, "--seconds", 1.5, "--fps", 30)
    equal(result["frames"], 45)
    equal(video(path)["nb_read_packets"], str(result["frames"]))
    refused("not_recording", "record", "stop")
    mc("record", "start", os.path.join(TMP, "background.webm"), "--fps", 20, "--stage", "ui")
    refused("busy", "record", "start")
    mc("move", "back", "--ticks", 10)
    done = mc("record", "stop")
    assert done["frames"] >= 5 and video(done["file"])["r_frame_rate"] == "20/1", done
    print("      ", result, done)


def streams(path):
    out = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "stream=codec_type", "-of", "csv=p=0", path], capture_output=True, check=True, text=True)
    return sorted(out.stdout.split())


@check
def hearing():
    """A film has the sound that the player hears, for as long as the picture, and a transparent one stays transparent."""
    fresh()
    path = os.path.join(TMP, "heard.webm")
    mc("record", "start", path, "--stage", "ui")
    mc("wait", "ticks", 5)
    mc("command", "playsound minecraft:block.note_block.bell master @s ~ ~ ~ 1 1")
    mc("wait", "ticks", 15)
    loud = mc("record", "stop")
    assert loud["sound"]["peak_db"] > -30 and streams(path) == ["audio", "video"], loud
    alpha = subprocess.run(["ffmpeg", "-v", "error", "-c:v", "libvpx-vp9", "-i", path, "-vf", "alphaextract,signalstats,metadata=print:file=-", "-frames:v", "1", "-f", "null", "-"], capture_output=True, text=True)
    average = float(alpha.stdout.split("YAVG=")[1].split()[0])
    assert average < 60, "the empty part of the interface is not transparent"
    # Where in the film it is heard: before the first half second there is only silence.
    levels = subprocess.run(["ffmpeg", "-v", "info", "-i", path, "-af", "silencedetect=n=-35dB:d=0.1", "-f", "null", "-"], capture_output=True, text=True).stderr
    first = float(levels.split("silence_end: ")[1].split()[0])
    assert 0.1 < first < 0.7, levels
    stepped = os.path.join(TMP, "stepped.mp4")
    mc("record", "start", stepped, "--fixed", "--fps", 20)
    mc("command", "playsound minecraft:block.note_block.bell master @s ~ ~ ~ 1 1")
    mc("wait", "ticks", 30)
    heard = mc("record", "stop")
    assert heard["sound"]["peak_db"] > -30, heard
    quiet = os.path.join(TMP, "quiet.mp4")
    assert "sound" not in raw_json("record", quiet, "--seconds", 0.3, "--no-sound")
    equal(streams(quiet), ["video"])
    took = []
    for more in ([], ["--no-sound"]):
        begun = time.monotonic()
        raw_json("record", quiet, "--seconds", 0.3, "--fixed", *more)
        took.append(time.monotonic() - begun)
    assert took[0] - took[1] < 0.8, f"the sound held up a film: {took}"
    print("      ", loud["sound"], first, heard["sound"])


@check
def clean_pictures():
    """--no-hud leaves out the hand and the outline of the block looked at."""
    fresh()
    mc("command", "time set noon")
    mc("look", "--at", 0, 64, 2)
    # The client hears the time once a second.
    mc("wait", "ticks", 40)
    without = shot("bare", "--no-hud", "--crop", 200, 100, 654, 380)
    seen = shot("seen", "--crop", 200, 100, 654, 380)
    mc("give", "minecraft:gold_block")
    mc("wait", "ticks", 20)
    held = shot("held", "--no-hud", "--crop", 200, 100, 654, 380)
    assert mc("diff", without, held)["changed_pixels"] < 200, mc("diff", without, held)
    assert mc("diff", without, seen)["changed_pixels"] > 200
    # The next ordinary picture has them again.
    assert mc("diff", held, shot("again", "--crop", 200, 100, 654, 380))["changed_pixels"] > 5000


@check
def moving_camera():
    fresh()
    mc("camera", "pose", 0.5, 70, -6, 0, 30)
    try:
        assert "camera" in mc("shot", "--out", os.path.join(TMP, "pose.png"))
        begin = shot("begin", "--no-hud")
        mc("camera", "pose", 0.5, 70, 6, 180, 30, "--over", 1)
        middle = shot("middle", "--no-hud")
        time.sleep(1.2)
        end, still = shot("end", "--no-hud"), shot("still", "--no-hud")
        changed = lambda a, b: mc("diff", a, b)["changed_pixels"]
        assert changed(middle, end) > 1000 and changed(begin, end) > 1000 and changed(end, still) < changed(middle, end), (changed(middle, end), changed(end, still))
    finally:
        mc("camera", "reset")
    turned = mc("look", 90, 0, "--over", 0.5)
    equal(round(mc("state", "player")["yaw"]), 90)
    assert turned["dispatched"]


def raw_json(*args):
    return json.loads(raw(*args, timeout=45))


@check
def fixed_steps_while_leaving():
    """Chunks that are still being made while the player leaves them do not hold up a fixed-step capture."""
    fresh()
    for i in range(4):
        # Where nobody has been.
        far = 100_000 + int(time.time()) % 50_000 * 100 + i * 4000
        mc("teleport", far, 65, far)
        mc("teleport", 0.5, 65, 0.5)
        frames = raw_json("capture", "--frames", 10, "--fixed", "--fps", 20, "--crop", 0, 0, 32, 32, "--timeout", "20s")["frames"]
        equal(len(frames) if isinstance(frames, list) else frames, 10)


@check
def fixed_steps():
    """A block falling in a fixed-step capture is where physics puts it, frame by frame."""
    fresh()
    before = mc("state")["server"]["tick"]
    result = raw_json("capture", "--frames", 20, "--fixed", "--fps", 20, "--crop", 0, 0, 64, 64)
    ticks = mc("state")["server"]["tick"] - before
    equal(len(result["frames"]), 20)
    equal(result["frames"][-1]["time_ms"], 950)
    # One tick for each frame, and those that ran before and after.
    assert 20 <= ticks <= 40, ticks
    path = os.path.join(TMP, "fixed.mp4")
    mc("command", "summon minecraft:pig 0.5 72 5.5")
    film = raw_json("record", path, "--seconds", 1, "--fps", 40, "--fixed")
    equal(film["frames"], 40)
    sheet = os.path.join(TMP, "sheet.png")
    mc("sheet", path, sheet, "--tiles", "4x2", "--width", 320)
    equal(size(open(sheet, "rb").read())[0], 4 * 320 + 3 * 4)
    mc("command", "kill @e[type=pig]")
    time.sleep(0.5)
    rate = mc("state", "performance")["server"]["ticks_per_second"]
    assert rate > 5, rate
    print("      ", film)


def kill_mobs():
    mc("command", "kill @e[type=!player]")


def clear_mobs():
    """With time paused."""
    kill_mobs()
    mc("step", 25)
    kill_mobs()  # What they dropped.


def aside():
    """Out of the herd's way but in hearing. The player pushes mobs whenever the client gets to it."""
    mc("teleport", 0.5, 65, -6.5)


def herd(seed, spawn="pig", ticks=100):
    """Where some mobs are after a while."""
    clear_mobs()
    mc("seed", seed)
    for i in range(6):
        mc("command", f"summon {spawn} {i * 3 - 7} 65 6")
    mc("step", ticks)
    found = [e for e in mc("state", "nearby", 60)["entities"] if e["type"] == f"minecraft:{spawn}"]
    return sorted((e["pos"], e.get("yaw")) for e in found)


@check
def seeded_mobs():
    aside()
    mc("pause")
    first, second, other = herd(7), herd(7), herd(8)
    clear_mobs()
    mc("resume")
    equal(len(first), 6)
    equal(first, second)
    assert first != other, "another seed gave the same walk"


@check
def seeded_sounds():
    aside()
    mc("pause")
    herds = []
    for seed in (7, 7, 8):
        clear_mobs()
        mc("wait", "frames", 5)  # The last sounds of the previous ones.
        cursor = mc("state", "sounds")["cursor"]
        herd(seed)
        mc("wait", "frames", 5)
        # The pigs' own, with the file that was picked for each.
        heard = [e for e in mc("state", "sounds", "--after", cursor, "--limit", 256)["recent"] if e["category"] == "neutral"]
        herds.append([(e["id"], e["file"], e["pitch"], e["volume"], e["pos"]) for e in heard if e["id"].split(".")[-1] in ("ambient", "step")])
    clear_mobs()
    mc("resume")
    first, second, other = herds
    print("       sounds:", len(first), "with", len({file for _, file, *_ in first}), "files")
    assert len({file for _, file, *_ in first}) > 2, first
    equal(first, second)
    assert first != other, "another seed made the same sounds"


@check
def seeded_frames():
    mc("resume")
    kill_mobs()
    mc("command", "fill -8 65 -8 12 70 12 air")
    mc("teleport", 0.5, 65, 0.5, "--yaw", 0, "--pitch", 35)
    mc("command", "setblock 0 64 3 lava")
    for x in (-1, 1):
        mc("setblock", x, 65, 3, "minecraft:campfire")
    mc("command", "time set midnight")  # No clouds to speak of.
    time.sleep(3)  # The sky fades there, and 90 frames can be less than a second.
    mc("wait", "frames", 90)
    films = []
    for seed in (5, 5, 6):
        done = mc("capture", "--frames", 30, "--fixed", "--fps", 20, "--stage", "world", "--seed", seed, timeout=60)
        films.append([open(os.path.join(done["dir"], f["file"]), "rb").read() for f in done["frames"]])
    same = sum(a == b for a, b in zip(films[0], films[1]))
    differ = sum(a != b for a, b in zip(films[0], films[2]))
    print(f"      {same} of 30 frames repeat, {differ} differ with another seed")
    equal(same, 30)
    assert differ > 15
    mc("setblock", 0, 64, 3, "minecraft:grass_block")
    mc("command", "time set day")


@check
def routes():
    fresh()
    # A wall with a gap, a step up onto a platform and a pit.
    mc("command", "fill -8 65 3 5 67 3 minecraft:stone")
    mc("command", "fill -3 65 6 -1 65 8 minecraft:stone")
    result = raw_json("goto", 0, 65, 5)
    equal(result["outcome"], "arrived")
    assert result["steps"] > 8, result
    equal(mc("state", "player")["block_pos"], [0, 65, 5])
    equal(raw_json("goto", -2, 66, 7)["outcome"], "arrived")
    equal(raw_json("goto", 7, 65, 0, "--via", 4, 65, 8, "--via", 7, 65, 4)["outcome"], "arrived")
    mc("command", "fill -1 65 -7 1 67 -5 minecraft:stone")
    mc("command", "fill 0 65 -6 0 66 -6 minecraft:air")
    refused("no_path", "goto", 0, 65, -6)
    refused("no_path", "goto", 0, 80, 0)
    refused("not_loaded", "goto", 9000, 65, 0)


@check
def tracing():
    fresh()
    refused("not_tracing", "trace", "stop")
    mc("trace", "start")
    mc("wait", "frames", 20)
    result = mc("trace", "stop", "--limit", 5)
    trace = json.load(open(result["file"]))
    names = {e["name"] for e in (trace["traceEvents"] if isinstance(trace, dict) else trace)}
    assert len(names) > 20, names
    equal([len(result[side]["most_self_time"]) for side in ("client", "server")], [5, 5])
    print("      ", json.dumps(result)[:600])


@check
def java():
    source = os.path.join(FIXTURE, "src/main/java/fixture/Fixture.java")
    mixin = os.path.join(FIXTURE, "src/main/java/fixture/mixin/MinecraftServerMixin.java")

    def value(name):
        return next(t for t in mc("tweak", "list")["tweaks"] if t["id"] == name)["value"]

    assert not mc("reload", "java")["replaced"]
    with edited(source, '"hello"', '"goodbye"'):
        result = mc("reload", "java")
        equal(result["changed"], {"fixture.Fixture": ["greeting()Ljava/lang/String;"]})
        equal(value("greeting"), "goodbye")
        print("      ", result["elapsed_ms"], "ms")
    mc("reload", "java")
    equal(value("greeting"), "hello")
    with edited(source, 'return "hello"', 'return 5'):
        refused("compile_failed", "reload", "java")
    if mc("state")["java_reload"] == "method bodies":
        with edited(source, 'static String greeting() {', 'static String extra() { return "x"; }\n\tstatic String greeting() {'):
            refused("restart_required", "reload", "java")
        equal(value("greeting"), "hello")
        mc("reload", "java")
    with edited(mixin, "+= 1", "+= 1000000"):
        equal(mc("reload", "java")["replaced"], ["fixture.mixin.MinecraftServerMixin"])
        mc("command", "say tick")
        time.sleep(0.2)
        assert value("counted") > 1000000, value("counted")
    mc("reload", "java")
    slow = value("counted")
    time.sleep(0.2)
    assert value("counted") - slow < 1000, "the mixin was not put back"


@check
def java_shape():
    """Needs JetBrains' Java, see get-jbr.sh."""
    if mc("state")["java_reload"] == "method bodies":
        print("       skipped, this Java only replaces method bodies")
        return
    source = os.path.join(FIXTURE, "src/main/java/fixture/Fixture.java")
    listed = os.path.join(FIXTURE, "src/main/resources/fixture.mixins.json")
    mixin = os.path.join(FIXTURE, "src/main/java/fixture/mixin/ServerPlayerMixin.java")

    def value(name):
        return next(t for t in mc("tweak", "list")["tweaks"] if t["id"] == name)["value"]

    mc("reload", "java")
    held = 'static final Supplier<String> HELD = () -> "held";'
    added = """static final Supplier<String> BEFORE = () -> "before";
        static final String TEXT = speed > 100 ? "fast" : "slow" + new StringBuilder("x").append(1);
        int count = 5;
        """
    with edited(source, held, added + held.replace('"held"', '"still"'), 'return "hello";', 'return BEFORE.get() + TEXT + HELD.get() + extra();\n\t}\n\tstatic String extra() {\n\t\treturn new Fixture().count + "!";'):
        result = mc("reload", "java")
        equal(value("greeting"), "beforeslowx1still5!")
        equal(result["not_applied"], ["fixture.Fixture.count is 0, false or null in objects that already existed"])
        with edited(source, '"fast"', '"quick"', '"!"', '"?"'):
            mc("reload", "java")
            equal(value("greeting"), "beforeslowx1still5?")
    # A new interface, and a lambda in a method that had none.
    with edited(source, "implements ModInitializer {", "implements ModInitializer, Supplier<String> {\n\tpublic String get() { return \"got\"; }", 'return "hello";', 'Object it = new Fixture();\n\t\tSupplier<String> to = () -> it instanceof Supplier<?> s ? "" + s.get() : "nothing";\n\t\treturn to.get();'):
        mc("reload", "java")
        equal(value("greeting"), "got")
    # Taking an interface away for real would make the virtual machine empty the game's own Supplier fields.
    equal(mc("reload", "java")["not_applied"], ["fixture.Fixture still counts as a java.util.function.Supplier until a restart"])
    equal(value("greeting"), "hello")

    speed = value("speed")
    code = """package fixture.mixin;
import fixture.Fixture;
@org.spongepowered.asm.mixin.Mixin(net.minecraft.server.level.ServerPlayer.class)
abstract class ServerPlayerMixin {
    @org.spongepowered.asm.mixin.injection.Inject(method = "METHOD", at = @org.spongepowered.asm.mixin.injection.At("HEAD"))
    private void fixture$tick(org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        Fixture.counted = -1000000;
    }
}
"""
    names = '["MinecraftServerMixin", "ServerPlayerMixin"]'
    try:
        # One that does not fit is refused, and the game goes on without it.
        with open(mixin, "w", encoding="utf-8", newline="") as f:
            f.write(code.replace("METHOD", "noSuchMethod"))
        with edited(listed, '["MinecraftServerMixin"]', names):
            refused("invalid_mixin", "reload", "java")
        now = value("counted")
        time.sleep(0.2)
        assert value("counted") > now, "the other mixin stopped"
        with open(mixin, "w", encoding="utf-8", newline="") as f:
            f.write(code.replace("METHOD", "tick"))
        assert "not listed" in mc("reload", "java")["not_applied"][0]
        with edited(listed, '["MinecraftServerMixin"]', names):
            equal(mc("reload", "java")["new_mixins"], ["fixture.mixin.ServerPlayerMixin"])
            time.sleep(0.2)
            assert value("counted") < 0, value("counted")
            with open(mixin, "w", encoding="utf-8", newline="") as f:
                f.write(code.replace("METHOD", "tick").replace("-1000000", "-2000000"))
            equal(mc("reload", "java")["replaced"], ["fixture.mixin.ServerPlayerMixin"])
            time.sleep(0.2)
            assert value("counted") < -1500000, value("counted")
    finally:
        os.remove(mixin)
    equal(mc("reload", "java")["removed_mixins"], ["fixture.mixin.ServerPlayerMixin"])
    time.sleep(0.2)
    now = value("counted")
    time.sleep(0.2)
    assert value("counted") > now, "the mixin still runs"
    equal(value("speed"), speed)

    # An accessor gives a class of the game, all its subclasses and the living objects a new interface.
    accessor = mixin.replace("ServerPlayerMixin", "TicksAccessor")
    server = mixin.replace("ServerPlayerMixin", "MinecraftServerMixin")
    code = """package fixture.mixin;
@org.spongepowered.asm.mixin.Mixin(net.minecraft.world.entity.TARGET.class)
public interface TicksAccessor {
    @org.spongepowered.asm.mixin.gen.Accessor("tickCount") int fixture$ticks();
}
"""
    names = '["MinecraftServerMixin", "TicksAccessor"]'
    try:
        with open(accessor, "w", encoding="utf-8", newline="") as f:
            f.write(code.replace("TARGET", "Entity"))
        with edited(listed, '["MinecraftServerMixin"]', names):
            with edited(server, "Fixture.counted += 1", "Fixture.counted = -((TicksAccessor) ((MinecraftServer) (Object) this).getPlayerList().getPlayers().get(0)).fixture$ticks()"):
                equal(mc("reload", "java")["new_mixins"], ["fixture.mixin.TicksAccessor"])
                time.sleep(0.2)
                assert value("counted") < 0, value("counted")
        os.remove(accessor)
        equal(mc("reload", "java")["removed_mixins"], ["fixture.mixin.TicksAccessor"])
        now = value("counted")
        time.sleep(0.2)
        assert value("counted") > now, "the mixin was not put back"
        # The field is in Entity, so this does not fit.
        with open(accessor, "w", encoding="utf-8", newline="") as f:
            f.write(code.replace("TARGET", "LivingEntity"))
        with edited(listed, '["MinecraftServerMixin"]', names):
            refused("invalid_mixin", "reload", "java")
    finally:
        if os.path.exists(accessor):
            os.remove(accessor)
    mc("reload", "java")
    now = value("counted")
    time.sleep(0.2)
    assert value("counted") > now, "the mixin stopped"


@check
def scenarios():
    fresh()
    path = os.path.join(TMP, "good.mcdev")
    with open(path, "w", encoding="utf-8", newline="") as f:
        f.write("""# opens a chest
teleport 0.5 65 0.5
setblock 0 65 2 minecraft:chest
interact 0 65 2
wait screen minecraft:generic_9x3
tree
expect slots.0.id == 0
expect no slots.0.item
click slot 0 --revision {revision}
key escape
events
let before = cursor
events --after {before}
fails not_found state recipe fixture:none
expect error.code == not_found
command "tellraw @s {\\"text\\":\\"two words\\"}"
try state recipe fixture:none
""")
    result = mc("test", path)
    assert result["passed"] and result["steps"] == 16, result
    # What try let pass is not lost.
    equal([(i["line"], i["error"]["code"]) for i in result["ignored"]], [(17, "not_found")])
    bad = os.path.join(TMP, "bad.mcdev")
    with open(bad, "w", encoding="utf-8", newline="") as f:
        f.write("state player\nexpect game_mode == adventure\n")
    done = subprocess.run([MCDEV, "test", bad], cwd=FIXTURE, capture_output=True)
    failure = json.loads(done.stdout)["failure"]
    assert done.returncode == 1 and failure["line"] == 2 and os.path.exists(failure["screenshot"]), done


@check
def batches():
    fresh()
    mc("setblock", 0, 65, 2, "minecraft:chest[facing=north]")
    steps = ["interact 0 65 2", "wait screen minecraft:generic_9x3", "tree", "expect slots.0.id == 0", "click slot 0 --revision {revision}", "close", "state recipe fixture:none", "state"]

    def lines(*args, **more):
        done = subprocess.run([MCDEV, "batch", *args], cwd=FIXTURE, capture_output=True, encoding="utf-8", **more)
        return done.returncode, [json.loads(line) for line in done.stdout.splitlines()]

    code, out = lines(*steps)
    assert (code, len(out)) == (1, 7) and out[-1]["error"]["code"] == "not_found", out
    code, out = lines("--keep-going", input="# from standard input\n" + "\n".join(steps))
    assert (code, len(out)) == (1, 8) and out[-1]["result"]["minecraft"] == VERSION, out
    code, out = lines("watch")
    assert code == 1 and out[0]["error"]["code"] == "bad_request", out


def main():
    failed = 0
    begun = time.time()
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
    print(f"{VERSION}: {failed} failed, {time.time() - begun:.0f} s" + (f", files in {TMP}" if failed or os.environ.get("KEEP") else ""))
    if not failed and not os.environ.get("KEEP"):
        shutil.rmtree(TMP)
    sys.exit(1 if failed else 0)


main()
