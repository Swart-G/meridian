#!/usr/bin/env python3
"""Export to a private file over SSH, never to an interactive console."""
import json
from pathlib import Path
import sys

if sys.stdout.isatty():
    raise SystemExit('Redirect stdout to a private file.')
config = Path('/etc/meridian')
print(json.dumps(dict(version=1, awg='10.77.0.1', token=(config/'token').read_text().strip(),
                      certificate=(config/'cert.pem').read_text())))
