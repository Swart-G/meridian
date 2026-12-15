#!/usr/bin/env python3
"""Read-only, bounded HTTPS endpoint on the VPN. Runs without privileges."""
import asyncio
import hmac
import json
import ipaddress
import os
from pathlib import Path
import socket
import ssl
import time

DATA = Path('/run/meridian')
CONFIG = Path('/etc/meridian')
HISTORY = Path('/var/lib/meridian-history/history.json')


def fresh(path, max_age):
    return 0 <= time.time() - path.stat().st_mtime <= max_age


def reply(headers, secret, source, listener, config):
    if listener != 'local':
        if not isinstance(listener, dict) or not any(
                ipaddress.ip_address(source) in ipaddress.ip_network(net) for net in listener['allow']):
            return 403, b''
        if listener.get('home_acl'):
            acl = DATA / 'allow'
            if not fresh(acl, 15) or source not in acl.read_text().splitlines():
                return 403, b''
    request, *lines = headers.split(b'\r\n')
    if request not in (b'GET /v1/snapshot HTTP/1.1', b'GET /v1/topology HTTP/1.1'):
        return 404, b''
    auth = [line.partition(b':')[2].strip() for line in lines
            if line.partition(b':')[0].lower() == b'authorization']
    if len(auth) != 1 or not hmac.compare_digest(auth[0], b'Bearer ' + secret):
        return 401, b''
    if request == b'GET /v1/topology HTTP/1.1':
        return 200, json.dumps(config['view'], ensure_ascii=False, separators=(',', ':')).encode()
    path = DATA / 'snapshot.json'
    if not fresh(path, 20):
        return 503, b''
    snapshot = json.loads(path.read_bytes())
    snapshot['topologyRevision'] = config['view']['revision']
    try:
        age = config['history']['interval'] * 3
        if fresh(HISTORY, age) and HISTORY.stat().st_size <= 262144:
            history = json.loads(HISTORY.read_bytes())
            if 0 <= time.time() - history['updated'] <= age:
                snapshot['probes'] = history.pop('probes', {})
                snapshot['history'] = history
    except (OSError, TypeError, KeyError, ValueError):
        pass  # The live snapshot remains available if the sampler stops.
    data = json.dumps(snapshot, separators=(',', ':')).encode()
    return (200, data) if len(data) <= 524288 else (503, b'')


async def handle(reader, writer, secret, transport, config):
    try:
        try:
            headers = await asyncio.wait_for(reader.readuntil(b'\r\n\r\n'), 3)
            addr = writer.get_extra_info('peername')
            status, body = reply(headers, secret, addr[0] if addr else '', transport, config)
        except (OSError, ValueError):
            status, body = 503, b''
        label = {200: 'OK', 401: 'Unauthorized', 403: 'Forbidden', 404: 'Not Found',
                 503: 'Service Unavailable'}[status]
        writer.write((f'HTTP/1.1 {status} {label}\r\nContent-Type: application/json\r\n'
                      f'Content-Length: {len(body)}\r\nCache-Control: no-store\r\n'
                      'Connection: close\r\n\r\n').encode() + body)
        await asyncio.wait_for(writer.drain(), 3)
    except (OSError, TimeoutError, asyncio.IncompleteReadError, asyncio.LimitOverrunError):
        pass
    finally:
        writer.close()


async def main(config):
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(CONFIG / 'cert.pem', CONFIG / 'key.pem')
    token = (CONFIG / 'token').read_bytes().strip()
    if len(token) != 64:
        raise ValueError('invalid token size')

    def options(transport):
        return dict(client_connected_cb=lambda r, w: handle(r, w, token, transport, config),
                    ssl=context, ssl_handshake_timeout=3, ssl_shutdown_timeout=2,
                    limit=4096, backlog=16)

    # Root can run an end-to-end TLS health check via SSH without a TCP
    # loopback listener or a special case in the AWG client allow-list.
    local = Path('/run/meridian-api/health.sock')
    servers = [await asyncio.start_unix_server(path=local, **options('local'))]
    os.chmod(local, 0o600)
    bindings = config['server']['listeners']

    async def listen(entry):
        interface, address = entry['interface'], entry['address']
        while True:
            sock = socket.socket(socket.AF_INET6 if ":" in address else socket.AF_INET, socket.SOCK_STREAM)
            try:
                sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                sock.setsockopt(socket.SOL_SOCKET, socket.SO_BINDTODEVICE, interface.encode() + b'\0')
                sock.bind((address, config['server']['port']))
                server = await asyncio.start_server(sock=sock, **options(entry))
            except OSError as exc:
                sock.close()
                print(f'{interface} unavailable: {exc}', flush=True)
                await asyncio.sleep(10)
                continue
            async with server:
                # Interface re-creation changes the Linux device index.
                while True:
                    await asyncio.sleep(5)
                    try:
                        if sock.getsockopt(socket.SOL_SOCKET, socket.SO_BINDTODEVICE, 32).rstrip(b'\0') != interface.encode():
                            break
                    except OSError:
                        break

    await asyncio.gather(servers[0].serve_forever(), *(listen(entry) for entry in bindings))
