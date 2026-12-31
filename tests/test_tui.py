import json
from pathlib import Path
import tempfile
import unittest

from agentorch.tui import Store, validate


MAC = '02:00:00:00:00:01'


class LifecycleStoreTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.config = {'schema_version': 1, 'nodes': {MAC: {}}, 'credentials': {},
                       'host_keys': {}, 'tunnels': {}, 'routes': [],
                       'outbound_paths': [], 'rdp_sessions': {}}
        self.info = {'schema_version': 1, 'machines': {MAC: {
            'name': 'Fixture', 'platform': 'linux',
            'aliases': [{'type': 'mac', 'value': MAC}], 'projects': []}},
            'mac_index': {MAC: MAC}, 'clusters': {}, 'subnets': {},
            'projects': {}, 'network_links': []}
        (self.root / 'AgentOrch.json').write_text(json.dumps(self.config))
        (self.root / 'AgentOrchInfo.json').write_text(json.dumps(self.info))

    def test_platform_limited_to_windows_linux(self):
        self.info['machines'][MAC]['platform'] = 'hyper_v'
        with self.assertRaisesRegex(ValueError, '平台'):
            validate(self.config, self.info)

    def test_mutation_updates_both_files(self):
        store = Store(self.root)
        store.mutate(lambda: store.info['machines'][MAC].__setitem__('platform', 'windows'))
        self.assertEqual(Store(self.root).config['nodes'][MAC]['platform'], 'windows')

    def test_failed_mutation_restores_store_and_files(self):
        store = Store(self.root)
        def invalid():
            store.info['machines'][MAC]['platform'] = 'other'
        with self.assertRaises(ValueError):
            store.mutate(invalid)
        self.assertEqual(store.info['machines'][MAC]['platform'], 'linux')
        self.assertEqual(Store(self.root).info['machines'][MAC]['platform'], 'linux')
