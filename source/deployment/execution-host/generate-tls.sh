#!/usr/bin/env bash
# Generates a private CA, a server certificate for the execution host's container engine and a
# client certificate for the AI-SEP application server (SDD 9.1, FR-EXE-003, SEC-32).
# Usage: generate-tls.sh <output-dir> <engine-hostname-or-ip> [days]
# Output: ca.pem, server-cert.pem, server-key.pem (engine side) and cert.pem, key.pem, ca.pem
# (application side; point aisep.execution.tls-cert-path at a directory holding those three).
set -euo pipefail
OUT="$1"; HOST="$2"; DAYS="${3:-825}"
mkdir -p "$OUT" && cd "$OUT" && umask 077
openssl genrsa -out ca-key.pem 4096
openssl req -x509 -new -key ca-key.pem -sha256 -days "$DAYS" -subj "/CN=AI-SEP execution CA" -out ca.pem
openssl genrsa -out server-key.pem 4096
openssl req -new -key server-key.pem -subj "/CN=$HOST" -out server.csr
if [[ "$HOST" =~ ^[0-9.]+$ ]]; then SAN="IP:$HOST"; else SAN="DNS:$HOST"; fi
printf 'subjectAltName=%s,IP:127.0.0.1\nextendedKeyUsage=serverAuth\n' "$SAN" > server-ext.cnf
openssl x509 -req -in server.csr -CA ca.pem -CAkey ca-key.pem -CAcreateserial -days "$DAYS" -sha256 \
  -extfile server-ext.cnf -out server-cert.pem
openssl genrsa -out key.pem 4096
openssl req -new -key key.pem -subj "/CN=ai-sep-application" -out client.csr
printf 'extendedKeyUsage=clientAuth\n' > client-ext.cnf
openssl x509 -req -in client.csr -CA ca.pem -CAkey ca-key.pem -CAcreateserial -days "$DAYS" -sha256 \
  -extfile client-ext.cnf -out cert.pem
rm -f server.csr client.csr server-ext.cnf client-ext.cnf ca.srl
echo "Engine: dockerd --tlsverify --tlscacert=$OUT/ca.pem --tlscert=$OUT/server-cert.pem --tlskey=$OUT/server-key.pem -H tcp://0.0.0.0:2376"
echo "Keep ca-key.pem offline."
