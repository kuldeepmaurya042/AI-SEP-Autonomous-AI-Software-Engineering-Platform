# OWASP Dependency-Check CLI with vulnerability data built on the build host (FR-SCN-003). Scans run
# with --noupdate on a copy of the data; nothing is fetched at run time.
FROM aisep/java:1
USER root
COPY dependency-check /opt/dependency-check
COPY data /opt/dependency-check/data
ARG DATA_LABEL=NVD
LABEL org.aisep.depcheck.data=${DATA_LABEL}
RUN chmod -R a+rX /opt/dependency-check && chmod 0755 /opt/dependency-check/bin/dependency-check.sh \
    && ( [ -f /opt/dependency-check/data/odc.mv.db ] && echo "${DATA_LABEL}" || echo absent ) > /etc/aisep-depcheck-data
USER 10001:10001
