#!/usr/bin/env python3
"""Checks who may start and stop what, over real stdio MCP but with stand-ins for Gradle and Minecraft.

Needs only a built mcdev (MCDEV, by default dist/bin/mcdev). Every check has its own project and runs at the
same time as the others. Takes about half a minute. Names select checks.
"""
import hashlib, json, os, shutil, subprocess, sys, tempfile, time, traceback
from concurrent.futures import ThreadPoolExecutor

from mcp import HERE, MCDEV, Server
from processes import WINDOWS, alive, find, kill

CHECKS = []


def check(body):
    CHECKS.append(body)
    return body


def until(done, what, seconds=30):
    end = time.monotonic() + seconds
    while not (value := done()):
        assert time.monotonic() < end, f"timed out: {what}"
        time.sleep(0.05)
    return value


class Project:
    def __init__(self, base, mode):
        self.root = os.path.join(base, "project")
        os.mkdir(self.root)
        shutil.copy(os.path.join(HERE, "fake_gradlew"), os.path.join(self.root, "gradlew"))
        os.chmod(os.path.join(self.root, "gradlew"), 0o755)
        if WINDOWS:
            with open(os.path.join(self.root, "gradlew.bat"), "w") as file:
                file.write(f'@"{sys.executable}" "%~dp0gradlew" %*\n@exit /b %errorlevel%\n')
        open(os.path.join(self.root, "settings.gradle"), "w").close()
        open(os.path.join(base, "dev.gradle"), "w").close()
        self.mode(mode)
        self.servers = []
        self.env = {"MCDEV_HOME": base, "MCDEV_DIR": os.path.join(base, "d"), "MCDEV_RUN": "default", "MCDEV_PROJECT": self.root, "FAKE_GAME": os.path.join(HERE, "fake_game.py"), "DISPLAY": ":99", "WAYLAND_DISPLAY": "none"}

    def mode(self, mode):
        with open(os.path.join(self.root, "mode"), "w") as file:
            file.write(mode)

    def server(self):
        self.servers.append(Server(self.root, **self.env))
        return self.servers[-1]

    def cli(self, *args, code=0):
        """What the command line prints, or its error."""
        done = subprocess.run([MCDEV, *args], cwd=self.root, env={**os.environ, **self.env}, capture_output=True, encoding="utf-8", timeout=60)
        assert done.returncode == code, (args, done.stdout, done.stderr)
        return json.loads(done.stderr)["error"] if code else json.loads(done.stdout)

    def run(self, name):
        digest = hashlib.sha256(f"{self.root}\0{name}".encode()).hexdigest()[:12]
        return os.path.join(self.env["MCDEV_DIR"], "runs", f"{name}-{digest}")

    def launches(self):
        path = os.path.join(self.root, "started")
        return [json.loads(line) for line in open(path)] if os.path.exists(path) else []

    def processes(self):
        """Every process of this project except its MCP servers and this script."""
        return find("MCDEV_DIR", self.env["MCDEV_DIR"])

    def gone(self):
        until(lambda: not self.processes(), "processes are left")


@check
def a_launch_is_ready_and_stops(project):
    server = project.server()
    began = server.call("mc_run", action="start", name="one")
    assert began["started"] and began["owner"] == "this_server" and began["run"] == "one", began
    assert server.call("mc_wait", **{"for": "ready"})["ready"]
    assert server.call("mc_run", action="status")["state"] == "ready"
    game = server.call("mc_state")["pid"]
    again = server.call("mc_run", action="start", name="one")
    assert not again["started"] and again["state"] == "ready" and server.call("mc_state")["pid"] == game
    ended = server.call("mc_run", action="stop")
    assert ended["state"] == "stopped" and ended["game"]["saved"] and ended["exit_code"] == 0 and "forced" not in ended, ended
    assert not alive(game) and not project.processes()
    server.refused("not_running", "mc_run", action="stop")
    assert server.call("mc_run", action="start")["run"] == "one"
    server.call("mc_wait", **{"for": "ready"})
    server.call("mc_run", action="stop")
    launches = project.launches()
    assert len(launches) == 2
    for launch in launches:
        assert launch["args"] == ["--no-daemon", "--no-configuration-cache", "--console=plain", "-I", os.path.join(project.env["MCDEV_HOME"], "dev.gradle"), "runClient"], launch
        assert launch["env"] == {"MCDEV_RUN": "one", "MCDEV_HEADLESS": "1"} and launch["cwd"] == project.root, launch


