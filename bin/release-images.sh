#!/usr/bin/env bash

# Completes a release for CD, .github/workflows/cd.yaml: makes sure every voters image has the release tag, and
# that voters-api's tag, the one Flux image automation watches in pc-dae-gitops/aws-eks-voters, appears last, so a
# release tag on voters-api means all six images can be pulled at that tag.
# - An image CD built for this release (--built) must already have the tag, the images job pushed it.
# - An image CD didn't build, as the release didn't change it, keeps the tag if it has it, otherwise its latest
#   earlier x.y.z release, from Docker Hub's API, is copied to the tag, with docker buildx imagetools create.
# - voters-api goes last: CD's images job pushes it under --staged, a pre-release tag Flux ignores, when it built it,
#   and this copies that to the tag. When CD didn't build it, it is handled like the other images, but last.
# - Then it checks that all six images have the tag, and fails if one doesn't.
# Needs docker with buildx, logged in to push, curl and yq. HUB_API sets Docker Hub's API, for the tests.
# Usage: bin/release-images.sh --registry docker.io/<namespace> --tag <x.y.z> [--built <image,...>] [--staged <tag>]
# Version: 1.0

set -euo pipefail

IMAGES=(voters-db voters-loader voters-election-manager voters-sim-engine voters-sim-api voters-api)
HUB_API="${HUB_API:-https://hub.docker.com/v2}"
RELEASE_REGEX='^[0-9]+\.[0-9]+\.[0-9]+$'

function usage() {
    echo "usage: ${0} --registry docker.io/<namespace> --tag <x.y.z> [--built <image,...>] [--staged <tag>]" >&2
    exit 1
}

REGISTRY=""
TAG=""
BUILT=""
STAGED=""
while [[ $# -gt 0 ]]; do
    case "$1" in
        --registry) REGISTRY="${2:-}"; shift 2 ;;
        --tag) TAG="${2:-}"; shift 2 ;;
        --built) BUILT="${2:-}"; shift 2 ;;
        --staged) STAGED="${2:-}"; shift 2 ;;
        *) usage ;;
    esac
done

if [[ -z "${REGISTRY}" || -z "${TAG}" ]]; then
    usage
fi
if [[ ! "${TAG}" =~ ${RELEASE_REGEX} ]]; then
    echo "${TAG} isn't a release, x.y.z" >&2
    exit 1
fi
if [[ "${REGISTRY}" != docker.io/* ]]; then
    echo "${REGISTRY} isn't on Docker Hub, docker.io/<namespace>, the earlier releases come from its API" >&2
    exit 1
fi
NAMESPACE="${REGISTRY#docker.io/}"

function built() {
    [[ ",${BUILT}," == *",$1,"* ]]
}

function exists() {
    docker buildx imagetools inspect "${REGISTRY}/$1:$2" > /dev/null 2>&1
}

# The image's latest x.y.z release before TAG, from Docker Hub's API, which pages its tags
function previous_release() {
    local image="$1" url tags="" page
    url="${HUB_API}/namespaces/${NAMESPACE}/repositories/${image}/tags?page_size=100"
    while [[ -n "${url}" && "${url}" != "null" ]]; do
        page="$(curl -sSfL "${url}")" || return 1
        tags+="$(yq -p json -r '.results[].name' <<<"${page}")"$'\n'
        url="$(yq -p json -r '.next' <<<"${page}")"
    done
    # The release tags and TAG, in version order, the one before TAG
    { grep -E "${RELEASE_REGEX}" <<<"${tags}" || true; echo "${TAG}"; } | sort -uV \
        | awk -v tag="${TAG}" '$0 == tag { print previous; exit } { previous = $0 }'
}

function copy() {
    local image="$1" from="$2"
    echo "Copying ${REGISTRY}/${image}:${from} to ${REGISTRY}/${image}:${TAG}"
    docker buildx imagetools create -t "${REGISTRY}/${image}:${TAG}" "${REGISTRY}/${image}:${from}"
}

failures=0
for image in "${IMAGES[@]}"; do
    if [[ "${image}" == "voters-api" ]] && built voters-api; then
        if [[ -z "${STAGED}" ]] || ! exists voters-api "${STAGED}"; then
            echo "::error::CD built voters-api, but ${REGISTRY}/voters-api:${STAGED:-<no --staged tag>} isn't there"
            failures=$((failures + 1))
        elif [[ "${failures}" -gt 0 ]]; then
            echo "::error::Not releasing ${REGISTRY}/voters-api:${TAG}, ${failures} other images don't have the tag"
        else
            copy voters-api "${STAGED}" || failures=$((failures + 1))
        fi
        continue
    fi
    if exists "${image}" "${TAG}"; then
        echo "${REGISTRY}/${image}:${TAG} is there"
        continue
    fi
    if built "${image}"; then
        echo "::error::CD built ${image}, but ${REGISTRY}/${image}:${TAG} isn't there"
        failures=$((failures + 1))
        continue
    fi
    if [[ "${image}" == "voters-api" && "${failures}" -gt 0 ]]; then
        echo "::error::Not releasing ${REGISTRY}/voters-api:${TAG}, ${failures} other images don't have the tag"
        continue
    fi
    if ! from="$(previous_release "${image}")" || [[ -z "${from}" ]]; then
        echo "::error::${image} has no ${TAG} and no earlier release to copy to it"
        failures=$((failures + 1))
        continue
    fi
    copy "${image}" "${from}" || failures=$((failures + 1))
done

# Every image must have the tag now
for image in "${IMAGES[@]}"; do
    if ! exists "${image}" "${TAG}"; then
        echo "::error::${REGISTRY}/${image}:${TAG} isn't there, the release is incomplete"
        failures=$((failures + 1))
    fi
done

if [[ "${failures}" -gt 0 ]]; then
    exit 1
fi
echo "All ${#IMAGES[@]} images have ${TAG}, voters-api's last"
