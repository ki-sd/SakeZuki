#!/usr/bin/env python3
"""Render the initial TLS template and preserve existing proxy controls."""
import argparse
from pathlib import Path

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("repository", type=Path)
parser.add_argument("destination", type=Path)
args = parser.parse_args()

server = (args.repository / "nginx/server.conf").read_text()
if "http://backend:8080" not in server or "http://frontend:3000" not in server:
    parser.error("existing proxy targets were not found")
server = server.replace("http://backend:8080", "http://sakezuki_backend")
server = server.replace("http://frontend:3000", "http://sakezuki_frontend")
server = """
# 유지보수 표식은 Nginx 재기동과 실행기 중단 이후에도 공개 요청을 차단한다.
if (-f /etc/nginx/blue-green/maintenance.flag) {
    return 503 "sakezuki schema maintenance";
}
""" + server
server += """
location ^~ /_next/static/ {
    alias /etc/nginx/blue-green/static/;
    add_header Cache-Control "public, max-age=31536000, immutable";
    add_header X-Content-Type-Options nosniff always;
    add_header Referrer-Policy no-referrer always;
}
location = /__sakezuki_release {
    access_log off;
    default_type text/plain;
    add_header Cache-Control "no-store" always;
    add_header X-Content-Type-Options nosniff always;
    add_header Referrer-Policy no-referrer always;
    return 200 "$sakezuki_release";
}
"""
template = (args.repository / "nginx/https.conf.template").read_text()
template = 'include /etc/nginx/blue-green/active.conf;\n' + template.replace(
    "include /etc/nginx/sakezuki/server.conf;", server
)
with args.destination.open("x") as output:
    output.write(template)
