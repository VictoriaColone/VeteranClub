import importlib.util
from pathlib import Path
import unittest


def load_module():
    target = Path(__file__).resolve().parents[1] / "deploy" / "public" / "setup-public.py"
    spec = importlib.util.spec_from_file_location("setup_public", target)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class PublicDeployConfigTest(unittest.TestCase):
    def test_host_nginx_removes_vpn_blocks_and_routes_admin_home_and_sse(self):
        mod = load_module()
        conf = mod.host_nginx_config(
            "veteranclub.icu",
            Path("/etc/letsencrypt/live/veteranclub.icu"),
            Path("/opt/norman-club/current/web"),
        )
        self.assertNotIn("NORMAN VPN ONLY", conf)
        self.assertNotIn("http_x_session_audience", conf)
        self.assertIn("location = /admin { return 302 /admin/home; }", conf)
        self.assertIn("location = /admin/ { return 302 /admin/home; }", conf)
        self.assertIn("try_files $uri /admin/index.html;", conf)
        self.assertIn("location = /api/v1/players/events", conf)
        self.assertIn("proxy_http_version 1.1;", conf)
        self.assertIn("proxy_buffering off;", conf)
        self.assertIn("proxy_read_timeout 75s;", conf)
        self.assertIn("server_name www.veteranclub.icu;", conf)
        self.assertIn("return 308 https://veteranclub.icu$request_uri;", conf)

    def test_rejects_malformed_domain_names(self):
        mod = load_module()
        for bad in ("", "https://veteranclub.icu", "veteranclub.icu/admin", "bad_domain.com", "-bad.com"):
            with self.assertRaises(ValueError):
                mod.host_nginx_config(bad, Path("/etc/certs"), Path("/var/www"))


if __name__ == "__main__":
    unittest.main()
