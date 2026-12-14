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
PORT = 8844
HISTORY = Path('/var/lib/meridian-history/history.json')


def fresh(path, max_age):
    return 0 <= time.time() - path.stat().st_mtime <= max_age


def reply(headers, secret, source, transport):
    if transport == 'awg':
        acl = DATA / 'allow'
        if not fresh(acl, 15) or source not in acl.read_text().splitlines():
            return 403, b''
    elif transport == 'tailscale':
        if not any(ipaddress.ip_address(source) in ipaddress.ip_network(net)
                   for net in ('100.64.0.0/10', 'fd7a:115c:a1e0::/48')):
            return 403, b''
    elif transport != 'local':
        return 403, b''
    request, *lines = headers.split(b'\r\n')
    if request != b'GET /v1/snapshot HTTP/1.1':
        return 404, b''
    auth = [line.partition(b':')[2].strip() for line in lines
            if line.partition(b':')[0].lower() == b'authorization']
    if len(auth) != 1 or not hmac.compare_digest(auth[0], b'Bearer ' + secret):
        return 401, b''
    path = DATA / 'snapshot.json'
    if not fresh(path, 20):
        return 503, b''
    data = path.read_bytes()
    try:
        if fresh(HISTORY, 90) and HISTORY.stat().st_size <= 65536:
            snapshot = json.loads(data)
            history = json.loads(HISTORY.read_bytes())
            if 0 <= time.time() - history['updated'] <= 90:
                snapshot['history'] = history
                data = json.dumps(snapshot, separators=(',', ':')).encode()
    except (OSError, TypeError, KeyError, ValueError):
        pass  # The live snapshot remains available if the sampler stops.
    return 200, data


async def handle(reader, writer, secret, transport):
    try:
        try:
            headers = await asyncio.wait_for(reader.readuntil(b'\r\n\r\n'), 3)
            addr = writer.get_extra_info('peername')
            status, body = reply(headers, secret, addr[0] if addr else '', transport)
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


async def main():
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(CONFIG / 'cert.pem', CONFIG / 'key.pem')
    token = (CONFIG / 'token').read_bytes().strip()
    if len(token) != 64:
        raise ValueError('invalid token size')

    def options(transport):
        return dict(client_connected_cb=lambda r, w: handle(r, w, token, transport),
                    ssl=context, ssl_handshake_timeout=3, ssl_shutdown_timeout=2,
                    limit=4096, backlog=16)

    # Root can run an end-to-end TLS health check via SSH without a TCP
    # loopback listener or a special case in the AWG client allow-list.
    local = Path('/run/meridian-api/health.sock')
    servers = [await asyncio.start_unix_server(path=local, **options('local'))]
    os.chmod(local, 0o600)
    bindings = [('awg', 'awg0', '10.77.0.1')]
    tail = os.environ.get('MERIDIAN_TAILSCALE')
    if tail:
        if ipaddress.IPv4Address(tail) not in ipaddress.IPv4Network('100.64.0.0/10'):
            raise ValueError('invalid Tailscale IP')
        bindings.append(('tailscale', 'tailscale0', tail))

    tail6 = os.environ.get('MERIDIAN_TAILSCALE6')
    if tail6:
        if ipaddress.IPv6Address(tail6) not in ipaddress.IPv6Network('fd7a:115c:a1e0::/48'):
            raise ValueError('invalid Tailscale IPv6')
        bindings.append(('tailscale', 'tailscale0', tail6))

    async def listen(transport, interface, address):
        while True:
            sock = socket.socket(socket.AF_INET6 if ":" in address else socket.AF_INET, socket.SOCK_STREAM)
            try:
                sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                sock.setsockopt(socket.SOL_SOCKET, socket.SO_BINDTODEVICE, interface.encode() + b'\0')
                sock.bind((address, PORT))
                server = await asyncio.start_server(sock=sock, **options(transport))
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

    await asyncio.gather(servers[0].serve_forever(), *(listen(*entry) for entry in bindings))


if __name__ == '__main__':
    asyncio.run(main())
