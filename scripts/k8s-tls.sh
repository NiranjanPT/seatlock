#!/usr/bin/env bash
# `make k8s-tls`: one TLS certificate for every SeatLock host on minikube, issued by mkcert's local CA, loaded as the
# Secret `seatlock-tls` into seatlock-dev (the app's Ingresses), argocd (ArgoCD's Ingress) and monitoring (Grafana's).
#
#   seatlock.local        the SPA, /api, /ws (wss://)
#   s3.seatlock.local     MinIO for the browser's presigned poster PUT/GET
#   argocd.seatlock.local ArgoCD's UI
#   mail.seatlock.local   Mailpit's inbox
#   grafana.seatlock.local Grafana (P15; Prometheus and Alertmanager have no Ingress: port-forward only)
#
# One-time setup, by you (it changes system trust stores, so it needs sudo):
#   sudo apt install mkcert libnss3-tools && mkcert -install
# mkcert -install puts its CA into the system store (curl, scripts/smoke.sh) and Chrome's/Firefox's NSS database,
# so the browser trusts these certificates without a warning.
#
# Trade-off, said out loud: mkcert's CA key (`mkcert -CAROOT`) can sign a certificate for ANY name that this
# laptop's browsers would trust. It never leaves this machine and is never copied into the cluster or git.
# The certificate and its key live outside the repository, in ~/.local/share/seatlock/tls (key mode 600).
set -euo pipefail
HOSTS=(seatlock.local s3.seatlock.local argocd.seatlock.local mail.seatlock.local grafana.seatlock.local)
DIR="${SEATLOCK_TLS_DIR:-$HOME/.local/share/seatlock/tls}"
CERT="$DIR/seatlock.pem"
KEY="$DIR/seatlock-key.pem"
NAMESPACES=(seatlock-dev argocd monitoring)

die() { echo "k8s-tls: $*" >&2; exit 1; }
command -v mkcert >/dev/null || die "mkcert is not installed: sudo apt install mkcert libnss3-tools && mkcert -install"
[[ -f "$(mkcert -CAROOT)/rootCA.pem" ]] || die "mkcert has no CA yet: run 'mkcert -install' first"

mkdir -p "$DIR"; chmod 700 "$DIR"
# A new certificate when there is none, when a host is missing from it, or when it expires within 30 days
renew=0
if [[ ! -f "$CERT" ]]; then renew=1
else
    for h in "${HOSTS[@]}"; do openssl x509 -in "$CERT" -noout -checkhost "$h" | grep -q "does match" || renew=1; done
    openssl x509 -in "$CERT" -noout -checkend $((30 * 86400)) >/dev/null || renew=1
fi
if (( renew )); then
    (umask 077; mkcert -cert-file "$CERT" -key-file "$KEY" "${HOSTS[@]}")
fi
echo "Certificate: $CERT ($(openssl x509 -in "$CERT" -noout -enddate))"

for ns in "${NAMESPACES[@]}"; do
    kubectl create namespace "$ns" --dry-run=client -o yaml | kubectl apply -f - >/dev/null
    kubectl create secret tls seatlock-tls -n "$ns" --cert="$CERT" --key="$KEY" --dry-run=client -o yaml \
        | kubectl label --local -f - -o yaml app.kubernetes.io/part-of=seatlock app.kubernetes.io/managed-by=k8s-tls.sh \
        | kubectl apply -f - >/dev/null
    echo "  secret/seatlock-tls applied in ${ns}"
done
