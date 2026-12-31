#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export AGENTORCH_AUTH_DIR="$PWD/examples/demo"
./agentorch inventory >/dev/null
jdk="$PWD/.runtime/jdk21"
if [[ ! -x "$jdk/bin/java" ]]; then jdk="${JAVA_HOME:?Set JAVA_HOME to JDK 21}"; fi
"$jdk/bin/javac" --release 21 -cp 'java/build:java/lib/*' -d java/build java/test/agentorch/*.java
"$jdk/bin/java" -ea -Dagentorch.auth="$AGENTORCH_AUTH_DIR" -Dagentorch.project="$PWD" -cp 'java/build:java/lib/*' agentorch.SshAccessTest
test_dir=$(mktemp -d)
trap 'rm -rf "$test_dir"' EXIT
export WORD_FIXTURE_DIR="$test_dir"
cat > "$test_dir/ssh" <<'MOCK'
#!/usr/bin/env bash
set -eu
command=${!#}
script=$(printf '%s' "${command##* }" | base64 -d | iconv -f UTF-16LE -t UTF-8)
case "$script" in
  *ReadBlock*)
    if [[ "$script" == *request.json* ]]; then base64 -d > "$WORD_FIXTURE_DIR/upload.log"; else cat >/dev/null; fi
    ;;
  *ReadAllBytes*result.json*) printf '{"length":5}' | base64 -w0 ;;
  *ReadAllBytes*review.pdf*) printf '%%PDF-1.4\n%%fixture' | base64 -w0 ;;
  *RegisterTaskDefinition*) [[ "$script" == *'Principal.LogonType=3'* ]] ;;
  *New-Item*|*Remove-Item*) ;;
  *) exit 2 ;;
esac
MOCK
chmod +x "$test_dir/ssh"
PATH="$test_dir:$PATH" "$jdk/bin/java" -ea -cp 'java/build:java/lib/*' agentorch.WordNativeTest "$test_dir"
