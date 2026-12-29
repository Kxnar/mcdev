# Reading the log

```sh
mcdev logs --level warn --limit 20
mcdev logs --contains Loader.java
mcdev logs --after CURSOR
```

The first command gives the last 20 warnings and errors in order. A stack trace belongs to the message above it, so a search can find the message by a file in the trace. Over MCP the first command is `mc_state` with `{"target":"logs","level":"warn","limit":20}`.

Pass the last answer's `cursor` to `--after` to see what came next. A line the game is still writing waits for the next read. A new file starts from the beginning. A read covers at most the last 8 MiB. `unread_bytes` says how much fell outside that window and `earlier` counts matches inside it that didn't fit the answer.

## What it costs

To count the earlier matches, `logs` still scans the window. It keeps only the requested matches and the message in progress. Long lines, large limits and a separate crash report can still take memory.

Before each file, `mcdev test` needs just the cursor so a failure can show the warnings since that file began. It now looks backwards for the last newline in 4 KiB blocks. Usually that takes one read. An unfinished line can make it look back up to 8 MiB.

## Measurements

Median milliseconds per CLI invocation, before and after, on synthetic logs.

| Command | 64 KiB before | After | 8 MiB before | After |
|---|---:|---:|---:|---:|
| `logs` | 2.29 | 1.96 | 43.14 | 19.54 |
| `logs --level warn --limit 20` | 2.22 | 1.81 | 41.44 | 14.71 |
| `logs --contains loader.java --limit 5` | 2.15 | 1.89 | 45.72 | 24.75 |
| `logs --after CURSOR` | 1.84 | 1.63 | 2.11 | 1.93 |
| `test` on 12 files | 7.04 | 3.65 | 380.70 | 3.88 |

On the 8 MiB log, peak resident memory for the 20 warnings fell from 34,360 to 4,900 KiB. At 64 KiB it barely changed (4,920 to 4,892 KiB). The incremental reads already skipped the old log. Their peak went up slightly, from 4,804 to 4,916 KiB on the larger file. The release executable grew by 2,904 bytes.

Each test file reads one new warning with `logs --after` and checks its text. This isolates the cost of saving a cursor before each file. There is no game, build or network time here.

Linux, Ryzen 7 5700U, Rust 1.101.0, release builds, one logical CPU on a shared machine. One warmup each, then 12 pairs alternating which binary went first. The script checks the same JSON apart from each test's elapsed time. Timing includes startup and reading stdout. Peak memory is the median of three separate runs with zsh's `time`.

From the repository root, with Python 3 and optionally zsh for memory figures (choose an available CPU in place of 5):

```sh
(
  set -e
  work=$(mktemp -d "$HOME/.cache/mcdev-logs.XXXXXXXX")
  trap 'rm -rf "$work"' EXIT
  git archive 115b0e9 cli | tar -x -C "$work"
  cargo build --locked --release -j2 --manifest-path "$work/cli/Cargo.toml" --target-dir "$work/before"
  cargo build --locked --release -j2 --manifest-path cli/Cargo.toml --target-dir "$work/after"
  nice -n 10 taskset -c 5 python3 tests/bench_logs.py "$work/before/release/mcdev" "$work/after/release/mcdev"
)
```
