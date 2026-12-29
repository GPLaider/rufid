#!/usr/bin/env bash
set -euo pipefail

# Build the same planner and test as Gradle, without Android or the USB runtime.
cd "$SRC/rufid"
kotlinc -jvm-target 11 -include-runtime -d "$OUT/planner.jar" \
  core/{CancellationToken,Progress,SeekableBlockDevice}.kt \
  format/{ExFatVolume,Fat16Volume,Fat32Volume,RecoveryVolumeLabel}.kt \
  partition/{MultiPartitionWriter,PartitionModels,UefiGptCodec}.kt
javac --release 11 -cp "$OUT/planner.jar:$JAZZER_API_PATH" -d "$OUT" PartitionLayoutFuzzer.java

# ClusterFuzzLite moves the output directory between the builder and runner.
cat > "$OUT/PartitionLayoutFuzzer" <<'EOF'
#!/bin/sh
# LLVMFuzzerTestOneInput is the discovery marker for a JVM launcher.
set -eu
here=$(dirname "$0")
export LD_LIBRARY_PATH="${JVM_LD_LIBRARY_PATH:-${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk-amd64}/lib/server}:$here${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
exec "$here/jazzer_driver" --agent_path="$here/jazzer_agent_deploy.jar" \
  --cp="$here/planner.jar:$here" \
  --target_class=io.github.rufid.partition.PartitionLayoutFuzzer \
  '--instrumentation_includes=io.github.rufid.partition.**' \
  --jvm_args=-Xmx512m:-Djava.awt.headless=true "$@"
EOF
chmod +x "$OUT/PartitionLayoutFuzzer"
