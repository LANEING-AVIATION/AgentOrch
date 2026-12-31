#!/usr/bin/env bash
set -euo pipefail

project_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$project_root"
jdk="$project_root/.runtime/jdk21"
if [[ ! -x "$jdk/bin/java" ]]; then jdk="${JAVA_HOME:-}"; fi
if [[ ! -x "$jdk/bin/java" ]]; then
  jdk="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"
fi
auth="${AGENTORCH_AUTH_DIR:-$HOME/.config/agentorch}"
if [[ -z "${AGENTORCH_AUTH_DIR:-}" && -d "$project_root/private" && -d "$HOME/TPDIR/DS/Auth/Orch" ]]; then
  auth="$HOME/TPDIR/DS/Auth/Orch"
fi
sshpass="$project_root/.runtime/sshpass"
if [[ ! -x "$sshpass" ]]; then sshpass="$(command -v sshpass || true)"; fi
if [[ ! -f "$project_root/dashboard/dist/detail.js" ]]; then
  npm --prefix "$project_root/dashboard" ci
  npm --prefix "$project_root/dashboard" run build
fi
classpath="$project_root/java/build:$project_root/java/lib/*"
if [[ ! -x "$jdk/bin/java" ]]; then
  echo 'Set JAVA_HOME to a JDK 21 installation' >&2
  exit 1
fi
mkdir -p "$project_root/java/build"
"$jdk/bin/javac" --release 21 -cp "$project_root/java/lib/*" -d "$project_root/java/build" \
  "$project_root"/java/src/agentorch/*.java
if [[ $# -gt 0 ]]; then
  exec "$jdk/bin/java" -cp "$classpath" -Dagentorch.auth="$auth" -Dagentorch.sshpass="$sshpass" agentorch.Cli "$@"
fi
exec "$jdk/bin/java" -cp "$classpath" \
  -Dagentorch.project="$project_root" \
  -Dagentorch.auth="$auth" \
  -Dagentorch.sshpass="$sshpass" \
  -Dagentorch.port="${AGENTORCH_PORT:-8765}" \
  agentorch.DashboardServer
