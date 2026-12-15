#!/usr/bin/env python3
"""Exercise the Android client against a loopback agent with a changing topology."""
import asyncio
import json
import os
from pathlib import Path
import secrets
import socket
import ssl
import subprocess
import sys
import tempfile
import time

root = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(root))
from service import agent, profile, serve, history


async def run(folder, peer):
    serve.DATA = folder
    serve.HISTORY = folder/'history.json'
    token = secrets.token_hex(32)
    cert = folder/'cert.pem'
    key = folder/'key.pem'
    subprocess.run(['openssl', 'req', '-x509', '-newkey', 'ec', '-pkeyopt',
                    'ec_paramgen_curve:prime256v1', '-nodes', '-days', '1',
                    '-subj', '/CN=meridian.internal', '-addext', 'subjectAltName=DNS:meridian.internal',
                    '-keyout', str(key), '-out', str(cert)], check=True)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(cert, key)
    path = folder/'agent.json'
    probe = dict(type='tcp', id='new_node', title='New endpoint',
                 target='127.0.0.1', port=peer.getsockname()[1])

    async def handle(reader, writer):
        config = agent.load(path)
        now = int(time.time())
        (folder/'snapshot.json').write_text(json.dumps(dict(version=1, updated=now)))
        if len(config['collectors']) > 1:
            ok, ms = history.probe(probe)
            serve.HISTORY.write_text(json.dumps(dict(updated=now, probes=dict(new_node=dict(ok=ok, ms=ms)))))
        await serve.handle(reader, writer, token.encode(), config['server']['listeners'][0], config)

    async with await asyncio.start_server(handle, '127.0.0.1', 0, ssl=context) as server:
        config = dict(server=dict(name='Laboratory', port=server.sockets[0].getsockname()[1]),
                      collectors=[dict(type='system')])
        path.write_text(json.dumps(config))
        bootstrap = folder/'bootstrap.json'
        bootstrap.write_text(json.dumps(profile.export(agent.load(path), token, cert.read_text())))
        config['collectors'].append(probe)
        (folder/'changed.json').write_text(json.dumps(config))
        env = dict(os.environ, MERIDIAN_SYNC_FIXTURE=str(bootstrap))
        p = await asyncio.create_subprocess_exec('./gradlew', '--no-daemon', '--offline',
                ':app:testDebugUnitTest', *sys.argv[1:], cwd=root, env=env)
        return await p.wait()


if __name__ == '__main__':
    with tempfile.TemporaryDirectory() as tmp, socket.socket() as dest:
        dest.bind(('127.0.0.1', 0))
        dest.listen()
        sys.exit(asyncio.run(run(Path(tmp), dest)))
