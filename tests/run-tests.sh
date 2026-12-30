#!/usr/bin/env bash
# JVM unit tests for the pure core (no Android, no device needed).
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p build/test-classes
javac -encoding UTF-8 -d build/test-classes \
  src/com/defha/pageinspector/CodeGen.java \
  src/com/defha/pageinspector/Events.java \
  src/com/defha/pageinspector/Sessions.java \
  src/com/defha/pageinspector/Adb.java \
  src/com/defha/pageinspector/AdbWire.java \
  src/com/defha/pageinspector/Library.java \
  tests/TestMain.java
java -cp build/test-classes TestMain
