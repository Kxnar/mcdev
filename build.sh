#!/bin/sh
# Builds the toolkit into dist/. Needs Rust, and Java 25 as JAVA_HOME or on PATH.
set -eu
cd "$(dirname "$0")"
(cd bridge && ./gradlew --quiet build)
target="${CARGO_TARGET_DIR:-$PWD/cli/target}"
CARGO_TARGET_DIR="$target" cargo build --quiet --release --manifest-path cli/Cargo.toml
mkdir -p dist/bin
# Replace instead of overwriting: a running MCP host may still have the old file open.
install -m 755 "$target/release/mcdev" dist/bin/mcdev
install -m 644 bridge/build/libs/mcdev-bridge-*.jar dist/mcdev-bridge.jar
install -m 644 dev.gradle dist/dev.gradle
echo "Built $PWD/dist"
echo "export MCDEV_HOME=$PWD/dist PATH=$PWD/dist/bin:\$PATH"
