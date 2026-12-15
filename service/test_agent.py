import json
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import random
import socket
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

from . import agent, collect, history, profile

BASE = Path(__file__).parent


class AgentTest(unittest.TestCase):
    def config(self, collectors, server=None, **extra):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)/'agent.json'
            path.write_text(json.dumps(dict(server=server or {'name': 'Node'}, collectors=collectors, **extra)))
            return agent.load(path)

    def test_isolated_default_and_example(self):
        default = agent.load(BASE/'agent.json')
        self.assertEqual(default['server']['listeners'][0]['address'], '127.0.0.1')
        self.assertEqual(len(default['view']['graphs'][0]['nodes']), 1)
        example = agent.load(BASE.parent/'examples/agent.json')
        self.assertEqual(len(example['view']['graphs'][0]['nodes']), 5)
        self.assertEqual(len(example['view']['graphs'][0]['sla']), 2)
        self.assertEqual(agent.restrictions(example)['history'].splitlines()[-1],
                         'IPAddressAllow=192.0.2.1 192.0.2.20')
        self.assertNotIn('awg0', str(example['view']))
        linked = profile.export(example, 'private', 'pem')
        self.assertNotIn('graphs', linked)
        self.assertEqual(linked['version'], 3)
        self.assertEqual(linked['sources']['api']['addresses'], {'LAN': ['192.0.2.10']})
        self.assertIn('graphs', profile.export(example, 'private', 'pem', True))

    def test_config_failures(self):
        for c in [dict(type='shell'), dict(type='awg', interface='../app'),
                  dict(type='ping', target='127.0.0.1/8'), dict(type='tcp', target='::1', port=0),
                  dict(type='system', xyz=1), dict(type='tcp', target='192.0.2.3', port=True)]:
            with self.assertRaises((ValueError, KeyError)):
                self.config([c])
        for allow in ([], ['0.0.0.0/0'], ['::1/128']):
            with self.assertRaises(ValueError):
                self.config([{'type':'system'}], server=dict(name='a',listeners=[
                    dict(interface='lo',address='127.0.0.1',mode='local',allow=allow)]))
        with self.assertRaises(ValueError):
            self.config([{'type':'system'}]*2)
        with self.assertRaises(ValueError):
            self.config([{'type':'system'}], history=dict(interval=31))

    def test_wireguard_and_awg(self):
        cfg = self.config([dict(type='wireguard', interface='wg1'), dict(type='awg', interface='tun2')])
        def read(cmd, **kwargs):
            return {'allowed-ips': 'secret 2001:db8::5/128 10.1.1.0/24\n',
                    'transfer': 'secret 29 44\n', 'latest-handshakes': 'secret 500\n'}[cmd[-1]]
        with patch('subprocess.check_output', side_effect=read) as report:
            result = collect.collect(cfg)
        self.assertEqual(report.call_args_list[0].args[0][:3], ['/usr/bin/wg', 'show', 'wg1'])
        self.assertEqual(report.call_args_list[-1].args[0][:3], ['/usr/bin/awg', 'show', 'tun2'])
        self.assertEqual(result['vpn']['wg1']['peers'][0]['ip'], '2001:db8::5')
        self.assertNotIn('secret', str(result))
        self.assertNotIn('peers', result)

    def test_tcp_success_and_refusal_without_echo(self):
        with socket.socket() as sock:
            sock.bind(('127.0.0.1', 0))
            c = dict(type='tcp', target='127.0.0.1', port=sock.getsockname()[1], id='website')
            self.assertFalse(history.tcp(c)[0])
            sock.listen()
            db = history.open_db(':memory:')
            self.addCleanup(db.close)
            with ThreadPoolExecutor(1) as pool:
                report = history.sample(self.config([c]), db, pool, {'website':c}, 1800000000)
            self.assertTrue(report['probes']['website']['ok'])
            self.assertEqual(report['series']['website']['3600'][-1], [0,0,1,1])

    def test_preserve_v2_and_restart(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)/'samples.db'
            db = sqlite3.connect(path)
            db.execute('CREATE TABLE samples(slot,channel,echo,ready,PRIMARY KEY(slot,channel)) WITHOUT ROWID')
            db.executemany("INSERT INTO samples VALUES(?, 'vpn', ?, ?)", [(1,0,1),(2,1,None),(3,None,0)])
            db.commit()
            db.close()
            for _ in range(2):
                db = history.open_db(path)
                history.record(db, 4, {'vpn':(True, True)})
                self.assertEqual(history.counters(db,'vpn',4), (3,1,3,2))
                db.close()

    def test_counters_across_retention_and_missing_samples(self):
        db = history.open_db(':memory:')
        self.addCleanup(db.close)
        rng = random.Random(12)
        events = {}
        for slot in range(1,930):
            if rng.randrange(3):
                events[slot] = tuple(rng.choice((None,True,False)) for _ in range(2))
                history.record(db, slot, {'line':events[slot]}, 300, 1)
        actual = history.report(db, 930, ['line'], 300, 1)
        self.assertEqual(set(actual['series']['line']), {'3600','86400'})
        for seconds, bins in actual['series']['line'].items():
            step = int(seconds)//300//len(bins)
            for i, values in enumerate(bins):
                end = 930 - step * (len(bins) - i - 1)
                found = [events[t] for t in range(end-step+1, end+1) if t in events]
                self.assertEqual(values, [sum(x is not None for x,y in found),sum(x is False for x,y in found),
                                          sum(y is not None for x,y in found),sum(y is True for x,y in found)])
        self.assertIn(90*86400, history.windows(30,90))

    def test_revision_and_custom_probes(self):
        c = dict(type='ping',target='192.0.2.10',title='A')
        view1 = self.config([c])['view']
        view2 = self.config([dict(c,title='B')])['view']
        self.assertNotEqual(view1['revision'], view2['revision'])
        self.assertEqual(view1['revision'], self.config([c])['view']['revision'])
        with patch.object(history.subprocess, 'run') as run:
            run.return_value.returncode = 0
            run.return_value.stdout = b'1 packets transmitted, 1 received,\nrtt min/avg/max/mdev = 1.0/1.5/2.0/0 ms\n'
            self.assertEqual(history.ping(c), (True, 1.5))
            self.assertNotIn('-I', run.call_args.args[0])
