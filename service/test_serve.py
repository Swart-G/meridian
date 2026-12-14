import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

if __package__:
    from . import serve
else:
    import serve

QUERY = b'GET /v1/snapshot HTTP/1.1\r\nAuthorization: Bearer abc\r\n\r\n'


class Access(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.data = Path(temp.name)
        mock = patch.object(serve, 'DATA', self.data)
        mock.start()
        self.addCleanup(mock.stop)
        (self.data / 'allow').write_text('10.78.0.22\n')
        (self.data / 'snapshot.json').write_bytes(b'{}')

    def request(self, headers=QUERY, source='10.78.0.22', network='awg'):
        return serve.reply(headers, b'abc', source, network)

    def test_allowed(self):
        self.assertEqual(self.request(), (200, b'{}'))
        self.assertEqual(self.request(network='tailscale', source='100.90.23.1')[0], 200)

    def test_network_and_token_both_required(self):
        self.assertEqual(self.request(source='10.78.0.2'), (403, b''))
        self.assertEqual(self.request(network='tailscale'), (403, b''))
        self.assertEqual(self.request(QUERY.replace(b'abc', b'wrong')), (401, b''))
        self.assertEqual(self.request(QUERY.replace(b'GET', b'POST')), (404, b''))
        self.assertEqual(self.request(QUERY.replace(b'/v1/snapshot', b'/token')), (404, b''))
        self.assertEqual(self.request(QUERY + b'Authorization: Bearer abc'), (401, b''))
        self.assertEqual(self.request(b'GET /v1/snapshot HTTP/1.1\r\n\r\n', network='local'), (401, b''))

    def test_tailnet_ipv6(self):
        self.assertEqual(self.request(network='tailscale', source='fd7a:115c:a1e0::2')[0], 200)
        self.assertEqual(self.request(network='tailscale', source='2001:db8::1')[0], 403)

    def test_expiry(self):
        os.utime(self.data / 'snapshot.json', (0, 0))
        self.assertEqual(self.request(), (503, b''))
        os.utime(self.data / 'allow', (0, 0))
        self.assertEqual(self.request(), (403, b''))
