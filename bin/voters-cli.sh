#!/usr/bin/env bash

# Runs voters-cli, see voters-cli/README.md, against the API on the kind or EKS cluster, or VOTERS_API_URL. For https
# URLs it verifies the API's certificate with the aws-eks-voters cluster repository's CA, unless VOTERS_API_CA_CERT
# is set. The sign in is saved per URL, so sign in to each cluster once with login
# Version: 1.0
# Author: Paul Carlton (mailto:paul.carlton@dae.mn)

set -euo pipefail

function usage() {
    echo "usage: ${0} [--kind | --eks] <voters-cli command> [options]" >&2
    echo "This script runs voters-cli, e.g. ${0} --kind login paul.carlton, then ${0} --kind stats" >&2
    echo "  --kind  The API on the kind cluster, https://voters.kubernetes.local.internal" >&2
    echo "  --eks   The API on the EKS cluster, https://voters.<ingress domain>, read from the cluster's" >&2
    echo "          cluster-config ConfigMap using EKS_KUBECONFIG, default ~/.kube/eks-voters.yaml" >&2
    echo "Otherwise the API is VOTERS_API_URL, default http://localhost:8080. VOTERS_CLUSTER_REPO is the cluster" >&2
    echo "repository, whose resources/CA.cer is used, default ../../pc-dae-gitops/aws-eks-voters from this repository" >&2
    echo "Run ${0} --help-cli for voters-cli's commands" >&2
    exit 1
}

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" &>/dev/null && pwd)
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
CLUSTER_REPO="${VOTERS_CLUSTER_REPO:-${ROOT_DIR}/../../pc-dae-gitops/aws-eks-voters}"

case "${1:-}" in
    --kind)
        shift
        export VOTERS_API_URL="https://voters.kubernetes.local.internal"
        ;;
    --eks)
        shift
        dns_suffix="$(kubectl --kubeconfig "${EKS_KUBECONFIG:-${HOME}/.kube/eks-voters.yaml}" get configmap cluster-config \
            -n flux-system -o jsonpath='{.data.dnsSuffix}')"
        if [[ -z "${dns_suffix}" ]]; then
            echo "Can't read the EKS cluster's ingress domain, check EKS_KUBECONFIG" >&2
            exit 1
        fi
        export VOTERS_API_URL="https://voters.${dns_suffix}"
        ;;
    --help | "")
        usage
        ;;
    --help-cli)
        shift
        set -- --help "$@"
        ;;
esac

if [[ "${VOTERS_API_URL:-}" == https://* && -z "${VOTERS_API_CA_CERT:-}" && -f "${CLUSTER_REPO}/resources/CA.cer" ]]; then
    export VOTERS_API_CA_CERT="${CLUSTER_REPO}/resources/CA.cer"
fi

exec python3 "${ROOT_DIR}/voters-cli/voters-cli.py" "$@"
