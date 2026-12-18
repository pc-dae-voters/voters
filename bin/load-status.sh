#!/usr/bin/env bash

# Shows how far the EKS cluster's data load has got: the infrastructure's Terraform objects, the voters-load unit on
# the manager VM, which bin/setup-aws.sh starts, the loader it is running and the end of its log, the database's rows
# and whether the administrator can sign in. Run it where you ran setup-aws.sh, kubectl must use the EKS cluster,
# e.g. KUBECONFIG=~/.kube/eks-voters.yaml
# Usage: bin/load-status.sh [--follow] [--lines <n>]

set -euo pipefail

function usage() {
    echo "usage: ${0} [--follow] [--lines <n>]" >&2
    echo "Shows the EKS cluster's data load's progress, kubectl must use the EKS cluster, e.g." >&2
    echo "KUBECONFIG=~/.kube/eks-voters.yaml" >&2
    echo "  --follow     Follow the load's log, Ctrl-C to stop" >&2
    echo "  --lines <n>  The number of the log's last lines to show, default 10" >&2
    exit 1
}

FOLLOW=false
LINES=10
while [[ $# -gt 0 ]]; do
    case "$1" in
        --follow)
            FOLLOW=true
            shift
            ;;
        --lines)
            [[ $# -ge 2 && "$2" =~ ^[0-9]+$ ]] || usage
            LINES="$2"
            shift 2
            ;;
        *)
            usage
            ;;
    esac
done

PROJECT_ROOT="${PROJECT_ROOT:-$(git rev-parse --show-toplevel)}"
IP_FILE="${PROJECT_ROOT}/infra/aws/mgr-vm/instance-ip.txt"
KEY_FILE="${PROJECT_ROOT}/infra/aws/mgr-vm/loader.key"
# The row counts: PostgreSQL's estimate, which is cheap and close enough while the load runs, or a count if the table
# hasn't been analysed yet, and whether the administrator exists, which the API adds once the tables exist. A table
# that doesn't exist yet is missing. query_to_xml runs a query only when it's reached, so it works without the table
COUNTS_SQL="(SELECT t, CASE WHEN r IS NULL THEN 'missing'
    WHEN n >= 0 THEN n::bigint::text || CASE WHEN n > 0 THEN ' (estimate)' ELSE '' END
    ELSE (xpath('/row/n/text()', query_to_xml(format('SELECT count(*) AS n FROM %s', r), false, true, '')))[1]::text END
  FROM (SELECT t, o, to_regclass(format('public.%I', t)) AS r FROM unnest(ARRAY['constituencies', 'con-postcodes',
    'first_names', 'surnames', 'places', 'addresses', 'citizen', 'voters', 'users']) WITH ORDINALITY AS a(t, o)) AS tables
  LEFT JOIN LATERAL (SELECT reltuples AS n FROM pg_class WHERE oid = r) AS c ON true ORDER BY o)
  UNION ALL SELECT 'admin user', CASE WHEN to_regclass('public.users') IS NULL THEN 'missing'
    WHEN (xpath('/row/n/text()', query_to_xml('SELECT count(*) AS n FROM users WHERE username = ''admin''', false,
      true, '')))[1]::text <> '0' THEN 'added' ELSE 'not added yet, the API adds it within a minute of the tables existing' END"

echo "=== Infrastructure, the Terraform objects in flux-system ==="
kubectl get terraforms.infra.contrib.fluxcd.io -n flux-system \
    -o custom-columns='NAME:.metadata.name,READY:.status.conditions[?(@.type=="Ready")].status,MESSAGE:.status.conditions[?(@.type=="Ready")].message' \
    voters-vpc voters-peering voters-db voters-data-volume voters-mgr-vm || true

echo
echo "=== Database, from the voters-debug pod ==="
echo "Rows, \"(estimate)\" is PostgreSQL's estimate from the table's last ANALYZE, pg_class.reltuples, the others are counted."
echo "A table shows 0 until its loader commits, con-postcodes commits every 5000 rows, so its count grows as it loads."
if ! kubectl exec -n voters deploy/voters-debug -- psql -X -q -tA -F ': ' -c "${COUNTS_SQL}"; then
    echo "Can't query the database, see kubectl get pods -n voters"
fi

echo
echo "=== The data load on the manager VM, the voters-load unit, see bin/setup-aws.sh ==="
# The IP address can change, read it again from the voters-mgr-vm-outputs secret
# shellcheck source=bin/mgr-vm-details.sh
source "$(dirname "${BASH_SOURCE[0]}")/mgr-vm-details.sh"
if ! mgr_vm_details "${IP_FILE}" "${KEY_FILE}"; then
    echo "The manager VM's details aren't in the voters-mgr-vm-outputs secret yet, the voters-mgr-vm Terraform object isn't ready"
    exit 1
fi
INSTANCE_IP="$(cat "${IP_FILE}")"

function mgr_ssh() {
    ssh -i "${KEY_FILE}" -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o ConnectTimeout=10 \
        -o LogLevel=ERROR ec2-user@"${INSTANCE_IP}" "$@"
}

# On the VM: the unit's state, when it started and finished, the loader it is running or ran last, and the log's end.
# voters-manager is the service that mounts the data volume and creates the tables when the VM starts
# shellcheck disable=SC2016
STATUS_SCRIPT='
setup="$(systemctl show voters-manager.service -p ActiveState --value 2>/dev/null)"
echo "VM setup, voters-manager: ${setup:-unknown}"
state="$(systemctl show voters-load -p ActiveState --value 2>/dev/null)"
result="$(systemctl show voters-load -p Result --value 2>/dev/null)"
if [ -z "${state}" ] || { [ "${state}" = inactive ] && [ ! -f ~/load-data.log ]; }; then
    echo "Data load: not started, run bin/setup-aws.sh"
    exit 0
fi
case "${state}/${result}" in
    active/*|activating/*) summary="running" ;;
    inactive/success) summary="finished" ;;
    *) summary="failed, ${result}" ;;
esac
echo "Data load: ${summary}"
echo "Started: $(systemctl show voters-load -p ExecMainStartTimestamp --value 2>/dev/null)"
[ "${summary}" = running ] || echo "Ended: $(systemctl show voters-load -p ExecMainExitTimestamp --value 2>/dev/null)"
step="$(grep -E "^--- Running " ~/load-data.log 2>/dev/null | tail -n 1 | sed -e "s/^--- Running //" -e "s/ ---$//")"
echo "Step: ${step:-starting}, $(grep -cE "^--- Running " ~/load-data.log 2>/dev/null || echo 0) loaders run so far"
echo "--- The end of ~/load-data.log ---"
tail -n "$1" ~/load-data.log 2>/dev/null
'
if ! mgr_ssh "bash -s -- ${LINES}" <<< "${STATUS_SCRIPT}"; then
    echo "Can't reach the manager VM at ${INSTANCE_IP}, see bin/mgr-ssh.sh and the tf-config ConfigMap's ssh_cidrs"
    exit 1
fi
if [[ "${FOLLOW}" == "true" ]]; then
    mgr_ssh "tail -n 0 -f ~/load-data.log"
fi
