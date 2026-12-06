#!/usr/bin/env bash
# `make k8s-push-minio`: make sure the self-built MinIO image (Decision 8) is in Nexus, where the cluster pulls it:
#   seatlock/minio:2025-10-15 (local, built from infra/minio)  ->  localhost:8092/seatlock/minio:2025-10-15
# The cluster sees the same Nexus as nexus:8092. Run it before ArgoCD's first sync (make argocd-up).
#
#   1. asks Nexus' registry API whether the tag exists (GET /v2/seatlock/minio/tags/list): if so, nothing to do
#   2. otherwise builds the image if it is not local, logs in with a throwaway Docker config, pushes, logs out
#   3. checks the tag again and prints the manifest digest the cluster will pull
# Credentials: the Nexus deploy user seatlock-ci (it may read and push), from a hidden prompt or NEXUS_USER /
# NEXUS_PASS. They reach curl and docker through stdin and a temporary file in a private directory, never as
# command-line arguments, and the temporary Docker config is deleted in any case.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
REGISTRY=localhost:8092
LOCAL_IMAGE=seatlock/minio:2025-10-15
REPO=seatlock/minio
TAG=2025-10-15
TARGET="${REGISTRY}/${REPO}:${TAG}"

die() { echo "k8s-push-minio: $*" >&2; exit 1; }
NEXUS_USER="${NEXUS_USER:-seatlock-ci}"
if [[ -z "${NEXUS_PASS:-}" ]]; then read -r -s -p "Password of the Nexus user ${NEXUS_USER}: " NEXUS_PASS; echo; fi
[[ -n "$NEXUS_PASS" ]] || die "empty password"

TMP="$(mktemp -d)"; chmod 700 "$TMP"
cleanup() { docker --config "$TMP/docker" logout "$REGISTRY" >/dev/null 2>&1 || true; rm -rf "$TMP"; }
trap cleanup EXIT
printf 'user = "%s:%s"\n' "$NEXUS_USER" "$NEXUS_PASS" > "$TMP/curl.cfg"

# Is <tag> listed for the repository? (401 = wrong credentials, 404 = repository not pushed yet)
has_tag() {
    local code
    code=$(curl -sS -K "$TMP/curl.cfg" -o "$TMP/tags.json" -w '%{http_code}' "http://${REGISTRY}/v2/${REPO}/tags/list")
    case "$code" in
        200) jq -e --arg t "$TAG" '.tags // [] | index($t) != null' "$TMP/tags.json" >/dev/null ;;
        404) return 1 ;;
        401) die "Nexus refused the credentials of ${NEXUS_USER} (HTTP 401)" ;;
        *) die "unexpected answer from the registry: HTTP ${code}" ;;
    esac
}
digest() {
    curl -sS -K "$TMP/curl.cfg" -o /dev/null -D - \
        -H 'Accept: application/vnd.oci.image.index.v1+json, application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json, application/vnd.docker.distribution.manifest.list.v2+json' \
        "http://${REGISTRY}/v2/${REPO}/manifests/${TAG}" | tr -d '\r' | awk -F': ' 'tolower($1)=="docker-content-digest"{print $2}'
}

if has_tag; then
    echo "${TARGET} is already in Nexus (digest $(digest)): nothing to push"
    exit 0
fi

if ! docker image inspect "$LOCAL_IMAGE" >/dev/null 2>&1; then
    echo "${LOCAL_IMAGE} is not local: building it from infra/minio (Go build, a few minutes the first time)"
    docker compose -f "$ROOT/docker-compose.yml" build minio
fi
mkdir -p "$TMP/docker"
printf '%s' "$NEXUS_PASS" | docker --config "$TMP/docker" login "$REGISTRY" --username "$NEXUS_USER" --password-stdin >/dev/null
docker tag "$LOCAL_IMAGE" "$TARGET"
docker --config "$TMP/docker" push --quiet "$TARGET"
docker rmi "$TARGET" >/dev/null   # only the extra tag; the local seatlock/minio image stays

has_tag || die "pushed, but ${TAG} is still not listed for ${REPO}"
echo "${TARGET} pushed and listed (digest $(digest))"
