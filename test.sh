#!/bin/sh
set -e
JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk-17.0.21.1+2}"
bash ./build.sh
mkdir -p out/test-classes
find src/test/java -name '*.java' > out/test-sources.txt
"$JAVA_HOME/bin/javac" -encoding UTF-8 -cp out/classes -d out/test-classes @out/test-sources.txt
"$JAVA_HOME/bin/java" -cp out/classes:out/test-classes dev.cinnagraph.Tests
