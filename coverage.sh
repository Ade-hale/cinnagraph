#!/bin/sh
# JaCoCo coverage over the zero-dependency test suite.
# Jars are cached in ~/.m2; downloaded from Maven Central once if missing.
set -e
JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk-17.0.21.1+2}"
M2="$HOME/.m2/repository/org/jacoco"
VER=0.8.12
AGENT="$M2/org.jacoco.agent/$VER/org.jacoco.agent-$VER-runtime.jar"
CLI="$M2/org.jacoco.cli/$VER/org.jacoco.cli-$VER-nodeps.jar"
for pair in "org.jacoco.agent org.jacoco.agent-$VER-runtime.jar $AGENT" \
            "org.jacoco.cli org.jacoco.cli-$VER-nodeps.jar $CLI"; do
  set -- $pair
  if [ ! -f "$3" ]; then
    mkdir -p "$(dirname "$3")"
    echo "downloading $2 from Maven Central"
    curl -fsSL -o "$3" "https://repo1.maven.org/maven2/org/jacoco/$1/$VER/$2"
  fi
done
bash ./build.sh
mkdir -p out/test-classes out/coverage
find src/test/java -name '*.java' > out/test-sources.txt
"$JAVA_HOME/bin/javac" -encoding UTF-8 -cp out/classes -d out/test-classes @out/test-sources.txt
"$JAVA_HOME/bin/java" -javaagent:"$AGENT"=destfile=out/coverage/jacoco.exec \
  -cp out/classes:out/test-classes dev.cinnagraph.Tests > out/coverage/tests.log
tail -1 out/coverage/tests.log
"$JAVA_HOME/bin/java" -jar "$CLI" report out/coverage/jacoco.exec \
  --classfiles out/classes --sourcefiles src/main/java \
  --html out/coverage/html --csv out/coverage/coverage.csv --name cinnagraph
python3 - <<'PY'
import csv
rows = list(csv.DictReader(open("out/coverage/coverage.csv")))
def pct(missed, covered):
    total = missed + covered
    return f"{100.0 * covered / total:.1f}%" if total else "n/a"
for r in sorted(rows, key=lambda r: r["CLASS"]):
    print(f"{r['CLASS']:28s} line {pct(int(r['LINE_MISSED']), int(r['LINE_COVERED'])):>6s}"
          f"  branch {pct(int(r['BRANCH_MISSED']), int(r['BRANCH_COVERED'])):>6s}")
for label, m, c in [("LINE", "LINE_MISSED", "LINE_COVERED"),
                    ("BRANCH", "BRANCH_MISSED", "BRANCH_COVERED"),
                    ("METHOD", "METHOD_MISSED", "METHOD_COVERED")]:
    missed = sum(int(r[m]) for r in rows); covered = sum(int(r[c]) for r in rows)
    print(f"TOTAL {label}: {pct(missed, covered)} ({covered}/{missed + covered})")
PY
echo "html report: out/coverage/html/index.html"
