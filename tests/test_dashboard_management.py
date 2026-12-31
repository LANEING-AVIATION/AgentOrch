import importlib.util
from pathlib import Path
import unittest


spec = importlib.util.spec_from_file_location(
    'agentorch_dashboard_test', Path(__file__).resolve().parents[1]/'private/dashboard.py')
dashboard = importlib.util.module_from_spec(spec)
spec.loader.exec_module(dashboard)


class DashboardManagementTests(unittest.TestCase):
    def test_password_management_account_overrides_banner_probe_account(self):
        route={'username':'admin','probe':{'username':'probe','identity_only':True}}
        self.assertEqual(dashboard.management_username(route,{'password':'secret'}),'admin')
        self.assertEqual(dashboard.management_username(route,{}),'probe')
