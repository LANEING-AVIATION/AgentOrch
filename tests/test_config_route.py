import unittest
from pathlib import Path

from agentorch.config import ConfigError, load_config
from agentorch.route import candidate_route


EXAMPLE = Path(__file__).resolve().parents[1] / "examples" / "cluster.json"


class ConfigRouteTests(unittest.TestCase):
    def test_candidate_shortest_path(self):
        cfg = load_config(EXAMPLE)
        self.assertEqual([r["id"] for r in candidate_route(cfg, "controller", "builder")],
                         ["direct-builder"])

    def test_route_fallback_on_configured_topology(self):
        cfg = load_config(EXAMPLE)
        cfg["routes"] = [r for r in cfg["routes"] if r["id"] != "direct-builder"]
        self.assertEqual([r["id"] for r in candidate_route(cfg, "controller", "builder")],
                         ["via-relay-1", "via-relay-2"])

    def test_invalid_endpoint(self):
        cfg = load_config(EXAMPLE)
        cfg["routes"][0]["to"] = "missing"
        import json
        from tempfile import TemporaryDirectory
        with TemporaryDirectory() as directory:
            path = Path(directory) / "bad.json"
            path.write_text(json.dumps(cfg))
            with self.assertRaises(ConfigError):
                load_config(path)


if __name__ == "__main__":
    unittest.main()
