#!/usr/bin/env bash
# Downloads the official Gradle binary distribution for the Java image and checks it against the
# SHA-256 that Gradle publishes beside it. Java 25 needs Gradle 9.1.0 or later.
# Usage: GRADLE_VERSION=9.x.y java/prepare-gradle.sh   (run on the build host before build-images.sh)
set -euo pipefail
cd "$(dirname "$0")"
: "${GRADLE_VERSION:?set GRADLE_VERSION to the Gradle release to install (9.1.0 or later)}"
case "$GRADLE_VERSION" in
  [0-8].*|9.0.*) echo "Gradle $GRADLE_VERSION cannot run on Java 25; use 9.1.0 or later" >&2; exit 1;;
esac
base="${GRADLE_DIST_BASE:-https://services.gradle.org/distributions}"
name="gradle-$GRADLE_VERSION-bin.zip"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
curl -fsSL -o "$tmp/$name" "$base/$name"
curl -fsSL -o "$tmp/$name.sha256" "$base/$name.sha256"
expected="$(tr -d '[:space:]' < "$tmp/$name.sha256")"
actual="$(sha256sum "$tmp/$name" | awk '{print $1}')"
[ -n "$expected" ] && [ "$expected" = "$actual" ] || { echo "Gradle checksum mismatch" >&2; exit 1; }
rm -f gradle/gradle-*-bin.zip
cp "$tmp/$name" "gradle/$name"
echo "$actual  $name" > gradle/SHA256SUMS
echo "Gradle $GRADLE_VERSION ($actual)"
