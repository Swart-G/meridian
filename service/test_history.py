import json
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch

from . import history as h
from . import serve


class History(unittest.TestCase):
    def test_windows_missing_samples_and_rollover(self):
        db = h.open_db(':memory:')
        self.addCleanup(db.close)
        end = 30000
        for offset, result in [(20160, (True, False)), (20159, (True, True)),
                               (2879, (True, False)), (120, (None, True)), (119, (False, None)),
                               (0, (True, False))]:
            h.record(db, end-offset, {'line': result})
        h.record(db, end, {'line': (False, True)})
        windows = h.report(db, end)['series']['line']
        self.assertEqual(len(windows['3600']), 60)
        self.assertEqual(windows['3600'][0], [1, 1, 0, 0])
        self.assertEqual(windows['3600'][1], [0, 0, 0, 0])
        for seconds, counts in [('3600', [2, 1, 1, 0]), ('86400', [3, 1, 3, 1]),
                                ('604800', [4, 1, 4, 2])]:
            self.assertEqual(list(map(sum, zip(*windows[seconds]))), counts)
        self.assertEqual(db.execute('SELECT count(*) FROM samples').fetchone()[0], 5)

    def test_selected_channel_and_stale_controller(self):
        snap = dict(updated=100, transit=dict(order=['b', 'a'],
                    ipv4=dict(updated=100, active='a', checks=[dict(ready=False), dict(ready=True)]),
                    ipv6=dict(updated=100, active='block', tailscale=dict(ready=False))))
        replies = {('ipv4', 'a'): False, ('ipv6', 'wgts'): True}
        result = h.observations(snap, 100, replies)
        self.assertEqual(result['active_ipv4'], (False, True))
        self.assertEqual(result['active_ipv6'], (None, False))
        self.assertEqual(result['wgts_ipv6'], (True, False))
        self.assertEqual(h.observations(snap, 130, replies)['a_ipv4'], (False, None))

    def test_real_echo_counts_required(self):
        config = json.loads(Path(h.__file__).with_suffix('.json').read_text())
        self.assertEqual(len(h.targets(config)), 6)
        with patch.object(h.subprocess, 'run') as run:
            for code, out, value in [(0, b'1 packets transmitted, 1 received,', True),
                                     (1, b'1 packets transmitted, 0 received,', False),
                                     (2, b'local error', None), (1, b'', None)]:
                run.return_value.returncode = code
                run.return_value.stdout = out
                self.assertIs(h.ping(('eth0', '192.0.2.1')), value)

    def test_api_omits_stale_history(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(serve, 'DATA', Path(tmp)), \
                patch.object(serve, 'HISTORY', Path(tmp)/'history.json'):
            (Path(tmp)/'snapshot.json').write_text('{}')
            for age in [0, 1000]:
                serve.HISTORY.write_text(json.dumps(dict(updated=int(time.time()) - age)))
                status, body = serve.reply(b'GET /v1/snapshot HTTP/1.1\r\nAuthorization: Bearer abc',
                                           b'abc', '', 'local')
                self.assertEqual(status, 200)
                self.assertEqual('history' in json.loads(body), age == 0)
