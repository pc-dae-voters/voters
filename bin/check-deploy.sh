#!/usr/bin/env bash

# Checks the manifests in deploy/kind and deploy/eks: builds each with kustomize, substitutes the variables the app's
# Flux Kustomization does, with flux envsubst --strict, so a variable without a value or a default fails, and
# validates the result against the Kubernetes schemas with kubeconform. Checks every StatefulSet has
# podManagementPolicy: Parallel, so a new image tag replaces a pod stuck pulling an image, see deploy/kind/README.md.
# Run by CI, see .github/workflows/ci.yaml
# Usage: bin/check-deploy.sh [<folder>...], default deploy/kind deploy/eks. Needs kubectl, flux, kubeconform and yq
# Version: 1.1

set -euo pipefail

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" &>/dev/null && pwd)
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

if [[ $# -eq 0 ]]; then
    set -- deploy/kind deploy/eks
fi

# What the app's Kustomization substitutes: its name and namespace, and the cluster-config ConfigMap's settings. The
# app's config, e.g. votersPeople, has defaults in the manifests, or comes from its ConfigMap
export appName=voters nameSpace=voters dnsSuffix=kubernetes.local.internal ingressClassName=traefik storageClass=standard

WORK="$(mktemp -d)"
trap 'rm -rf "${WORK}"' EXIT
for folder in "$@"; do
    echo "--- ${folder} ---"
    kubectl kustomize "${ROOT_DIR}/${folder}" > "${WORK}/built.yaml"
    flux envsubst --strict < "${WORK}/built.yaml" > "${WORK}/substituted.yaml"
    kubeconform -strict -summary "${WORK}/substituted.yaml"
    ordered="$(yq -N 'select(.kind == "StatefulSet" and .spec.podManagementPolicy != "Parallel") | .metadata.name' \
        "${WORK}/substituted.yaml")"
    if [[ -n "${ordered}" ]]; then
        echo "These StatefulSets need podManagementPolicy: Parallel, see deploy/kind/README.md: ${ordered//$'\n'/ }" >&2
        exit 1
    fi
done
