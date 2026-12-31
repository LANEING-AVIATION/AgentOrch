"""Portable reverse SSH runner; the OS service manager is the second supervisor."""

from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import time

from .runtime_profile import validate


def command(profile: dict) -> list[str]:
    profile = validate(profile)
    if profile['engine'] != 'openssh':
        raise ValueError('Python runner supports OpenSSH; select the Windows adapter for Plink')
    if profile.get('source_interfaces'):
        raise ValueError('Python runner does not select source interfaces; select the Windows adapter')
    args = [profile['executable'], '-N', '-T', '-F', os.devnull,
            '-i', profile['identity_file'], '-p', str(profile['port']),
            '-o', 'IdentitiesOnly=yes', '-o', 'BatchMode=yes',
            '-o', 'StrictHostKeyChecking=yes',
            '-o', 'UserKnownHostsFile='+profile['known_hosts_file'],
            '-o', 'ExitOnForwardFailure=yes',
            '-o', 'ServerAliveInterval='+str(profile['alive_interval']),
            '-o', 'ServerAliveCountMax='+str(profile['alive_failures'])]
    for forward in profile['forwards']:
        args += ['-L' if forward.direction == 'local' else '-R', forward.ssh_value]
    if profile.get('host_key_algorithms'):
        args += ['-o', 'HostKeyAlgorithms='+profile['host_key_algorithms']]
    args.append(profile['user']+'@'+profile['host'])
    return args


def run(profile: dict) -> None:
    argv = command(profile)
    delay = 2
    while True:
        start = time.monotonic()
        options = {'stdin': subprocess.DEVNULL, 'stdout': subprocess.DEVNULL,
                   'stderr': subprocess.DEVNULL}
        if sys.platform == 'win32':
            options['creationflags'] = subprocess.CREATE_NO_WINDOW
        child = subprocess.Popen(argv, **options)
        try:
            child.wait()
        except KeyboardInterrupt:
            child.terminate()
            try:
                child.wait(timeout=5)
            except subprocess.TimeoutExpired:
                child.kill()
            return
        if time.monotonic()-start > 60:
            delay = 2
        else:
            delay = min(60, delay*2)
        time.sleep(delay)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument('profile', type=Path)
    args = parser.parse_args()
    run(json.loads(args.profile.read_text(encoding='utf-8')))


if __name__ == '__main__':
    main()
