#!/usr/bin/env bash

# Tests bin/release-images.sh, CD's release job, with a stand-in registry: docker buildx imagetools and Docker Hub's
# tags API, curl, read and write a folder per image with a file per tag, and every imagetools create is logged. Checks
# that an unchanged image's latest earlier release is copied to the tag, an image that already has it is left alone,
# a built image without the tag fails the release, voters-api's staged image is copied last and not at all when
# another image is missing, the earlier release comes from the API's second page, and the tags it is given are
# checked. And checks bin/ci-image-tag.sh's release and staged outputs. Run by CI, see .github/workflows/ci.yaml
# Usage: tests/bin/release-images-test.sh. Needs yq
# The stand-ins are written with single quotes, they expand their variables when they run
# shellcheck disable=SC2016

set -euo pipefail

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" &>/dev/null && pwd)
ROOT_DIR="$(cd "${SCRIPT_DIR}/../.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "${WORK}"' EXIT
failures=0

function fail() {
    echo "FAIL: $*" >&2
    failures=$((failures + 1))
}

mkdir -p "${WORK}/stubs"
# docker buildx imagetools inspect|create, on ${WORK}/registry/<image>/<tag>
cat > "${WORK}/stubs/docker" <<'EOF'
#!/usr/bin/env bash
ref() { local path="${1#docker.io/hub/}"; echo "${WORK}/registry/${path%%:*}/${path#*:}"; }
case "$1 $2 $3" in
    "buildx imagetools inspect") [[ -f "$(ref "$4")" ]] ;;
    "buildx imagetools create")
        [[ "$4" == "-t" && -f "$(ref "$6")" ]] || exit 1
        echo "$5 from $6" >> "${WORK}/created.txt"
        cp "$(ref "$6")" "$(ref "$5")" ;;
    *) echo "unexpected docker $*" >&2; exit 1 ;;
