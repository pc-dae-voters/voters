#!/usr/bin/env bash

# Build the voters-api, voters-db, voters-loader, voters-election-manager, voters-sim-engine and voters-sim-api images and push them to the kind cluster's local registry, or another
# registry, e.g. Docker Hub for the EKS cluster
# Version: 1.2
# Author: Paul Carlton (mailto:paul.carlton@dae.mn)

set -euo pipefail

function usage() {
    echo "usage: ${0} [--tag <tag>] [--registry <registry>] [--platform <platforms>] [--images <images>]" >&2
    echo "       [--data-folder <path>] [--address-files <n>] [--names-sample <n>] [--restart] [--debug]" >&2
    echo "This script builds the voters-api image, the API and web UI, the voters-db image, PostgreSQL with the" >&2
    echo "voters schema, and the voters-loader image, the loaders and a subset of the data, and pushes them to the kind" >&2
    echo "cluster's local registry, see deploy/kind/README.md. The EKS cluster uses the voters-api image on Docker Hub:" >&2
    echo "  ${0} --registry docker.io/paulcarltondae --platform linux/amd64,linux/arm64 --images voters-api" >&2
    echo "  --tag <tag>             Image tag, default the voters-api version in voters-api/pom.xml" >&2
    echo "  --registry <registry>   Registry, default localhost:\${KIND_REGISTRY_PORT:-5001}" >&2
    echo "  --platform <platforms>  Comma separated platforms to build a multi-platform image for, e.g." >&2
    echo "                          linux/amd64,linux/arm64, default this machine's" >&2
    echo "  --images <images>       Comma separated images to build, default voters-api,voters-db,voters-loader," >&2
    echo "                          voters-election-manager,voters-sim-engine,voters-sim-api" >&2
    echo "  --data-folder <path>   The data folder the subset is taken from, default ../data" >&2
    echo "  --address-files <n>    The number of address files in the subset, about 1000 addresses each, default 5" >&2
    echo "  --names-sample <n>     One in <n> of the names in names/data/GB.csv are in the subset, the other countries'" >&2
    echo "                         names aren't, default 200" >&2
    echo "  --restart              Restart the workloads that use the built images, in the voters namespace, to use them" >&2
    echo "  --debug                Enable debug mode (set -x)" >&2
    exit 1
}

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" &>/dev/null && pwd)
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

# The version element follows voters-api's artifactId in its pom.xml
TAG="$(sed -n '/<artifactId>voters-api<\/artifactId>/{n;s:.*<version>\(.*\)</version>.*:\1:p;}' "${ROOT_DIR}/voters-api/pom.xml")"
REGISTRY="localhost:${KIND_REGISTRY_PORT:-5001}"
PLATFORM=""
IMAGES="voters-api,voters-db,voters-loader,voters-election-manager,voters-sim-engine,voters-sim-api"
DATA_FOLDER="${ROOT_DIR}/../data"
ADDRESS_FILES=5
NAMES_SAMPLE=200
RESTART=false
NAMESPACE="voters"

while [[ $# -gt 0 ]]; do
    case "$1" in
        --tag) TAG="$2"; shift 2 ;;
        --registry) REGISTRY="$2"; shift 2 ;;
        --platform) PLATFORM="$2"; shift 2 ;;
        --images) IMAGES="$2"; shift 2 ;;
        --data-folder) DATA_FOLDER="$2"; shift 2 ;;
        --address-files) ADDRESS_FILES="$2"; shift 2 ;;
        --names-sample) NAMES_SAMPLE="$2"; shift 2 ;;
        --restart) RESTART=true; shift ;;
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
        voters-api|voters-db|voters-loader|voters-election-manager|voters-sim-engine|voters-sim-api) ;;
        *) echo "Unknown image ${image}" >&2; usage ;;
    esac
done

