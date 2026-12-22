#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
revision=8511c3bfaba240d3e57a805c085351c6ffac1871
mkdir -p build
out=$(mktemp -d "$PWD/build/kinetica-XXXXXX")
git init -q "$out"
git -C "$out" fetch --no-tags --depth=1 https://github.com/Heapy/kinetica.git "$revision"
git -C "$out" checkout -q --detach "$revision"
git -C "$out" apply "$PWD/patches/kinetica.patch"
cp kotlin "$out/kotlin"
cd "$out"
# Limit Kotlin 2.5 migration to the modules Kuatu uses.
cat > project.yaml <<'YAML'
modules:
  - ./kinetica-appkit
  - ./kinetica-application
  - ./kinetica-compiler
  - ./kinetica-render-core
  - ./kinetica-runtime
  - ./plugins/kinetica-compiler-local

plugins:
  - //plugins/kinetica-compiler-local
YAML
./kotlin publish mavenLocal -m kinetica-compiler
./kotlin publish mavenLocal -m kinetica-appkit --transitive
