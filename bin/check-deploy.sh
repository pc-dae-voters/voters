#!/usr/bin/env bash

# Checks the manifests in deploy/kind and deploy/eks: builds each with kustomize, substitutes the variables the app's
# Flux Kustomization does, with flux envsubst --strict, so a variable without a value or a default fails, and
# validates the result against the Kubernetes schemas with kubeconform. Checks every StatefulSet has
# podManagementPolicy: Parallel, so a new image tag replaces a pod stuck pulling an image, see deploy/kind/README.md.
# Checks the apps' pods, SCRAPED, have the prometheus.io annotations the cluster's collector scrapes their metrics by,
# with a port one of their containers has, and that no Service exposes the Spring apps' management port, 8081, so the
# ingress can't serve their health checks and metrics. Checks the apps' tracing settings, see deploy/tracing: each
# has TRACING_ENABLED and the booleans and numbers from the app's config ConfigMap, and the Spring apps have the New
# Relic agent's settings, with the licence key from the optional newrelic-key secret. Checks every Deployment and
# StatefulSet that reads the app's config ConfigMap or the newrelic-key secret has Reloader's annotation for it, so
# Reloader rolls its pods when it changes, as the apps only read them when they start. Checks every voters image's tag
# follows its own variable, IMAGE_TAGS, falling back to votersImageTag, so Flux image automation in the cluster
# repository can raise each image's tag when that image is released, see deploy/kind/README.md.
# Run by CI, see .github/workflows/ci.yaml
# Usage: bin/check-deploy.sh [<folder>...], default deploy/kind deploy/eks. Needs kubectl, flux, kubeconform and yq
# Version: 1.6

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
# The apps that send traces, and those that can load the New Relic Java agent
TRACED="${SCRAPED}"
NEW_RELIC="voters-api sim-api"
MANAGEMENT_PORT=8081
# Each voters image's tag variable, which falls back to votersImageTag
IMAGE_TAGS="voters-api=votersApiImageTag voters-db=votersDbImageTag voters-loader=votersLoaderImageTag
voters-election-manager=votersElectionManagerImageTag voters-sim-engine=votersSimEngineImageTag
voters-sim-api=votersSimApiImageTag"

