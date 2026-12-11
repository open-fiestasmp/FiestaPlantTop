#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
"$root/build.sh"
server_home=$(cd "$FIESTA_SERVER_HOME" && pwd)
server_jar=${FIESTA_SERVER_JAR:-"$server_home/versions/1.21.11/paper-1.21.11.jar"}
landclaim_jar=${LANDCLAIM_PLUGIN_JAR:-}
if [[ -z "$landclaim_jar" ]]; then
  landclaim_jar=$(find "$server_home/plugins" -maxdepth 1 -type f -name 'LandClaimPlugin*.jar' -print -quit)
fi
libraries=$(find "$server_home/libraries" -type f -name '*.jar' -print | paste -sd:)
classpath="$root/build/classes:$server_jar:$landclaim_jar:$libraries"
mkdir -p "$root/build/test-classes"
find "$root/build/test-classes" -type f -delete
javac --release 21 -proc:none -cp "$classpath" -d "$root/build/test-classes" \
  "$root"/src/test/java/org/openfiestasmp/planttop/*.java
java -ea -cp "$root/build/test-classes:$classpath" \
  org.openfiestasmp.planttop.PlantTopCoreTest