@check
def nothing_can_be_added_to_the_command(project):
    server = project.server()
    for extra in ("window", "args", "task", "jvm_args", "env", "command"):
        server.refused("bad_request", "mc_run", action="start", **{extra: "x"})
    for name in ("../x", "a b", "", "x" * 25):
        server.refused("bad_run", "mc_run", action="start", name=name)
    server.refused("bad_request", "mc_run")
    assert not project.launches()


@check
def a_failed_build_is_told_at_once(project):
    project.mode("fail")
    server = project.server()
    server.call("mc_run", action="start")
    begun = time.monotonic()
    error = server.refused("startup_failed", "mc_wait", **{"for": "ready"})
    assert time.monotonic() - begun < 10
    assert error.detail["exit_code"] == 1 and "BUILD FAILED" in error.detail["output"], error
    assert server.call("mc_run", action="status")["state"] == "failed"
    project.mode("game")
    assert server.call("mc_run", action="start")["started"]
    assert server.call("mc_wait", **{"for": "ready"})["ready"]
    server.call("mc_run", action="stop")


@check
def a_crash_before_ready_is_told(project):
    project.mode("crash")
    server = project.server()
    server.call("mc_run", action="start")
    assert server.refused("startup_failed", "mc_wait", **{"for": "ready"}).detail["exit_code"] == 3


@check
def two_servers_do_not_share_a_launch(project):
    project.mode("slow")
    first, second = project.server(), project.server()
    with ThreadPoolExecutor() as pool:
        starts = list(pool.map(lambda _: first.call("mc_run", action="start", name="one"), range(4)))
    assert sorted(s["started"] for s in starts) == [False, False, False, True]
    until(project.launches, "Gradle starts")
    assert starts[0]["state"] == "building"
    error = first.refused("timeout", "mc_wait", **{"for": "ready", "timeout_ms": 300})
    assert error.detail["state"] == "building"
    second.refused("already_running", "mc_run", action="start", name="one")
    assert second.call("mc_run", action="status", name="one")["owner"] == "another_server"
    second.refused("not_owner", "mc_run", action="stop", name="one")
    second.call("mc_run", action="start", name="two")
    until(lambda: len(project.launches()) == 2, "the second launch starts")
    second.disconnect()
    # A worker and Gradle, which on Windows is a batch file that starts it.
    until(lambda: len(project.processes()) == (3 if WINDOWS else 2), "only the other launch ends")
    assert first.call("mc_run", action="status")["state"] == "building"
    assert first.call("mc_run", action="stop")["state"] == "stopped"
    project.gone()
    assert len(project.launches()) == 2


@check
def disconnecting_saves_and_stops(project):
    server = project.server()
    server.call("mc_run", action="start", name="one")
    server.call("mc_wait", **{"for": "ready"})
    server.disconnect()
    project.gone()
    assert os.path.exists(os.path.join(project.run("one"), "saved"))


@check
def killing_the_server_saves_and_stops(project):
    server = project.server()
    server.call("mc_run", action="start", name="one")
    server.call("mc_wait", **{"for": "ready"})
    server.kill()
    project.gone()
    assert os.path.exists(os.path.join(project.run("one"), "saved"))


@check
def killing_the_worker_ends_the_launch(project):
    server = project.server()
    server.call("mc_run", action="start", name="one")
    server.call("mc_wait", **{"for": "ready"})
    worker = [pid for pid, (_, command) in project.processes().items() if "launch-worker" in command]
    assert len(worker) == 1
    kill(worker[0])
    project.gone()
    until(lambda: server.call("mc_run", action="status")["state"] == "failed", "the server notices")


@check
def a_game_started_elsewhere_is_left_alone(project):
    server = project.server()
    os.makedirs(project.env["MCDEV_DIR"], mode=0o700)
    os.mkdir(os.path.join(project.env["MCDEV_DIR"], "runs"), 0o700)
    game = subprocess.Popen([sys.executable, os.path.join(HERE, "fake_game.py"), project.run("theirs"), "game"], env={**os.environ, "MCDEV_DIR": project.env["MCDEV_DIR"]})
    try:
        until(lambda: os.path.exists(os.path.join(project.run("theirs"), "sock")), "the game listens")
        server.refused("already_running", "mc_run", action="start", name="theirs")
        # A refused start does not change which run is used.
        server.refused("not_running", "mc_state")
        status = server.call("mc_run", action="select", name="theirs")
        assert (status["owner"], status["state"]) == ("external", "ready"), status
        assert server.call("mc_state")["pid"] == game.pid
        assert server.call("mc_wait", **{"for": "ready"})["ready"]
        server.refused("not_owner", "mc_run", action="stop")
        server.disconnect()
        time.sleep(1)
        assert game.poll() is None and not os.path.exists(os.path.join(project.run("theirs"), "saved"))
    finally:
        game.kill()
        game.wait()


