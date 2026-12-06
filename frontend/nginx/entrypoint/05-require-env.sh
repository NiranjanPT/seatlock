#!/bin/sh
# Runs before the image's envsubst step (/docker-entrypoint.d/ is executed in name order). The CSP and the proxy need
# these values; an unset variable would otherwise stay as the literal text "${PUBLIC_HOST}" in the rendered config and
# silently break the policy. Fail the container start instead, with a clear message.
set -eu
missing=""
for name in PUBLIC_HOST S3_PUBLIC_ENDPOINT GATEWAY_UPSTREAM; do
    eval "value=\${$name:-}"
    [ -n "$value" ] || missing="$missing $name"
done
if [ -n "$missing" ]; then
    echo "seatlock: required environment variable(s) not set:$missing" >&2
    exit 1
fi
