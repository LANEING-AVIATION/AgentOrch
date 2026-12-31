import unittest

from agentorch.runtime_profile import validate, windows_profile
from agentorch.ssh_runtime import command


class RuntimeProfileTests(unittest.TestCase):
    def profile(self):
        return {'engine': 'openssh', 'executable': 'ssh',
                'host': 'relay.example.invalid', 'user': 'relay',
                'identity_file': '/private/key', 'known_hosts_file': '/private/hosts',
                'forwards': [{'direction': 'local', 'bind': '127.0.0.1',
                              'listen_port': 7000, 'target_host': '127.0.0.1',
                              'target_port': 7000},
                             {'direction': 'remote', 'bind': '127.0.0.1',
                              'listen_port': 16022, 'target_host': '127.0.0.1',
                              'target_port': 22}]}

    def test_same_forwards_on_python_and_ps2(self):
        profile = self.profile()
        arguments = command(profile)
        compiled = windows_profile(profile)
        self.assertIn('-L', arguments)
        self.assertIn('-R', arguments)
        self.assertIn('forward=L|127.0.0.1:7000:127.0.0.1:7000', compiled)
        self.assertIn('forward=R|127.0.0.1:16022:127.0.0.1:22', compiled)

    def test_duplicate_listener_rejected(self):
        profile = self.profile()
        profile['forwards'].append(dict(profile['forwards'][1]))
        with self.assertRaises(ValueError):
            validate(profile)

    def test_source_binding_compiles_for_windows(self):
        profile = self.profile()
        profile['source_interfaces'] = ['Ethernet']
        self.assertIn('source_interface=Ethernet', windows_profile(profile))

    def test_plink_uses_same_forward_contract(self):
        profile = self.profile()
        profile.update(engine='plink', host_key_fingerprint='ssh-ed25519 255 pinned-key')
        self.assertIn('engine=plink', windows_profile(profile))
        self.assertIn('forward=R|127.0.0.1:16022:127.0.0.1:22', windows_profile(profile))


if __name__ == '__main__':
    unittest.main()
