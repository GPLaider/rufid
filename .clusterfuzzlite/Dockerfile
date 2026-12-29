FROM gcr.io/oss-fuzz-base/base-builder-jvm@sha256:e79e745a06cee8b555cd645b1cce3657918ee9beb29b7a7dfa08bd832923b11a

# Match the Kotlin plugin in build.gradle.kts. Only the JVM compiler is needed.
ENV FUZZING_LANGUAGE=jvm
RUN curl -fsSL --retry 3 -o /tmp/kotlin.zip https://github.com/JetBrains/kotlin/releases/download/v2.4.20/kotlin-compiler-2.4.20.zip && \
    echo "59e9ca74c7904ef2c122b12114937673ccce68de820a663f0ed66ccf8799e0b7  /tmp/kotlin.zip" | sha256sum -c - && \
    unzip -q /tmp/kotlin.zip -d /opt && rm /tmp/kotlin.zip
ENV PATH="/opt/kotlinc/bin:${PATH}"

WORKDIR $SRC/rufid
COPY app/src/main/java/io/github/rufid/core/ core/
COPY app/src/main/java/io/github/rufid/format/ format/
COPY app/src/main/java/io/github/rufid/partition/ partition/
COPY app/src/test/java/io/github/rufid/partition/PartitionLayoutFuzzer.java ./
COPY .clusterfuzzlite/build.sh $SRC/build.sh
