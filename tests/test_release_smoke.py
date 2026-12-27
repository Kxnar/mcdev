#!/usr/bin/env python3
"""Tests release-smoke/release_smoke.py with a stand-in for Java, so without the network or a game.

tests/release_smoke_real.py does it with the real ones.
"""
import contextlib, hashlib, importlib.util, io, json, os, subprocess, sys, tempfile, textwrap, time, unittest, zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("release_smoke", ROOT / "release-smoke/release_smoke.py")
smoke = importlib.util.module_from_spec(spec)
spec.loader.exec_module(smoke)
sys.path.insert(0, str(ROOT / "tests/lifecycle"))
from processes import WINDOWS, alive

# Stands in for java: the version, HeadlessMc's installation, and a game that behaves as the mod's name says.
JAVA = r'''#!{python}
import json, os, pathlib, subprocess, sys, time, zipfile
args = sys.argv[1:]
if args == ["-version"]:
    sys.exit(print('openjdk version "25.0.1" 2025-10-21', file=sys.stderr))
own = dict(a[2:].split("=", 1) for a in args[:args.index("-jar")])
mc, game = pathlib.Path(own["hmc.files.mc"]), pathlib.Path(own["hmc.files.game"])
if "--dry-run" in args:
    jar = mc / "libraries/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar"
    jar.parent.mkdir(parents=True, exist_ok=True)
    jar.touch()
    sys.exit(3 if args[-2] == "0.0" else 0)
jvm = dict(a[2:].split("=", 1) for a in args[args.index("--jvm") + 1].split() if a.startswith("-D"))
report = pathlib.Path(jvm["mcdev.release.report"])
(report.parent / "seen.json").write_text(json.dumps({{"args": args, "env": dict(os.environ), "jvm": jvm}}))
print("a line from the game", flush=True)
path = next(p for p in (game / "mods").glob("*.jar") if "probe" not in p.name)
about = json.loads(zipfile.ZipFile(path).read("fabric.mod.json"))
does = about["id"]
def write(phase, **more):
    mod = {{"id": does, "version": about["version"], "paths": [str(path)], **more.pop("mod", {{}})}}
    state = {{"nonce": jvm["mcdev.release.nonce"], "phase": phase, "detail": "", "mods": [mod], **more}}
    new = report.with_suffix(".new"); new.write_text(json.dumps(state)); new.replace(report)
if does == "refused": sys.exit(1)
write("loading")
if does == "quits": sys.exit(0)
if does == "absent": write("missing_mod", mods=[]); sys.exit(1)
if does == "crashes":
    (game / "crash-reports").mkdir(); (game / "crash-reports/crash-1.txt").write_text("boom"); time.sleep(60)
if does == "hangs":
    child = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(60)"])
    (report.parent.parent / "child").write_text(str(child.pid)); time.sleep(60)
if does == "forged": write("ready", nonce="another"); sys.exit(0)
if does == "nested": write("ready", mod={{"paths": []}}); sys.exit(0)
if does == "older": write("ready", mod={{"version": "0.9"}}); sys.exit(0)
if does == "unknown": write("probe_failed", detail="NoSuchMethodException"); sys.exit(1)
write("ready")
sys.exit(1 if does == "dies_late" else 0)
'''


