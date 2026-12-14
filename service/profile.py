#!/usr/bin/env python3
"""Export to a private file over SSH, never to an interactive console."""
import json
from pathlib import Path
import sys
import subprocess

if sys.stdout.isatty():
    raise SystemExit('Redirect stdout to a private file.')
config = Path('/etc/meridian')
environment = subprocess.check_output(['systemctl', 'show', '-p', 'Environment', '--value',
                                       'meridian-api'], text=True).split()
tail = next((v.split('=', 1)[1] for v in environment if v.startswith('MERIDIAN_TAILSCALE=')), '')
tail6 = next((v.split('=', 1)[1] for v in environment if v.startswith('MERIDIAN_TAILSCALE6=')), '')
print(json.dumps(dict(version=1, tailscale=tail, tailscale6=tail6, awg='10.77.0.1', token=(config/'token').read_text().strip(),
                      certificate=(config/'cert.pem').read_text())))
