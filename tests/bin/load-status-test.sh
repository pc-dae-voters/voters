#!/usr/bin/env bash

# Tests bin/load-status.sh, with stand-ins for kubectl, ssh and the manager VM's systemctl: that it shows the
# Terraform objects and the database's rows, and the voters-load unit's state, step and log when the load hasn't
# started, is running, has finished or has failed, fails when the manager VM isn't there yet, and reads the VM's IP
# address again from the secret, warning when it has changed, see bin/mgr-vm-details.sh. Run by CI, see
# .github/workflows/ci.yaml
# Usage: tests/bin/load-status-test.sh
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

# A copy of the repository's layout, for the manager VM's details, and the manager VM's home folder
mkdir -p "${WORK}/project/infra/aws/mgr-vm" "${WORK}/stubs" "${WORK}/vm-home"

# kubectl: the Terraform objects, the database's rows from psql in the voters-debug pod, which records its query, and
# the voters-mgr-vm-outputs secret, if MGR_VM is set, with the IP address MGR_IP, default 192.0.2.1
cat > "${WORK}/stubs/kubectl" <<'EOF'
#!/usr/bin/env bash
case "$*" in
    get\ terraforms*) echo "voters-mgr-vm   True   Outputs written" ;;
    exec\ *) printf '%s\n' "$@" > "${WORK}/query.txt"; echo "citizen: 2000 (estimate)"; echo "admin user: added" ;;
    get\ secret\ voters-mgr-vm-outputs*public_ip*) [[ -n "${MGR_VM:-}" ]] && echo -n "${MGR_IP:-192.0.2.1}" | base64 ;;
    get\ secret\ voters-mgr-vm-outputs*private_key*) [[ -n "${MGR_VM:-}" ]] && echo -n key | base64 ;;
    *) echo "unexpected kubectl $*" >&2; exit 1 ;;
esac
EOF
# ssh runs the remote command here, in the VM's home folder, with the stand-in systemctl
cat > "${WORK}/stubs/ssh" <<'EOF'
#!/usr/bin/env bash
printf '%s\n' "$@" >> "${WORK}/ssh.txt"
HOME="${WORK}/vm-home" PATH="${WORK}/vm-stubs:${PATH}" bash -c "${*: -1}"
EOF
# systemctl show <unit> -p <property> --value, from STATE, RESULT and SETUP
mkdir -p "${WORK}/vm-stubs"
cat > "${WORK}/vm-stubs/systemctl" <<'EOF'
#!/usr/bin/env bash
case "$2/$4" in
    voters-manager.service/ActiveState) echo "${SETUP:-active}" ;;
    voters-load/ActiveState) echo "${STATE}" ;;
    voters-load/Result) echo "${RESULT:-success}" ;;
    voters-load/ExecMainStartTimestamp) echo "Wed 2026-12-16 10:00:00 UTC" ;;
    voters-load/ExecMainExitTimestamp) echo "Wed 2026-12-16 14:00:00 UTC" ;;
esac
EOF
chmod +x "${WORK}"/stubs/* "${WORK}"/vm-stubs/*
export PATH="${WORK}/stubs:${PATH}" WORK PROJECT_ROOT="${WORK}/project"

LOG="${WORK}/vm-home/load-data.log"
OUT="${WORK}/out.txt"

function run() {
    local name="$1"
    shift
    : > "${WORK}/ssh.txt"
    echo "--- ${name} ---"
    if env "$@" "${ROOT_DIR}/bin/load-status.sh" --lines 2 > "${OUT}" 2>&1; then
        status=0
    else
        status=$?
    fi
    cat "${OUT}"
}

function expect() {
    grep -qF -- "$1" "${OUT}" || fail "${name:-}: no '$1' in the output"
}

name="The manager VM isn't there yet"
run "${name}" STATE=inactive
[[ "${status}" -eq 1 ]] || fail "${name}: exit ${status}, not 1"
expect "voters-mgr-vm   True   Outputs written"
expect "citizen: 2000 (estimate)"
expect "\"(estimate)\" is PostgreSQL's estimate from the table's last ANALYZE"
expect "the voters-mgr-vm Terraform object isn't ready"
grep -q "query_to_xml" "${WORK}/query.txt" || fail "${name}: the database's rows weren't queried with psql"
grep -qx "psql" "${WORK}/query.txt" || fail "${name}: psql wasn't run in the voters-debug pod"

name="The load hasn't started"
run "${name}" STATE=inactive MGR_VM=1
[[ "${status}" -eq 0 ]] || fail "${name}: exit ${status}"
expect "VM setup, voters-manager: active"
expect "Data load: not started, run bin/setup-aws.sh"
[[ "$(cat "${WORK}/project/infra/aws/mgr-vm/instance-ip.txt")" == "192.0.2.1" ]] || fail "${name}: the VM's IP wasn't saved"
grep -qx "ec2-user@192.0.2.1" "${WORK}/ssh.txt" || fail "${name}: didn't ssh to the VM"
if [[ "$(stat -c %a "${WORK}/project/infra/aws/mgr-vm/loader.key")" != 600 ]]; then fail "${name}: the key isn't 600"; fi

printf '%s\n' "Starting data loading process..." "--- Running load-constituencies.py ---" "Loaded 650" \
    "--- Running load-addresses.py ---" "Loaded 1000 addresses" "Loaded 2000 addresses" > "${LOG}"

name="The load is running"
run "${name}" STATE=active
[[ "${status}" -eq 0 ]] || fail "${name}: exit ${status}"
expect "Data load: running"
expect "Started: Wed 2026-12-16 10:00:00 UTC"
expect "Step: load-addresses.py, 2 loaders run so far"
expect "Loaded 2000 addresses"
if grep -qF "Loaded 650" "${OUT}"; then fail "${name}: showed more than --lines 2 of the log"; fi
if grep -qF "Ended:" "${OUT}"; then fail "${name}: showed an end time"; fi

echo "Data loading process completed." >> "${LOG}"
name="The load has finished"
run "${name}" STATE=inactive RESULT=success
expect "Data load: finished"
expect "Ended: Wed 2026-12-16 14:00:00 UTC"

name="The load failed"
run "${name}" STATE=failed RESULT=exit-code
expect "Data load: failed, exit-code"

name="The manager VM has a new IP address"
run "${name}" STATE=active MGR_VM=1 MGR_IP=192.0.2.2
[[ "${status}" -eq 0 ]] || fail "${name}: exit ${status}"
expect "IP address has changed from 192.0.2.1 to 192.0.2.2"
[[ "$(cat "${WORK}/project/infra/aws/mgr-vm/instance-ip.txt")" == "192.0.2.2" ]] || fail "${name}: the new IP wasn't saved"
grep -qx "ec2-user@192.0.2.2" "${WORK}/ssh.txt" || fail "${name}: didn't ssh to the new IP"

name="The secret can't be read, the saved IP address is used"
run "${name}" STATE=active
[[ "${status}" -eq 0 ]] || fail "${name}: exit ${status}"
grep -qx "ec2-user@192.0.2.2" "${WORK}/ssh.txt" || fail "${name}: didn't ssh to the saved IP"
if grep -qF "has changed" "${OUT}"; then fail "${name}: warned of a change"; fi

name="A bad option"
if "${ROOT_DIR}/bin/load-status.sh" --lines x > "${OUT}" 2>&1; then fail "${name}: --lines x didn't fail"; fi
expect "usage:"

if [[ "${failures}" -gt 0 ]]; then
    echo "${failures} failure(s)" >&2
    exit 1
fi
echo "All load-status.sh tests passed"
