#!/bin/sh
# Apply only validated settings. Reload policy before the new workers start.
set -eu
dir=/usr/local/lib/meridian
python3 -IB "$dir" check
host=$(python3 -IB "$dir" tls-name)
openssl x509 -in /etc/meridian/cert.pem -noout -checkhost "$host" | grep -q 'does match certificate'
python3 -IB "$dir" policy
systemctl daemon-reload
systemctl restart meridian-collect.service
systemctl restart meridian-history.service meridian-api.service
