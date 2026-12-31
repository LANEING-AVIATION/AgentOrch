import unittest

from agentorch.ssh_runtime import command


class RuntimeTests(unittest.TestCase):
    def test_loopback_reverse_forward_and_keepalive(self):
        profile = {'ssh': 'ssh', 'host': 'relay.example.invalid', 'user': 'relay',
                   'identity_file': '/private/key', 'known_hosts_file': '/private/hosts',
                   'forwards': [{'bind': '127.0.0.1', 'remote_port': 16022,
                                 'target_host': '127.0.0.1', 'target_port': 22}]}
        args = command(profile)
        self.assertIn('127.0.0.1:16022:127.0.0.1:22', args)
        self.assertIn('ExitOnForwardFailure=yes', args)
        self.assertIn('ServerAliveInterval=30', args)

    def test_public_bind_is_rejected(self):
        profile = {'ssh': 'ssh', 'host': 'relay.example.invalid', 'user': 'relay',
                   'identity_file': '/private/key', 'known_hosts_file': '/private/hosts',
                   'forwards': [{'bind': '0.0.0.0', 'remote_port': 16022,
                                 'target_host': '127.0.0.1', 'target_port': 22}]}
        with self.assertRaises(ValueError):
            command(profile)

    def test_local_forward_for_private_frp(self):
        profile = {'ssh': 'ssh', 'host': 'relay.example.invalid', 'user': 'relay',
                   'identity_file': '/private/key', 'known_hosts_file': '/private/hosts',
                   'forwards': [{'direction': 'local', 'bind': '127.0.0.1',
                                 'listen_port': 7000, 'target_host': '127.0.0.1',
                                 'target_port': 7000}]}
        args = command(profile)
        self.assertIn('-L', args)
        self.assertIn('127.0.0.1:7000:127.0.0.1:7000', args)
