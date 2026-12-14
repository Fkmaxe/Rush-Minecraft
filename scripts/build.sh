#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p .cache artifacts
# Paper 1.9.4 (paperclip) and its Java 8 runtime, then the patched server jar the plugin compiles
# against (Bukkit API and Minecraft internals v1_9_R2). Pinned and verified; cached afterwards.
python3 scripts/download.py
python3 scripts/patch_paper.py
if command -v mvn >/dev/null; then
  MAVEN=mvn
else
  MAVEN="$PWD/.cache/apache-maven-3.9.9/bin/mvn"
  if [ ! -x "$MAVEN" ]; then
    curl -fL https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.9.9/apache-maven-3.9.9-bin.tar.gz -o .cache/maven.tar.gz
    tar -xzf .cache/maven.tar.gz -C .cache
  fi
fi
"$MAVEN" -B -Dmaven.repo.local="$PWD/.cache/m2" package "$@"
# A running network copies these jars into each new game: replace them in one step.
for jar in paper proxy; do
  cp "plugins/$jar/target/rush-$jar-1.0.0.jar" "artifacts/.rush-$jar.jar.tmp"
  mv -f "artifacts/.rush-$jar.jar.tmp" "artifacts/rush-$jar.jar"
done
