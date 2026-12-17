#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}"
API="${SERVER_API:-/opt/minecraft/libraries/org/purpurmc/purpur/purpur-api/1.21.8-R0.1-SNAPSHOT/purpur-api-1.21.8-R0.1-SNAPSHOT.jar}"
TOWNY="${TOWNY_JAR:-$ROOT/../townbank/libs/Towny-0.103.2.0.jar}"
OUT="${BUILD_DIR:-$ROOT/build}"
DIST="${DIST_DIR:-$ROOT/dist}"
exec 9>/tmp/minecraft-build.lock
flock 9
CP="$API:$TOWNY"
for pattern in 'guava-*-jre.jar' 'adventure-api-*.jar' 'adventure-key-*.jar' 'bungeecord-chat-*.jar' 'annotations-*.jar'; do
  dep="$(find /opt/minecraft/libraries -name "$pattern" -print | sort -V | tail -1)"
  if [ -n "$dep" ]; then CP="$CP:$dep"; fi
done
mkdir -p "$OUT/classes" "$OUT/tests" "$DIST"
find "$ROOT/domtownnavigation/src/main/java" -name '*.java' > "$OUT/sources.txt"
"$JAVA_HOME/bin/javac" --release 21 -encoding UTF-8 -cp "$CP" -d "$OUT/classes" @"$OUT/sources.txt"
"$JAVA_HOME/bin/javac" --release 21 -encoding UTF-8 -cp "$OUT/classes" -d "$OUT/tests" "$ROOT/tests/net/domcraft/townnavigation/TravelRulesTest.java"
"$JAVA_HOME/bin/java" -cp "$OUT/classes:$OUT/tests" net.domcraft.townnavigation.TravelRulesTest
cp -a "$ROOT/domtownnavigation/src/main/resources/." "$OUT/classes/"
"$JAVA_HOME/bin/jar" --create --file "$DIST/DomTownNavigation-1.0.0.jar" -C "$OUT/classes" .
sha256sum "$DIST/DomTownNavigation-1.0.0.jar"
