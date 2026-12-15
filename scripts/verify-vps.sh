#!/bin/bash
# Compare the installed services with the committed sources and test local TLS.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${1:?Pass the SSH destination for the entrance VPS}"
ssh_opts=(-o BatchMode=yes -o StrictHostKeyChecking=yes -o ConnectTimeout=8)
{
    for name in __main__.py agent.py collect.py serve.py profile.py history.py apply.sh meridian-history.service meridian-collect.service meridian-api.service; do
        directory=/usr/local/lib/meridian
        if [[ $name == *.service ]]; then directory=/etc/systemd/system; fi
        digest=$(git show "HEAD:service/$name" | sha256sum | cut -d' ' -f1)
        printf '%s  %s/%s\n' "$digest" "$directory" "$name"
    done
} | ssh "${ssh_opts[@]}" "$1" 'sha256sum --check -'
ssh "${ssh_opts[@]}" "$1" 'bash -se' <<'REMOTE'
for service in meridian-collect meridian-api meridian-history; do
    systemctl is-active "$service"
    systemctl is-enabled "$service"
done
cd /usr/local/lib/meridian
python3 -IB . check
python3 -IB - <<'PY'
import sys
import subprocess
sys.path.insert(0, '/usr/local/lib/meridian')
import agent
config = agent.load()
settings = config['server']
from pathlib import Path
import json
import socket
import ssl
import time

etc = Path('/etc/meridian')
context = ssl.create_default_context(cafile=str(etc/'cert.pem'))

for name, text in agent.restrictions(config).items():
    assert Path(f'/etc/systemd/system/meridian-{name}.service.d/30-agent.conf').read_text() == text
sockets = subprocess.check_output(['ss','-H','-ltn','sport = :' + str(settings['port'])], text=True)
for entry in settings['listeners']:
    assert entry['address']+'%'+entry['interface'] in sockets.replace(']', '')
print('HTTPS listeners:', len(settings['listeners']))
def fetch(token, path='snapshot'):
    with socket.socket(socket.AF_UNIX) as raw:
        raw.settimeout(5)
        raw.connect('/run/meridian-api/health.sock')
        with context.wrap_socket(raw, server_hostname=settings['tls_name']) as conn:
            conn.sendall((f"GET /v1/{path} HTTP/1.1\r\nHost: {settings['tls_name']}\r\n"
                          'Authorization: Bearer ' + token + '\r\n\r\n').encode())
            headers, data = conn.makefile('rb').read().split(b'\r\n\r\n', 1)
            return int(headers.split()[1]), data

assert fetch('invalid') == (401, b'')
status, data = fetch((etc/'token').read_text().strip())
assert status == 200
snapshot = json.loads(data)
assert snapshot['version'] == 1
assert 0 <= time.time() - snapshot['updated'] < 20
assert not snapshot.get('unavailable'), snapshot.get('unavailable')
assert fetch('invalid','topology') == (401, b'')
status, view = fetch((etc/'token').read_text().strip(), 'topology')
assert status == 200 and json.loads(view) == config['view']
assert json.loads(view)['revision'] == snapshot['topologyRevision']
print('HTTPS topology and revision OK')
assert 0 <= time.time() - snapshot['history']['updated'] <= 3 * config['history']['interval']
print('History channels:', len(snapshot['history']['series']))
assert all(set(p) == {'ip', 'handshake', 'rx', 'tx'} for p in snapshot.get('peers', []))
print('TLS OK, 401/200, peers', len(snapshot.get('peers', [])))
print('Active paths:', {k: snapshot.get('transit', {}).get(k, {}).get('active') for k in ('ipv4','ipv6')})
PY
REMOTE
