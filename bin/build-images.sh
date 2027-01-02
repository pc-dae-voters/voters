#!/usr/bin/env bash

# Build the voters-api, voters-db, voters-loader, voters-election-manager, voters-sim-engine, voters-sim-api, voters-mcp
# and voters-chat images and push them to the kind cluster's local registry, or another
# registry, e.g. Docker Hub for the EKS cluster
# Version: 1.6
# Author: Paul Carlton (mailto:paul.carlton@dae.mn)

set -euo pipefail

function usage() {
    echo "usage: ${0} [--tag <tag>] [--registry <registry>] [--platform <platforms>] [--images <images>]" >&2
    echo "       [--restart] [--debug]" >&2
    echo "This script builds the voters-api image, the API and web UI, the voters-db image, PostgreSQL with the" >&2
    echo "voters schema, the voters-loader image, the loaders, which load the data mounted in its Job, and the election" >&2
    echo "manager's, simulator's, MCP server's and chat service's images, and pushes them to the kind cluster's local registry, see" >&2
    echo "deploy/kind/README.md. CD pushes them to Docker Hub, as this does for the EKS cluster's voters-api image:" >&2
    echo "  ${0} --registry docker.io/paulcarltondae --platform linux/amd64,linux/arm64 --images voters-api" >&2
    echo "  --tag <tag>             Image tag, default the voters-api version in voters-api/pom.xml" >&2
    echo "  --registry <registry>   Registry, default localhost:\${KIND_REGISTRY_PORT:-5001}" >&2
    echo "  --platform <platforms>  Comma separated platforms to build a multi-platform image for, e.g." >&2
    echo "                          linux/amd64,linux/arm64, default this machine's" >&2
    echo "  --images <images>       Comma separated images to build, default voters-api,voters-db,voters-loader," >&2
    echo "                          voters-election-manager,voters-sim-engine,voters-sim-api,voters-mcp,voters-chat" >&2
    echo "  --restart              Delete the pods that use the built images, in the voters namespace, to use them" >&2
    echo "  --dry-run              Check each image's Dockerfile and Go command exist, and print the docker commands" >&2
    echo "                          instead of running them, see tests/bin/build-images-test.sh" >&2
    echo "  --debug                Enable debug mode (set -x)" >&2
    exit 1
}

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" &>/dev/null && pwd)
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

# The version element follows voters-api's artifactId in its pom.xml
TAG="$(sed -n '/<artifactId>voters-api<\/artifactId>/{n;s:.*<version>\(.*\)</version>.*:\1:p;}' "${ROOT_DIR}/voters-api/pom.xml")"
REGISTRY="localhost:${KIND_REGISTRY_PORT:-5001}"
PLATFORM=""
IMAGES="voters-api,voters-db,voters-loader,voters-election-manager,voters-sim-engine,voters-sim-api,voters-mcp,voters-chat"
RESTART=false
DRY_RUN=false
NAMESPACE="voters"

while [[ $# -gt 0 ]]; do
    case "$1" in
        --tag) TAG="$2"; shift 2 ;;
        --registry) REGISTRY="$2"; shift 2 ;;
        --platform) PLATFORM="$2"; shift 2 ;;
        --images) IMAGES="$2"; shift 2 ;;
        --restart) RESTART=true; shift ;;
        --dry-run) DRY_RUN=true; shift ;;
        --debug) set -x; shift ;;
        --help) usage ;;
        *) echo "Unknown argument: $1" >&2; usage ;;
    esac
done

if [[ -z "${TAG}" ]]; then
    echo "Can't read the voters-api version from voters-api/pom.xml, use --tag" >&2
    exit 1
fi

IFS=, read -r -a images <<<"${IMAGES}"
for image in "${images[@]}"; do
    case "${image}" in
        voters-api|voters-db|voters-loader|voters-election-manager|voters-sim-engine|voters-sim-api|voters-mcp|voters-chat) ;;
        *) echo "Unknown image ${image}" >&2; usage ;;
    esac
done

for image in "${images[@]}"; do
    build_args=()
    context="${ROOT_DIR}"
    case "${image}" in
        voters-api) dockerfile="voters-api/Dockerfile" ;;
        # The Go images, each built from go/Dockerfile with its command, go/cmd/<command>, but voters-chat, from
        # go/chat.Dockerfile, which adds Claude Code
        voters-election-manager|voters-sim-engine|voters-mcp|voters-chat)
            dockerfile="go/Dockerfile"
            case "${image}" in
                voters-election-manager) command=election-manager ;;
                voters-sim-engine) command=sim-engine ;;
                voters-mcp) command=voters-mcp ;;
                voters-chat) command=voters-chat; dockerfile="go/chat.Dockerfile" ;;
            esac
            if [[ ! -d "${ROOT_DIR}/go/cmd/${command}" ]]; then
                echo "${image}'s command, go/cmd/${command}, doesn't exist" >&2
                exit 1
            fi
            context="${ROOT_DIR}/go"
            build_args=(--build-arg "CMD=${command}" --build-arg "VERSION=${TAG}") ;;
        voters-sim-api) dockerfile="simulator/Dockerfile" ;;
        voters-db) dockerfile="db/Dockerfile" ;;
        voters-loader) dockerfile="db/loader.Dockerfile" ;;
    esac
    if [[ ! -f "${ROOT_DIR}/${dockerfile}" ]]; then
        echo "${image}'s Dockerfile, ${dockerfile}, doesn't exist" >&2
        exit 1
    fi
    echo "Building ${REGISTRY}/${image}:${TAG}${PLATFORM:+ for ${PLATFORM}}"
    if [[ "${DRY_RUN}" == "true" ]]; then
        relative="${context#"${ROOT_DIR}"}"
        relative="${relative#/}"
        echo "docker build -f ${dockerfile} ${build_args[*]+${build_args[*]} }-t ${REGISTRY}/${image}:${TAG} ${relative:-.}"
    elif [[ -n "${PLATFORM}" ]]; then
        # A multi-platform image is pushed by the build, it can't be loaded into the local image store
        docker buildx build --platform "${PLATFORM}" --push -f "${ROOT_DIR}/${dockerfile}" ${build_args[@]+"${build_args[@]}"} \
            -t "${REGISTRY}/${image}:${TAG}" "${context}"
    else
        docker build -f "${ROOT_DIR}/${dockerfile}" ${build_args[@]+"${build_args[@]}"} -t "${REGISTRY}/${image}:${TAG}" "${context}"
        docker push "${REGISTRY}/${image}:${TAG}"
    fi
done

if [[ "${RESTART}" == "true" && "${DRY_RUN}" != "true" ]]; then
    # Deletes the pods that use the built images, so they start with them, as they pull their images on every start.
    # Not kubectl rollout restart, Flux undoes its annotation, rolling them out again. voters-db isn't restarted, it
    # keeps its data, nor the loader Job
    for image in "${images[@]}"; do
        case "${image}" in
            voters-api) apps=(voters-api) ;;
            voters-election-manager) apps=(election-manager) ;;
            voters-sim-engine) apps=(sim-manager sim-worker) ;;
            voters-sim-api) apps=(sim-api) ;;
            voters-mcp) apps=(voters-mcp) ;;
            voters-chat) apps=(voters-chat) ;;
            *) apps=() ;;
        esac
        for app in ${apps[@]+"${apps[@]}"}; do
            kubectl delete pod -n "${NAMESPACE}" -l "app=${app}" --wait=false
        done
    done
fi
