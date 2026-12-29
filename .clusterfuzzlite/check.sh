#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

# Send only the test and its source directories to the Docker build.
tar -cf - .clusterfuzzlite/ app/src/main/java/io/github/rufid/{core,format,partition}/ \
  app/src/test/java/io/github/rufid/partition/PartitionLayoutFuzzer.java |
  docker build --file .clusterfuzzlite/Dockerfile --tag rufid-layout-check -
docker run --rm --network=none rufid-layout-check \
  bash -ec 'compile && "$OUT/PartitionLayoutFuzzer" -runs=10000 -seed=20261229'
