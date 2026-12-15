"""Produce a linked profile with local credentials and no topology."""
from pathlib import Path
import json
import sys


def export(config, secret, cert, offline=False):
    server = config['server']
    routes, modes = {}, {}
    for entry in server['listeners']:
        key = entry['mode']
        routes.setdefault(key, []).append(entry['address'])
        modes[key] = entry.get('title', key)
    client = config.get('client', {})
    api = dict(url=f"https://{server['tls_name']}:{server['port']}/v1/snapshot",
               adapter=client.get('adapter', 'json'), addresses=routes, token=secret, certificate=cert)
    out = dict(version=3, title=config['view']['title'], sources=dict(api=api),
               modes=[dict(id=k, title=v) for k, v in modes.items()],
               defaultMode=client.get('defaultMode', next(iter(modes))), probes=client.get('probes', {}))
    if offline:
        out.update(version=2, graphs=config['view']['graphs'], data=config['view'].get('data', {}))
    return out


def main(config, offline):
    if sys.stdout.isatty():
        raise SystemExit('Redirect stdout to a private file.')
    etc = Path('/etc/meridian')
    print(json.dumps(export(config, (etc/'token').read_text().strip(),
                            (etc/'cert.pem').read_text(), offline), ensure_ascii=False))
