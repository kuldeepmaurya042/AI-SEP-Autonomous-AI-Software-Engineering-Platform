# Node.js build/test/runtime image (node-app runtime profile; npm and pnpm).
# Ubuntu 26.04 (resolute) base: its nodejs package is the Node 22 LTS line (Ubuntu 24.04 ships 18, past end of life).
FROM aisep/base:resolute
USER root
ARG APT_MIRROR
# pnpm is installed from the npm registry at a pinned version; npm checks the tarball against the
# registry's sha512 integrity value. A build CA (APT_CA_FILE) is trusted for that one step only. Override PNPM_VERSION to move to a newer release.
ARG PNPM_VERSION=10.34.9
RUN --mount=type=secret,id=aptca,required=false if [ -n "$APT_MIRROR" ]; then cp /etc/apt/sources.list /tmp/sources.bak && sed -i "s|http://archive.ubuntu.com/ubuntu|$APT_MIRROR|" /etc/apt/sources.list && if [ -f /run/secrets/aptca ]; then cp /run/secrets/aptca /tmp/aisep-ca.crt && chmod 0644 /tmp/aisep-ca.crt && echo "Acquire::https::CaInfo \"/tmp/aisep-ca.crt\";" > /etc/apt/apt.conf.d/99aisep-ca; fi; fi \
    && apt-get update && apt-get install -y --no-install-recommends nodejs npm \
    && if [ -n "$APT_MIRROR" ]; then mv /tmp/sources.bak /etc/apt/sources.list && rm -f /etc/apt/apt.conf.d/99aisep-ca /tmp/aisep-ca.crt; fi \
    && apt-get clean && rm -rf /var/lib/apt/lists/* \
    && if [ -f /run/secrets/aptca ]; then export NODE_EXTRA_CA_CERTS=/run/secrets/aptca; fi \
    && npm install --global --no-fund --no-audit "pnpm@${PNPM_VERSION}" && npm cache clean --force \
    && node --version && npm --version && pnpm --version
USER 10001:10001
ENV npm_config_cache=/tmp/.npm PNPM_HOME=/tmp/.pnpm npm_config_store_dir=/tmp/.pnpm-store
