# Egress proxy for sandbox dependency downloads (SDD 9.3). Squid allows only the hosts in
# /etc/squid/allowlist.txt, which AI-SEP writes into the container from the admin's registry allowlist.
FROM aisep/base:noble
USER root
RUN apt-get update && apt-get install -y --no-install-recommends squid \
    && apt-get clean && rm -rf /var/lib/apt/lists/* \
    && mkdir -p /var/spool/squid /var/log/squid /run/squid && chown -R proxy:proxy /var/spool/squid /var/log/squid /run/squid
COPY squid.conf /etc/squid/squid.conf
RUN touch /etc/squid/allowlist.txt && chown proxy:proxy /etc/squid/allowlist.txt
USER proxy
EXPOSE 3128
# A PID file left by a stopped container (engine or host restart) would make Squid refuse to start.
CMD ["sh", "-c", "rm -f /run/squid/squid.pid && exec squid -N -f /etc/squid/squid.conf"]
