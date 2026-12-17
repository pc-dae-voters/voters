#!/usr/bin/env bash

# SSH script for connecting to the Voters Manager instance
# Version: 1.0
# Author: Gemini (Daemon Consulting Software Engineer)

set -euo pipefail

# Get the project root
PROJECT_ROOT=$(git rev-parse --show-toplevel)
IP_FILE="${PROJECT_ROOT}/infra/aws/mgr-vm/instance-ip.txt"
KEY_FILE="${PROJECT_ROOT}/infra/aws/mgr-vm/loader.key"

# The IP address can change, read it again from the EKS cluster's voters-mgr-vm-outputs secret when kubectl can
# shellcheck source=bin/mgr-vm-details.sh
source "${PROJECT_ROOT}/bin/mgr-vm-details.sh"
mgr_vm_details "$IP_FILE" "$KEY_FILE" || exit 1

# Read the IP address
INSTANCE_IP=$(cat "$IP_FILE")

# Construct and execute SSH command
echo "Connecting to manager instance at $INSTANCE_IP..."
ssh -i "$KEY_FILE" -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o ConnectTimeout=15 ec2-user@"$INSTANCE_IP" "$@" 