import unittest
from unittest.mock import patch

from agentorch.connect import ProbeSpec, probe, probe_all


class ConnectionProbeTests(unittest.TestCase):
    def test_every_route_is_probed(self):
        specs = [ProbeSpec('a', 'tcp', '127.0.0.1', 1),
                 ProbeSpec('b', 'unknown', '127.0.0.1', 2)]
        with patch('agentorch.connect.socket.create_connection', side_effect=OSError):
            result = probe_all(specs)
        self.assertEqual(set(result), {'a', 'b'})
        self.assertEqual(result['a'].state, 'offline')
        self.assertEqual(result['b'].state, 'unknown')

    def test_ssh_requires_identity_configuration(self):
        result = probe(ProbeSpec('ssh', 'ssh', 'example.invalid', 22))
        self.assertEqual(result.reason, 'missing_credential')

    def test_tcp_is_only_tcp_evidence(self):
        with patch('agentorch.connect.socket.create_connection'):
            result = probe(ProbeSpec('rdp', 'rdp', 'example.invalid', 3389))
        self.assertEqual(result.level, 'tcp')


if __name__ == '__main__':
    unittest.main()
