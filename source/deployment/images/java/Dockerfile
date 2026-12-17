# Java build/test/runtime image (java-jar runtime profile; Maven and Gradle builds). Built from the local base.
# Gradle comes from java/gradle/, filled by java/prepare-gradle.sh with a checksum-verified official
# distribution; without it the image is built with Maven only and labelled org.aisep.gradle=absent.
FROM aisep/base:noble
USER root
ARG APT_MIRROR
RUN --mount=type=secret,id=aptca,required=false if [ -n "$APT_MIRROR" ]; then cp /etc/apt/sources.list /tmp/sources.bak && sed -i "s|http://archive.ubuntu.com/ubuntu|$APT_MIRROR|" /etc/apt/sources.list && if [ -f /run/secrets/aptca ]; then cp /run/secrets/aptca /tmp/aisep-ca.crt && chmod 0644 /tmp/aisep-ca.crt && echo "Acquire::https::CaInfo \"/tmp/aisep-ca.crt\";" > /etc/apt/apt.conf.d/99aisep-ca; fi; fi \
    && apt-get update && apt-get install -y --no-install-recommends openjdk-25-jdk-headless maven unzip \
    && if [ -n "$APT_MIRROR" ]; then mv /tmp/sources.bak /etc/apt/sources.list && rm -f /etc/apt/apt.conf.d/99aisep-ca /tmp/aisep-ca.crt; fi \
    && apt-get clean && rm -rf /var/lib/apt/lists/*
COPY gradle/ /tmp/gradle/
ARG GRADLE_LABEL=absent
RUN set -e; cd /tmp/gradle; \
    if ls gradle-*-bin.zip >/dev/null 2>&1; then \
      sha256sum -c SHA256SUMS; \
      unzip -q gradle-*-bin.zip -d /opt; \
      ln -s /opt/gradle-*/bin/gradle /usr/local/bin/gradle; \
      gradle --version --no-daemon -q >/dev/null; \
    fi; \
    rm -rf /tmp/gradle
LABEL org.aisep.gradle="${GRADLE_LABEL}"
USER 10001:10001
ENV MAVEN_OPTS="-Dmaven.repo.local=/workspace/.m2" GRADLE_USER_HOME=/workspace/.gradle
