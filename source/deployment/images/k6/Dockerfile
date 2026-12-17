# k6 load test runner image (K6 runner; FR-TST-006/007). The k6 binary is fetched on the build host
# (prepare.sh) and copied in, because the image build reaches no public registry.
FROM aisep/base:noble
USER root
COPY k6 /usr/local/bin/k6
RUN chmod 0755 /usr/local/bin/k6 && /usr/local/bin/k6 version
USER 10001:10001
ENV K6_NO_USAGE_REPORT=true
