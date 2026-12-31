"""Audit controller access coverage without exposing private connection parameters."""

from __future__ import annotations


def coverage(config: dict, info: dict) -> list[dict]:
    """Return configured capabilities, not a claim of live reachability."""
    result = []
    managers = {cluster['manager']: key for key,cluster in info.get('clusters',{}).items()}
    for mac, machine in info['machines'].items():
        ssh = []
        for route in config.get('routes', []):
            if route.get('target') != mac or route.get('protocol') != 'ssh':
                continue
            credential = config.get('credentials', {}).get(route.get('credential'), {})
            has_identity = bool(credential.get('identity_file') or
                                credential.get('private_key') or
                                (credential.get('password') and route.get('username')))
            via = route.get('via', [])
            enabled = has_identity and not route.get('probe', {}).get('identity_only')
            windows = machine.get('platform') == 'windows'
            ssh.append({'route': route['id'], 'authenticated_candidate': has_identity,
                        'probe_only': bool(route.get('probe',{}).get('identity_only')),
                        'standard_ssh': enabled,
                        'desktop_commands': enabled and windows,
                        'rdp': enabled and windows and mac in config.get('rdp_sessions', {}),
                        'via': len(via),
                        'via_cluster_manager': next((managers[hop] for hop in via
                                                    if hop in managers), None)})
        systems = machine.get('operating_systems') or ([machine['platform']]
            if machine.get('platform') else [])
        result.append({'machine': mac, 'name': machine.get('mnemonic', mac),
                       'platforms': systems, 'ssh_routes': ssh,
                       'rdp_profile': mac in config.get('rdp_sessions', {}),
                       'ssh_session_broker': False})
    return result
