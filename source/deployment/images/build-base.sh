#!/usr/bin/env bash
# Builds the AI-SEP sandbox base image from Ubuntu 24.04 (noble) with debootstrap, so no container
# registry is needed (SRS ASM: registries may be unreachable; SDD 9.2). Run as root on the
# execution host. Produces aisep/base:<suite> (default noble) with the unprivileged user "runner"
# (UID 10001). The Node image uses SUITE=resolute (Ubuntu 26.04), whose nodejs package is an LTS line.
set -euo pipefail
MIRROR="${UBUNTU_MIRROR:-http://archive.ubuntu.com/ubuntu}"
SUITE="${SUITE:-noble}"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
debootstrap --variant=minbase --include=ca-certificates,curl,bash,coreutils,tar,gzip,procps "$SUITE" "$WORK/rootfs" "$MIRROR"
cat > "$WORK/rootfs/etc/apt/sources.list" <<SOURCES
deb $MIRROR $SUITE main universe
deb $MIRROR $SUITE-updates main universe
deb $MIRROR $SUITE-security main universe
SOURCES
# debootstrap installs the release pocket only; apply every published update (security included)
# before the image is sealed (Phase 7, D-251). Rebuild the images regularly to pick up later updates.
cp /etc/resolv.conf "$WORK/rootfs/etc/resolv.conf"
chroot "$WORK/rootfs" /bin/sh -c 'export DEBIAN_FRONTEND=noninteractive; apt-get update -q && apt-get -y -q dist-upgrade'
: > "$WORK/rootfs/etc/resolv.conf"
chroot "$WORK/rootfs" /bin/sh -c 'groupadd -g 10001 runner && useradd -u 10001 -g 10001 -m -d /home/runner -s /bin/bash runner \
  && mkdir -p /workspace && chown 10001:10001 /workspace && apt-get clean && rm -rf /var/lib/apt/lists/* /var/cache/apt/*'
tar -C "$WORK/rootfs" -c . | docker import \
  --change 'USER 10001:10001' --change 'WORKDIR /workspace' --change 'ENV LANG=C.UTF-8 HOME=/home/runner' \
  --change 'CMD ["/bin/bash"]' - "aisep/base:$SUITE"
docker image inspect "aisep/base:$SUITE" --format "aisep/base:$SUITE {{.Id}}"