@check
def a_game_that_does_not_stop_is_killed(project):
    project.mode("hung")
    server = project.server()
    server.call("mc_run", action="start")
    server.call("mc_wait", **{"for": "ready"})
    server.refused("timeout", "mc_run", action="stop", timeout_ms=300)
    server.refused("stopping", "mc_run", action="start")
    ended = server.call("mc_run", action="stop")
    assert ended["state"] == "stopped" and ended["forced"] and ended["stop_error"]["code"] == "connection_lost", ended
    assert not project.processes()


@check
def stopping_from_the_game_ends_the_launch(project):
    server = project.server()
    server.call("mc_run", action="start")
    server.call("mc_wait", **{"for": "ready"})
    assert server.call("mc_world", action="stop")["exited"]
    until(lambda: server.call("mc_run", action="status")["state"] == "exited", "the launch ends")
    project.gone()


@check
def the_command_line_starts_and_stops(project):
    assert "mcdev start" in project.cli("state", code=1)["message"]
    began = project.cli("start")
    assert began["started"] and began["state"] == "building", began
    assert project.cli("wait", "ready")["ready"]
    game = project.cli("state")["pid"]
    again = project.cli("start", "--size", "1280x720")
    assert not again["started"] and again["state"] == "ready" and "ignored" in again["warning"], again
    # An MCP server can use it but not end it.
    server = project.server()
    assert server.call("mc_run", action="status")["owner"] == "external"
    server.refused("not_owner", "mc_run", action="stop")
    server.disconnect()
    assert alive(game)
    assert project.cli("stop")["exited"]
    assert not alive(game) and not project.processes()
    # The next start finds nothing in its way.
    assert project.cli("start", "--wait", "--size", "1280x720", "--seed", "7", "--fresh")["ready"]["ready"]
    project.cli("stop")
    first, second = project.launches()
    assert first["env"] == {"MCDEV_RUN": "default", "MCDEV_HEADLESS": "1"} and first["args"][-1] == "runClient", first
    assert second["env"] == {"MCDEV_RUN": "default", "MCDEV_HEADLESS": "1", "MCDEV_SIZE": "1280x720", "MCDEV_TERRAIN": "normal 7", "MCDEV_FRESH": "1"}, second


@check
def the_command_line_tells_a_failed_build_at_once(project):
    project.mode("fail")
    project.cli("start")
    begun = time.monotonic()
    error = project.cli("wait", "ready", code=1)
    assert error["code"] == "startup_failed" and "BUILD FAILED" in error["detail"]["output"], error
    # Also if it failed before anyone waited.
    assert project.cli("wait", "ready", code=1)["code"] == "startup_failed"
    assert project.cli("start", "--wait", code=1)["code"] == "startup_failed"
    assert time.monotonic() - begun < (15 if WINDOWS else 10)
    project.mode("game")
    assert project.cli("start", "--wait", "--server")["ready"]["ready"]
    assert project.launches()[-1]["args"][-1] == "runServer"
    project.cli("stop")


@check
def a_launch_ends_while_it_builds(project):
    project.mode("slow")
    project.cli("start")
    until(project.launches, "Gradle starts")
    assert "still being built" in project.cli("state", code=1)["message"]
    assert project.cli("wait", "ready", "--timeout", "300ms", code=1)["detail"]["state"] == "building"
    assert "stopped" in project.cli("stop")
    assert not project.processes()
    assert project.cli("stop", code=1)["code"] == "not_running"
    # Neither of these stops is for the next launch.
    before = len(project.launches())
    project.cli("start")
    until(lambda: len(project.launches()) > before, "Gradle starts again")
    time.sleep(1)
    assert project.cli("wait", "ready", "--timeout", "300ms", code=1)["detail"]["state"] == "building"
    assert "stopped" in project.cli("stop")
    assert not project.processes()


