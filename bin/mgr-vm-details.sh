#!/usr/bin/env bash

# The manager VM's IP address and SSH key, for bin/mgr-ssh.sh, bin/upload-data.sh and bin/load-status.sh, which source
# this file. bin/setup-aws.sh saves them to infra/aws/mgr-vm/instance-ip.txt and loader.key, but the instance gets a
# new public IP address whenever it is replaced or stopped and started, so they are read again from the
# voters-mgr-vm-outputs secret on the EKS cluster whenever kubectl can read it, e.g. KUBECONFIG=~/.kube/eks-voters.yaml
# Usage: source bin/mgr-vm-details.sh; mgr_vm_details <ip file> <key file>

# Updates the IP and key files from the secret, when kubectl can read it, warning when the IP address has changed, as a
# data load the old instance was running has stopped. Fails if either file is still missing
function mgr_vm_details() {
    local ip_file="$1" key_file="$2" old_ip="" ip key
    if [[ -s "${ip_file}" ]]; then
        old_ip="$(cat "${ip_file}")"
    fi
    ip="$(kubectl get secret voters-mgr-vm-outputs -n flux-system --request-timeout=15s \
        -o jsonpath='{.data.public_ip}' 2>/dev/null | base64 -d 2>/dev/null || true)"
    if [[ -n "${ip}" ]]; then
        if [[ -n "${old_ip}" && "${ip}" != "${old_ip}" ]]; then
            echo "The manager instance's IP address has changed from ${old_ip} to ${ip}: it has been replaced or" \
                "restarted, so a data load it was running has stopped, bin/load-status.sh shows its state" >&2
        fi
        printf '%s' "${ip}" > "${ip_file}"
        key="$(kubectl get secret voters-mgr-vm-outputs -n flux-system --request-timeout=15s \
            -o jsonpath='{.data.private_key}' 2>/dev/null | base64 -d 2>/dev/null || true)"
        if [[ -n "${key}" ]]; then
            ( umask 077; printf '%s\n' "${key}" > "${key_file}" )
        fi
    fi
    if [[ ! -s "${ip_file}" || ! -s "${key_file}" ]]; then
        echo "The manager instance's IP address or SSH key isn't in ${ip_file} or ${key_file}, nor in the" \
            "voters-mgr-vm-outputs secret, run bin/setup-aws.sh with kubectl using the EKS cluster, e.g." \
            "KUBECONFIG=~/.kube/eks-voters.yaml" >&2
        return 1
    fi
}
