#!/usr/bin/env python3
"""Compare two Linux mcdev binaries on the same disposable logs. See docs/logs.md."""
import hashlib, json, os, shutil, statistics, subprocess, sys, tempfile, time
from pathlib import Path

BEFORE, AFTER = map(os.path.abspath, sys.argv[1:3])
PAIRS = 12


def fixture(path, size, env):
    """Mixed levels, multiline exceptions and a line still being written."""
    tail = b"[12:00:04] [main/WARN] Asset reload complete\n[12:00:05] [main/INFO] unfinished"
    start = size - len(tail)
    with path.open("wb") as log:
        for i in range(size):
            if i % 50 == 0:
                line = "[12:00:01] [Worker/ERROR] Loading assets failed\n\tat example.Loader.read(Loader.java:42)\n"
            elif i % 10 == 0:
                line = f"[12:00:02] [Render thread/WARN] Missing texture example:tile_{i}\n"
            else:
                line = f"[12:00:03] [Server thread/INFO] Preparing region {i}, 16 chunks loaded\n"
            if log.tell() + len(line) >= start:
                break
            log.write(line.encode())
        log.write(b" " * (start - log.tell() - 1) + b"\n")
        log.flush()
        # Use the cursor an agent would have received before the last append.
        def mark(binary):
            return json.loads(subprocess.check_output([binary, "logs", "--limit", "0"], env=env))
        page = mark(BEFORE)
        assert page == mark(AFTER) and page["earlier"] and not page["entries"]
        log.write(tail)
    return page["cursor"]


def compare(env, name, args):
    def run(binary):
        start = time.perf_counter_ns()
        data = subprocess.check_output([binary, *args], env=env)
        elapsed = (time.perf_counter_ns() - start) / 1e6
        rows = [json.loads(line) for line in data.splitlines()]
        for row in rows:
            row.pop("elapsed_ms", None)
        return elapsed, rows

    # One warmup apiece. Include process launch, exclude Python's JSON checks.
    reference = run(BEFORE)[1]
    assert reference == run(AFTER)[1]
    if args[0] == "test":
        assert len(reference) == len(args) - 1 and all(row["passed"] for row in reference)
    else:
        assert reference[0]["entries"]
    samples = [[], []]
    for i in range(PAIRS):
        for j in (i % 2, 1 - i % 2):
            elapsed, rows = run((BEFORE, AFTER)[j])
            assert rows == reference
            samples[j].append(elapsed)
    print(name, "median ms:", *(round(statistics.median(s), 3) for s in samples),
          "faster pairs:", sum(b < a for a, b in zip(*samples)), "/", PAIRS)
    if shutil.which("zsh"):
        # Separate from timing. zsh time reports the child's peak RSS in KiB on Linux.
        def rss(binary):
            cmd = ["zsh", "-fc", 'TIMEFMT="%M"; time "$@"', "--", binary, *args]
            result = subprocess.run(cmd, env=env, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, check=True)
            return int(result.stderr)
        print("  median peak KiB:", *(statistics.median(rss(binary) for _ in range(3)) for binary in [BEFORE, AFTER]))


with tempfile.TemporaryDirectory(prefix="mcdev-logs-", dir=Path.home() / ".cache") as tmp:
    root = Path(tmp).resolve()
    env = dict(os.environ, MCDEV_DIR=str(root), MCDEV_PROJECT=str(root), MCDEV_RUN="dev")
    digest = hashlib.sha256(f"{root}\0dev".encode()).hexdigest()[:12]
    log = root / "runs" / f"dev-{digest}" / "client/logs/latest.log"
    log.parent.mkdir(parents=True)
    for size in [64 << 10, 8 << 20]:
        cursor = fixture(log, size, env)
        print("log bytes:", log.stat().st_size)
        files = [root / f"check-{i}.mcdev" for i in range(12)]
        for path in files:
            path.write_text(f"logs --after {cursor} --level warn\nexpect entries.0.text == Asset reload complete\n")
        compare(env, "recent", ["logs"])
        compare(env, "warnings", ["logs", "--level", "warn", "--limit", "20"])
        compare(env, "search", ["logs", "--contains", "loader.java", "--limit", "5"])
        compare(env, "incremental", ["logs", "--after", cursor])
        compare(env, "12 checks", ["test", *files])
