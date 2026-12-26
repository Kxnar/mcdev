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
rm -f dist/mcdev-bridge*.jar
for libs in bridge/versions/*/build/libs; do
	version=$(basename "${libs%/build/libs}")
	newest=$(ls -t "$libs"/mcdev-bridge-"$version"-*.jar | head -n 1)
	install -m 644 "$newest" "dist/mcdev-bridge-$version.jar"
done
install -m 644 dev.gradle dist/dev.gradle
install -m 755 get-jbr.sh dist/get-jbr.sh
install -m 644 GUIDE.md dist/GUIDE.md
echo "Built $PWD/dist"
echo "export MCDEV_HOME=$PWD/dist PATH=$PWD/dist/bin:\$PATH"
