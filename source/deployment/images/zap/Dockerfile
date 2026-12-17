# OWASP ZAP (headless, automation framework) for baseline and authenticated active scans of a
# project's test environment (FR-SCN-003). ZAP is fetched and checksum-verified on the build host
# (prepare.sh); scans run offline with update checks and telemetry off.
FROM aisep/java:1
ARG ZAP_VERSION=2.17.0
USER root
COPY ZAP_${ZAP_VERSION} /opt/zap
COPY zap-auto /usr/local/bin/zap-auto
RUN ln -s /opt/zap/zap-${ZAP_VERSION}.jar /opt/zap/zap.jar && chmod -R a+rX /opt/zap && chmod 0755 /usr/local/bin/zap-auto \
    && echo "${ZAP_VERSION}" > /etc/aisep-zap-version
USER 10001:10001
