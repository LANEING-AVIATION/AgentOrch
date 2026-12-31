"""One transport profile contract for Linux and Windows tunnel supervisors.

Node-specific profiles remain private. Bash and PowerShell consume the same
compiled line-oriented form; PowerShell 2 cannot rely on ConvertFrom-Json.
"""

from __future__ import annotations

from dataclasses import dataclass
import argparse
import json
from pathlib import Path


@dataclass(frozen=True)
class Forward:
    direction: str
    bind: str
    listen_port: int
    target_host: str
    target_port: int

    @property
    def ssh_value(self) -> str:
        return f'{self.bind}:{self.listen_port}:{self.target_host}:{self.target_port}'


def _port(value: object) -> int:
    try:
        port = int(value)
    except (TypeError, ValueError) as error:
        raise ValueError('invalid port') from error
    if not 1 <= port <= 65535:
        raise ValueError('port outside 1..65535')
    return port


def _atom(value: object, name: str) -> str:
    if not isinstance(value, str) or not value or '\n' in value or '\r' in value:
        raise ValueError(f'invalid {name}')
    return value


def forwards(profile: dict) -> list[Forward]:
    source = profile.get('forwards')
    if not isinstance(source, list) or not source:
        raise ValueError('forwards must be a nonempty list')
    result = []
    for item in source:
        if isinstance(item, str):
            parts = item.split(':')
            if len(parts) != 4:
                raise ValueError('invalid forward')
            direction,bind,listen,target,port = 'remote',parts[0],parts[1],parts[2],parts[3]
        elif isinstance(item, dict):
            direction = item.get('direction','remote')
            bind = item.get('bind')
            listen = item.get('listen_port',item.get('remote_port'))
            target = item.get('target_host')
            port = item.get('target_port')
        else:
            raise ValueError('invalid forward')
        if direction not in ('local','remote'):
            raise ValueError('invalid forward direction')
        if bind not in ('127.0.0.1','::1'):
            raise ValueError('forward listener must bind to loopback')
        target = _atom(target,'forward target')
        if ':' in target:
            raise ValueError('IPv6 forward targets require a future adapter')
        result.append(Forward(direction,bind,_port(listen),target,_port(port)))
    if len({(f.direction,f.bind,f.listen_port) for f in result}) != len(result):
        raise ValueError('duplicate forward listener')
    return result


def validate(profile: dict) -> dict:
    if not isinstance(profile, dict):
        raise ValueError('profile must be an object')
    engine = profile.get('engine','openssh')
    if engine not in ('openssh','plink'):
        raise ValueError('unsupported tunnel engine')
    executable = profile.get('executable',profile.get('ssh'))
    for name,value in [('executable',executable),('host',profile.get('host')),
                       ('user',profile.get('user')),
                       ('identity_file',profile.get('identity_file'))]:
        _atom(value,name)
    if engine == 'openssh':
        _atom(profile.get('known_hosts_file'),'known_hosts_file')
    else:
        _atom(profile.get('host_key_fingerprint'),'host_key_fingerprint')
    aliases = profile.get('source_interfaces',[])
    if not isinstance(aliases,list):
        raise ValueError('source_interfaces must be a list')
    if aliases and engine != 'openssh':
        raise ValueError('source binding requires OpenSSH')
    for alias in aliases:
        _atom(alias,'source interface')
    values = dict(profile)
    values['engine'] = engine
    values['executable'] = executable
    values['port'] = _port(profile.get('port',22))
    values['alive_interval'] = _port(profile.get('alive_interval',30))
    values['alive_failures'] = _port(profile.get('alive_failures',3))
    values['forwards'] = forwards(profile)
    return values


def windows_profile(profile: dict) -> str:
    """Compile the canonical JSON profile to PowerShell 2-compatible data."""
    values = validate(profile)
    names = ['engine','executable','host','port','user','identity_file',
             'alive_interval','alive_failures']
    names += ['known_hosts_file'] if values['engine']=='openssh' else ['host_key_fingerprint']
    if values.get('host_key_algorithms'):
        names.append('host_key_algorithms')
    lines = [f'{name}={values[name]}' for name in names]
    lines += [f'source_interface={alias}' for alias in values.get('source_interfaces',[])]
    lines += [f"forward={'L' if item.direction=='local' else 'R'}|{item.ssh_value}"
              for item in values['forwards']]
    return '\n'.join(lines)+'\n'


def main() -> None:
    parser = argparse.ArgumentParser(description='Compile a private tunnel profile for Bash or PowerShell')
    parser.add_argument('input', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    content = windows_profile(json.loads(args.input.read_text(encoding='utf-8')))
    args.output.write_text(content, encoding='utf-8')


if __name__ == '__main__':
    main()