# The data subset in the voters-loader image, the loaders insert a row at a time, so the full data takes hours to load
function build_data_subset() {
    for file in parl_constituencies_2025.csv postcodes_with_con.csv 2024-results-by-constituency.csv names/data/GB.csv \
        addresses/addresses-1.csv; do
        if [[ ! -f "${DATA_FOLDER}/${file}" ]]; then
            echo "${DATA_FOLDER}/${file} does not exist, use --data-folder" >&2
            exit 1
        fi
    done

    # The constituency postcodes are those of the subset's addresses, plus up to 20 in every constituency, so
    # db/top-up-constituencies.py can give every constituency voters at real postcodes
    SUBSET="$(mktemp -d)"
    trap 'rm -rf "${SUBSET}"' EXIT
    echo "Creating the data subset, ${ADDRESS_FILES} address files and one in ${NAMES_SAMPLE} GB names"
    mkdir -p "${SUBSET}/addresses" "${SUBSET}/names/data"
    cp "${DATA_FOLDER}/parl_constituencies_2025.csv" "${DATA_FOLDER}/2024-results-by-constituency.csv" "${SUBSET}/"
    # The known test people, see db/load-test-people.py, their postcodes are added to the subset's
    : > "${SUBSET}/test-people-postcodes.csv"
    if [[ -f "${DATA_FOLDER}/test-people.json" ]]; then
        cp "${DATA_FOLDER}/test-people.json" "${SUBSET}/"
        python3 -c 'import json, sys; [print("x," + a["postcode"]) for a in json.load(open(sys.argv[1]))["addresses"].values()]' \
            "${DATA_FOLDER}/test-people.json" > "${SUBSET}/test-people-postcodes.csv"
    fi
    for ((i = 1; i <= ADDRESS_FILES; i++)); do
        cp "${DATA_FOLDER}/addresses/addresses-${i}.csv" "${SUBSET}/addresses/"
    done
    # The postcode is the address files' last field, only the address is quoted
    postcodes_file="${DATA_FOLDER}/postcodes_with_con.csv"
    awk -F, -v postcodes_file="${postcodes_file}" \
        'FILENAME != postcodes_file { sub(/\r$/, ""); postcodes[$NF] = 1; next } FNR == 1 || $1 in postcodes || n[$2]++ < 20' \
        "${SUBSET}"/addresses/*.csv "${SUBSET}"/test-people-postcodes.csv "${postcodes_file}" > "${SUBSET}/postcodes_with_con.csv"
    rm -f "${SUBSET}/test-people-postcodes.csv"
    awk -v n="${NAMES_SAMPLE}" 'NR % n == 1' "${DATA_FOLDER}/names/data/GB.csv" > "${SUBSET}/names/data/GB.csv"
}

for image in "${images[@]}"; do
    build_args=()
    context="${ROOT_DIR}"
    case "${image}" in
        voters-api) dockerfile="voters-api/Dockerfile" ;;
        voters-election-manager|voters-sim-engine)
            dockerfile="go/Dockerfile"; context="${ROOT_DIR}/go"
            build_args=(--build-arg "CMD=${image#voters-}" --build-arg "VERSION=${TAG}") ;;
        voters-sim-api) dockerfile="simulator/Dockerfile" ;;
        voters-db) dockerfile="db/Dockerfile" ;;
        voters-loader) dockerfile="db/loader.Dockerfile"; build_data_subset; build_args=(--build-context "data=${SUBSET}") ;;
    esac
    echo "Building ${REGISTRY}/${image}:${TAG}${PLATFORM:+ for ${PLATFORM}}"
    if [[ -n "${PLATFORM}" ]]; then
        # A multi-platform image is pushed by the build, it can't be loaded into the local image store
        docker buildx build --platform "${PLATFORM}" --push -f "${ROOT_DIR}/${dockerfile}" ${build_args[@]+"${build_args[@]}"} \
            -t "${REGISTRY}/${image}:${TAG}" "${context}"
    else
        docker build -f "${ROOT_DIR}/${dockerfile}" ${build_args[@]+"${build_args[@]}"} -t "${REGISTRY}/${image}:${TAG}" "${context}"
        docker push "${REGISTRY}/${image}:${TAG}"
    fi
done

if [[ "${RESTART}" == "true" ]]; then
    # The workloads pull their images on every start; voters-db is not restarted, it keeps its data, nor the loader Job
    for image in "${images[@]}"; do
        case "${image}" in
            voters-api) workloads=(deployment/voters-api) ;;
            voters-election-manager) workloads=(statefulset/election-manager) ;;
            voters-sim-engine) workloads=(deployment/sim-manager statefulset/sim-worker) ;;
            voters-sim-api) workloads=(deployment/sim-api) ;;
            *) workloads=() ;;
        esac
        for workload in ${workloads[@]+"${workloads[@]}"}; do
            kubectl rollout restart "${workload}" -n "${NAMESPACE}"
        done
        for workload in ${workloads[@]+"${workloads[@]}"}; do
            kubectl rollout status "${workload}" -n "${NAMESPACE}" --timeout=5m
        done
    done
fi