# The tag each voters image in $1 has, as <image>=<tag> lines
function voters_image_tags() {
    yq -N '.. | select(tag == "!!map" and has("image")) | .image' "$1" | sed -n 's|^.*/\(voters-[^:/]*\):\(.*\)$|\1=\2|p' | sort -u
}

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
    # The app's config is in the app-vars-<app> ConfigMap the cluster repository's apps ResourceSet makes, an optional
    # reference to any other name silently reads nothing, so every ConfigMap reference must be to it or to a ConfigMap
    # the manifests make
    known="$(printf 'app-vars-%s\n' "${appName}"; yq -N 'select(.kind == "ConfigMap") | .metadata.name' "${WORK}/substituted.yaml")"
    refs="$(yq -N '.. | select(has("configMapKeyRef")) | .configMapKeyRef.name' "${WORK}/substituted.yaml" | sort -u)"
    for ref in ${refs}; do
        if ! grep -qx -- "${ref}" <<< "${known}"; then
            echo "A configMapKeyRef names ${ref}, which is neither the app's config ConfigMap, app-vars-${appName}, nor one the manifests make" >&2
            exit 1
        fi
    done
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
    for app in ${TRACED}; do
        env=".spec.template.spec.containers[0].env[]"
        workload="select((.kind == \"Deployment\" or .kind == \"StatefulSet\") and .metadata.name == \"${app}\")"
        from_config="$(yq -N "${workload} | ${env} | select(.name == \"TRACING_ENABLED\") | .valueFrom.configMapKeyRef | .name + \"/\" + .key + \"/\" + (.optional | tostring)" \
            "${WORK}/substituted.yaml")"
        if [[ "${from_config}" != "app-vars-${appName}/votersTracing/true" ]]; then
            echo "${app}'s TRACING_ENABLED must come from the optional key votersTracing of app-vars-${appName}, see deploy/tracing, not ${from_config:-nothing}" >&2
            exit 1
        fi
        endpoint="$(yq -N "${workload} | ${env} | select(.name == \"OTEL_EXPORTER_OTLP_ENDPOINT\") | .value" "${WORK}/substituted.yaml")"
        if [[ ! "${endpoint}" =~ ^https?://[^/]+:[0-9]+$ ]]; then
            echo "${app}'s OTEL_EXPORTER_OTLP_ENDPOINT, ${endpoint:-none}, must be a collector's http://<host>:<port>" >&2
            exit 1
        fi
    done
    for app in ${NEW_RELIC}; do
        workload="select(.kind == \"Deployment\" and .metadata.name == \"${app}\")"
        key="$(yq -N "${workload} | .spec.template.spec.containers[0].env[] | select(.name == \"NEW_RELIC_LICENSE_KEY\") | .valueFrom.secretKeyRef | .name + \"/\" + .key + \"/\" + (.optional | tostring)" \
            "${WORK}/substituted.yaml")"
        enabled="$(yq -N "${workload} | .spec.template.spec.containers[0].env[] | select(.name == \"NEW_RELIC_AGENT_ENABLED\") | .valueFrom.configMapKeyRef.key" \
            "${WORK}/substituted.yaml")"
        name="$(yq -N "${workload} | .spec.template.spec.containers[0].env[] | select(.name == \"NEW_RELIC_APP_NAME\") | .value" \
            "${WORK}/substituted.yaml")"
        if [[ "${key}" != "newrelic-key/licenseKey/true" || "${enabled}" != "votersNewRelic" || "${name}" != "${app}" ]]; then
            echo "${app} needs NEW_RELIC_LICENSE_KEY from the optional newrelic-key secret's licenseKey, not ${key:-nothing}, NEW_RELIC_AGENT_ENABLED from votersNewRelic, not ${enabled:-nothing}, and NEW_RELIC_APP_NAME ${app}, not ${name:-nothing}, see deploy/tracing" >&2
            exit 1
        fi
    done
    # Reloader rolls a workload's pods when a ConfigMap or Secret its annotations name changes, see deploy/tracing
    for workload in $(yq -N 'select(.kind == "Deployment" or .kind == "StatefulSet") | .kind + "/" + .metadata.name' "${WORK}/substituted.yaml"); do
        select="select(.kind + \"/\" + .metadata.name == \"${workload}\")"
        for reloaded in "configmap app-vars-${appName} configMapKeyRef configMapRef" "secret newrelic-key secretKeyRef secretRef"; do
            read -r type name key_ref env_ref <<< "${reloaded}"
            reads="$(yq -N "${select} | .spec.template.spec | .. | select(has(\"${key_ref}\") or has(\"${env_ref}\")) | (.${key_ref}.name // .${env_ref}.name)" \
                "${WORK}/substituted.yaml")"
            annotation="$(yq -N "${select} | .metadata.annotations[\"${type}.reloader.stakater.com/reload\"] // \"\"" "${WORK}/substituted.yaml")"
            if grep -qx -- "${name}" <<< "${reads}" && ! tr ',' '\n' <<< "${annotation}" | tr -d ' ' | grep -qx -- "${name}"; then
                echo "${workload} reads the ${type} ${name}, so it needs the annotation ${type}.reloader.stakater.com/reload: ${name}, see deploy/tracing, so Reloader rolls its pods when it changes, not ${annotation:-none}" >&2
                exit 1
            fi
        done
    done
    # Each voters image follows its own tag variable, and without it votersImageTag
    tag_vars=()
    for pair in ${IMAGE_TAGS}; do tag_vars+=("${pair#*=}=own-${pair%%=*}"); done
    env "${tag_vars[@]}" flux envsubst --strict < "${WORK}/built.yaml" > "${WORK}/own-tags.yaml"
    votersImageTag=shared flux envsubst --strict < "${WORK}/built.yaml" > "${WORK}/shared-tag.yaml"
    for line in $(voters_image_tags "${WORK}/own-tags.yaml"); do
        image="${line%%=*}"
        variable="$(tr -s ' \n' '\n' <<< "${IMAGE_TAGS}" | sed -n "s/^${image}=//p")"
        if [[ -z "${variable}" ]]; then
            echo "${image} has no tag variable in bin/check-deploy.sh's IMAGE_TAGS, add one for Flux image automation" >&2
            exit 1
        fi
        if [[ "${line}" != "${image}=own-${image}" ]]; then
            echo "${image}'s tag must be \${${variable}:=\${votersImageTag:=0.0.1}}, so its own variable sets it, not ${line#*=}" >&2
            exit 1
        fi
    done
    for line in $(voters_image_tags "${WORK}/shared-tag.yaml"); do
        if [[ "${line#*=}" != "shared" ]]; then
            echo "${line%%=*}'s tag must fall back to votersImageTag, not ${line#*=}" >&2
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
