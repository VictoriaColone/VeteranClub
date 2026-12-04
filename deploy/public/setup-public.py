#!/usr/bin/env python3
"""Retire legacy WireGuard VPN ingress and deploy Junmao Esports on public HTTPS + Aliyun Redis + RDS."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time
import urllib.error
import urllib.request

DOMAIN_RE = re.compile(r"(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,24}")
RELEASE_RE = re.compile(r"[A-Za-z0-9][A-Za-z0-9_-]{6,63}")


def run(*args, required=True):
    result = subprocess.run(args, text=True, capture_output=True, timeout=120)
    if required and result.returncode != 0:
        detail = (result.stderr or result.stdout or "").strip()
        raise RuntimeError(f"{args[0]} failed ({result.returncode}): {detail}")
    return result


def atomic_write(path: Path, content: str, mode: int = 0o644):
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp = tempfile.mkstemp(prefix=".junmao-", dir=path.parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as handle:
            os.fchmod(handle.fileno(), mode)
            handle.write(content)
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(tmp, path)
    finally:
        Path(tmp).unlink(missing_ok=True)


def iptables_delete(chain: str, *rule: str):
    while run("iptables", "-w", "5", "-C", chain, *rule, required=False).returncode == 0:
        run("iptables", "-w", "5", "-D", chain, *rule, required=False)


def retire_vpn() -> dict:
    removed = []
    for unit in ("norman-staff-gateway.service", "wg-quick@wg-norman.service"):
        if run("systemctl", "list-unit-files", unit, required=False).returncode == 0:
            run("systemctl", "disable", "--now", unit, required=False)
            removed.append(unit)

    if shutil.which("iptables"):
        iptables_delete("INPUT", "-p", "udp", "--dport", "51820", "-m", "comment", "--comment", "norman-vpn", "-j", "ACCEPT")
        iptables_delete("INPUT", "-i", "wg-norman", "-m", "comment", "--comment", "norman-vpn", "-j", "NORMAN_VPN_INPUT")
        for direction in ("-i", "-o"):
            iptables_delete("FORWARD", direction, "wg-norman", "-m", "comment", "--comment", "norman-vpn", "-j", "DROP")
        run("iptables", "-w", "5", "-F", "NORMAN_VPN_INPUT", required=False)
        run("iptables", "-w", "5", "-X", "NORMAN_VPN_INPUT", required=False)

    backup_root = Path("/var/backups/norman-vpn-retired") / str(int(time.time()))
    backup_root.mkdir(parents=True, mode=0o700)

    for target in (
        Path("/etc/norman-vpn"),
        Path("/etc/wireguard/wg-norman.conf"),
        Path("/usr/local/lib/norman-vpn"),
        Path("/etc/systemd/system/norman-staff-gateway.service"),
        Path("/etc/nginx/conf.d/norman-private-preview.conf"),
    ):
        if target.exists():
            dest = backup_root / target.name
            if target.is_dir():
                shutil.copytree(target, dest)
                shutil.rmtree(target)
            else:
                shutil.copy2(target, dest)
                target.unlink()
            removed.append(str(target))

    run("systemctl", "daemon-reload", required=False)
    return {"vpnRetired": True, "removed": removed, "backup": str(backup_root)}


def host_nginx_config(domain: str, cert_dir: Path, web_root: Path, api_port: int = 8080, include_www: bool = True) -> str:
    if not DOMAIN_RE.fullmatch(domain):
        raise ValueError("Invalid domain name")
    www_domain = f"www.{domain}" if include_www and not domain.startswith("www.") else ""
    redirect_block = ""
    if www_domain:
        redirect_block = f"""
server {{
    listen 80;
    listen [::]:80;
    server_name {www_domain};
    location ^~ /.well-known/acme-challenge/ {{
        root /var/www/html;
    }}
    location / {{
        return 308 https://{domain}$request_uri;
    }}
}}

server {{
    listen 443 ssl;
    listen [::]:443 ssl;
    server_name {www_domain};
    ssl_certificate {cert_dir}/fullchain.pem;
    ssl_certificate_key {cert_dir}/privkey.pem;
    ssl_protocols TLSv1.2 TLSv1.3;
    return 308 https://{domain}$request_uri;
}}
"""
    return f"""limit_req_zone $binary_remote_addr zone=junmao_api:10m rate=20r/s;
