#!/usr/bin/env bash
set -euo pipefail

OUT_DIR="${1:-./certs}"
STORE_PASS="${CERT_STORE_PASSWORD:-changeit}"
mkdir -p "$OUT_DIR"

echo "==> 1) CA privada interna"
openssl req -x509 -newkey rsa:4096 -sha256 -days 365 -nodes \
  -keyout "$OUT_DIR/ca.key" \
  -out "$OUT_DIR/ca.crt" \
  -subj "/CN=SIDIS-G09-Internal-CA/O=ISEP-SIDIS"

echo "==> 2) Certificado de servidor (SAN DNS + IP)"
cat > "$OUT_DIR/server.ext" <<EOF
basicConstraints=CA:FALSE
keyUsage=digitalSignature,keyEncipherment
extendedKeyUsage=serverAuth
subjectAltName=DNS:localhost,DNS:rabbitmq,DNS:aircraft-maintenance-1,DNS:aircraft-maintenance-2,IP:127.0.0.1
EOF

openssl req -newkey rsa:2048 -nodes \
  -keyout "$OUT_DIR/server.key" \
  -out "$OUT_DIR/server.csr" \
  -subj "/CN=aircraft-maintenance-service/O=ISEP-SIDIS"

openssl x509 -req -in "$OUT_DIR/server.csr" \
  -CA "$OUT_DIR/ca.crt" -CAkey "$OUT_DIR/ca.key" -CAcreateserial \
  -out "$OUT_DIR/server.crt" -days 90 -sha256 \
  -extfile "$OUT_DIR/server.ext"

openssl pkcs12 -export \
  -in "$OUT_DIR/server.crt" \
  -inkey "$OUT_DIR/server.key" \
  -certfile "$OUT_DIR/ca.crt" \
  -name aircraft-maintenance \
  -out "$OUT_DIR/server-keystore.p12" \
  -passout "pass:$STORE_PASS"

echo "==> 3) Certificado de cliente (SPIFFE ID + clientAuth)"
cat > "$OUT_DIR/client.ext" <<EOF
basicConstraints=CA:FALSE
keyUsage=digitalSignature
extendedKeyUsage=clientAuth
subjectAltName=URI:spiffe://sidis.isep.ipp.pt/ns/g09/sa/flight-service,DNS:sidis-client
EOF

openssl req -newkey rsa:2048 -nodes \
  -keyout "$OUT_DIR/client.key" \
  -out "$OUT_DIR/client.csr" \
  -subj "/CN=sidis-flight-service/O=ISEP-SIDIS"

openssl x509 -req -in "$OUT_DIR/client.csr" \
  -CA "$OUT_DIR/ca.crt" -CAkey "$OUT_DIR/ca.key" -CAcreateserial \
  -out "$OUT_DIR/client.crt" -days 90 -sha256 \
  -extfile "$OUT_DIR/client.ext"

openssl pkcs12 -export \
  -in "$OUT_DIR/client.crt" \
  -inkey "$OUT_DIR/client.key" \
  -certfile "$OUT_DIR/ca.crt" \
  -name sidis-client \
  -out "$OUT_DIR/client-keystore.p12" \
  -passout "pass:$STORE_PASS"

echo "==> 4) Truststore PKCS12 com a CA interna"
rm -f "$OUT_DIR/truststore.p12"
keytool -importcert -noprompt \
  -alias sidis-internal-ca \
  -file "$OUT_DIR/ca.crt" \
  -keystore "$OUT_DIR/truststore.p12" \
  -storetype PKCS12 \
  -storepass "$STORE_PASS"

echo "==> 5) Par de chaves RSA-2048 para JWT (PKCS#8 + X.509)"
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 \
  -out "$OUT_DIR/jwt-private.pem"
openssl rsa -pubout \
  -in "$OUT_DIR/jwt-private.pem" \
  -out "$OUT_DIR/jwt-public.pem"

# Permite leitura pelo utilizador não-root (app) dentro do contentor em dev local
chmod 644 "$OUT_DIR"/*.p12 "$OUT_DIR"/*.crt "$OUT_DIR"/*.pem "$OUT_DIR"/*.key

echo "Certificados e chaves JWT gerados em: $OUT_DIR"