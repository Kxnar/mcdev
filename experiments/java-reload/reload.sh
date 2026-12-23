#!/bin/sh
# An experiment, not part of the toolkit: reload.sh SOURCE.java package.ClassName
# Replaces the body of an already loaded class in the game that `mcdev state` finds here.
set -eu
java="${JAVA_HOME:+$JAVA_HOME/bin/}"
here=$(cd "$(dirname "$0")" && pwd)
run=$(mcdev state | sed -n 's/.*"run": *"\([^"]*\)".*/\1/p')
[ -n "$run" ] || { echo "no game is running here" >&2; exit 1; }
# The process that holds the run's lock is the game.
pid=$(awk -v inode=":$(stat -c %i "$run/lock")\$" '$2 == "POSIX" && $4 == "WRITE" && $6 ~ inode { print $5 }' /proc/locks)
[ -n "$pid" ] || { echo "cannot tell which process owns $run" >&2; exit 1; }
build="$here/build"
if [ ! "$build/reload.jar" -nt "$here/Reload.java" ]; then
	mkdir -p "$build/classes"
	"${java}javac" --release 25 --add-modules jdk.attach -d "$build/classes" "$here/Reload.java"
	printf 'Agent-Class: Reload\nCan-Redefine-Classes: true\n' > "$build/manifest"
	"${java}jar" cfm "$build/reload.jar" "$build/manifest" -C "$build/classes" .
fi
exec "${java}java" --add-modules jdk.attach -cp "$build/reload.jar" Reload "$pid" "$1" "$2" "$run"