map $uri $junmao_auth_limit_key {{
    default "";
    ~^/api/v1/auth/ $binary_remote_addr;
}}
limit_req_zone $junmao_auth_limit_key zone=junmao_login:10m rate=2r/s;
limit_req_status 429;

log_format junmao_safe '$remote_addr $request_method $uri $status $request_time';

upstream junmao_backend {{
    server 127.0.0.1:{api_port};
    keepalive 16;
}}
{redirect_block}
server {{
    listen 80;
    listen [::]:80;
    server_name {domain};
    location ^~ /.well-known/acme-challenge/ {{
        root /var/www/html;
    }}
    location / {{
        return 308 https://{domain}$request_uri;
    }}
}}

server {{
    listen 443 ssl;
    listen [::]:443 ssl;
    server_name {domain};

    ssl_certificate {cert_dir}/fullchain.pem;
    ssl_certificate_key {cert_dir}/privkey.pem;
    ssl_protocols TLSv1.2 TLSv1.3;
    ssl_session_cache shared:JunmaoTLS:10m;
    ssl_session_timeout 10m;
    ssl_session_tickets off;

    root {web_root};
    index index.html;

    client_max_body_size 64k;
    client_body_timeout 10s;
    client_header_timeout 10s;
    access_log /var/log/nginx/junmao-access.log junmao_safe;
    error_log /var/log/nginx/junmao-error.log warn;

    gzip on;
    gzip_comp_level 5;
    gzip_min_length 1024;
    gzip_vary on;
    gzip_types text/plain text/css application/json application/javascript image/svg+xml;

    add_header X-Content-Type-Options nosniff always;
    add_header Referrer-Policy strict-origin-when-cross-origin always;
    add_header X-Frame-Options DENY always;
    add_header Strict-Transport-Security "max-age=31536000" always;

    location = / {{ return 302 /mobile/; }}
    location = /mobile {{ return 302 /mobile/; }}
    location = /admin {{ return 302 /admin/home; }}
    location = /admin/ {{ return 302 /admin/home; }}

    location ^~ /mobile/assets/ {{
        expires 365d;
        add_header Cache-Control "public, max-age=31536000, immutable" always;
        add_header X-Content-Type-Options nosniff always;
        try_files $uri =404;
    }}

    location ^~ /admin/assets/ {{
        expires 365d;
        add_header Cache-Control "public, max-age=31536000, immutable" always;
        add_header X-Content-Type-Options nosniff always;
        try_files $uri =404;
    }}

    location /mobile/ {{
        add_header Cache-Control "no-cache" always;
        add_header X-Content-Type-Options nosniff always;
        add_header Referrer-Policy strict-origin-when-cross-origin always;
        add_header X-Frame-Options DENY always;
        add_header Strict-Transport-Security "max-age=31536000" always;
        try_files $uri $uri/ /mobile/index.html;
    }}

    location ^~ /admin/ {{
        add_header Cache-Control "no-cache" always;
        add_header X-Content-Type-Options nosniff always;
        add_header Referrer-Policy strict-origin-when-cross-origin always;
        add_header X-Frame-Options DENY always;
        add_header Strict-Transport-Security "max-age=31536000" always;
        try_files $uri /admin/index.html;
    }}

    location = /api/v1/players/events {{
        limit_req zone=junmao_api burst=20 nodelay;
        proxy_pass http://junmao_backend/v1/players/events;
        proxy_http_version 1.1;
        proxy_set_header Connection "";
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For "";
        proxy_set_header X-Forwarded-Proto https;
        proxy_buffering off;
        proxy_cache off;
        proxy_connect_timeout 3s;
        proxy_read_timeout 75s;
        proxy_hide_header X-Powered-By;
    }}

    location /api/ {{
        limit_req zone=junmao_api burst=40 nodelay;
        limit_req zone=junmao_login burst=10 nodelay;
        proxy_pass http://junmao_backend/;
        proxy_http_version 1.1;
        proxy_set_header Connection "";
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For "";
        proxy_set_header X-Forwarded-Proto https;
        proxy_connect_timeout 3s;
        proxy_read_timeout 30s;
        proxy_hide_header X-Powered-By;
    }}

    location ~ /\\. {{ deny all; }}
}}
"""


def deploy_bundle(bundle: Path, release: str, domain: str, cert_dir: Path, include_www: bool) -> dict:
    if not RELEASE_RE.fullmatch(release):
        raise ValueError("Invalid release identifier")
    base = Path("/opt/norman-club")
    releases = base / "releases"
    releases.mkdir(parents=True, mode=0o755, exist_ok=True)
    Path("/var/log/norman-club").mkdir(parents=True, mode=0o750, exist_ok=True)
    if run("id", "-u", "norman-app", required=False).returncode != 0:
        run("useradd", "--system", "--no-create-home", "--shell", "/usr/sbin/nologin", "norman-app")
    shutil.chown("/var/log/norman-club", user="norman-app", group="norman-app")

    env_file = Path("/etc/norman-club/api.env")
    if not env_file.is_file():
        raise ValueError("Missing /etc/norman-club/api.env; prepare server secrets before deployment")

    target = releases / release
    if not target.exists():
        stage = Path(tempfile.mkdtemp(prefix=".stage-", dir=releases))
        try:
            with tarfile.open(bundle, mode="r:gz") as archive:
                archive.extractall(stage, filter="data")
            for required in ("norman-server.jar", "web/mobile/index.html", "web/admin/index.html"):
                if not (stage / required).is_file():
                    raise ValueError(f"Bundle missing {required}")
            for root, dirs, files in os.walk(stage):
                os.chmod(root, 0o755)
                for name in files:
                    os.chmod(os.path.join(root, name), 0o644)
            stage.chmod(0o755)
            os.rename(stage, target)
        finally:
            if stage.exists():
                shutil.rmtree(stage)

    tmp_link = base / f".current-{os.urandom(6).hex()}"
    tmp_link.symlink_to(target)
    os.replace(tmp_link, base / "current")

    service_path = Path("/etc/systemd/system/norman-club.service")
    atomic_write(service_path, (Path(__file__).with_name("norman-club.service")).read_text(), 0o644)

    if run("systemctl", "is-active", "--quiet", "norman-acceptance.service", required=False).returncode == 0:
        run("systemctl", "disable", "--now", "norman-acceptance.service", required=False)

    run("systemctl", "daemon-reload")
    run("systemctl", "enable", "--now", "norman-club.service")
    run("systemctl", "restart", "norman-club.service")

    healthy = False
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    for _ in range(45):
        try:
            with opener.open("http://127.0.0.1:8080/actuator/health", timeout=2) as resp:
                if json.loads(resp.read(4096)).get("status") == "UP":
                    healthy = True
                    break
        except (OSError, ValueError):
            pass
        time.sleep(1)
    if not healthy:
        raise RuntimeError("norman-club.service failed health check on 127.0.0.1:8080")

    site_available = Path("/etc/nginx/sites-available/norman-club")
    atomic_write(site_available, host_nginx_config(domain, cert_dir, base / "current/web", 8080, include_www), 0o644)
    site_enabled = Path("/etc/nginx/sites-enabled/norman-club")
    if site_enabled.exists() or site_enabled.is_symlink():
        site_enabled.unlink()
    site_enabled.symlink_to(site_available)
    for legacy in ("default", "norman-acceptance"):
        legacy_link = Path("/etc/nginx/sites-enabled") / legacy
        if legacy_link.exists() or legacy_link.is_symlink():
            legacy_link.unlink()

    run("nginx", "-t")
    run("systemctl", "reload", "nginx")
    return {
        "deployed": True,
        "release": release,
        "mobileUrl": f"https://{domain}/mobile/",
        "adminUrl": f"https://{domain}/admin/home",
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("retire-vpn")
    dep = sub.add_parser("deploy")
    dep.add_argument("--bundle", type=Path, required=True)
    dep.add_argument("--release", required=True)
    dep.add_argument("--domain", required=True)
    dep.add_argument("--cert-dir", type=Path, required=True)
    dep.add_argument("--no-www", action="store_true")

    args = parser.parse_args()
    if os.geteuid() != 0:
        raise SystemExit("Run as root on the target server")
    if args.command == "retire-vpn":
        print(json.dumps(retire_vpn(), ensure_ascii=False))
    elif args.command == "deploy":
        print(json.dumps(deploy_bundle(args.bundle, args.release, args.domain, args.cert_dir, not args.no_www), ensure_ascii=False))


if __name__ == "__main__":
    main()
