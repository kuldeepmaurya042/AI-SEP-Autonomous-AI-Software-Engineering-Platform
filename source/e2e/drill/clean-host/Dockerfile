# A "clean supported host" for the M18 install and restore drill: Ubuntu 26.04 LTS minimal (debootstrap
# of the official archive, imported as aisep-drill/ubuntu:26.04) with systemd as PID 1 and the usual
# server basics. Nothing of AI-SEP, Java or PostgreSQL is preinstalled.
FROM aisep-drill/ubuntu:26.04
RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends systemd systemd-sysv dbus rsync sudo iproute2 less openssl && apt-get clean && rm -rf /var/lib/apt/lists/*
STOPSIGNAL SIGRTMIN+3
COPY init.sh /usr/local/sbin/drill-init
RUN chmod 0755 /usr/local/sbin/drill-init
CMD ["/usr/local/sbin/drill-init"]
