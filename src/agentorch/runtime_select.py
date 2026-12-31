"""Select a supported runtime from verified target capabilities."""

from __future__ import annotations

from dataclasses import dataclass

from .runtime_profile import validate


@dataclass(frozen=True)
class TargetCapabilities:
    system: str
    powershell_major: int = 0
    python_major: int = 0
    has_systemd: bool = False
    has_task_scheduler: bool = False
    has_bash: bool = True


def select_runtime(target: TargetCapabilities, profile: dict | None = None) -> str:
    if profile is not None:
        settings = validate(profile)
    else:
        settings = None
    system = target.system.lower()
    if system == 'linux' and target.has_systemd and target.has_bash:
        if settings and (settings['engine'] != 'openssh' or settings.get('source_interfaces')):
            raise ValueError('Linux adapter supports OpenSSH without source-interface selection')
        return 'bash-systemd'
    if system == 'windows' and target.powershell_major >= 2 and target.has_task_scheduler:
        return 'powershell-wscript-task'
    raise ValueError('no supported silent, reboot-persistent SSH runtime')
