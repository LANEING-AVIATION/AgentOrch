import tempfile
import time
import unittest
from unittest.mock import patch, Mock

from agentorch import rdp


class RdpLauncherTests(unittest.TestCase):
    def test_authentication_retries_transport_failure_only(self):
        failed = Mock(returncode=1, stderr=b'ERRCONNECT_CONNECT_TRANSPORT_FAILED')
        success = Mock(returncode=0, stderr=b'')
        with patch.object(rdp.subprocess, 'run', side_effect=[failed, success]) as run, \
             patch.object(rdp.time, 'sleep'):
            self.assertTrue(rdp._authenticated(['xfreerdp'], '', ':0'))
        self.assertEqual(run.call_count, 2)
        rejected = Mock(returncode=1, stderr=b'ERRCONNECT_LOGON_FAILURE')
        with patch.object(rdp.subprocess, 'run', return_value=rejected) as run:
            self.assertFalse(rdp._authenticated(['xfreerdp'], '', ':0'))
        run.assert_called_once()

    def test_passwordless_confirmation_targets_only_client_window(self):
        client=Mock(pid=42)
        client.poll.return_value=None
        search=Mock(returncode=0,stdout=b'12345\n')
        with patch.object(rdp.shutil,'which',return_value='/usr/bin/xdotool'), \
             patch.object(rdp.subprocess,'run',side_effect=[search,Mock(),Mock()]) as run, \
             patch.object(rdp.time,'sleep'):
            rdp._confirm_empty_login(client,':0')
        self.assertEqual(run.call_args.args[0],
                         ['xdotool','key','--window','12345','Return'])

    def test_overlay_endpoint_is_not_a_direct_rdp_candidate(self):
        with patch.object(rdp,'path_kind',return_value='overlay'), \
             patch.object(rdp,'reachable') as reachable:
            result=rdp._preflight(0,{'endpoint':'192.168.1.3','port':3389}, {})
        self.assertIsNone(result[1])
        reachable.assert_not_called()

    def test_falls_back_to_controller_tunnel_and_keeps_password_off_argv(self):
        config = {
            'rdp_sessions': {'machine': {
                'username': 'credential:login', 'password_mode': 'credential:login',
                'graphics': 'gfx', 'candidates': [
                    {'endpoint': '192.0.2.1', 'port': 3389},
                    {'access_route': 'relay', 'endpoint': '192.0.2.2', 'port': 3389}]}},
            'routes': [{'id': 'relay', 'endpoint': '127.0.0.1', 'port': 10022,
                        'username': 'remote', 'credential': 'key', 'host_key': 'pin'}],
            'credentials': {'login': {'username': 'admin', 'password': 'secret'},
                            'key': {'identity_file': '/tmp/key'}},
            'host_keys': {'pin': {'alias': 'verified-host'}}}
        client = Mock(pid=42)
        client.stdin = Mock()
        client.wait.return_value = 0
        tunnel = Mock()
        with tempfile.TemporaryDirectory() as runtime_dir, \
             patch.dict(rdp.os.environ, {'XDG_RUNTIME_DIR': runtime_dir}), \
             patch.object(rdp.shutil, 'which', return_value='/usr/bin/tool'), \
             patch.object(rdp.subprocess, 'run', return_value=Mock(returncode=0)), \
             patch.object(rdp, 'reachable', return_value=False), \
             patch.object(rdp, '_tunnel', return_value=(tunnel, 23000)), \
             patch.object(rdp.subprocess, 'Popen', return_value=client) as popen:
            result = rdp.launch('machine', config)
        self.assertEqual(result['client_pid'], 42)
        command = popen.call_args.args[0]
        self.assertIn('/v:127.0.0.1:23000', command)
        self.assertIn('-decorations', command)
        self.assertIn('/cert:tofu', command)
        self.assertNotIn('/cert:ignore', command)
        self.assertNotIn('secret', ' '.join(command))
        client.stdin.write.assert_called_once_with(b'secret\n')

    def test_tcp_open_but_rdp_auth_failed_uses_next_route(self):
        config = {'rdp_sessions': {'fallback': {
            'username': 'user', 'password_mode': 'empty', 'graphics': 'gfx',
            'candidates': [{'endpoint': '192.0.2.1', 'port': 3389},
                           {'access_route': 'jump', 'endpoint': '127.0.0.1', 'port': 3389}]}},
            'routes': [{'id': 'jump', 'endpoint': '127.0.0.1', 'port': 2222,
                        'username': 'user', 'credential': 'key', 'host_key': 'pin'}],
            'credentials': {'key': {'identity_file': '/tmp/key'}},
            'host_keys': {'pin': {'alias': 'known-host'}}}
        client = Mock(pid=43)
        client.stdin = Mock()
        with tempfile.TemporaryDirectory() as runtime_dir, \
             patch.dict(rdp.os.environ, {'XDG_RUNTIME_DIR': runtime_dir}), \
             patch.object(rdp.shutil, 'which', return_value='/usr/bin/tool'), \
             patch.object(rdp.subprocess, 'run', return_value=Mock(returncode=0)), \
             patch.object(rdp, 'reachable', return_value=True), \
             patch.object(rdp, '_authenticated', side_effect=[False, True]) as authenticate, \
             patch.object(rdp, '_tunnel', return_value=(Mock(), 23001)), \
             patch.object(rdp.subprocess, 'Popen', return_value=client) as popen:
            rdp.launch('fallback', config)
        self.assertEqual(authenticate.call_count, 2)
        self.assertIn('/v:127.0.0.1:23001', popen.call_args.args[0])

    def test_graph_filter_then_direct_first_by_probe_completion(self):
        node='ordered'
        config={'rdp_sessions': {node: {'username':'user','password_mode':'empty',
                'graphics':'gfx','candidates':[
                    {'endpoint':'192.0.2.1','port':3389},
                    {'endpoint':'192.0.2.2','port':3389},
                    {'access_route':'jump','endpoint':'192.0.2.3','port':3389}]}},
                'routes':[], 'credentials':{}, 'host_keys':{}}
        def preflight(index,candidate,_config):
            time.sleep([.04,.02,.001][index])
            return index,.01,(candidate['endpoint'],candidate['port']),None
        client=Mock(pid=44)
        client.stdin=Mock()
        links={rdp.candidate_id(node,i):[f'edge-{i}'] for i in range(3)}
        states={'edge-0':'online','edge-1':'online','edge-2':'online'}
        with tempfile.TemporaryDirectory() as runtime_dir, \
             patch.dict(rdp.os.environ,{'XDG_RUNTIME_DIR':runtime_dir}), \
             patch.object(rdp.shutil,'which',return_value='/usr/bin/tool'), \
             patch.object(rdp.subprocess,'run',return_value=Mock(returncode=0)), \
             patch.object(rdp,'_preflight',side_effect=preflight), \
             patch.object(rdp,'_authenticated',return_value=True), \
             patch.object(rdp.subprocess,'Popen',return_value=client) as popen:
            rdp.launch(node,config,candidate_links=links,link_states=states)
        self.assertIn('/v:192.0.2.2:3389',popen.call_args.args[0])

    def test_offline_graph_link_is_not_probed(self):
        node='filtered'
        config={'rdp_sessions':{node:{'username':'user','password_mode':'empty',
            'candidates':[{'endpoint':'192.0.2.1','port':3389},
                          {'endpoint':'192.0.2.2','port':3389}]}},'routes':[]}
        links={rdp.candidate_id(node,0):['down'],
               rdp.candidate_id(node,1):['up']}
        with tempfile.TemporaryDirectory() as runtime_dir, \
             patch.dict(rdp.os.environ,{'XDG_RUNTIME_DIR':runtime_dir}), \
             patch.object(rdp.shutil,'which',return_value='/usr/bin/tool'), \
             patch.object(rdp.subprocess,'run',return_value=Mock(returncode=0)), \
             patch.object(rdp,'_preflight',return_value=(1,.01,('192.0.2.2',3389),None)) as preflight, \
             patch.object(rdp,'_authenticated',return_value=True), \
             patch.object(rdp.subprocess,'Popen',return_value=Mock(pid=45,stdin=Mock())):
            rdp.launch(node,config,candidate_links=links,
                       link_states={'down':'offline','up':'online'})
        self.assertEqual(preflight.call_count,1)
        self.assertEqual(preflight.call_args.args[0],1)


if __name__ == '__main__':
    unittest.main()
