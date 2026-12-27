#!/usr/bin/env python3
"""Checks with a real Gradle that build.lock says when Gradle works on a run. Starts no game.

Needs MCDEV_HOME, a toolkit built with build.sh, and the Java that tests/fixture needs as JAVA_HOME. Names select checks.
Runs go to a new directory under ~/.cache, and Gradle's daemon is one of our own that ends with the checks.
"""
import glob, os, shutil, subprocess, sys, tempfile, time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "lifecycle"))
from processes import WINDOWS, held

FIXTURE = os.path.join(HERE, "fixture")
HOME = os.path.abspath(os.environ["MCDEV_HOME"])
BASE = tempfile.mkdtemp(prefix="mcdev-bl-", dir=os.path.expanduser("~/.cache"))
GRADLE = [os.path.join(FIXTURE, "gradlew.bat" if WINDOWS else "gradlew"), f"-Dorg.gradle.daemon.registry.base={BASE}/daemons", "--console=plain"]
CACHED, UNCACHED = "--configuration-cache", "--no-configuration-cache"
# Whatever happens between Gradle's configuration and our first task takes as long as in a large project.
BEGUN, WAITED = (os.path.join(BASE, name).replace("\\", "/") for name in ("begun", "waited"))
SLOW = f"""
rootProject {{ tasks.configureEach {{ if (it.name == 'mcdevAnnounce') it.doFirst {{ new File('{BEGUN}').text = ''; Thread.sleep(2000); new File('{WAITED}').text = '' }} }} }}
"""
# Goes on after it, for longer than the lock waits for a service that never comes.
LONG = f"""
rootProject {{ tasks.configureEach {{ if (it.name == 'mcdevAnnounce') it.doFirst {{ new File('{BEGUN}').text = '' }} }} }}
gradle.taskGraph.whenReady {{ it.allTasks.find {{ it.name == 'mcdevAnnounce' }}.doLast {{ Thread.sleep(12000); new File('{WAITED}').text = '' }} }}
"""
# Gradle can load the classes of dev.gradle once more during a build. Here the lock is taken by classes that are not
# those of any service.
AGAIN = """
class Again {
    static void join(String script, String run) {
        def text = new File(script).text
        def source = text.substring(text.indexOf('class LockKeeper'), text.indexOf('abstract class Working'))
        source = 'import java.nio.channels.FileChannel; import java.nio.file.*\\n' + source.substring(0, source.lastIndexOf('/**'))
        def keeper = new GroovyClassLoader(Again.classLoader).parseClass(source).join(run)
        keeper.expectTasks(true)
        keeper.leave()
    }
    static void look() {
        def keepers = Thread.allStackTraces.keySet().findAll { it.name.startsWith('mcdev build.lock ') }
        println "keepers: ${keepers.collect { it.class.classLoader.class.simpleName }}"
    }
}
gradle.beforeSettings { Again.join('SCRIPT', 'RUN') }
rootProject { tasks.configureEach { if (it.name == 'mcdevAnnounce') it.doFirst { Again.look() } } }
"""
CHECKS = []


def check(body):
    CHECKS.append(body)
    return body


def gradle(run, extra, *args):
    """Runs our first task. Returns the exit code, the output, how often the lock was taken, whether the first task
    began with it, and how long it was held after Gradle had left."""
    script = os.path.join(BASE, f"{run}.gradle")
    with open(script, "w") as f:
        f.write(extra)
    env = {k: v for k, v in os.environ.items() if k not in ("DISPLAY", "WAYLAND_DISPLAY")}
    env |= {"MCDEV_DIR": os.path.join(BASE, "m"), "MCDEV_RUN": run, "MCDEV_HEADLESS": "1"}
    lock = lambda: any(held(path) for path in glob.glob(os.path.join(BASE, "m", "runs", f"{run}-*", "build.lock")))
    with open(os.path.join(BASE, "log"), "w+", encoding="utf-8", errors="replace") as log:
        process = subprocess.Popen([*GRADLE, "-I", os.path.join(HOME, "dev.gradle"), "-I", script, *args, "mcdevAnnounce"], cwd=FIXTURE, env=env, stdout=log, stderr=log)
        taken, last, during = 0, False, []
        for mark in (BEGUN, WAITED):
            if os.path.exists(mark):
                os.remove(mark)
        end = time.monotonic() + 600
        while process.poll() is None:
            assert time.monotonic() < end, "Gradle takes too long"
            begun, now = os.path.exists(BEGUN), lock()
            taken += now and not last
            last = now
            if begun and not os.path.exists(WAITED):
                during.append(now)
            time.sleep(0.05)
        left = time.monotonic()
        while lock():
            assert time.monotonic() < left + 60, "the lock stays after Gradle"
            time.sleep(0.05)
        with open(log.name, encoding="utf-8", errors="replace") as text:
            return process.returncode, text.read(), taken, during, time.monotonic() - left


