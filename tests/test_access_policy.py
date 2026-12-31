import unittest

from agentorch.access_policy import Grant, ManagementPath, NodeTrust, allowed, path_allowed
from agentorch.route import authorized_management_route


class AccessPolicyTests(unittest.TestCase):
    def test_public_node_can_probe_without_management_credential(self):
        public = NodeTrust('shared', 'public')
        private = NodeTrust('relay', 'private')
        self.assertTrue(allowed(public, private, 'probe', [], 10))
        self.assertFalse(allowed(public, private, 'manage', [], 10))

    def test_public_management_needs_unexpired_target_grant(self):
        public = NodeTrust('shared', 'public')
        private = NodeTrust('relay', 'private')
        grant = Grant('shared', 'relay', 'manage', 20)
        self.assertTrue(allowed(public, private, 'manage', [grant], 10))
        self.assertFalse(allowed(public, private, 'manage', [grant], 20))
        self.assertFalse(allowed(public, NodeTrust('other', 'private'), 'manage', [grant], 10))

    def test_public_jump_does_not_hold_management_credential(self):
        nodes = {'controller': NodeTrust('controller','private',controller=True),
                 'vps': NodeTrust('vps','private'),
                 'shared': NodeTrust('shared','public'),
                 'manager': NodeTrust('manager','private')}
        path = ManagementPath('controller',('vps','shared'),'manager','controller')
        self.assertTrue(path_allowed(path,nodes,[],10))
        self.assertFalse(path_allowed(ManagementPath('shared',(), 'manager','shared'),nodes,[],10))
        self.assertFalse(path_allowed(ManagementPath('controller',('vps','shared'),
                                                 'manager','shared'),nodes,[],10))

    def test_route_planning_keeps_controller_as_origin(self):
        nodes = {'controller': NodeTrust('controller','private',controller=True),
                 'shared': NodeTrust('shared','public'),
                 'manager': NodeTrust('manager','private')}
        cfg={'hosts':[{'id':key} for key in nodes],
             'routes':[{'id':'one','from':'controller','to':'shared','transport':'ssh'},
                       {'id':'two','from':'shared','to':'manager','transport':'ssh'}]}
        self.assertEqual(len(authorized_management_route(cfg,'controller','manager',nodes,[],10)),2)
        self.assertEqual(authorized_management_route(cfg,'shared','manager',nodes,[],10),[])
