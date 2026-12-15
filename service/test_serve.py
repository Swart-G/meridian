import os
import json
from . import agent
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

if __package__:
    from . import serve
else:
    import serve

CONFIG = agent.load(Path(__file__).parent / 'bridge/agent.json')
AWG, TAIL6, TAIL = CONFIG['server']['listeners']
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

    def request(self, headers=QUERY, source='10.78.0.22', network=AWG):
        return serve.reply(headers, b'abc', source, network, CONFIG)

    def test_allowed(self):
        self.assertEqual(json.loads(self.request()[1])['topologyRevision'], CONFIG['view']['revision'])
        self.assertEqual(self.request(network=TAIL, source='100.71.87.116')[0], 200)

    def test_network_and_token_both_required(self):
        self.assertEqual(self.request(source='10.78.0.2'), (403, b''))
        self.assertEqual(self.request(network=TAIL), (403, b''))
        self.assertEqual(self.request(QUERY.replace(b'abc', b'wrong')), (401, b''))
        self.assertEqual(self.request(QUERY.replace(b'GET', b'POST')), (404, b''))
        self.assertEqual(self.request(QUERY.replace(b'/v1/snapshot', b'/token')), (404, b''))
        self.assertEqual(self.request(QUERY + b'Authorization: Bearer abc'), (401, b''))
        self.assertEqual(self.request(b'GET /v1/snapshot HTTP/1.1\r\n\r\n', network='local'), (401, b''))

    def test_tailnet_ipv6(self):
        self.assertEqual(self.request(network=TAIL6, source='fd7a:115c:a1e0::8a2b:5775')[0], 200)
        self.assertEqual(self.request(network=TAIL6, source='2001:db8::1')[0], 403)

    def test_expiry(self):
        os.utime(self.data / 'snapshot.json', (0, 0))
        self.assertEqual(self.request(), (503, b''))
        os.utime(self.data / 'allow', (0, 0))
        self.assertEqual(self.request(), (403, b''))

    def test_topology_uses_both_guards(self):
        query = QUERY.replace(b'snapshot', b'topology')
        self.assertEqual(self.request(query, source='10.78.0.4')[0], 403)
        self.assertEqual(self.request(query, source='100.90.23.1', network=TAIL)[0], 403)
        self.assertEqual(self.request(query.replace(b'abc', b'wrong'))[0], 401)
        status, body = self.request(query)
        self.assertEqual(status, 200)
        self.assertEqual(set(json.loads(body)), {'title', 'graphs', 'revision', 'version'})
        self.assertNotIn(b'certificate', body)
        self.assertNotIn(b'token', body)
