# Document rendering (FR-DGN-002; SDD 10.2 step 4): LibreOffice headless turns DOCX into PDF, PlantUML
# and Mermaid CLI turn diagram sources into PNG and SVG. Built on the Playwright image for its
# Node.js and Chromium (used by Mermaid CLI). PlantUML and Mermaid CLI are fetched on the build host.
FROM aisep/playwright:1
USER root
ARG APT_MIRROR
COPY plantuml.jar /opt/plantuml/plantuml.jar
COPY mmdc/ /opt/mmdc/
COPY render-diagram /usr/local/bin/render-diagram
RUN --mount=type=secret,id=aptca,required=false if [ -n "$APT_MIRROR" ]; then cp /etc/apt/sources.list /tmp/sources.bak && sed -i "s|http://archive.ubuntu.com/ubuntu|$APT_MIRROR|" /etc/apt/sources.list && if [ -f /run/secrets/aptca ]; then cp /run/secrets/aptca /tmp/aisep-ca.crt && chmod 0644 /tmp/aisep-ca.crt && echo "Acquire::https::CaInfo \"/tmp/aisep-ca.crt\";" > /etc/apt/apt.conf.d/99aisep-ca; fi; fi \
    && apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
       libreoffice-writer-nogui default-jre-headless graphviz fonts-dejavu-core fonts-liberation \
    && if [ -n "$APT_MIRROR" ]; then mv /tmp/sources.bak /etc/apt/sources.list && rm -f /etc/apt/apt.conf.d/99aisep-ca /tmp/aisep-ca.crt; fi \
    && apt-get clean && rm -rf /var/lib/apt/lists/* \
    && chmod -R a+rX /opt/plantuml /opt/mmdc && chmod 0755 /usr/local/bin/render-diagram
USER 10001:10001
ENV HOME=/workspace/work
