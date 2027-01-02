#!/usr/bin/env bash

# Tests bin/build-images.sh --dry-run: every image it builds has its Dockerfile and, for the Go images, a command in
# go/cmd, passed as the CMD build argument, so a CD image build can't fail for a command that doesn't exist, as
# voters-mcp's first build did, CMD=mcp. Needs no Docker. Run by CI, see .github/workflows/ci.yaml
# Usage: tests/bin/build-images-test.sh

set -euo pipefail

ROOT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." &>/dev/null && pwd)"
failed=0

function fail() {
    echo "FAIL: $*" >&2
    failed=1
}

out="$("${ROOT_DIR}/bin/build-images.sh" --dry-run --tag test --registry example.test 2>&1)" || fail "--dry-run of every image failed: ${out}"

# Every image is built, with its Dockerfile
images="$(sed -n 's/^IMAGES="\(.*\)"$/\1/p' "${ROOT_DIR}/bin/build-images.sh" | tr ',' ' ')"
for image in ${images}; do
    grep -q -- "-t example.test/${image}:test " <<< "${out}" || fail "${image} isn't built: ${out}"
done

# Each Go image's CMD is a command in go/cmd, and every command in go/cmd has an image
while read -r cmd; do
    [[ -d "${ROOT_DIR}/go/cmd/${cmd}" ]] || fail "CMD=${cmd} isn't a command in go/cmd"
done < <(sed -n 's/.*CMD=\([^ ]*\).*/\1/p' <<< "${out}")
for dir in "${ROOT_DIR}"/go/cmd/*/; do
    cmd="$(basename "${dir}")"
    grep -q -- "CMD=${cmd} " <<< "${out}" || fail "go/cmd/${cmd} isn't built by any image"
done
grep -q -- "CMD=voters-mcp .*-t example.test/voters-mcp:test go" <<< "${out}" || fail "voters-mcp isn't built from go/cmd/voters-mcp: ${out}"
# voters-chat is built from go/chat.Dockerfile, which adds Claude Code
grep -q -- "docker build -f go/chat.Dockerfile --build-arg CMD=voters-chat .*-t example.test/voters-chat:test go" <<< "${out}" ||
    fail "voters-chat isn't built from go/chat.Dockerfile and go/cmd/voters-chat: ${out}"

# An unknown image is refused
if "${ROOT_DIR}/bin/build-images.sh" --dry-run --images voters-nothing > /dev/null 2>&1; then
    fail "an unknown image wasn't refused"
fi

if [[ "${failed}" -ne 0 ]]; then
    exit 1
fi
echo "build-images tests passed"
