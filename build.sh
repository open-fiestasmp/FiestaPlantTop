#!/usr/bin/env bash
set -euo pipefail

if [[ -z "${FIESTA_SERVER_HOME:-}" ]]; then
  echo 'Set FIESTA_SERVER_HOME to a Paper server installation.' >&2
  exit 2
fi

server_home=$(cd "$FIESTA_SERVER_HOME" && pwd)
server_jar=${FIESTA_SERVER_JAR:-"$server_home/versions/1.21.11/paper-1.21.11.jar"}
landclaim_jar=${LANDCLAIM_PLUGIN_JAR:-}
if [[ -z "$landclaim_jar" ]]; then
  landclaim_jar=$(find "$server_home/plugins" -maxdepth 1 -type f -name 'LandClaimPlugin*.jar' -print -quit)
fi

if [[ ! -f "$server_jar" || ! -f "$landclaim_jar" || ! -d "$server_home/libraries" ]]; then
  echo 'Expected the matching Paper jar, libraries/, and LandClaimPlugin jar.' >&2
  echo 'Override FIESTA_SERVER_JAR or LANDCLAIM_PLUGIN_JAR for a different layout.' >&2
  exit 2
fi

libraries=$(find "$server_home/libraries" -type f -name '*.jar' -print | paste -sd:)
classpath="$server_jar:$landclaim_jar:$libraries"
root=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$root/build/classes" "$root/dist"
find "$root/build/classes" -type f -delete

javac --release 21 -proc:none -cp "$classpath" -d "$root/build/classes" \
  "$root"/src/main/java/org/openfiestasmp/planttop/*.java
cp "$root"/src/main/resources/plugin.yml "$root"/src/main/resources/config.yml "$root/build/classes/"
jar --create --file "$root/dist/FiestaPlantTop.jar" -C "$root/build/classes" .
sha256sum "$root/dist/FiestaPlantTop.jar"
