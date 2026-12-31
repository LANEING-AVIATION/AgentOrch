import unittest
from unittest.mock import Mock, patch

from agentorch.network_path import path_kind


class NetworkPathTests(unittest.TestCase):
    def test_tun_is_overlay_and_wifi_direct(self):
        for kind, expected in [('tun', 'overlay'), (None, 'direct')]:
            route = Mock(stdout='[{"dev":"adapter"}]')
            link = Mock(stdout='[{"link_type":"none","linkinfo":{"info_kind":"tun"}}]'
                        if kind else '[{"link_type":"ether","linkinfo":{}}]')
            with self.subTest(kind=kind), patch('subprocess.run', side_effect=[route, link]):
                self.assertEqual(path_kind('192.0.2.1'), expected)

    def test_tun_route_with_native_alternative_is_direct(self):
        route = Mock(stdout='[{"dev":"Meta"}]')
        link = Mock(stdout='[{"link_type":"none","linkinfo":{"info_kind":"tun"}}]')
        with patch('subprocess.run',side_effect=[route,link]), \
             patch('agentorch.network_path._physical_reachable',return_value=True):
            self.assertEqual(path_kind('192.0.2.1',3389),'direct')
