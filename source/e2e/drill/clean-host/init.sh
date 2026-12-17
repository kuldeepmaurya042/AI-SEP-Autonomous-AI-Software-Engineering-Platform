#!/bin/sh
# The build machine's kernel exposes cgroup v1 to Docker; systemd 259 needs the unified (v2) hierarchy,
# so the drill host mounts cgroup2 itself before starting systemd. Drill-harness only.
umount /sys/fs/cgroup 2>/dev/null || true
mount -t cgroup2 cgroup2 /sys/fs/cgroup
exec /lib/systemd/systemd
