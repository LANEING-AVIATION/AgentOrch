import unittest

from agentorch.port_policy import next_relay_port, relay_ports


class RelayPortPolicyTests(unittest.TestCase):
    def test_loopback_and_unique_ports(self):
        config = {'tunnels': {'one': {'bind_endpoint': '127.0.0.1',
            'forwards': [{'remote_port': 16000, 'local_port': 22}]}}}
        self.assertEqual(relay_ports(config), {16000})
        self.assertEqual(next_relay_port(config), 16001)
        self.assertEqual(next_relay_port(config, reserved=[16001]), 16002)
        config['tunnels']['two'] = {'bind_endpoint': '127.0.0.1',
            'ssh_forward': {'remote_port': 16000, 'local_port': 22}}
        with self.assertRaisesRegex(ValueError, 'duplicate'):
            relay_ports(config)
        config['tunnels']['two']['ssh_forward']['remote_port'] = 16002
        config['tunnels']['two']['bind_endpoint'] = '0.0.0.0'
        with self.assertRaisesRegex(ValueError, 'loopback'):
            relay_ports(config)
