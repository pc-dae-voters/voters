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
# StatefulSet that reads keys of the app's config ConfigMap has them in its pod template's voters.pc-dae/settings
# annotation, so a change to one rolls its pods, and only a change to one it reads, and that every one that reads the
# newrelic-key secret has Reloader's annotation for it, so Reloader rolls its pods when it changes, as the apps only
# read them when they start, see deploy/tracing. Checks every voters image's tag
# follows its own variable, IMAGE_TAGS, falling back to votersImageTag, so Flux image automation in the cluster
# repository can raise each image's tag when that image is released, see deploy/kind/README.md. Checks the Spring
# apps, SPRING, request at least SPRING_CPU of CPU and their startup probes allow SPRING_STARTUP seconds, so they start
# on a busy node, where CPU is shared by requests, rather than being killed and starting again, see #60, and have at
# least their SPRING_MEMORY limit, and a memory request no more than it, so their working set, heap, non-heap, the New
# Relic agent and native memory, stays below the cluster's KubeContainerMemoryHigh alert, 70% of the limit, see #55, #62.
# Run by CI, see .github/workflows/ci.yaml
# Usage: bin/check-deploy.sh [<folder>...], default deploy/kind deploy/eks. Needs kubectl, flux, kubeconform and yq
# Version: 1.11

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
SCRAPED="voters-api sim-api election-manager sim-manager sim-worker voters-mcp voters-chat"
# The apps that send traces, and those that can load the New Relic Java agent
TRACED="${SCRAPED}"
NEW_RELIC="voters-api sim-api"
MANAGEMENT_PORT=8081
# The Spring apps, their least CPU request, in millicores, and the least time their startup probes allow, in seconds
SPRING="voters-api sim-api"
SPRING_CPU=100
SPRING_STARTUP=300
# Each Spring app's least memory limit, in Mi, from its measured working set with the New Relic agent, #55, #62
SPRING_MEMORY="voters-api=1024 sim-api=768"
# Each voters image's tag variable, which falls back to votersImageTag
IMAGE_TAGS="voters-api=votersApiImageTag voters-db=votersDbImageTag voters-loader=votersLoaderImageTag
voters-election-manager=votersElectionManagerImageTag voters-sim-engine=votersSimEngineImageTag
voters-sim-api=votersSimApiImageTag voters-mcp=votersMcpImageTag voters-chat=votersChatImageTag"

# A CPU quantity, e.g. 250m, 0.5 or 2, in millicores, or nothing when it isn't one
function millicores() {
    if [[ "$1" =~ ^[0-9]+m$ ]]; then
        echo "${1%m}"
    elif [[ "$1" =~ ^[0-9]*\.?[0-9]+$ ]]; then
        awk -v cpu="$1" 'BEGIN { printf "%d\n", cpu * 1000 }'
    fi
}

