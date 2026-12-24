#!/usr/bin/env python3
"""Runs release-smoke/release_smoke.py on the built example, and on copies that are broken the way releases are.

Build the example first, then: tests/release_smoke_real.py [NAME...]
Names select cases whose name contains one of them. Downloads about 300 MB the first time, and starts one game a case.
RELEASE_CACHE keeps downloads elsewhere. Needs what docs/release.md says.
"""
import json, os, subprocess, sys, tempfile, zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
settings = dict(line.split("=", 1) for line in (ROOT / "example/gradle.properties").read_text().split() if "=" in line)
BUILT = ROOT / f"example/build/libs/example-{settings['version']}.jar"
API = ["--fabric-api", settings["fabric_api_version"]]


def changed(folder, drop=None, **metadata):
    """The built JAR with one thing wrong."""
    path = Path(folder, BUILT.name)
    with zipfile.ZipFile(BUILT) as old, zipfile.ZipFile(path, "w") as new:
        for name in old.namelist():
            data = old.read(name)
            if name == "fabric.mod.json":
                data = json.dumps(json.loads(data) | metadata).encode()
            if name != drop:
                new.writestr(name, data)
    return path


# Name: the JAR, its options, the exit code, the error and what the game's log has to say.
CASES = {
    "built_example": (lambda _: BUILT, API, 0, None, "Loading Minecraft"),
    "without_fabric_api": (lambda _: BUILT, [], 1, "exited", "fabric-api"),
    "class_left_out": (lambda folder: changed(folder, drop="example/Example.class"), API, 1, "exited|crashed", "example.Example"),
    "server_only": (lambda folder: changed(folder, environment="server"), API, 1, "missing_mod", "Loading Minecraft"),
}


def main(wanted):
    if not BUILT.is_file():
        sys.exit(f"{BUILT} is missing, run ./gradlew build in example/")
    more = ["--cache", os.environ["RELEASE_CACHE"]] if "RELEASE_CACHE" in os.environ else []
    failed = 0
    for name, (jar, options, code, error, logged) in CASES.items():
        if wanted and not any(part in name for part in wanted):
            continue
        with tempfile.TemporaryDirectory(prefix="mcdev-release-real-") as folder:
            done = subprocess.run([sys.executable, ROOT / "release-smoke/release_smoke.py", jar(folder), "--minecraft", settings["minecraft_version"],
                                   "--loader", settings["loader_version"], "--keep", *options, *more], stdout=subprocess.PIPE, text=True)
        result = json.loads(done.stdout)
        got = result.get("error", {}).get("code")
        log = Path(result.get("run", ""), "game.log")
        fine = done.returncode == code and (got in error.split("|") if error else got is None) and log.is_file() and logged in log.read_text(errors="replace")
        failed += not fine
        print(f"{'ok  ' if fine else 'FAIL'} {name}: {json.dumps(result)[:600]}", flush=True)
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main(sys.argv[1:])
