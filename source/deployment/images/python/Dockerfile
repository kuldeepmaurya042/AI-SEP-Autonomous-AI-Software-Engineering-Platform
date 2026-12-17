# Python build/test/runtime image (python-app runtime profile; pytest runner).
FROM aisep/base:noble
USER root
ARG APT_MIRROR
RUN --mount=type=secret,id=aptca,required=false if [ -n "$APT_MIRROR" ]; then cp /etc/apt/sources.list /tmp/sources.bak && sed -i "s|http://archive.ubuntu.com/ubuntu|$APT_MIRROR|" /etc/apt/sources.list && if [ -f /run/secrets/aptca ]; then cp /run/secrets/aptca /tmp/aisep-ca.crt && chmod 0644 /tmp/aisep-ca.crt && echo "Acquire::https::CaInfo \"/tmp/aisep-ca.crt\";" > /etc/apt/apt.conf.d/99aisep-ca; fi; fi \
    && apt-get update && apt-get install -y --no-install-recommends python3 python3-pip python3-venv python3-pytest \
    && if [ -n "$APT_MIRROR" ]; then mv /tmp/sources.bak /etc/apt/sources.list && rm -f /etc/apt/apt.conf.d/99aisep-ca /tmp/aisep-ca.crt; fi \
    && apt-get clean && rm -rf /var/lib/apt/lists/*
USER 10001:10001
ENV PIP_CACHE_DIR=/tmp/.pip PYTHONDONTWRITEBYTECODE=1
