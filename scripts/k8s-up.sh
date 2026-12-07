#!/usr/bin/env bash
# `make k8s-up`: start (or create) the local minikube cluster SeatLock deploys to, and give it access to Nexus.
#
#   1. Refuses to start with less than MIN_FREE_GB free on / : minikube's kubelet has disk-pressure eviction
#      switched off (thresholds 0 %), so a full host disk would be the first sign of trouble. Stop rule: 8 GB.
#   2. minikube start with the agreed flags (same flags on an existing cluster are a plain start).
#   3. Joins the Nexus container (dev tools) to the "minikube" Docker network under the alias "nexus", so the node
#      pulls nexus:8092/seatlock/<image> over that host-only bridge. Nexus' published ports stay on 127.0.0.1;
#      nothing is opened to the LAN. Idempotent: run it again after `make devtools-up` recreated Nexus.
#   4. Proves the node can reach the registry: GET http://nexus:8092/v2/ must answer 401 (alive, wants a login).
#
# Never deletes anything: `make k8s-down` stops the cluster, deleting it is a deliberate manual step.
set -euo pipefail

PROFILE="${MINIKUBE_PROFILE:-minikube}"
K8S_VERSION="${K8S_VERSION:-v1.37.0}"   # minikube v1.39.0's default (its preload is cached locally)
CPUS="${MINIKUBE_CPUS:-4}"
# A cap for the node container, not a reservation. 7g since P15 (the monitoring stack adds ~1.2 GiB to the app's
# ~3.7 GiB). minikube applies --memory only when it creates a cluster; an existing node was raised live, without a
# restart, with `docker update --memory 7g --memory-swap 14g minikube` (persists across Docker restarts).
MEMORY="${MINIKUBE_MEMORY:-7g}"
MIN_FREE_GB="${MIN_FREE_GB:-8}"
NEXUS_CONTAINER="${NEXUS_CONTAINER:-seatlock-devtools-nexus-1}"
REGISTRY_HOST=nexus
REGISTRY_PORT=8092

die() { echo "k8s-up: $*" >&2; exit 1; }

free_gb=$(df -BG --output=avail / | tail -1 | tr -dc '0-9')
(( free_gb >= MIN_FREE_GB )) || die "only ${free_gb} GB free on / (stop rule: ${MIN_FREE_GB} GB). Free space first."
echo "Disk: ${free_gb} GB free on / (stop rule ${MIN_FREE_GB} GB)"

docker inspect "$NEXUS_CONTAINER" >/dev/null 2>&1 \
    || die "Nexus container '$NEXUS_CONTAINER' not found: run 'make devtools-up' first (the cluster pulls from it)"

# --insecure-registry: Nexus' Docker connector speaks plain HTTP; this allows exactly that one registry name.
# --disk-size is not passed: with the docker driver the node uses the host's filesystem and the flag has no effect.
minikube start \
    --profile="$PROFILE" \
    --driver=docker \
    --container-runtime=containerd \
    --kubernetes-version="$K8S_VERSION" \
    --cpus="$CPUS" \
    --memory="$MEMORY" \
    --insecure-registry="${REGISTRY_HOST}:${REGISTRY_PORT}" \
    --addons=ingress,metrics-server

network="$PROFILE"   # minikube's Docker network is named after the profile
if docker inspect -f '{{json .NetworkSettings.Networks}}' "$NEXUS_CONTAINER" | grep -q "\"${network}\""; then
    echo "Nexus is already on the '${network}' network"
else
    docker network connect --alias "$REGISTRY_HOST" "$network" "$NEXUS_CONTAINER"
    echo "Nexus joined the '${network}' network as '${REGISTRY_HOST}'"
fi

# The node resolves "nexus" through Docker's embedded DNS. If it cannot (a different node resolver), fall back to a
# hosts entry with Nexus' address on the minikube network.
probe() { minikube -p "$PROFILE" ssh -- "curl -s -o /dev/null -w '%{http_code}' --max-time 5 http://${REGISTRY_HOST}:${REGISTRY_PORT}/v2/" 2>/dev/null || true; }
status="$(probe)"
if [[ "$status" != 401 ]]; then
    ip=$(docker inspect -f "{{(index .NetworkSettings.Networks \"${network}\").IPAddress}}" "$NEXUS_CONTAINER")
    echo "The node could not reach ${REGISTRY_HOST}:${REGISTRY_PORT} by name (got '${status}'): adding '${ip} ${REGISTRY_HOST}' to its /etc/hosts"
    minikube -p "$PROFILE" ssh -- "grep -q ' ${REGISTRY_HOST}\$' /etc/hosts || echo '${ip} ${REGISTRY_HOST}' | sudo tee -a /etc/hosts >/dev/null"
    status="$(probe)"
fi
[[ "$status" == 401 ]] || die "the node cannot reach the registry at ${REGISTRY_HOST}:${REGISTRY_PORT} (HTTP '${status}', expected 401)"
echo "Registry reachable from the node: http://${REGISTRY_HOST}:${REGISTRY_PORT}/v2/ -> 401 (authentication required)"

echo
echo "minikube is up: $(minikube -p "$PROFILE" ip)  (next: make k8s-secrets, make k8s-tls, make k8s-push-minio, make argocd-up)"
