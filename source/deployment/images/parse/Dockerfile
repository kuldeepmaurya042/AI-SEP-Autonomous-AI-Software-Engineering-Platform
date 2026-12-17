# Document parsing sandbox (SDD 10.1, ADR-10): Apache Tika 3.3.3 for text and tables, Tesseract for
# OCR with per-page confidence, poppler for rasterizing scanned PDF pages. Network-less at run time.
FROM aisep/java:1
USER root
RUN apt-get update && apt-get install -y --no-install-recommends tesseract-ocr tesseract-ocr-eng poppler-utils \
    && apt-get clean && rm -rf /var/lib/apt/lists/*
COPY lib/ /opt/tika/lib/
COPY Parse.java /opt/aisep/Parse.java
RUN chmod -R a+rX /opt/tika /opt/aisep
USER 10001:10001
ENV JAVA_TOOL_OPTIONS="-Xss2m"
