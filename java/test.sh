#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export AGENTORCH_AUTH_DIR="$PWD/examples/demo"
./agentorch inventory >/dev/null
jdk="$PWD/.runtime/jdk21"
if [[ ! -x "$jdk/bin/java" ]]; then jdk="${JAVA_HOME:?Set JAVA_HOME to JDK 21}"; fi
"$jdk/bin/javac" --release 21 -cp 'java/build:java/lib/*' -d java/build java/test/agentorch/*.java
"$jdk/bin/java" -ea -Dagentorch.auth="$AGENTORCH_AUTH_DIR" -Dagentorch.project="$PWD" -cp 'java/build:java/lib/*' agentorch.SshAccessTest