# A memory quantity, e.g. 768Mi, 1Gi, 1G or 536870912, in Mi, rounded down, or nothing when it isn't one
function mebibytes() {
    local value unit
    if [[ "$1" =~ ^([0-9]+)(Ki|Mi|Gi|Ti|k|M|G|T)?$ ]]; then
        value="${BASH_REMATCH[1]}" unit="${BASH_REMATCH[2]}"
        case "${unit}" in
            Ki) echo $((value / 1024)) ;;
            Mi) echo "${value}" ;;
            Gi) echo $((value * 1024)) ;;
            Ti) echo $((value * 1024 * 1024)) ;;
            k) echo $((value * 1000 / 1048576)) ;;
            M) echo $((value * 1000000 / 1048576)) ;;
            G) echo $((value * 1000000000 / 1048576)) ;;
            T) echo $((value * 1000000000000 / 1048576)) ;;
            *) echo $((value / 1048576)) ;;
        esac
    fi
}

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
    for app in ${SPRING}; do
        container="select(.kind == \"Deployment\" and .metadata.name == \"${app}\") | .spec.template.spec.containers[0]"
        cpu="$(yq -N "${container} | .resources.requests.cpu" "${WORK}/substituted.yaml")"
        cpu_m="$(millicores "${cpu}")"
        if [[ -z "${cpu_m}" || "${cpu_m}" -lt "${SPRING_CPU}" ]]; then
            echo "${app} requests ${cpu:-no} CPU, a JVM needs at least ${SPRING_CPU}m to start within its startup probe on a busy node, which shares CPU by requests, see #60" >&2
            exit 1
        fi
        period="$(yq -N "${container} | .startupProbe.periodSeconds" "${WORK}/substituted.yaml")"
        threshold="$(yq -N "${container} | .startupProbe.failureThreshold" "${WORK}/substituted.yaml")"
        startup=0
        if [[ "${period}" =~ ^[0-9]+$ && "${threshold}" =~ ^[0-9]+$ ]]; then
            startup=$((period * threshold))
        fi
        if [[ "${startup}" -lt "${SPRING_STARTUP}" ]]; then
            echo "${app}'s startup probe allows ${startup} seconds, its periodSeconds, ${period}, × failureThreshold, ${threshold}, set both, it needs at least ${SPRING_STARTUP}s to start on a busy node, see #60" >&2
            exit 1
        fi
        least="$(tr ' ' '\n' <<< "${SPRING_MEMORY}" | sed -n "s/^${app}=//p")"
        limit="$(yq -N "${container} | .resources.limits.memory" "${WORK}/substituted.yaml")"
        request="$(yq -N "${container} | .resources.requests.memory" "${WORK}/substituted.yaml")"
        limit_mi="$(mebibytes "${limit}")"
        request_mi="$(mebibytes "${request}")"
        if [[ -z "${limit_mi}" || "${limit_mi}" -lt "${least}" ]]; then
            echo "${app}'s memory limit is ${limit:-not set}, it needs at least ${least}Mi so its working set with the New Relic agent stays below the KubeContainerMemoryHigh alert, 70% of the limit, see #55, #62" >&2
            exit 1
        fi
        if [[ -z "${request_mi}" || "${request_mi}" -gt "${limit_mi}" ]]; then
            echo "${app}'s memory request, ${request:-not set}, must be set and no more than its limit, ${limit}" >&2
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
    # A workload's pods roll when a key of the app's config ConfigMap they read changes, as Flux substitutes it into
    # their pod template's voters.pc-dae/settings annotation, see deploy/tracing. Substitute each key the manifests
    # read with a value of its own, and check each workload's annotation has <key>=<that value> for every key it reads
    config_keys="$(yq -N ".. | select(has(\"configMapKeyRef\")) | select(.configMapKeyRef.name == \"app-vars-${appName}\") | .configMapKeyRef.key" \
        "${WORK}/substituted.yaml" | sort -u)"
    key_vars=()
    for key in ${config_keys}; do key_vars+=("${key}=set-${key}"); done
    env "${key_vars[@]}" flux envsubst --strict < "${WORK}/built.yaml" > "${WORK}/settings.yaml"
    for workload in $(yq -N 'select(.kind == "Deployment" or .kind == "StatefulSet") | .kind + "/" + .metadata.name' "${WORK}/settings.yaml"); do
        select="select(.kind + \"/\" + .metadata.name == \"${workload}\")"
        whole="$(yq -N "${select} | .spec.template.spec | .. | select(has(\"configMapRef\")) | .configMapRef.name" "${WORK}/settings.yaml")"
        if grep -qx -- "app-vars-${appName}" <<< "${whole}"; then
            echo "${workload} reads all of app-vars-${appName} with envFrom, read the keys it needs with configMapKeyRef, so its voters.pc-dae/settings annotation can name them, see deploy/tracing" >&2
            exit 1
        fi
        reads="$(yq -N "${select} | .spec.template.spec | .. | select(has(\"configMapKeyRef\")) | select(.configMapKeyRef.name == \"app-vars-${appName}\") | .configMapKeyRef.key" \
            "${WORK}/settings.yaml" | sort -u)"
        annotation="$(yq -N "${select} | .spec.template.metadata.annotations[\"voters.pc-dae/settings\"] // \"\"" "${WORK}/settings.yaml")"
        for key in ${reads}; do
            if ! tr ',' '\n' <<< "${annotation}" | grep -qx -- "${key}=set-${key}"; then
                echo "${workload} reads ${key} from app-vars-${appName}, so its pod template's voters.pc-dae/settings annotation needs ${key}=\${${key}:=}, see deploy/tracing, so its pods roll when it changes, not ${annotation:-none}" >&2
                exit 1
            fi
        done
    done
    # Reloader rolls a workload's pods when the newrelic-key secret its annotation names changes, see deploy/tracing
    for workload in $(yq -N 'select(.kind == "Deployment" or .kind == "StatefulSet") | .kind + "/" + .metadata.name' "${WORK}/substituted.yaml"); do
        select="select(.kind + \"/\" + .metadata.name == \"${workload}\")"
        name=newrelic-key
        reads="$(yq -N "${select} | .spec.template.spec | .. | select(has(\"secretKeyRef\") or has(\"secretRef\")) | (.secretKeyRef.name // .secretRef.name)" \
            "${WORK}/substituted.yaml")"
        annotation="$(yq -N "${select} | .metadata.annotations[\"secret.reloader.stakater.com/reload\"] // \"\"" "${WORK}/substituted.yaml")"
        if grep -qx -- "${name}" <<< "${reads}" && ! tr ',' '\n' <<< "${annotation}" | tr -d ' ' | grep -qx -- "${name}"; then
            echo "${workload} reads the secret ${name}, so it needs the annotation secret.reloader.stakater.com/reload: ${name}, see deploy/tracing, so Reloader rolls its pods when it changes, not ${annotation:-none}" >&2
            exit 1
        fi
        # Reloader would roll every app on any change to the app's config ConfigMap, e.g. one image's tag
        if yq -N -e "${select} | .metadata.annotations | has(\"configmap.reloader.stakater.com/reload\")" "${WORK}/substituted.yaml" > /dev/null 2>&1; then
            echo "${workload} has Reloader's configmap.reloader.stakater.com/reload annotation, which rolls its pods on any change to the ConfigMap, e.g. another image's tag, use the voters.pc-dae/settings annotation, see deploy/tracing" >&2
            exit 1
        fi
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
