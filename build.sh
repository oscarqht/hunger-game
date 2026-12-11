#!/bin/sh
# Build with a JDK 25 and libraries from an initialized Paper server.
set -eu
libs=${1:?Usage: sh build.sh /path/to/paper/libraries /path/to/floodgate-spigot.jar}
floodgate=${2:-"$libs/../plugins/floodgate-spigot.jar"}
[ -d "$libs" ] || { echo 'Paper libraries directory not found.' >&2; exit 1; }
[ -f "$floodgate" ] || { echo 'Provide the Floodgate 2.2.x plugin JAR as the second argument.' >&2; exit 1; }
root=$(cd "$(dirname "$0")" && pwd)
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
cp=$(find "$libs" -name '*.jar' | LC_ALL=C sort -r | paste -sd : -)
mkdir "$tmp/classes" "$tmp/tests"
"${JAVAC:-javac}" --release 21 -proc:none -cp "$cp:$floodgate" -d "$tmp/classes" "$root"/src/main/java/mcai/extensions/*.java
"${JAVAC:-javac}" --release 21 -proc:none -cp "$tmp/classes:$cp:$floodgate" -d "$tmp/tests" "$root"/src/test/java/mcai/extensions/*.java
"${JAVA:-java}" -ea -cp "$tmp/classes:$tmp/tests:$cp:$floodgate" mcai.extensions.BedrockFormsTest
"${JAVA:-java}" -ea -cp "$tmp/classes:$tmp/tests:$cp:$floodgate" mcai.extensions.FireRingTest
mkdir -p "$root/build"
"${JAR:-jar}" --create --date=2026-01-01T00:00:00Z --file "$root/build/HungerGame.jar" -C "$tmp/classes" . -C "$root/src/main/resources" plugin.yml
printf '%s\n' 'Tests passed. Built build/HungerGame.jar'
