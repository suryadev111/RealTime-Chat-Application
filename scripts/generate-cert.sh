#!/usr/bin/env bash
set -euo pipefail

EXTRA_HOST="${1:-}"
STORE_PASS="${2:-changeit}"
CERT_DIR="certs"
KEYSTORE="${CERT_DIR}/server.p12"
CERT_FILE="${CERT_DIR}/server.crt"

mkdir -p "${CERT_DIR}"
rm -f "${KEYSTORE}" "${CERT_FILE}"

SAN="dns:localhost,ip:127.0.0.1"
if [[ -n "${EXTRA_HOST}" ]]; then
    if [[ "${EXTRA_HOST}" =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]] || [[ "${EXTRA_HOST}" == *:* ]]; then
        SAN="${SAN},ip:${EXTRA_HOST}"
    else
        SAN="${SAN},dns:${EXTRA_HOST}"
    fi
fi

keytool -genkeypair \
    -alias chatserver \
    -keyalg RSA \
    -keysize 2048 \
    -storetype PKCS12 \
    -keystore "${KEYSTORE}" \
    -storepass "${STORE_PASS}" \
    -validity 365 \
    -dname "CN=localhost, OU=Chat, O=RealTimeChat, L=Local, ST=Local, C=US" \
    -ext "SAN=${SAN}"

keytool -exportcert \
    -alias chatserver \
    -keystore "${KEYSTORE}" \
    -storepass "${STORE_PASS}" \
    -rfc \
    -file "${CERT_FILE}"

echo ""
echo "Generated PKCS12 keystore: ${KEYSTORE}"
echo "Exported public certificate: ${CERT_FILE}"
echo "SAN: ${SAN}"
echo ""
echo "Enable in src/main/resources/config.properties:"
echo "  server.tls.enabled=true"
echo "  server.tls.keystore=${KEYSTORE}"
echo "  server.tls.keystorePassword=${STORE_PASS}"