def held_throughout(run, *args, script=SLOW):
    code, text, taken, during, after = gradle(run, script, *args)
    assert code == 0, text[-3000:]
    assert len(during) > 20 and all(during), f"free in {during.count(False)} of {len(during)} looks before the first task"
    assert taken == 1, f"taken {taken} times"
    assert after < 1, f"held for {after:.1f} s after Gradle"
    return text


@check
def without_the_configuration_cache():
    held_throughout("plain", UNCACHED)


@check
def while_the_configuration_cache_is_written_and_read():
    assert "Configuration cache entry stored" in held_throughout("cached", CACHED)
    # Gradle writes it again now that the run has its directory.
    held_throughout("cached", CACHED)
    # From then on nothing of ours runs before the first task, so that is what takes the lock. With no game after it
    # that is too short to be seen, but the file is written each time.
    code, text, _, _, after = gradle("cached", SLOW, CACHED)
    assert code == 0 and "Configuration cache entry reused" in text, text[-3000:]
    [lock] = glob.glob(os.path.join(BASE, "m", "runs", "cached-*", "build.lock"))
    assert os.path.getmtime(lock) >= os.path.getmtime(WAITED), "the first task did not take the lock"
    assert after < 1, f"held for {after:.1f} s after Gradle"


@check
def classes_that_are_loaded_twice_share_it():
    held_throughout("twice", UNCACHED)
    [run] = glob.glob(os.path.join(BASE, "m", "runs", "twice-*"))
    again = AGAIN.replace("SCRIPT", os.path.join(HOME, "dev.gradle").replace("\\", "/")).replace("RUN", run.replace("\\", "\\\\"))
    for cache in (UNCACHED, CACHED):
        text = held_throughout("twice", cache, script=again + LONG)
        assert "keepers: [InnerLoader]" in text, text[-3000:]


@check
def a_build_that_fails_early_frees_it():
    code, text, taken, _, after = gradle("broken", "projectsEvaluated { throw new GradleException('on purpose') }", UNCACHED)
    assert code != 0 and "on purpose" in text and taken == 1, (code, taken, text[-3000:])
    assert after < 1, f"held for {after:.1f} s after Gradle"


@check
def a_build_that_cannot_be_cached_frees_it():
    # Its first task was about to begin, so the lock is only given up after a while.
    code, text, taken, _, after = gradle("uncacheable", "rootProject { tasks.configureEach { if (it.name == 'mcdevAnnounce') { def task = it; it.doFirst { task.project } } } }", CACHED)
    assert code != 0 and "problem was found storing the configuration cache" in text and taken, (code, taken, text[-3000:])
    assert after < 15, f"held for {after:.1f} s after Gradle"
    # The same daemon starts over at once.
    held_throughout("uncacheable", CACHED)


def main():
    failed = 0
    try:
        for body in CHECKS:
            if sys.argv[1:] and not any(name in body.__name__ for name in sys.argv[1:]):
                continue
            try:
                body()
                print(f"ok    {body.__name__}", flush=True)
            except AssertionError as e:
                failed += 1
                print(f"FAIL  {body.__name__}: {e}", flush=True)
    finally:
        subprocess.run([*GRADLE, "--stop"], cwd=FIXTURE, capture_output=True)
        # The daemon writes there once more when it leaves, a moment after that.
        quiet, end = 0, time.monotonic() + 20
        while quiet < 4 and time.monotonic() < end:
            quiet = 0 if os.path.exists(BASE) else quiet + 1
            shutil.rmtree(BASE, ignore_errors=True)
            time.sleep(0.5)
    sys.exit(1 if failed else 0)


main()