esac
EOF
# curl -sSfL <HUB_API>/namespaces/hub/repositories/<image>/tags?page_size=100[&page=2]: two tags a page
cat > "${WORK}/stubs/curl" <<'EOF'
#!/usr/bin/env bash
url="${*: -1}"
image="${url#*/repositories/}"; image="${image%%/*}"
page=1; [[ "${url}" == *"&page="* ]] && page="${url##*&page=}"
mapfile -t tags < <(ls "${WORK}/registry/${image}" 2>/dev/null)
names=""
for tag in "${tags[@]:$(((page - 1) * 2)):2}"; do names+="${names:+,}{\"name\":\"${tag}\"}"; done
next=null
if [[ $((page * 2)) -lt ${#tags[@]} ]]; then next="\"${url%%&page=*}&page=$((page + 1))\""; fi
echo "{\"next\":${next},\"results\":[${names}]}"
EOF
chmod +x "${WORK}"/stubs/*
export PATH="${WORK}/stubs:${PATH}" WORK HUB_API="https://hub.example/v2"

IMAGES=(voters-api voters-db voters-loader voters-election-manager voters-sim-engine voters-sim-api)
OUT="${WORK}/out.txt"

# Every image has the given tags, each tag's file holds <image>:<tag>, for checking what was copied
function registry() {
    rm -rf "${WORK}/registry" "${WORK}/created.txt"
    touch "${WORK}/created.txt"
    local image tag
    for image in "${IMAGES[@]}"; do
        mkdir -p "${WORK}/registry/${image}"
        for tag in "$@"; do echo "${image}:${tag}" > "${WORK}/registry/${image}/${tag}"; done
    done
}

function add() {
    echo "$1:$2" > "${WORK}/registry/$1/$2"
}

function remove() {
    rm -f "${WORK}/registry/$1/$2"
}

function run() {
    name="$1"
    shift
    echo "--- ${name} ---"
    if "${ROOT_DIR}/bin/release-images.sh" --registry docker.io/hub "$@" > "${OUT}" 2>&1; then status=0; else status=$?; fi
    cat "${OUT}"
}

function expect_status() {
    [[ "${status}" == "$1" ]] || fail "${name}: exit status ${status}, want $1"
}

function expect_image() {
    local got
    got="$(cat "${WORK}/registry/$1/$2" 2>/dev/null || echo missing)"
    [[ "${got}" == "$3" ]] || fail "${name}: $1:$2 is ${got}, want $3"
}

function expect_last_created() {
    local got
    got="$(tail -n 1 "${WORK}/created.txt" | cut -d' ' -f1)"
    [[ "${got}" == "$1" ]] || fail "${name}: the last image created is ${got:-none}, want $1"
}

function expect_not_created() {
    if grep -q "^docker.io/hub/$1 " "${WORK}/created.txt"; then fail "${name}: $1 was created"; fi
}

# A release that built voters-api and voters-db: the other four get their latest earlier release, 1.0.10 not 1.0.9
# or the later 1.1.0-pre, voters-loader that has no 1.0.10 gets its 1.0.8, and voters-api's staged image goes last
registry 1.0.8 1.0.9 1.0.10 1.1.0-claude-x-261231-101010
remove voters-loader 1.0.9
remove voters-loader 1.0.10
add voters-db 1.1.0
# Two pre-releases that list first, so voters-sim-api's 1.0.10 is on the API's second page
add voters-sim-api 1.0.0-a
add voters-sim-api 1.0.0-b
add voters-api 1.1.0-release-261231-101010
run "partial release" --tag 1.1.0 --built voters-api,voters-db --staged 1.1.0-release-261231-101010
expect_status 0
expect_image voters-api 1.1.0 voters-api:1.1.0-release-261231-101010
expect_image voters-db 1.1.0 voters-db:1.1.0
expect_image voters-loader 1.1.0 voters-loader:1.0.8
for image in voters-election-manager voters-sim-engine voters-sim-api; do expect_image "${image}" 1.1.0 "${image}:1.0.10"; done
expect_last_created docker.io/hub/voters-api:1.1.0
expect_not_created voters-db:1.1.0

# Every image built: nothing to copy but voters-api's staged image
registry 1.0.0
for image in "${IMAGES[@]}"; do add "${image}" 1.0.1; done
remove voters-api 1.0.1
add voters-api 1.0.1-release-261231-101010
run "full release" --tag 1.0.1 --built "$(IFS=,; echo "${IMAGES[*]}")" --staged 1.0.1-release-261231-101010
expect_status 0
expect_image voters-api 1.0.1 voters-api:1.0.1-release-261231-101010
[[ "$(wc -l < "${WORK}/created.txt")" == 1 ]] || fail "${name}: created more than voters-api"

# A built image without the tag: the release fails, and voters-api doesn't get the tag
registry 1.0.0
add voters-api 1.0.1-release-261231-101010
run "built image missing" --tag 1.0.1 --built voters-api,voters-sim-engine --staged 1.0.1-release-261231-101010
expect_status 1
grep -qF "CD built voters-sim-engine, but docker.io/hub/voters-sim-engine:1.0.1 isn't there" "${OUT}" || fail "${name}: no error for voters-sim-engine"
expect_image voters-api 1.0.1 missing
expect_not_created voters-api:1.0.1

# An unchanged image with no earlier release: the release fails, and voters-api doesn't get the tag
registry 1.0.0
rm -f "${WORK}/registry/voters-election-manager/"*
run "no earlier release" --tag 1.0.1
expect_status 1
grep -qF "voters-election-manager has no 1.0.1 and no earlier release" "${OUT}" || fail "${name}: no error for voters-election-manager"
expect_image voters-api 1.0.1 missing

# voters-api built, but its staged image isn't there
registry 1.0.0
run "staged image missing" --tag 1.0.1 --built voters-api --staged 1.0.1-release-261231-101010
expect_status 1
expect_image voters-api 1.0.1 missing

# Nothing built, e.g. a documentation change, and every image has the version already: nothing copied
registry 1.0.0 1.0.1
run "already released" --tag 1.0.1
expect_status 0
[[ ! -s "${WORK}/created.txt" ]] || fail "${name}: copied an image"

# Nothing built, a new version: voters-api is copied too, last
registry 1.0.0
run "only copies" --tag 1.0.1
expect_status 0
expect_last_created docker.io/hub/voters-api:1.0.1
for image in "${IMAGES[@]}"; do expect_image "${image}" 1.0.1 "${image}:1.0.0"; done

# Not a release tag, or not Docker Hub
registry 1.0.0
run "pre-release tag" --tag 1.0.1-claude-x-261231-101010
expect_status 1
name="not Docker Hub"
echo "--- ${name} ---"
if "${ROOT_DIR}/bin/release-images.sh" --registry localhost:5000 --tag 1.0.1 > "${OUT}" 2>&1; then status=0; else status=$?; fi
expect_status 1

# bin/ci-image-tag.sh: a push, or a manual run with an x.y.z tag, is a release with a staged pre-release tag
name="ci-image-tag"
echo "--- ${name} ---"
out="$("${ROOT_DIR}/bin/ci-image-tag.sh" workflow_dispatch main 2.3.4)"
grep -qx "release=true" <<<"${out}" || fail "${name}: 2.3.4 isn't a release"
grep -qE '^staged=2\.3\.4-release-[0-9]{6}-[0-9]{6}$' <<<"${out}" || fail "${name}: no staged tag for 2.3.4: ${out}"
out="$("${ROOT_DIR}/bin/ci-image-tag.sh" pull_request claude/x)"
grep -qx "release=false" <<<"${out}" || fail "${name}: a pull request's tag is a release"
grep -qx "staged=" <<<"${out}" || fail "${name}: a pull request's tag has a staged tag"
out="$("${ROOT_DIR}/bin/ci-image-tag.sh" push main)"
grep -qx "release=true" <<<"${out}" || fail "${name}: a push to main isn't a release"

if [[ "${failures}" -gt 0 ]]; then
    echo "${failures} failures" >&2
    exit 1
fi
echo "All release-images tests passed"
