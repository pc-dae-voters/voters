#!/usr/bin/env bash

# Checks the images' version, voters-api's in voters-api/pom.xml, which tags every image the CD workflow publishes, see
# bin/ci-image-tag.sh. A merge to main publishes that version as a release, and a released tag must not be reused, so
# it fails when:
# - the change touches what goes into an image, bin/ci-changes.sh's image_files, and the version isn't raised
# - the version changed and isn't the next patch, minor or major release after the base's, x.y.z+1, x.y+1.0 or x+1.0.0
# - simulator/api/pom.xml's version isn't the same as voters-api's
# Without a base it only checks the two versions match. Run by CI, see .github/workflows/ci.yaml
# Usage: bin/ci-version-check.sh <base commit> [<head commit>]
# Version: 1.0

set -euo pipefail

BASE="${1:?usage: ${0} <base commit> [<head commit>]}"
HEAD="${2:-HEAD}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# The version element follows the artifactId in each pom.xml
function version() {
    local commit="$1" file="$2" artifact="$3"
    git show "${commit}:${file}" | sed -n "/<artifactId>${artifact}<\/artifactId>/{n;s:.*<version>\(.*\)</version>.*:\1:p;}"
}

head_version="$(version "${HEAD}" voters-api/pom.xml voters-api)"
sim_version="$(version "${HEAD}" simulator/api/pom.xml sim-api)"
if [[ ! "${head_version}" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    echo "voters-api/pom.xml's version, '${head_version}', isn't x.y.z" >&2
    exit 1
fi
if [[ "${sim_version}" != "${head_version}" ]]; then
    echo "simulator/api/pom.xml's version, ${sim_version}, isn't voters-api/pom.xml's, ${head_version}" >&2
    exit 1
fi

if [[ "${BASE}" =~ ^0+$ ]] || ! git cat-file -e "${BASE}^{commit}" 2>/dev/null; then
    echo "No base commit, the version is ${head_version}"
    exit 0
fi

base_version="$(version "${BASE}" voters-api/pom.xml voters-api)"
image_files="$("${SCRIPT_DIR}/ci-changes.sh" "${BASE}" "${HEAD}" | sed -n 's/^image_files=//p')"

if [[ "${base_version}" == "${head_version}" ]]; then
    if [[ "${image_files}" == "true" ]]; then
        echo "The change alters what goes into an image, but the version is still ${base_version}, the base's." >&2
        echo "Raise it in voters-api/pom.xml and simulator/api/pom.xml to the next patch, minor or major release" >&2
        exit 1
    fi
    echo "The version is ${head_version}, unchanged, and no image's files changed"
    exit 0
fi

IFS=. read -r major minor patch <<<"${base_version}"
allowed=("${major}.${minor}.$((patch + 1))" "${major}.$((minor + 1)).0" "$((major + 1)).0.0")
for next in "${allowed[@]}"; do
    if [[ "${head_version}" == "${next}" ]]; then
        echo "The version is ${head_version}, the next release after the base's, ${base_version}"
        exit 0
    fi
done
echo "The version is ${head_version}, it must be the next release after the base's, ${base_version}: one of ${allowed[*]}" >&2
exit 1
