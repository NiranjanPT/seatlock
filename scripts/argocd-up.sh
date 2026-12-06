#!/usr/bin/env bash
# `make argocd-up`: install or upgrade ArgoCD (pinned) and hand the cluster over to git.
#
#   1. helm upgrade --install the argo-cd chart, version and values from the gitops repo
#      (bootstrap/argocd/versions.env and values.yaml): one place pins the version, Renovate bumps it there.
#   2. kubectl apply argocd/root.yaml: the app-of-apps. From here on ArgoCD syncs argocd/apps/* from GitHub
#      (seatlock-dev: the chart + values-dev.yaml), and nothing is deployed by hand any more.
#
# The gitops repo is public: ArgoCD needs no repository credentials. Its local clone is only read for the bootstrap
# files (GITOPS_DIR, default ../seatlock-gitops); ArgoCD itself always reads GitHub's main branch.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
GITOPS_DIR="$(cd "${GITOPS_DIR:-$ROOT/../seatlock-gitops}" && pwd)"
die() { echo "argocd-up: $*" >&2; exit 1; }
[[ -f "$GITOPS_DIR/bootstrap/argocd/versions.env" ]] || die "no bootstrap/argocd/versions.env in $GITOPS_DIR"
# shellcheck source=/dev/null
. "$GITOPS_DIR/bootstrap/argocd/versions.env"

echo "ArgoCD chart ${ARGOCD_CHART_VERSION} from ${ARGOCD_CHART_REPO}"
kubectl create namespace argocd --dry-run=client -o yaml | kubectl apply -f - >/dev/null
helm upgrade --install argocd argo-cd \
    --repo "$ARGOCD_CHART_REPO" --version "$ARGOCD_CHART_VERSION" \
    --namespace argocd -f "$GITOPS_DIR/bootstrap/argocd/values.yaml" \
    --wait --timeout 10m
kubectl apply -f "$GITOPS_DIR/argocd/root.yaml"

cat <<MSG

ArgoCD is up: https://argocd.seatlock.local (needs the /etc/hosts entry and make k8s-tls)
  First login, user admin, initial password (printed only in your terminal):
    argocd admin initial-password -n argocd
  Then change it and remove the initial secret:
    argocd login argocd.seatlock.local --grpc-web --username admin
    argocd account update-password
    kubectl -n argocd delete secret argocd-initial-admin-secret
  Forgotten password, or the initial one does not work: reset it through argocd-secret
    (scripts/ci-bootstrap.md section 5, commands in the seatlock-gitops README)
  Applications: kubectl -n argocd get applications   (or make k8s-status)
MSG
