#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")"
: "${SPIGOT_API:?Set SPIGOT_API to the absolute path of the Spigot 1.20 API JAR}"
out="$(mktemp -d)"
for version in 1.0 2.0; do
    dir="$out/$version"
    mkdir "$dir"
    sed "s/VERSION_HERE/$version/g" JarProbe.java > "$dir/JarProbe.java"
    sed "s/VERSION_HERE/$version/g" plugin.yml > "$dir/plugin.yml"
    javac --release 17 -cp "$SPIGOT_API" -d "$dir" "$dir/JarProbe.java"
    jar --create --file "$out/JarProbe-$version.jar" -C "$dir" smoke -C "$dir" plugin.yml
done
echo "Built test plugins in $out"
