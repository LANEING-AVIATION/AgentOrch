import unittest

from agentorch.access_audit import coverage


class AccessAuditTests(unittest.TestCase):
    def test_identity_only_probe_does_not_count_as_ssh_access(self):
        mac = '02:00:00:00:00:01'
        info = {'machines': {mac: {'mnemonic': 'node', 'platform': 'windows'}},
                'clusters': {}}
        config = {'routes': [
            {'id': 'banner', 'target': mac, 'protocol': 'ssh', 'credential': 'none'},
            {'id': 'keyed', 'target': mac, 'protocol': 'ssh', 'credential': 'key'}],
            'credentials': {'key': {'identity_file': '/private/key'}},
            'rdp_sessions': {mac: {'candidates': []}}}
        node = coverage(config, info)[0]
        self.assertEqual([r['authenticated_candidate'] for r in node['ssh_routes']],
                         [False, True])
        self.assertTrue(node['rdp_profile'])
        self.assertFalse(node['ssh_session_broker'])

    def test_password_route_via_manager_is_management_candidate(self):
        manager,member = '02:00:00:00:00:02','02:00:00:00:00:03'
        info={'machines': {member: {'mnemonic':'member','platform':'linux'}},
              'clusters': {'group': {'manager':manager,'members':[member]}}}
        config={'routes':[{'id':'via-manager','target':member,'protocol':'ssh',
                           'credential':'password','username':'user',
                           'via':[manager], 'probe':{'identity_only':True}}],
                'credentials':{'password':{'method':'password','password':'secret'}}}
        route=coverage(config,info)[0]['ssh_routes'][0]
        self.assertTrue(route['authenticated_candidate'])
        self.assertTrue(route['probe_only'])
        self.assertEqual(route['via_cluster_manager'],'group')
