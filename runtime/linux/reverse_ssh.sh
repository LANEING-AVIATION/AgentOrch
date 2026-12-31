#!/usr/bin/env bash
# Shared AgentOrch relay profile runner for Linux nodes.
set -u
profile=${1:?profile path required}
mode=${2:-run}
engine= executable= host= port=22 user= identity_file= known_hosts_file=
host_key_algorithms= alive_interval=30 alive_failures=3
declare -a forwards=()
while IFS= read -r line || [[ -n $line ]]; do
  [[ $line == \#* || $line != *=* ]] && continue
  key=${line%%=*}; value=${line#*=}
  case $key in
    engine|executable|host|port|user|identity_file|known_hosts_file|host_key_algorithms|alive_interval|alive_failures)
      printf -v "$key" '%s' "$value" ;;
    forward) forwards+=("$value") ;;
    source_interface) echo 'Linux Bash adapter does not select source interfaces' >&2; exit 2 ;;
    *) echo 'Unknown profile field' >&2; exit 2 ;;
  esac
done < "$profile"
[[ $engine == openssh && -n $executable && -n $host && -n $user &&
   -n $identity_file && -n $known_hosts_file && ${#forwards[@]} -gt 0 ]] || exit 2
args=(-N -T -F /dev/null -i "$identity_file" -p "$port"
  -o IdentitiesOnly=yes -o BatchMode=yes -o StrictHostKeyChecking=yes
  -o "UserKnownHostsFile=$known_hosts_file" -o ExitOnForwardFailure=yes
  -o "ServerAliveInterval=$alive_interval" -o "ServerAliveCountMax=$alive_failures")
[[ -z $host_key_algorithms ]] || args+=(-o "HostKeyAlgorithms=$host_key_algorithms")
for spec in "${forwards[@]}"; do
  [[ $spec =~ ^([LR])\|(127\.0\.0\.1:[0-9]+:[^:]+:[0-9]+)$ ]] || exit 2
  args+=("-${BASH_REMATCH[1]}" "${BASH_REMATCH[2]}")
done
args+=("$user@$host")
[[ $mode != check ]] || { echo valid; exit 0; }
[[ $mode == run ]] || exit 2
delay=2
while :; do
  start=$SECONDS
  "$executable" "${args[@]}" </dev/null >/dev/null 2>&1 || true
  if (( SECONDS-start >= 60 )); then delay=2
  else (( delay = delay < 60 ? delay * 2 : 60 )); fi
  sleep "$delay"
done
