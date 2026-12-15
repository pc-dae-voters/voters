#!/usr/bin/env bash

# Make a subset of the data, small enough to load in a few minutes, as the loaders insert a row at a time and the
# full data takes hours to load. The voters-loader Job runs it on the kind cluster, see bin/kind-load-data.sh, to load
# a subset of the data mounted from the Mac, it can be run anywhere else too, e.g. to load a Docker Compose database
# Version: 1.0
# Author: Paul Carlton (mailto:paul.carlton@dae.mn)

set -euo pipefail

function usage() {
    echo "usage: ${0} --data-folder <path> --output <path> [--address-files <n>] [--names-sample <n>] [--debug]" >&2
    echo "This script copies a subset of the data folder, the folder bin/setup-aws.sh uploads to the manager VM, to the" >&2
    echo "output folder, for bin/load-data.sh's DATA_DIR" >&2
    echo "  --data-folder <path>   The data folder the subset is taken from" >&2
    echo "  --output <path>        The folder the subset is written to, created if it doesn't exist, it must be empty" >&2
    echo "  --address-files <n>    The number of address files in the subset, about 1000 addresses each, default 5" >&2
    echo "  --names-sample <n>     One in <n> of the names in names/data/GB.csv are in the subset, the other countries'" >&2
    echo "                         names aren't, default 200" >&2
    echo "  --debug                Enable debug mode (set -x)" >&2
    exit 1
}

DATA_FOLDER=""
OUTPUT=""
ADDRESS_FILES=5
NAMES_SAMPLE=200

while [[ $# -gt 0 ]]; do
    case "$1" in
        --data-folder) DATA_FOLDER="${2:-}"; shift 2 || usage ;;
        --output) OUTPUT="${2:-}"; shift 2 || usage ;;
        --address-files) ADDRESS_FILES="${2:-}"; shift 2 || usage ;;
        --names-sample) NAMES_SAMPLE="${2:-}"; shift 2 || usage ;;
        --debug) set -x; shift ;;
        --help) usage ;;
        *) echo "Unknown argument: $1" >&2; usage ;;
    esac
done

if [[ -z "${DATA_FOLDER}" || -z "${OUTPUT}" ]]; then
    echo "--data-folder and --output are required" >&2
    usage
fi
if ! [[ "${ADDRESS_FILES}" =~ ^[1-9][0-9]*$ && "${NAMES_SAMPLE}" =~ ^[1-9][0-9]*$ ]]; then
    echo "--address-files and --names-sample must be whole numbers, 1 or more" >&2
    exit 1
fi

for file in parl_constituencies_2025.csv postcodes_with_con.csv 2024-results-by-constituency.csv names/data/GB.csv; do
    if [[ ! -f "${DATA_FOLDER}/${file}" ]]; then
        echo "${DATA_FOLDER}/${file} does not exist, is ${DATA_FOLDER} the data folder?" >&2
        exit 1
    fi
done
for ((i = 1; i <= ADDRESS_FILES; i++)); do
    if [[ ! -f "${DATA_FOLDER}/addresses/addresses-${i}.csv" ]]; then
        echo "${DATA_FOLDER}/addresses/addresses-${i}.csv does not exist, use a smaller --address-files" >&2
        exit 1
    fi
done

mkdir -p "${OUTPUT}"
if [[ -n "$(ls -A "${OUTPUT}")" ]]; then
    echo "${OUTPUT} isn't empty" >&2
    exit 1
fi

echo "Creating the data subset in ${OUTPUT}, ${ADDRESS_FILES} address files and one in ${NAMES_SAMPLE} GB names"
mkdir -p "${OUTPUT}/addresses" "${OUTPUT}/names/data"
cp "${DATA_FOLDER}/parl_constituencies_2025.csv" "${DATA_FOLDER}/2024-results-by-constituency.csv" "${OUTPUT}/"
# The known test people, see db/load-test-people.py, their postcodes are added to the subset's
test_postcodes="$(mktemp)"
trap 'rm -f "${test_postcodes}"' EXIT
if [[ -f "${DATA_FOLDER}/test-people.json" ]]; then
    cp "${DATA_FOLDER}/test-people.json" "${OUTPUT}/"
    python3 -c 'import json, sys; [print("x," + a["postcode"]) for a in json.load(open(sys.argv[1]))["addresses"].values()]' \
        "${DATA_FOLDER}/test-people.json" > "${test_postcodes}"
fi
for ((i = 1; i <= ADDRESS_FILES; i++)); do
    cp "${DATA_FOLDER}/addresses/addresses-${i}.csv" "${OUTPUT}/addresses/"
done
# The constituency postcodes are those of the subset's addresses and the test people, plus up to 20 in every
# constituency, so db/top-up-constituencies.py can give every constituency voters at real postcodes. The postcode is
# the address files' last field, only the address is quoted
postcodes_file="${DATA_FOLDER}/postcodes_with_con.csv"
awk -F, -v postcodes_file="${postcodes_file}" \
    'FILENAME != postcodes_file { sub(/\r$/, ""); postcodes[$NF] = 1; next } FNR == 1 || $1 in postcodes || n[$2]++ < 20' \
    "${OUTPUT}"/addresses/*.csv "${test_postcodes}" "${postcodes_file}" > "${OUTPUT}/postcodes_with_con.csv"
awk -v n="${NAMES_SAMPLE}" 'NR % n == 1' "${DATA_FOLDER}/names/data/GB.csv" > "${OUTPUT}/names/data/GB.csv"
echo "Created the data subset: $(($(wc -l < "${OUTPUT}/postcodes_with_con.csv") - 1)) postcodes," \
    "$(wc -l < "${OUTPUT}/names/data/GB.csv") names"
