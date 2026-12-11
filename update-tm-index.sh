#!/bin/bash
# Updates data/betterworkspace/tm-aoi-index.csv, the bundled index "Find HOT TM projects" uses:
# adds HOT TM projects published since the last update and drops ones that are no longer public.
# Run it before each release, then build.sh. Only new projects are fetched, so it's usually quick.
# Needs a JDK 17+ (the same one build.sh uses) and lib/josm-tested.jar (for its JSON library).
set -e

if [ ! -f lib/josm-tested.jar ]; then
    echo "lib/josm-tested.jar not found. Download it from https://josm.openstreetmap.de/josm-tested.jar"
    exit 1
fi

# Use the java next to javac: a plain "java" on PATH can be an old Java 8 that can't run this.
JAVA=java
if command -v javac >/dev/null 2>&1; then
    JAVA="$(dirname "$(command -v javac)")/java"
fi
"$JAVA" -cp lib/josm-tested.jar tools/UpdateTmAoiIndex.java data/betterworkspace/tm-aoi-index.csv "$@"