class Fake(unittest.TestCase):
    def setUp(self):
        held = tempfile.TemporaryDirectory(prefix="mcdev-release-test-")
        self.addCleanup(held.cleanup)
        self.dir = Path(held.name).resolve()
        self.java = self.dir / "jdk"
        (self.java / "bin").mkdir(parents=True)
        for name, text in (("java", textwrap.dedent(JAVA).format(python=sys.executable)), ("javac", f"#!{sys.executable}\n")):
            (self.java / "bin" / name).write_text(text)
            (self.java / "bin" / name).chmod(0o755)
        if WINDOWS:
            # It does not run scripts by their first line.
            program = smoke.program
            smoke.program = lambda home, name: [sys.executable, *program(home, name)]
            self.addCleanup(setattr, smoke, "program", program)
        tool = self.dir / "headlessmc.jar"
        tool.write_bytes(b"tool")
        for name, value in (("HMC_URL", tool.as_uri()), ("HMC_SHA256", hashlib.sha256(b"tool").hexdigest()), ("CRASH_GRACE", 1)):
            old = getattr(smoke, name)
            setattr(smoke, name, value)
            self.addCleanup(setattr, smoke, name, old)
        old = os.environ.pop("JAVA_HOME", None)
        if old is not None:
            self.addCleanup(os.environ.__setitem__, "JAVA_HOME", old)
        self.cache = self.dir / "cache"

    def jar(self, mod, version="1.0.0", name=None):
        path = self.dir / (name or f"{mod}-{version}.jar")
        with zipfile.ZipFile(path, "w") as out:
            out.writestr("fabric.mod.json", json.dumps({"schemaVersion": 1, "id": mod, "version": version}))
        return path

    def run_on(self, jar, *more, minecraft="26.4.1"):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = smoke.main([str(jar), "--minecraft", minecraft, "--java", str(self.java), "--cache", str(self.cache), *more])
        self.log = err.getvalue()
        return code, json.loads(out.getvalue())

    def fails(self, mod, error, *more, code=1):
        got, result = self.run_on(self.jar(mod), *more)
        self.assertEqual((got, result["ok"], result["error"]["code"]), (code, False, error), result)
        return result

    def test_passes_and_cleans_up(self):
        code, result = self.run_on(self.jar("good"))
        self.assertEqual((code, result["ok"], result["phase"], result["mods"]), (0, True, "ready", {"good": "1.0.0"}), result)
        self.assertEqual(list((self.cache / "runs").iterdir()), [])

    def test_is_cut_off_from_the_session(self):
        os.environ.update(WAYLAND_DISPLAY="wayland-1", DISPLAY=":0", SECRET_TOKEN="x")
        self.addCleanup(lambda: [os.environ.pop(name, None) for name in ("WAYLAND_DISPLAY", "DISPLAY", "SECRET_TOKEN")])
        _, result = self.run_on(self.jar("good"), "--keep")
        run = Path(result["run"])
        seen = json.loads((run / "seen.json").read_text())
        for name in ("WAYLAND_DISPLAY", "DISPLAY", "SECRET_TOKEN", "DBUS_SESSION_BUS_ADDRESS", "XDG_RUNTIME_DIR"):
            self.assertNotIn(name, seen["env"])
        for value in (seen["env"]["HOME"], seen["env"]["XDG_CONFIG_HOME"], seen["jvm"]["user.home"], seen["jvm"]["java.io.tmpdir"]):
            self.assertTrue(Path(value).is_relative_to(run), value)
        launcher = [a for a in seen["args"] if a.startswith("-Duser.home=") or a.startswith("-Dhmc.files.")]
        self.assertEqual(len(launcher), 4)
        for argument in launcher:
            self.assertTrue(Path(argument.split("=", 1)[1]).is_relative_to(self.cache), argument)
        self.assertIn("--offline", seen["args"])
        self.assertIn("--headless", seen["args"])

    def test_exit_code_0_is_not_enough(self):
        result = self.fails("quits", "exited")
        self.assertIn("a line from the game", self.log)
        self.assertTrue(Path(result["run"]).is_dir())

    def test_refused_by_the_loader(self):
        self.assertEqual(self.fails("refused", "exited")["phase"], "not_started")

    def test_missing_mod(self):
        self.fails("absent", "missing_mod")

    def test_crash(self):
        started = time.monotonic()
        self.assertIn("crash-1.txt", self.fails("crashes", "crashed")["error"]["message"])
        self.assertLess(time.monotonic() - started, 30)

    def test_timeout_leaves_nothing_running(self):
        self.fails("hangs", "timeout", "--timeout", "2")
        child = int((self.cache / "runs/child").read_text())
        self.assertFalse(alive(child))

    def test_other_ways_to_look_ready(self):
        self.fails("dies_late", "exited")
        self.fails("forged", "exited")
        self.fails("nested", "other_jar")
        self.fails("older", "other_version")

    def test_what_is_not_the_mods_fault(self):
        self.fails("unknown", "unusable", code=2)
        code, result = self.run_on(self.jar("good"), minecraft="0.0")
        self.assertEqual((code, result["error"]["code"]), (2, "unusable"))
        smoke.HMC_SHA256 = "0" * 64
        self.fails("good", "unusable", code=2)

    def test_bad_jars(self):
        empty = self.dir / "sources.jar"
        zipfile.ZipFile(empty, "w").close()
        junk = self.dir / "junk.jar"
        junk.write_text("no")
        for jar in (empty, junk, self.jar("good", "${version}", "raw.jar")):
            code, result = self.run_on(jar)
            self.assertEqual((code, result["error"]["code"]), (1, "bad_jar"), jar)
        self.assertEqual(self.run_on(self.dir / "none.jar")[0], 2)

    def test_dependencies(self):
        other = self.jar("library")
        _, result = self.run_on(self.jar("agood"), "--mod", str(other), "--keep")
        self.assertTrue(Path(result["run"], "game/mods", other.name).is_file())
        self.assertEqual(self.run_on(self.jar("good"), "--mod", str(self.dir / "none.jar"))[0], 2)
        same = self.jar("good")
        self.assertEqual(self.run_on(same, "--mod", str(same))[0], 2)

    def test_command_line(self):
        done = subprocess.run([sys.executable, ROOT / "release-smoke/release_smoke.py", "--help"], capture_output=True, text=True)
        self.assertEqual(done.returncode, 0)


if __name__ == "__main__":
    unittest.main()
