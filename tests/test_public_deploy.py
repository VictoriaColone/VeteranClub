import importlib.util
from pathlib import Path
from subprocess import CompletedProcess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch


def load_module():
    target = Path(__file__).resolve().parents[1] / "deploy" / "public" / "setup-public.py"
    spec = importlib.util.spec_from_file_location("setup_public", target)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class PublicDeployConfigTest(unittest.TestCase):
    def test_vpn_retirement_disables_template_instance_and_backs_up_matching_names(self):
        mod = load_module()
        with TemporaryDirectory() as directory:
            root = Path(directory)
            targets = (root / "etc/norman-vpn", root / "usr/local/lib/norman-vpn")
            for target in targets:
                target.mkdir(parents=True)
                (target / "marker").write_text(str(target))

            def system_command(*args, required=True):
                if args[1] == "show":
                    return CompletedProcess(args, 0, "loaded\n")
                return CompletedProcess(args, 3 if args[1] == "is-active" else 0)

            with (
                patch.object(mod, "VPN_PATHS", targets),
                patch.object(mod, "VPN_BACKUP_DIR", root / "backups"),
                patch.object(mod.shutil, "which", return_value=None),
                patch.object(mod, "run", side_effect=system_command) as run,
            ):
                result = mod.retire_vpn()

            run.assert_any_call("systemctl", "disable", "--now", "wg-quick@wg-norman.service")
            for target in targets:
                self.assertFalse(target.exists())
                saved = Path(result["backup"]) / target.relative_to(target.anchor) / "marker"
                self.assertEqual(saved.read_text(), str(target))

    def test_public_vhost_serves_www_entries_and_maps_legacy_links(self):
        mod = load_module()
        conf = mod.host_nginx_config(
            "veteranclub.icu",
            Path("/etc/letsencrypt/live/veteranclub.icu"),
            Path("/opt/norman-club/current/web"),
            api_port=8092,
            acme_root=Path("/var/www/junmao-acme"),
        )
        self.assertNotIn("NORMAN VPN ONLY", conf)
        self.assertNotIn("http_x_session_audience", conf)
        self.assertEqual(conf.count("server_name www.veteranclub.icu veteranclub.icu;"), 2)
        self.assertIn("root /var/www/junmao-acme;", conf)
        self.assertIn("return 308 https://www.veteranclub.icu$request_uri;", conf)
        self.assertNotIn("return 308 https://veteranclub.icu", conf)
        for old in ("/mobile", "/mobile/", "/mobile/index.html"):
            self.assertIn(f"    {old} /;", conf)
        for old in ("/admin", "/admin/", "/admin/home", "/home/admin/"):
            self.assertIn(f"    {old} /home/admin;", conf)
        self.assertEqual(conf.count("return 302 https://www.veteranclub.icu$junmao_legacy_entry$is_args$args;"), 2)
        for path, target in (("/", "/mobile/index.html"), ("/home/admin", "/admin/index.html")):
            block = conf.split(f"location = {path} {{", 1)[1].split("\n    }", 1)[0]
            self.assertIn("if ($host = veteranclub.icu) { return 302 https://www.veteranclub.icu$uri$junmao_www_args; }", block)
            self.assertIn(f"try_files {target} =404;", block)
        self.assertIn('default "?entry=www&$args";', conf)
        for path in ("/mobile/assets/", "/mobile/static/", "/admin/assets/"):
            self.assertIn(f"location ^~ {path}", conf)
        self.assertIn("server 127.0.0.1:8092;", conf)
        self.assertIn("location = /api/v1/auth/sms/login/acceptance { return 404; }", conf)
        self.assertIn("location ^~ /api/v1/acceptance/ { return 404; }", conf)
        self.assertIn("location = /api/v1/players/events", conf)
        self.assertIn("proxy_http_version 1.1;", conf)
        self.assertIn("proxy_buffering off;", conf)
        self.assertIn("proxy_read_timeout 75s;", conf)

    def test_single_domain_config_preserves_explicit_hostname(self):
        mod = load_module()
        for domain, include_www in (("club.example.com", False), ("www.example.com", True)):
            with self.subTest(domain=domain, include_www=include_www):
                conf = mod.host_nginx_config(domain, Path("/certs"), Path("/web"), include_www=include_www)
                self.assertEqual(mod.public_domain(domain, include_www), domain)
                self.assertEqual(conf.count(f"server_name {domain};"), 2)
                self.assertIn(f"return 308 https://{domain}$request_uri;", conf)
                self.assertNotIn("$junmao_www_args", conf)
                self.assertNotIn("www.www.", conf)

    def test_wechat_verification_stays_outside_releases_for_http_and_https(self):
        mod = load_module()
        location = r"location ~ ^/MP_verify_[A-Za-z0-9]+[.]txt\z {"
        for release in ("first", "second"):
            with self.subTest(release=release):
                site_root = Path("/releases") / release / "web"
                conf = mod.host_nginx_config("veteranclub.icu", Path("/certs"), site_root)
                self.assertIn(f"root {site_root};", conf)
                http, https = conf.split("listen 443 ssl;")
                for server in (http, https):
                    block = server.split(location, 1)[1].split("\n    }", 1)[0]
                    self.assertIn("if ($host != www.veteranclub.icu)", block)
                    self.assertIn("root /var/www/junmao-wechat-verification;", block)
                    self.assertIn("default_type text/plain;", block)
                    self.assertIn("limit_except GET { deny all; }", block)
                    self.assertIn("disable_symlinks on;", block)
                    self.assertIn("try_files $uri =404;", block)
                    self.assertIn("location /MP_verify_ { return 404; }", server)

    def test_rejects_malformed_domain_names(self):
        mod = load_module()
        for bad in ("", "https://veteranclub.icu", "veteranclub.icu/admin", "bad_domain.com", "-bad.com"):
            with self.assertRaises(ValueError):
                mod.host_nginx_config(bad, Path("/etc/certs"), Path("/var/www"))


if __name__ == "__main__":
    unittest.main()
