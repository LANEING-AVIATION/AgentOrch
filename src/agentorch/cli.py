"""Read-only first milestone CLI."""

from __future__ import annotations

import argparse
import json
import os
import sys

from .config import load_config
from .route import candidate_route


def main() -> None:
    # The private topology is the ordinary operator workflow.  Keep the
    # original example-config commands below for reproducible read-only demos.
    if len(sys.argv) == 1:
        from .tui import main as tui_main
        tui_main()
        return
    if sys.argv[1] == 'word':
        from .word import main as word_main
        word_main(sys.argv[2:])
        return
    if sys.argv[1] == 'add':
        parser = argparse.ArgumentParser(prog='agentorch add',
            description='Enroll a directed SSH or WinRM element from a reachable source MAC')
        parser.add_argument('source_mac')
        parser.add_argument('target_ip')
        arguments = parser.parse_args(sys.argv[2:])
        from .onboarding import add
        try:
            result = add(arguments.source_mac, arguments.target_ip)
        except (ValueError, OSError) as error:
            parser.exit(1, f'agentorch add: {error}\n')
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return
    if sys.argv[1] == 'manage':
        from .tui import main as tui_main
        sys.argv.pop(1)
        tui_main()
        return
    parser = argparse.ArgumentParser(prog="agentorch")
    parser.add_argument("--config", default=os.environ.get("AGENTORCH_CONFIG"))
    actions = parser.add_subparsers(dest="action", required=True)
    actions.add_parser("inventory")
    route = actions.add_parser("route")
    route.add_argument("source")
    route.add_argument("target")
    route.add_argument("--transport", default="ssh")
    args = parser.parse_args()
    if not args.config:
        parser.error("set --config or AGENTORCH_CONFIG")
    config = load_config(args.config)
    if args.action == "inventory":
        result = {"hosts": config["hosts"], "route_count": len(config["routes"])}
    else:
        path = candidate_route(config, args.source, args.target, args.transport)
        result = {"source": args.source, "target": args.target, "transport": args.transport,
                  "candidate_only": True, "authenticated": False,
                  "route_ids": [edge["id"] for edge in path]}
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
