#!/usr/bin/env bash

# Build the voters-api, voters-db and voters-loader images and push them to the kind cluster's local registry
# Version: 1.1
# Author: Paul Carlton (mailto:paul.carlton@dae.mn)

set -euo pipefail

function usage() {
    echo "usage: ${0} [--tag <tag>] [--registry <registry>] [--data-folder <path>] [--address-files <n>]" >&2
    echo "       [--names-sample <n>] [--restart] [--debug]" >&2
    echo "This script builds the voters-api image, the API and web UI, the voters-db image, PostgreSQL with the" >&2
    echo "voters schema, and the voters-loader image, the loaders and a subset of the data, and pushes them to the kind" >&2
    echo "cluster's local registry, see deploy/kind/README.md" >&2
    echo "  --tag <tag>            Image tag, default the voters-api version in voters-api/pom.xml" >&2
    echo "  --registry <registry>  Registry, default localhost:\${KIND_REGISTRY_PORT:-5001}" >&2
    echo "  --data-folder <path>   The data folder the subset is taken from, default ../data" >&2
    echo "  --address-files <n>    The number of address files in the subset, about 1000 addresses each, default 5" >&2
    echo "  --names-sample <n>     One in <n> of the names in names/data/GB.csv are in the subset, the other countries'" >&2
    echo "                         names aren't, default 200" >&2
    echo "  --restart              Restart the voters-api deployment, in the voters namespace, to use the new image" >&2
    echo "  --debug                Enable debug mode (set -x)" >&2
    exit 1
}

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" &>/dev/null && pwd)
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

# The version element follows voters-api's artifactId in its pom.xml
TAG="$(sed -n '/<artifactId>voters-api<\/artifactId>/{n;s:.*<version>\(.*\)</version>.*:\1:p;}' "${ROOT_DIR}/voters-api/pom.xml")"
REGISTRY="localhost:${KIND_REGISTRY_PORT:-5001}"
DATA_FOLDER="${ROOT_DIR}/../data"
ADDRESS_FILES=5
NAMES_SAMPLE=200
RESTART=false
NAMESPACE="voters"

while [[ $# -gt 0 ]]; do
    case "$1" in
        --tag) TAG="$2"; shift 2 ;;
        --registry) REGISTRY="$2"; shift 2 ;;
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

for file in parl_constituencies_2025.csv postcodes_with_con.csv names/data/GB.csv addresses/addresses-1.csv; do
    if [[ ! -f "${DATA_FOLDER}/${file}" ]]; then
        echo "${DATA_FOLDER}/${file} does not exist, use --data-folder" >&2
        exit 1
    fi
done

# The data subset, the loaders insert a row at a time, so the full data takes hours to load. The constituency
# postcodes are only those of the subset's addresses
SUBSET="$(mktemp -d)"
trap 'rm -rf "${SUBSET}"' EXIT
echo "Creating the data subset, ${ADDRESS_FILES} address files and one in ${NAMES_SAMPLE} GB names"
mkdir -p "${SUBSET}/addresses" "${SUBSET}/names/data"
cp "${DATA_FOLDER}/parl_constituencies_2025.csv" "${SUBSET}/"
for ((i = 1; i <= ADDRESS_FILES; i++)); do
    cp "${DATA_FOLDER}/addresses/addresses-${i}.csv" "${SUBSET}/addresses/"
done
# The postcode is the address files' last field, only the address is quoted
postcodes_file="${DATA_FOLDER}/postcodes_with_con.csv"
awk -F, -v postcodes_file="${postcodes_file}" \
    'FILENAME != postcodes_file { sub(/\r$/, ""); postcodes[$NF] = 1; next } FNR == 1 || $1 in postcodes' \
    "${SUBSET}"/addresses/*.csv "${postcodes_file}" > "${SUBSET}/postcodes_with_con.csv"
awk -v n="${NAMES_SAMPLE}" 'NR % n == 1' "${DATA_FOLDER}/names/data/GB.csv" > "${SUBSET}/names/data/GB.csv"

for image in voters-api voters-db voters-loader; do
    build_args=()
    case "${image}" in
        voters-api) dockerfile="voters-api/Dockerfile" ;;
        voters-db) dockerfile="db/Dockerfile" ;;
        voters-loader) dockerfile="db/loader.Dockerfile"; build_args=(--build-context "data=${SUBSET}") ;;
    esac
    echo "Building ${REGISTRY}/${image}:${TAG}"
    docker build -f "${ROOT_DIR}/${dockerfile}" ${build_args[@]+"${build_args[@]}"} -t "${REGISTRY}/${image}:${TAG}" "${ROOT_DIR}"
    docker push "${REGISTRY}/${image}:${TAG}"
done

if [[ "${RESTART}" == "true" ]]; then
    # The voters-api deployment pulls its image on every start, voters-db is not restarted, it keeps its data
    kubectl rollout restart deployment/voters-api -n "${NAMESPACE}"
    kubectl rollout status deployment/voters-api -n "${NAMESPACE}" --timeout=5m
fi
