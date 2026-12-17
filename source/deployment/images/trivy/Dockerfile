# Trivy for filesystem (vulnerability), configuration, secret and image scans (FR-SCN-003). The
# binary is checksum-verified on the build host; scans never update databases at run time. An
# offline vulnerability database is included when the administrator supplied one (prepare.sh).
FROM aisep/base:noble
USER root
COPY trivy /usr/local/bin/trivy
COPY trivy-cache /opt/trivy-cache
RUN chmod 0755 /usr/local/bin/trivy && chmod -R a+rX /opt/trivy-cache && /usr/local/bin/trivy --version | head -1 \
    && ( [ -f /opt/trivy-cache/db/trivy.db ] && echo present || echo absent ) > /etc/aisep-trivy-db
USER 10001:10001
