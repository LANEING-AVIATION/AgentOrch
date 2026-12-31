import unittest

from agentorch.topology_model import ssh_directions, validate_sections


A = '02:00:00:00:00:01'
B = '02:00:00:00:00:02'
ALT = '02:00:00:00:00:03'


class TopologySectionsTests(unittest.TestCase):
    def setUp(self):
        self.info = {'machines': {A: {}, B: {}},
                     'mac_index': {A: A, ALT: A, B: B}}
        self.config = {'nodes': {A: {'kind': 'computer'},
                                 B: {'kind': 'virtual_machine', 'parent': A},
                                 'cluster:group': {'kind': 'cluster'}},
                       'elements': [{'id': 'a_to_b', 'source_mac': ALT,
                                     'target_ip': '192.0.2.2', 'target': B,
                                     'protocol': 'ssh', 'port': 22}]}

    def test_adapter_alias_resolves_to_physical_source(self):
        directions = ssh_directions(self.config, self.info)
        self.assertEqual(directions[frozenset((A, B))]['a_to_b'], A + '>' + B)

    def test_reverse_tunnel_does_not_imply_reverse_element(self):
        self.config['routes'] = [{'id': 'reverse', 'target': A, 'via': [B]}]
        directions = ssh_directions(self.config, self.info)
        self.assertEqual(len(directions[frozenset((A, B))]), 1)

    def test_winrm_element_does_not_light_ssh_direction(self):
        self.config['elements'].append({'id': 'b_to_a_winrm', 'source_mac': B,
                                         'target_ip': '192.0.2.1', 'target': A,
                                         'protocol': 'winrm', 'port': 5985})
        self.assertEqual(len(ssh_directions(self.config, self.info)[frozenset((A, B))]), 1)

    def test_unregistered_adapter_is_rejected(self):
        self.config['elements'][0]['source_mac'] = '02:00:00:00:00:09'
        with self.assertRaisesRegex(ValueError, 'source MAC is unregistered'):
            validate_sections(self.config, self.info)


if __name__ == '__main__':
    unittest.main()
