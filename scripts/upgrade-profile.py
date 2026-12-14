#!/usr/bin/env python3
"""Build a standalone private v2 file from the VPS v1 export and the bundled topology."""
import argparse
import ipaddress
import json
import os
from pathlib import Path

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('source', type=Path)
parser.add_argument('output', type=Path)
args = parser.parse_args()
template = Path(__file__).resolve().parents[1]/'app/src/main/assets/legacy.json'
doc = json.loads(template.read_text())
auth = json.loads(args.source.read_text())
api = doc['sources']['api']
if auth['version'] != 1 or auth['awg'] != api['addresses']['AWG'][0]:
    parser.error('Unexpected VPS export')
api.update(token=auth['token'], certificate=auth['certificate'])
if auth.get('tailscale'):
    ips = [auth[key] for key in ('tailscale6', 'tailscale') if auth.get(key)]
    if not all(any(ipaddress.ip_address(ip) in ipaddress.ip_network(network)
                   for network in ('100.64.0.0/10', 'fd7a:115c:a1e0::/48')) for ip in ips):
        parser.error('Invalid Tailscale address')
    api['addresses']['TAIL'] = ips
else:
    doc.update(modes=doc['modes'][:1], defaultMode='AWG')
    for probe in doc['probes'].values():
        probe.pop('TAIL', None)
with os.fdopen(os.open(args.output, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), 'w') as stream:
    json.dump(doc, stream, indent=2, ensure_ascii=False)
    stream.write('\n')
