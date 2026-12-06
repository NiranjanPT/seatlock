#!/usr/bin/env bash
# `make k8s-secrets`: create (or update) the Secrets the seatlock chart refers to, in namespace seatlock-dev.
# The chart never contains secret values; it only names these Secrets (charts/seatlock/values.yaml `secrets`).
#
#   seatlock-jwt       JWT_SECRET                      gateway, auth, catalog, booking (Decision 6: one shared key)
#   seatlock-db        DB_USERNAME, DB_PASSWORD        auth, catalog, booking; the dev PostgreSQL's superuser
#   seatlock-s3        S3_ACCESS_KEY, S3_SECRET_KEY    catalog; the dev MinIO's root user
#   seatlock-admin     ADMIN_EMAIL, ADMIN_PASSWORD     auth's bootstrap admin (Decision 10)
#   seatlock-registry  .dockerconfigjson               pulls from nexus:8092 as the read-only Nexus user seatlock-pull
#
# Values come from the local .env (the same throwaway local values docker compose uses) and, for the pull user's
# password, from a hidden prompt (or SEATLOCK_PULL_PASSWORD). No value is printed or passed as a command-line
# argument (visible in `ps`): they reach kubectl through file descriptors.
#
# WHAT THESE SECRETS ARE, honestly: a Kubernetes Secret is base64, an encoding, not encryption. minikube does not
# encrypt Secrets at rest, so the values are readable in etcd on the node's volume and by anyone allowed to `get
# secrets` in the namespace. Acceptable only for local, throwaway values.
#   P16: encryption at rest on k3s (--secrets-encryption) if feasible.
#   P17: External Secrets Operator replaces this script: the values live in AWS Secrets Manager.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NAMESPACE="${NAMESPACE:-seatlock-dev}"
REGISTRY="${REGISTRY:-nexus:8092}"
PULL_USER="${PULL_USER:-seatlock-pull}"

die() { echo "k8s-secrets: $*" >&2; exit 1; }
[[ -f "$ROOT/.env" ]] || die ".env is missing (cp .env.example .env)"
set -a; . "$ROOT/.env"; set +a

need() { [[ -n "${!1:-}" ]] || die "$1 is not set in .env"; }
for v in JWT_SECRET POSTGRES_USER DB_PASSWORD ADMIN_EMAIL ADMIN_PASSWORD; do need "$v"; done
S3_ACCESS_KEY="${S3_ACCESS_KEY:-${MINIO_ROOT_USER:-}}"
S3_SECRET_KEY="${S3_SECRET_KEY:-${MINIO_ROOT_PASSWORD:-}}"
need S3_ACCESS_KEY; need S3_SECRET_KEY

if [[ -z "${SEATLOCK_PULL_PASSWORD:-}" ]]; then
    read -r -s -p "Password of the Nexus user ${PULL_USER} (read-only pulls): " SEATLOCK_PULL_PASSWORD; echo
fi
[[ -n "$SEATLOCK_PULL_PASSWORD" ]] || die "empty password for ${PULL_USER}"

# The namespace first: the Secrets live there before ArgoCD's first sync (CreateNamespace=true would also make it)
kubectl create namespace "$NAMESPACE" --dry-run=client -o yaml | kubectl apply -f - >/dev/null

# apply_secret <name> <env-file contents on stdin>: a generic Secret from KEY=value lines, created or updated in
# place; labelled so `kubectl get secrets -l app.kubernetes.io/managed-by=k8s-secrets.sh` lists exactly these
apply_secret() {
    local name="$1"
    kubectl create secret generic "$name" -n "$NAMESPACE" --from-env-file=/dev/stdin --dry-run=client -o yaml \
        | kubectl label --local -f - -o yaml app.kubernetes.io/part-of=seatlock app.kubernetes.io/managed-by=k8s-secrets.sh \
        | kubectl apply -f - >/dev/null
    echo "  secret/${name} applied"
}

echo "Secrets in namespace ${NAMESPACE}:"
printf 'JWT_SECRET=%s\n' "$JWT_SECRET" | apply_secret seatlock-jwt
printf 'DB_USERNAME=%s\nDB_PASSWORD=%s\n' "$POSTGRES_USER" "$DB_PASSWORD" | apply_secret seatlock-db
printf 'S3_ACCESS_KEY=%s\nS3_SECRET_KEY=%s\n' "$S3_ACCESS_KEY" "$S3_SECRET_KEY" | apply_secret seatlock-s3
printf 'ADMIN_EMAIL=%s\nADMIN_PASSWORD=%s\n' "$ADMIN_EMAIL" "$ADMIN_PASSWORD" | apply_secret seatlock-admin

# The pull secret: a docker config JSON for one registry. Built here (not `kubectl create secret docker-registry
# --docker-password=...`, which would put the password on the command line).
auth=$(printf '%s:%s' "$PULL_USER" "$SEATLOCK_PULL_PASSWORD" | base64 -w0)
printf '{"auths":{"%s":{"username":"%s","auth":"%s"}}}' "$REGISTRY" "$PULL_USER" "$auth" \
    | kubectl create secret generic seatlock-registry -n "$NAMESPACE" --type=kubernetes.io/dockerconfigjson \
        --from-file=.dockerconfigjson=/dev/stdin --dry-run=client -o yaml \
    | kubectl label --local -f - -o yaml app.kubernetes.io/part-of=seatlock app.kubernetes.io/managed-by=k8s-secrets.sh \
    | kubectl apply -f - >/dev/null
echo "  secret/seatlock-registry applied (${PULL_USER} @ ${REGISTRY})"
unset SEATLOCK_PULL_PASSWORD auth

echo "Done. A changed value reaches the pods on their next start: kubectl -n ${NAMESPACE} rollout restart deployment"
