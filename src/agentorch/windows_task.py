"""Generate one Windows 7+ boot supervisor for the shared relay runner."""

from __future__ import annotations

import argparse
from pathlib import Path, PureWindowsPath
import xml.etree.ElementTree as ET

NS = 'http://schemas.microsoft.com/windows/2004/02/mit/task'
ET.register_namespace('', NS)


def task_xml(script: str, profile: str, launcher: str) -> str:
    for path in (script, profile, launcher):
        if not PureWindowsPath(path).is_absolute() or '"' in path or '\n' in path:
            raise ValueError('task paths must be absolute Windows paths without quotes')
    def add(parent, tag, value=None):
        element = ET.SubElement(parent, f'{{{NS}}}{tag}')
        if value is not None:
            element.text = value
        return element
    task = ET.Element(f'{{{NS}}}Task', {'version': '1.2'})
    add(add(task, 'RegistrationInfo'), 'Description', 'AgentOrch relay supervisor')
    add(add(add(task, 'Triggers'), 'BootTrigger'), 'Enabled', 'true')
    principal = add(add(task, 'Principals'), 'Principal')
    principal.set('id', 'System')
    add(principal, 'UserId', 'S-1-5-18')
    add(principal, 'RunLevel', 'HighestAvailable')
    settings = add(task, 'Settings')
    add(settings, 'MultipleInstancesPolicy', 'IgnoreNew')
    add(settings, 'DisallowStartIfOnBatteries', 'false')
    add(settings, 'StopIfGoingOnBatteries', 'false')
    add(settings, 'AllowStartOnDemand', 'true')
    add(settings, 'StartWhenAvailable', 'true')
    add(settings, 'ExecutionTimeLimit', 'PT0S')
    add(settings, 'Hidden', 'true')
    restart = add(settings, 'RestartOnFailure')
    add(restart, 'Interval', 'PT1M')
    add(restart, 'Count', '999')
    action = add(add(task, 'Actions'), 'Exec')
    add(action, 'Command', r'C:\Windows\System32\wscript.exe')
    add(action, 'Arguments', f'"{launcher}" "{script}" "{profile}"')
    return ET.tostring(task, encoding='unicode')


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument('script')
    parser.add_argument('profile')
    parser.add_argument('launcher')
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    args.output.write_text(task_xml(args.script,args.profile,args.launcher),encoding='utf-16')


if __name__ == '__main__':
    main()
