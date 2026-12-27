#!/bin/sh
# Fetches JetBrains' Java into the toolkit, for: get-jbr.sh [21|25]
# With it, 'mcdev reload java' can also add methods, fields and mixins to a running game. dev.gradle uses
# it by itself once it is here. On Windows, run this in Git Bash.
# About 250 MB to download and 330 MB unpacked. Delete the directory to undo this.
set -eu
major="${1:-}"
case "$major" in
	21) build=21.0.13.1; number=b1163.136 ;;
	25) build=25.0.5.1; number=b635.117 ;;
	*) echo "Usage: $0 21 if your game runs on Java 21 or older, or $0 25 if on a later one" >&2; exit 2 ;;
esac
case "$(uname -s)" in
	Linux) os=linux ;;
	Darwin) os=osx ;;
	MINGW* | MSYS* | CYGWIN*) os=windows ;;
	*) echo "Only for Linux, macOS and Windows" >&2; exit 1 ;;
esac
case "$(uname -m)" in
	x86_64 | amd64) cpu=x64 ;;
	aarch64 | arm64) cpu=aarch64 ;;
	*) echo "JetBrains has no build for $(uname -m)" >&2; exit 1 ;;
esac

home="$(cd "$(dirname "$0")" && pwd)"
target="$home/jbr-$major"
if [ -e "$target" ]; then
	echo "$target is already there"
	exit 0
fi
name="jbrsdk-$build-$os-$cpu-$number.tar.gz"
from="https://cache-redirector.jetbrains.com/intellij-jbr/$name"
work="$(mktemp -d "$home/.jbr-XXXXXX")"
trap 'rm -rf "$work"' EXIT
echo "Fetching $from"
curl -fL --proto '=https' --progress-bar -o "$work/$name" "$from"
curl -fsSL --proto '=https' -o "$work/checksum" "$from.checksum"
wanted="$(cut -d ' ' -f 1 "$work/checksum")"
if command -v sha512sum > /dev/null; then got="$(sha512sum "$work/$name")"; else got="$(shasum -a 512 "$work/$name")"; fi
if [ -z "$wanted" ] || [ "${got%% *}" != "$wanted" ]; then
	echo "The download does not match JetBrains' checksum" >&2
	exit 1
fi
mkdir "$work/jbr"
tar -xzf "$work/$name" -C "$work/jbr" --strip-components=1
# A macOS archive holds an application bundle.
if [ -d "$work/jbr/Contents/Home" ]; then mv "$work/jbr/Contents/Home" "$target"; else mv "$work/jbr" "$target"; fi
"$target/bin/java" -version 2>&1 | head -n 1
echo "Games started with dev.gradle use $target from now on"
