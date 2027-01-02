#!/usr/bin/env bash
# checks the app code that needs no headset. Needs one ./build.sh first (BuildInfo.java, apksig.jar)
set -euo pipefail
cd "$(dirname "$0")/.."
JAR=${ANDROID_HOME:-$HOME/Android/Sdk}/platforms/android-34/android.jar
JSON=dl/json.jar      # android.jar only has empty org.json classes
[ -f $JSON ] || curl -fsSL https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar -o $JSON
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
mkdir "$T/root"
sed "s#\"/sdcard/vrfrida\"#\"$T/root\"#" src/dev/vrfrida/Paths.java > "$T/Paths.java"
javac -source 11 -target 11 -Xlint:-options -nowarn -encoding UTF-8 -cp "$JAR:build/apksig.jar" -d "$T/out" \
    $(find src build/gen -name '*.java' ! -name Paths.java) "$T/Paths.java" test/*.java 2>&1 | grep -v '^Note:' || true
java -cp "$T/out:$JSON:$JAR" dev.vrfrida.SelfTest
