#!/usr/bin/env bash

# Works out the image tag for the CD workflow, .github/workflows/cd.yaml, and prints tag=<tag>, release=true|false and
# staged=<tag>, for $GITHUB_OUTPUT.
# - push (to main): the version in voters-api/pom.xml, x.y.z, the release.
# - workflow_dispatch with a tag: that tag.
# - Otherwise, a pull request or a manual run without a tag: x.y.z-<branch>-<yymmdd-hhmmss>, the time in UTC, with the
#   branch made Docker tag safe, characters other than A-Za-z0-9._- become -, and cut to 60 characters.
# - release: true when the tag is a release, x.y.z, which Flux image automation picks up from voters-api. CD then
#   pushes voters-api under staged, x.y.z-release-<yymmdd-hhmmss>, a pre-release Flux ignores, and its release job,
#   bin/release-images.sh, gives every image the tag, voters-api's last.
# Usage: bin/ci-image-tag.sh <event> <branch> [<tag>]
# Version: 1.1

set -euo pipefail

EVENT="${1:?usage: ${0} <event> <branch> [<tag>]}"
BRANCH="${2:?usage: ${0} <event> <branch> [<tag>]}"
TAG="${3:-}"

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

# A Docker tag: up to 128 characters, starting with a letter, digit or _
TAG_REGEX='^[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}$'

# The version element follows voters-api's artifactId in its pom.xml
version="$(sed -n '/<artifactId>voters-api<\/artifactId>/{n;s:.*<version>\(.*\)</version>.*:\1:p;}' "${ROOT_DIR}/voters-api/pom.xml")"
if [[ -z "${version}" ]]; then
    echo "Can't read the voters-api version from voters-api/pom.xml" >&2
    exit 1
fi

if [[ "${EVENT}" == "push" ]]; then
    tag="${version}"
elif [[ "${EVENT}" == "workflow_dispatch" && -n "${TAG}" ]]; then
    tag="${TAG}"
else
    branch="$(tr -c 'A-Za-z0-9._\n-' '-' <<<"${BRANCH}")"
    tag="${version}-${branch:0:60}-$(date -u +%y%m%d-%H%M%S)"
fi

if [[ ! "${tag}" =~ ${TAG_REGEX} ]]; then
    echo "${tag} isn't a valid image tag" >&2
    exit 1
fi

release=false
staged=""
if [[ "${tag}" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    release=true
    staged="${tag}-release-$(date -u +%y%m%d-%H%M%S)"
fi

echo "tag=${tag}"
echo "release=${release}"
echo "staged=${staged}"
