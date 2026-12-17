#!/usr/bin/env bash

# Checks the manifests in deploy/kind and deploy/eks: builds each with kustomize, substitutes the variables the app's
# Flux Kustomization does, with flux envsubst --strict, so a variable without a value or a default fails, and
# validates the result against the Kubernetes schemas with kubeconform. Checks every StatefulSet has
# podManagementPolicy: Parallel, so a new image tag replaces a pod stuck pulling an image, see deploy/kind/README.md.
# Checks the apps' pods, SCRAPED, have the prometheus.io annotations the cluster's collector scrapes their metrics by,
# with a port one of their containers has, and that no Service exposes the Spring apps' management port, 8081, so the
# ingress can't serve their health checks and metrics.
# Run by CI, see .github/workflows/ci.yaml
# Usage: bin/check-deploy.sh [<folder>...], default deploy/kind deploy/eks. Needs kubectl, flux, kubeconform and yq
# Version: 1.2

set -euo pipefail

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" &>/dev/null && pwd)
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

if [[ $# -eq 0 ]]; then
    set -- deploy/kind deploy/eks
fi

# What the app's Kustomization substitutes: its name and namespace, and the cluster-config ConfigMap's settings. The
# app's config, e.g. votersPeople, has defaults in the manifests, or comes from its ConfigMap
export appName=voters nameSpace=voters dnsSuffix=kubernetes.local.internal ingressClassName=traefik storageClass=standard

# The apps whose metrics the cluster's collector scrapes, see the apps' pod templates' prometheus.io annotations
SCRAPED="voters-api sim-api election-manager sim-manager sim-worker"
MANAGEMENT_PORT=8081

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
    for app in ${SCRAPED}; do
        workload="select((.kind == \"Deployment\" or .kind == \"StatefulSet\") and .metadata.name == \"${app}\")"
        scrape="$(yq -N "${workload} | .spec.template.metadata.annotations[\"prometheus.io/scrape\"]" "${WORK}/substituted.yaml")"
        port="$(yq -N "${workload} | .spec.template.metadata.annotations[\"prometheus.io/port\"]" "${WORK}/substituted.yaml")"
        ports="$(yq -N "${workload} | .spec.template.spec.containers[].ports[].containerPort" "${WORK}/substituted.yaml")"
        if [[ "${scrape}" != "true" ]]; then
            echo "${app}'s pods need the annotation prometheus.io/scrape: \"true\", so its metrics are collected" >&2
            exit 1
        fi
        if ! grep -qx -- "${port}" <<< "${ports}"; then
            echo "${app}'s prometheus.io/port annotation, ${port}, isn't one of its containers' ports: ${ports//$'\n'/ }" >&2
            exit 1
        fi
    done
    exposed="$(yq -N "select(.kind == \"Service\" and (.spec.ports[] | .port == ${MANAGEMENT_PORT} or .targetPort == ${MANAGEMENT_PORT} or .targetPort == \"management\")) | .metadata.name" \
        "${WORK}/substituted.yaml")"
    if [[ -n "${exposed}" ]]; then
        echo "These Services expose the management port, ${MANAGEMENT_PORT}, its health checks and metrics mustn't be public: ${exposed//$'\n'/ }" >&2
        exit 1
    fi
done
