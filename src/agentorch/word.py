"""Operate on an existing Word window through the registered desktop broker."""

import argparse
import base64
import json

from .tui import Store
from .virtual_machine import host_transport


def operate(store, node, action, document='', text='', search='', save=False):
    machines = store.info['machines']
    matches = [key for key, item in machines.items()
               if node in (key, item.get('name'), item.get('mnemonic'))
               or store.info['mac_index'].get(node.lower()) == key]
    if len(matches) != 1 or machines[matches[0]].get('platform') != 'windows':
        raise ValueError('Select one registered Windows node')
    if action not in ('ListOpen', 'FindOpen', 'Append', 'Replace'):
        raise ValueError('Unsupported Word operation')
    payload = base64.b64encode(json.dumps(dict(document=document, text=text,
                                               search=search, save=save)).encode()).decode()
    if len(payload) > 1800:
        raise ValueError('Word request too large')
    import uuid
    name = 'AgentOrch-Word-' + uuid.uuid4().hex
    worker = r"""
$ErrorActionPreference='Stop'
try {
    & 'C:\ProgramData\AgentOrch\word_com.ps1' -Action ACTION -Payload PAYLOAD |
        Set-Content -Encoding UTF8 'C:\ProgramData\AgentOrch\NAME.txt'
} catch {
    $_.Exception.Message | Set-Content -Encoding UTF8 'C:\ProgramData\AgentOrch\NAME.txt'
}
""".replace('NAME', name).replace('ACTION', action).replace('PAYLOAD', payload)
    task = base64.b64encode(worker.encode('utf-16le')).decode()
    script = r"""
$ProgressPreference='SilentlyContinue'
$ErrorActionPreference='Stop'
$name='NAME'
$out="C:\ProgramData\AgentOrch\$name.txt"
$launcher="C:\ProgramData\AgentOrch\$name.vbs"
[IO.File]::WriteAllBytes($launcher,[Convert]::FromBase64String('LAUNCHER'))
$action=New-ScheduledTaskAction -Execute "$env:SystemRoot\System32\wscript.exe" -Argument "//B //NoLogo $launcher TASK"
$principal=New-ScheduledTaskPrincipal -UserId ([Security.Principal.WindowsIdentity]::GetCurrent().Name) -LogonType Interactive -RunLevel Limited
Register-ScheduledTask -TaskName $name -Action $action -Principal $principal | Out-Null
try {
    Start-ScheduledTask -TaskName $name
    for($i=0;$i -lt 25 -and !(Test-Path $out);$i++){Start-Sleep 1}
    if(!(Test-Path $out)){throw 'Word operation timed out'}
    Get-Content $out
} finally {
    Unregister-ScheduledTask $name -Confirm:$false
    Remove-Item $out,$launcher -ErrorAction SilentlyContinue
}
""".replace('NAME', name).replace('TASK', task)
    from pathlib import Path
    launcher = Path(__file__).resolve().parents[2] / 'runtime/windows/word_hidden.vbs'
    script = script.replace('LAUNCHER', base64.b64encode(launcher.read_bytes()).decode())
    transport = host_transport(store, matches[0])
    try:
        channel = transport.open_session(timeout=8)
        channel.settimeout(45)
        encoded = base64.b64encode(script.encode('utf-16le')).decode()
        channel.exec_command('powershell.exe -NoProfile -NonInteractive -EncodedCommand ' + encoded)
        output = channel.makefile().read().decode('utf-8', 'replace')
        if not output:
            output = channel.makefile_stderr().read().decode("utf-8", "replace")
        for line in output.splitlines():
            if 'AGENTORCH_WORD:' in line:
                return json.loads(base64.b64decode(line.split('AGENTORCH_WORD:', 1)[1]))
        raise ValueError('Word did not confirm the operation: ' + output[-500:])
    finally:
        transport.close()


def main(args):
    parser = argparse.ArgumentParser(prog='agentorch word')
    parser.add_argument('node')
    commands = parser.add_subparsers(dest='action', required=True)
    commands.add_parser('list')
    commands.add_parser('find').add_argument('document')
    for name in ('append', 'replace'):
        command = commands.add_parser(name)
        command.add_argument('document')
        if name == 'replace':
            command.add_argument('search')
        command.add_argument('text')
        command.add_argument('--save', action='store_true')
    values = vars(parser.parse_args(args))
    values['action'] = {'list':'ListOpen', 'find':'FindOpen', 'append':'Append',
                        'replace':'Replace'}[values['action']]
    try:
        print(json.dumps(operate(Store(), **values), ensure_ascii=False))
    except (OSError, ValueError) as error:
        parser.exit(1, (str(error) or type(error).__name__) + '\n')
