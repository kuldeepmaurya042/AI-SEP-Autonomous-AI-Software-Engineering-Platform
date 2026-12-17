# Playwright test runner image (PLAYWRIGHT runner; FR-TST-008). Node.js 22 and Playwright are copied
# in by build-images.sh from files fetched on the build host (prepare.sh), because the image build
# reaches no public registry. Browsers come from PLAYWRIGHT_BROWSERS (default all three); the
# image records the ones it holds in AISEP_BROWSERS, and the platform marks compatibility runs on
# missing browsers as Blocked rather than passed.
FROM aisep/base:noble
USER root
COPY node/ /usr/local/
COPY node_modules/ /usr/local/lib/node_modules/
COPY ms-playwright/ /ms-playwright/
COPY browsers.txt /etc/aisep-browsers
ARG APT_MIRROR
RUN --mount=type=secret,id=aptca,required=false if [ -n "$APT_MIRROR" ]; then cp /etc/apt/sources.list /tmp/sources.bak && sed -i "s|http://archive.ubuntu.com/ubuntu|$APT_MIRROR|" /etc/apt/sources.list && if [ -f /run/secrets/aptca ]; then cp /run/secrets/aptca /tmp/aisep-ca.crt && chmod 0644 /tmp/aisep-ca.crt && echo "Acquire::https::CaInfo \"/tmp/aisep-ca.crt\";" > /etc/apt/apt.conf.d/99aisep-ca; fi; fi \
    && ln -sf /usr/local/lib/node_modules/playwright/cli.js /usr/local/bin/playwright \
    && chmod -R a+rX /ms-playwright /usr/local/lib/node_modules \
    && PLAYWRIGHT_BROWSERS_PATH=/ms-playwright /usr/local/bin/node /usr/local/lib/node_modules/playwright/cli.js \
       install-deps $(tr ',' ' ' < /etc/aisep-browsers) \
    && if [ -n "$APT_MIRROR" ]; then mv /tmp/sources.bak /etc/apt/sources.list && rm -f /etc/apt/apt.conf.d/99aisep-ca /tmp/aisep-ca.crt; fi \
    && apt-get clean && rm -rf /var/lib/apt/lists/*
USER 10001:10001
ENV PLAYWRIGHT_BROWSERS_PATH=/ms-playwright NODE_PATH=/usr/local/lib/node_modules PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1 \
    npm_config_cache=/tmp/.npm
