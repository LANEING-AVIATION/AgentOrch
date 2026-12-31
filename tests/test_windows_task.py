import unittest
import xml.etree.ElementTree as ET

from agentorch.windows_task import NS, task_xml


class WindowsTaskTests(unittest.TestCase):
    def test_boot_supervisor_is_hidden_and_restarting(self):
        task=ET.fromstring(task_xml(r'C:\AgentOrch\runtime.ps1',
            r'C:\AgentOrch\node.profile',r'C:\AgentOrch\hidden.vbs'))
        lookup=lambda path: task.findtext(path, namespaces={'t':NS})
        self.assertEqual(lookup('.//t:BootTrigger/t:Enabled'),'true')
        self.assertEqual(lookup('.//t:RestartOnFailure/t:Count'),'999')
        self.assertEqual(lookup('.//t:MultipleInstancesPolicy'),'IgnoreNew')
        self.assertIn('node.profile',lookup('.//t:Exec/t:Arguments'))

    def test_relative_paths_rejected(self):
        with self.assertRaises(ValueError):
            task_xml('runtime.ps1',r'C:\AgentOrch\node.profile',r'C:\AgentOrch\hidden.vbs')
