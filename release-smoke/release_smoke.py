#!/usr/bin/env python3
"""Starts a built Fabric mod JAR in a real client, outside Loom, and checks that the game gets into a world.

  release-smoke/release_smoke.py build/libs/mymod-1.0.0.jar --minecraft 26.4.1 --fabric-api 0.170.1+26.4.1

HeadlessMc installs and launches the game. See docs/release.md.
Prints one JSON object. Exits with 0 if the JAR passed, 1 if it did not, 2 if it could not be tried.
"""
import argparse, contextlib, fcntl, hashlib, json, os, re, secrets, shutil, signal, subprocess, sys, tempfile, threading, time, urllib.request, zipfile
from pathlib import Path

HMC_VERSION = "3.0.0-RC9"
HMC_SHA256 = "a343a7c51e48c566a5cd408bd0012ddf091ea105ecc31daff00af600d3a7218a"
HMC_URL = f"https://github.com/headlesshq/headlessmc/releases/download/{HMC_VERSION}/headlessmc.jar"
HMC_JAVA = 25
LOADER_VERSION = "0.20.1"
FABRIC_API_URL = "https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/{0}/fabric-api-{0}.jar"
PROBE = Path(__file__).resolve().parent / "probe"
PROBE_ID = "mcdev-release-probe"
CRASH_GRACE = 10


class Unusable(Exception):
    """The check could not be made. Says nothing about the mod."""


class Failed(Exception):
    """The JAR did not pass."""

    def __init__(self, code, message):
        super().__init__(message)
        self.code = code


def say(text):
    print(f"release-smoke: {text}", file=sys.stderr, flush=True)


# What to test.

def read_mod(jar):
    """ID and version of the mod in a JAR."""
    try:
        with zipfile.ZipFile(jar) as file:
            # Fabric allows raw line breaks in strings.
            about = json.loads(file.read("fabric.mod.json"), strict=False)
            found = about["id"], str(about["version"])
    except FileNotFoundError:
        raise Unusable(f"{jar} does not exist") from None
    except KeyError as e:
        raise Failed("bad_jar", f"{jar} is not a built Fabric mod: {e.args[0]}") from None
    except (zipfile.BadZipFile, ValueError, TypeError) as e:
        raise Failed("bad_jar", f"{jar} is not a readable Fabric mod: {e}") from None
    if "${" in found[1]:
        raise Failed("bad_jar", f"{jar} has the unexpanded version {found[1]}")
    return found


def sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as file:
        for block in iter(lambda: file.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def fetch(url, path, expected=None):
    """Downloads once. Without a pinned checksum it takes the one the repository publishes."""
    if not path.exists():
        say(f"downloading {url}")
        path.parent.mkdir(parents=True, exist_ok=True)
        part = path.with_name(path.name + ".part")
        try:
            with urllib.request.urlopen(url, timeout=60) as reply, open(part, "wb") as out:
                shutil.copyfileobj(reply, out)
            if expected is None:
                with urllib.request.urlopen(url + ".sha256", timeout=60) as reply:
                    expected = reply.read().decode().split()[0]
        except (OSError, IndexError) as e:
            raise Unusable(f"cannot download {url}: {e}") from None
        if sha256(part) != expected:
            part.unlink()
            raise Unusable(f"{url} does not have the expected checksum {expected}")
        part.rename(path)
    elif expected is not None and sha256(path) != expected:
        raise Unusable(f"{path} does not have the expected checksum {expected}, delete it to download it again")
    return path


# Where to run it.

def java_major(home):
    java = Path(home, "bin", "java")
    try:
        text = subprocess.run([java, "-version"], capture_output=True, text=True, timeout=30).stderr
    except OSError as e:
        raise Unusable(f"{home} is not a Java home: {e}") from None
    found = re.search(r'version "(?:1\.)?(\d+)', text)
    if not found:
        raise Unusable(f"cannot tell the version of {java}")
    return int(found[1])


def environment(run):
    """Nothing of the user's session: no home, no display, no sound, no login."""
    home = run / "home"
    env = {"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8", "HOME": str(home), "TMPDIR": str(run / "tmp"), "ALSOFT_DRIVERS": "null"}
    for name in ("config", "data", "state", "cache"):
        env[f"XDG_{name.upper()}_HOME"] = str(home / name)
    return env


@contextlib.contextmanager
def locked(cache):
    cache.mkdir(parents=True, exist_ok=True)
    with open(cache / "lock", "w") as file:
        try:
            fcntl.flock(file, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            say("waiting for another release smoke test to finish")
            fcntl.flock(file, fcntl.LOCK_EX)
        yield


class Game:
    """HeadlessMc with everything it and the game write kept below two directories."""

    def __init__(self, cache, run, javas, hmc):
        self.run = run
        self.java = next((home for home, major in javas.items() if major >= HMC_JAVA), None)
        if self.java is None:
            raise Unusable(f"HeadlessMc {HMC_VERSION} needs Java {HMC_JAVA}, set JAVA_HOME or pass --java")
        settings = {
            "user.home": run / "home",
            "java.io.tmpdir": run / "tmp",
            "hmc.files.location": cache / "headlessmc",
            "hmc.files.mc": cache / "minecraft",
            "hmc.files.game": run / "game",
            "hmc.java.versions": ",".join(javas),
            "hmc.java.download": "false",
            "hmc.updater.enabled": "false",
            "hmc.jline.enabled": "false",
            "hmc.assets.dummy": "true",
        }
        self.command = [f"{self.java}/bin/java", *(f"-D{key}={value}" for key, value in settings.items()), "-jar", str(hmc),
                        # Stands in for the graphics library. The default patcher cannot start 26.4.1, this one can.
                        "launch", "--offline", "--headless", "--patchers", "lwjgl-pre"]

    def start(self, version, log, *more):
        # Its own process group, so that the game goes with the launcher.
        with open(log, "ab") as out:
            return subprocess.Popen([*self.command, *more, "fabric", *version], cwd=self.run, env=environment(self.run),
                                    stdin=subprocess.DEVNULL, stdout=out, stderr=out, start_new_session=True)


def stop(process):
    for sent in (signal.SIGTERM, signal.SIGKILL):
        with contextlib.suppress(ProcessLookupError):
            os.killpg(process.pid, sent)
        end = time.monotonic() + 10
        while time.monotonic() < end:
            process.poll()
            try:
                os.killpg(process.pid, 0)
            except ProcessLookupError:
                return
            time.sleep(0.1)


def build_probe(java, loader, run):
    classes = run / "probe"
    classes.mkdir()
    done = subprocess.run([f"{java}/bin/javac", "--release", "17", "-cp", str(loader), "-d", str(classes), str(PROBE / "Probe.java")],
                          capture_output=True, text=True)
    if done.returncode:
        raise Unusable(f"cannot compile the probe:\n{done.stderr}")
    jar = run / "game/mods/mcdev-release-probe.jar"
    with zipfile.ZipFile(jar, "w") as out:
        out.write(PROBE / "fabric.mod.json", "fabric.mod.json")
        for path in sorted(classes.rglob("*.class")):
            out.write(path, path.relative_to(classes).as_posix())


# What happened.

def read_report(path, nonce):
    try:
        report = json.loads(path.read_text())
    except (OSError, ValueError):
        return None
    return report if report.get("nonce") == nonce else None


def tail(log, lines=40):
    with contextlib.suppress(OSError):
        return "\n".join(Path(log).read_text(errors="replace").splitlines()[-lines:])
    return ""


def judge(report, exit_code, timed_out, crashes, mod, jar):
    """Raises unless everything that has to be true is."""
    phase = report["phase"] if report else "not_started"
    where = f"{phase}, {report['detail']}" if report and report["detail"] else phase
    loaded = {entry["id"]: entry for entry in report["mods"]} if report else {}
    if phase == "missing_mod" or report and mod[0] not in loaded:
        raise Failed("missing_mod", f"Fabric did not load {mod[0]}, for example because its environment is not the client")
    if crashes:
        raise Failed("crashed", f"the game crashed ({where}): {crashes[0]}")
    if phase == "probe_failed":
        raise Unusable(f"the probe does not know this Minecraft version:\n{report['detail']}")
    if timed_out:
        raise Failed("timeout", f"the game was not done in time ({where})")
    if phase != "ready":
        raise Failed("exited", f"the game exited with {exit_code} before it was ready ({where})")
    if exit_code != 0:
        raise Failed("exited", f"the game was ready but exited with {exit_code}")
    found = loaded[mod[0]]
    if found["paths"] != [str(jar)]:
        raise Failed("other_jar", f"{mod[0]} was loaded from {found['paths'] or 'inside another JAR'}, not from the JAR to test")
    if found["version"] != mod[1]:
        raise Failed("other_version", f"{mod[0]} was loaded as {found['version']}, not {mod[1]}")


def smoke(options, run, result):
    cache = options.cache
    jar = options.jar.resolve()
    mod = read_mod(jar)
    result.update(id=mod[0], version=mod[1], sha256=sha256(jar))
    if mod[0] == PROBE_ID:
        raise Unusable("this is the probe itself")
    javas = {}
    for home in [*options.java, os.environ.get("JAVA_HOME")]:
        if home:
            home = str(Path(home).expanduser().resolve())
            javas[home] = java_major(home)

    for name in ("home", "tmp", "game/mods"):
        (run / name).mkdir(parents=True)
    # What would stop an unattended first start, and a small world.
    (run / "game/options.txt").write_text("onboardAccessibility:false\npauseOnLostFocus:false\nnarrator:0\nrenderDistance:4\nsimulationDistance:5\n")
    staged = run / "game/mods" / jar.name
    shutil.copyfile(jar, staged)
    extras = list(options.mod)
    if options.fabric_api:
        extras.append(fetch(FABRIC_API_URL.format(options.fabric_api), cache / f"mods/fabric-api-{options.fabric_api}.jar"))
    for extra in extras:
        there = run / "game/mods" / extra.name
        if there.exists():
            raise Unusable(f"two mods are called {extra.name}")
        if not extra.is_file():
            raise Unusable(f"{extra} does not exist")
        shutil.copyfile(extra, there)

    hmc = fetch(HMC_URL, cache / f"headlessmc-{HMC_VERSION}.jar", HMC_SHA256)
    game = Game(cache, run, javas, hmc)
    version = [options.minecraft, options.loader]

    # Installing is not the mod's fault, so it is a step of its own.
    say(f"installing Minecraft {options.minecraft} with Fabric Loader {options.loader}")
    log = run / "install.log"
    process = game.start(version, log, "--dry-run")
    try:
        code = process.wait(options.install_timeout)
    except subprocess.TimeoutExpired:
        raise Unusable(f"installing the game took more than {options.install_timeout} s") from None
    finally:
        stop(process)
    if code:
        raise Unusable(f"HeadlessMc cannot install the game:\n{tail(log, 15)}")
    loader = cache / f"minecraft/libraries/net/fabricmc/fabric-loader/{options.loader}/fabric-loader-{options.loader}.jar"
    if not loader.is_file():
        raise Unusable(f"HeadlessMc did not install {loader}")
    build_probe(game.java, loader, run)

    nonce = secrets.token_hex(16)
    report_path = run / "report.json"
    properties = {"user.home": run / "home", "java.io.tmpdir": run / "tmp", "java.awt.headless": "true",
                  "mcdev.release.report": report_path, "mcdev.release.nonce": nonce, "mcdev.release.target": mod[0]}
    jvm = " ".join([f"-Xmx{options.memory}", *(f"-D{key}={value}" for key, value in properties.items())])
    say(f"starting {mod[0]} {mod[1]}")
    started = time.monotonic()
    process = game.start(version, run / "game.log", "--jvm", jvm)
    timed_out, seen = False, None
    try:
        while process.poll() is None:
            report = read_report(report_path, nonce)
            if report and report["phase"] != seen:
                seen = report["phase"]
                say(f"{seen} after {time.monotonic() - started:.0f} s")
            if any((run / "game/crash-reports").glob("*.txt")):
                # Some crashes leave the process behind.
                with contextlib.suppress(subprocess.TimeoutExpired):
                    process.wait(CRASH_GRACE)
                break
            if time.monotonic() - started > options.timeout:
                timed_out = True
                break
            time.sleep(0.2)
    finally:
        stop(process)
    report = read_report(report_path, nonce)
    result.update(seconds=round(time.monotonic() - started, 1), phase=report["phase"] if report else "not_started",
                  mods={entry["id"]: entry["version"] for entry in report["mods"] if entry["paths"] and entry["id"] != PROBE_ID} if report else {})
    judge(report, process.returncode, timed_out, sorted(map(str, (run / "game/crash-reports").glob("*.txt"))), mod, staged)


def main(arguments=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("jar", type=Path, help="the built JAR, the one you would publish")
    parser.add_argument("--minecraft", required=True, metavar="VERSION")
    parser.add_argument("--loader", default=LOADER_VERSION, metavar="VERSION", help="Fabric Loader, default %(default)s")
    parser.add_argument("--fabric-api", metavar="VERSION", help="downloads this Fabric API, such as 0.170.1+26.4.1")
    parser.add_argument("--mod", type=Path, action="append", default=[], metavar="JAR", help="another mod it needs, can be repeated")
    parser.add_argument("--java", action="append", default=[], metavar="HOME",
                        help=f"a JDK, can be repeated. HeadlessMc needs {HMC_JAVA}, the game the one it asks for. JAVA_HOME is always tried")
    parser.add_argument("--timeout", type=int, default=600, metavar="SECONDS", help="for the game, default %(default)s")
    parser.add_argument("--install-timeout", type=int, default=1200, metavar="SECONDS", help="for downloads, default %(default)s")
    parser.add_argument("--memory", default="2G", metavar="SIZE", help="the game's heap, default %(default)s")
    parser.add_argument("--cache", type=lambda p: Path(p).expanduser().resolve(), default=Path.home() / ".cache/mcdev-release", metavar="DIR",
                        help="where downloads are kept, default %(default)s")
    parser.add_argument("--keep", action="store_true", help="keep the run's directory even if the JAR passed")
    options = parser.parse_args(arguments)
    options.mod = [path.resolve() for path in options.mod]

    # A terminated check must not leave a game behind.
    if threading.current_thread() is threading.main_thread():
        signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))
    result = {"ok": False, "minecraft": options.minecraft, "loader": options.loader, "headlessmc": HMC_VERSION}
    exit_code = 2
    run = None
    try:
        if re.search(r"\s", str(options.cache)):
            raise Unusable(f"the cache directory {options.cache} must not contain spaces")
        with locked(options.cache):
            runs = options.cache / "runs"
            runs.mkdir(exist_ok=True)
            run = Path(tempfile.mkdtemp(prefix=time.strftime("%Y%m%d-%H%M%S-"), dir=runs))
            smoke(options, run, result)
        result["ok"] = True
        exit_code = 0
    except Failed as e:
        result["error"] = {"code": e.code, "message": str(e)}
        exit_code = 1
    except Unusable as e:
        result["error"] = {"code": "unusable", "message": str(e)}
    finally:
        if run is not None:
            if exit_code == 0 and not options.keep:
                shutil.rmtree(run)
            else:
                result["run"] = str(run)
                if exit_code == 1 and (run / "game.log").exists():
                    say(f"the last lines of {run / 'game.log'}:\n{tail(run / 'game.log')}")
    print(json.dumps(result, indent=2))
    return exit_code


if __name__ == "__main__":
    sys.exit(main())
