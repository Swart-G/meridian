#!/bin/bash
# Compare the installed services with the committed sources and test local TLS.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${1:?Pass the SSH destination for the entrance VPS}"
ssh_opts=(-o BatchMode=yes -o StrictHostKeyChecking=yes -o ConnectTimeout=8)
{
    for name in collect.py serve.py profile.py history.py history.json meridian-history.service meridian-collect.service meridian-api.service 20-tail.conf; do
        directory=/usr/local/lib/meridian
        if [[ $name == *.service ]]; then directory=/etc/systemd/system; fi
        if [[ $name == 20-tail.conf ]]; then directory=/etc/systemd/system/meridian-api.service.d; fi
        digest=$(git show "HEAD:service/$name" | sha256sum | cut -d' ' -f1)
        printf '%s  %s/%s\n' "$digest" "$directory" "$name"
    done
} | ssh "${ssh_opts[@]}" "$1" 'sha256sum --check -'
ssh "${ssh_opts[@]}" "$1" 'bash -se' <<'REMOTE'
for service in meridian-collect meridian-api meridian-history; do
    systemctl is-active "$service"
    systemctl is-enabled "$service"
done
ss -H -ltn 'sport = :8844' | grep -F '10.77.0.1%awg0:8844'
ss -H -ltn 'sport = :8844' | grep -F '100.67.76.12%tailscale0:8844'
ss -H -ltn 'sport = :8844' | grep -F 'fd7a:115c:a1e0::192b:4c0d]%tailscale0:8844'
python3 -IB - <<'PY'
from pathlib import Path
import json
import socket
import ssl
import time

etc = Path('/etc/meridian')
context = ssl.create_default_context(cafile=str(etc/'cert.pem'))

def fetch(token):
    with socket.socket(socket.AF_UNIX) as raw:
        raw.settimeout(5)
        raw.connect('/run/meridian-api/health.sock')
        with context.wrap_socket(raw, server_hostname='meridian.internal') as conn:
            conn.sendall(('GET /v1/snapshot HTTP/1.1\r\nHost: meridian.internal\r\n'
                          'Authorization: Bearer ' + token + '\r\n\r\n').encode())
            headers, data = conn.makefile('rb').read().split(b'\r\n\r\n', 1)
            return int(headers.split()[1]), data

assert fetch('invalid') == (401, b'')
status, data = fetch((etc/'token').read_text().strip())
assert status == 200
snapshot = json.loads(data)
assert snapshot['version'] == 1
assert 0 <= time.time() - snapshot['updated'] < 20
assert 'bridge' in snapshot['hosts']
assert 0 <= time.time() - snapshot['history']['updated'] <= 90
print('History channels:', len(snapshot['history']['series']))
assert all(set(p) == {'ip', 'handshake', 'rx', 'tx'} for p in snapshot['peers'])
print('TLS OK, 401/200, peers', len(snapshot['peers']))
print('Active paths:', {k: snapshot.get('transit', {}).get(k, {}).get('active') for k in ('ipv4','ipv6')})
PY
REMOTE
