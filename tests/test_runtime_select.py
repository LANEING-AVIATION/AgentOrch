import unittest

from agentorch.runtime_select import TargetCapabilities, select_runtime


class RuntimeSelectionTests(unittest.TestCase):
    def test_linux(self):
        self.assertEqual(select_runtime(TargetCapabilities('Linux', python_major=3,
                                                          has_systemd=True)), 'bash-systemd')

    def test_windows_7(self):
        self.assertEqual(select_runtime(TargetCapabilities('Windows', powershell_major=2,
                                                          has_task_scheduler=True)),
                         'powershell-wscript-task')

    def test_modern_windows(self):
        self.assertEqual(select_runtime(TargetCapabilities('Windows', powershell_major=5,
                                                          python_major=3, has_task_scheduler=True)),
                         'powershell-wscript-task')

    def test_plink_uses_same_windows_runner(self):
        profile = {'engine':'plink','executable':'plink.exe','host':'relay.invalid',
                   'user':'relay','identity_file':'key.ppk','host_key_fingerprint':'pinned',
                   'forwards':[{'direction':'remote','bind':'127.0.0.1',
                                'listen_port':16022,'target_host':'127.0.0.1','target_port':22}]}
        self.assertEqual(select_runtime(TargetCapabilities('Windows',powershell_major=5,
                                                          has_task_scheduler=True),profile),
                         'powershell-wscript-task')
        with self.assertRaises(ValueError):
            select_runtime(TargetCapabilities('Linux',python_major=3,has_systemd=True),profile)
