#!/usr/bin/env bash

# Works out what a change affects, for the CI and CD workflows in .github/workflows. Prints name=value lines, for
# $GITHUB_OUTPUT: java, go, ui, db, deploy, infra, workflows (true or false, which checks to run), version_changed
# (true if voters-api's version in voters-api/pom.xml, every image's tag, differs from the base's) and images (a comma
# separated list of the images to build, e.g. voters-api,voters-sim-api, empty if none).
# Usage: bin/ci-changes.sh <base commit> [<head commit>]
# Version: 1.3

set -euo pipefail

BASE="${1:?usage: ${0} <base commit> [<head commit>]}"
HEAD="${2:-HEAD}"

# The version element follows voters-api's artifactId in its pom.xml
VERSION_SED='/<artifactId>voters-api<\/artifactId>/{n;s:.*<version>\(.*\)</version>.*:\1:p;}'

# A new branch's push has an all zero base, or a base that isn't in the clone: test everything
have_base=true
if [[ "${BASE}" =~ ^0+$ ]] || ! git cat-file -e "${BASE}^{commit}" 2>/dev/null; then
    have_base=false
fi

if [[ "${have_base}" == "true" ]]; then
    files="$(git diff --name-only "${BASE}" "${HEAD}")"
else
    files="$(git ls-files)"
fi

function changed() {
    if grep -Eq "$1" <<<"${files}"; then echo true; else echo false; fi
}

java="$(changed '^(pom\.xml|mvnw|\.mvn/|voters-api/|simulator/api/|newrelic/)')"
go="$(changed '^go/')"
ui="$(changed '^(simulator/ui/|voters-api/src/main/resources/static/|tests/ui/)')"
db="$(changed '^(db/|bin/|voters-cli/|tests/(bin|db)/|newrelic/)')"
deploy="$(changed '^(deploy/|debug/|bin/check-deploy\.sh|tests/bin/check-deploy-test\.sh)')"
infra="$(changed '^(infra/aws/|bin/check-infra\.sh)')"
workflows="$(changed '^(\.github/(workflows/|actionlint\.yaml)|bin/ci-runs-on)')"

# A new version rebuilds every image, as the tag is the version
version_changed=true
if [[ "${have_base}" == "true" ]]; then
    base_version="$(git show "${BASE}:voters-api/pom.xml" | sed -n "${VERSION_SED}")"
    head_version="$(git show "${HEAD}:voters-api/pom.xml" | sed -n "${VERSION_SED}")"
    if [[ "${base_version}" == "${head_version}" ]]; then
        version_changed=false
    fi
fi

# What the images' Dockerfiles copy
images=()
if [[ "${version_changed}" == "true" ]]; then
    images=(voters-api voters-db voters-loader voters-election-manager voters-sim-engine voters-sim-api)
else
    if [[ "$(changed '^(pom\.xml|voters-api/|simulator/api/pom\.xml|newrelic/)')" == "true" ]]; then images+=(voters-api); fi
    if [[ "$(changed '^(db/.*\.sql|db/Dockerfile|db/docker-init\.sh|bin/create-tables\.sh)')" == "true" ]]; then images+=(voters-db); fi
    if [[ "$(changed '^(db/.*\.(py|sql|txt)|db/loader\.Dockerfile|bin/(load-data|kind-load-data|make-data-subset|upgrade-db|load-elections)\.sh)$')" == "true" ]]; then images+=(voters-loader); fi
    if [[ "${go}" == "true" ]]; then images+=(voters-election-manager voters-sim-engine); fi
    if [[ "$(changed '^(pom\.xml|simulator/|voters-api/pom\.xml|voters-api/src/main/resources/static/|newrelic/)')" == "true" ]]; then images+=(voters-sim-api); fi
fi

list=""
for image in "${images[@]}"; do
    list="${list:+${list},}${image}"
done

echo "java=${java}"
echo "go=${go}"
echo "ui=${ui}"
echo "db=${db}"
echo "deploy=${deploy}"
echo "infra=${infra}"
echo "workflows=${workflows}"
echo "version_changed=${version_changed}"
echo "images=${list}"