@check
def gradle_run_by_hand_is_waited_for(project):
    # A failed launch from before would otherwise be the answer.
    project.mode("fail")
    assert project.cli("start", "--wait", code=1)["code"] == "startup_failed"
    # From another directory, so that only the lock tells whose Gradle it is.
    command = [sys.executable, os.path.join(project.root, "gradlew"), "runClient"]
    by_hand = lambda: subprocess.Popen(command, cwd=project.env["MCDEV_HOME"], env={**os.environ, **project.env}, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    project.mode("slow")
    gradle, lock = by_hand(), os.path.join(project.run("default"), "build.lock")
    try:
        until(lambda: "still being built" in project.cli("state", code=1)["message"], "Gradle marks the run")
        assert project.cli("wait", "ready", "--timeout", "8s", code=1)["code"] == "timeout"
    finally:
        gradle.kill()
        gradle.wait()
    # The file is still there, but nobody holds it.
    assert os.path.exists(lock) and "mcdev start" in project.cli("state", code=1)["message"]
    assert project.cli("wait", "ready", code=1)["code"] == "startup_failed"
    project.mode("late")
    gradle = by_hand()
    try:
        assert project.cli("wait", "ready")["ready"]
        project.cli("stop")
        assert gradle.wait(10) == 0
    finally:
        gradle.kill()
        gradle.wait()


@check
def waiting_for_nothing_ends(project):
    begun = time.monotonic()
    assert project.cli("wait", "ready", code=1)["code"] == "not_running"
    assert 25 < time.monotonic() - begun < 45


@check
def a_crash_is_called_one(project):
    project.cli("start", "--wait")
    error = project.cli("use", code=1)
    assert error["code"] == "crashed" and "NullPointerException: because it is null" in error["message"], error
    assert "fresh start" in error["message"] and error["detail"]["last_java_reload"] == {"replaced": "a.B, a.C", "seconds_before": 2}, error
    project.gone()
    # Later commands say it too, until something else is started.
    assert project.cli("state", code=1)["code"] == "crashed"
    project.mode("slow")
    project.cli("start")
    assert project.cli("state", code=1)["code"] == "not_running"
    project.cli("stop")


@check
def a_crash_is_told_while_the_world_still_saves(project):
    project.cli("start", "--wait")
    error = project.cli("save", code=1)
    assert error["code"] == "crashed" and "because it is null" in error["message"], error
    # The report is there, but it says nothing about a world that is not ours.
    assert project.cli("seed", "1", code=1) == {"code": "not_test_world", "message": "from the game"}
    project.cli("stop")
    project.gone()
    # Nor does one from an earlier game about the next.
    time.sleep(0.1)
    project.cli("start", "--wait")
    assert project.cli("seed", "0", code=1)["code"] == "world_closed"
    project.cli("stop")


@check
def a_batch_is_one_call(project):
    server = project.server()
    server.call("mc_run", action="start")
    server.call("mc_wait", **{"for": "ready"})
    done = server.call("mc_batch", commands=["state", "let game = pid", "expect pid == {game}", "wait ready"])
    assert [next(k for k in s if k != "step") for s in done["steps"]] == ["result", "ok", "ok", "result"], done
    failed = server.refused("batch_failed", "mc_batch", commands=["state", "expect pid == 0", "state"])
    assert failed.detail["steps"][-1]["error"]["code"] == "expectation_failed" and failed.detail["not_run"] == 1, failed
    server.call("mc_run", action="stop")


@check
def a_failed_recording_is_told_once(project):
    server = project.server()
    server.call("mc_run", action="start")
    server.call("mc_wait", **{"for": "ready"})
    with open(os.path.join(project.run("default"), "recording.json"), "w") as note:
        json.dump({"state": "failed", "pid": 1, "error": {"code": "connection_lost", "message": "gone"}}, note)
    server.refused("connection_lost", "mc_record", action="stop")
    server.refused("not_recording", "mc_record", action="stop")
    server.call("mc_run", action="stop")


def perform(body):
    base = tempfile.mkdtemp(prefix="mcdev-lc-", dir=os.path.expanduser("~/.cache"))
    project = Project(base, "game")
    try:
        body(project)
        return None
    except Exception:
        return traceback.format_exc()
    finally:
        for pid in project.processes():
            kill(pid)
        # Windows keeps a directory while a process is in it.
        for server in project.servers:
            server.process.kill()
            server.process.wait()
        shutil.rmtree(base, ignore_errors=True)


wanted = [c for c in CHECKS if len(sys.argv) < 2 or any(n in c.__name__ for n in sys.argv[1:])]
with ThreadPoolExecutor(len(wanted)) as pool:
    results = list(pool.map(perform, wanted))
for body, error in zip(wanted, results):
    print("ok    " if error is None else "FAILED", body.__name__)
    if error:
        print(error)
sys.exit(any(results))
