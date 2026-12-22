#!/bin/sh
set -e
JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk-17.0.21.1+2}"
mkdir -p out/classes
find src/main/java -name '*.java' > out/sources.txt
"$JAVA_HOME/bin/javac" -encoding UTF-8 -d out/classes @out/sources.txt
printf 'Main-Class: dev.cinnagraph.Main\n' > out/manifest.mf
"$JAVA_HOME/bin/jar" cfm cinnagraph.jar out/manifest.mf -C out/classes . >/dev/null
echo "built cinnagraph.jar"
