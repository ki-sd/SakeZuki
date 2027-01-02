#!/usr/bin/env python3
"""Exercise real disposable Nginx TLS, Compose slots and static asset continuity."""
import contextlib
import fcntl
import io
import json
import os
from pathlib import Path
import socket
import ssl
import statistics
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request
from unittest.mock import patch

from release import DeployError, Deployment, command, replace
from test_release import payload

REPO = Path(__file__).resolve().parents[2]


class LocalImages(Deployment):
    def image(self, release, kind):
        return f"{self.config['project_prefix']}-{kind}:{release['generation']}"

    def compose(self, release, *args, **kwargs):
        # Release images are local fixtures. Production registry resolution is not altered.
        if args == ("pull",):
            return None
        return super().compose(release, *args, **kwargs)

    def slot_ready(self, release):
        try:
            return super().slot_ready(release)
        except subprocess.CalledProcessError:
            slot = release["slot"]
            self.nginx("wget", "-Y", "off", "-S", "-T", "3", "-O", "-",
                       f"http://sakezuki-backend-{slot}:8080/api/health/ready")
            raise

    def wait(self, operation, description, seconds=45):
        super().wait(operation, description, min(seconds, 20))

    def preflight(self):
        command("docker", "network", "inspect", self.config["network"], capture=True)


def build_fixture(temp, deployment, number):
    asset = temp / "asset"
    asset.write_text(f"static for {number}")
    for kind, port in (("backend", 8080), ("frontend", 3000)):
        conf = temp / "fixture.conf"
        conf.write_text(f"""
server {{
    listen {port};
    location = /api/health/ready {{ default_type application/json; return 200 '{{"status":"UP","oauthProviderContract":"auth-next-03:off","memberIdentityContract":"auth-next-03a:v20","creditContract":"auth-next-05:v22:Asia/Seoul:10:1209600:3:10","accountSecurityContract":"auth-next-07:v24:false:false:false","sessionManagementContract":"auth-next-08:v25:family-required","verificationContract":"auth-next-06:v23:00000000-0000-0000-0000-000000000000","onboardingContract":"auth-next-04:v21:0000000000000000000000000000000000000000000000000000000000000000","signupPolicy":"auth-next-02:CLOSED:false:00000000-0000-0000-0000-000000000000"}}'; }}
    location = /api/sake/list {{ default_type application/json; return 200 '{{"list":[],"version":{number}}}'; }}
    location / {{ default_type text/html; return 200 '<html><body>frontend-{number}</body></html>'; }}
}}
""")
        dockerfile = temp / "Dockerfile"
        dockerfile.write_text(
            "FROM nginx:alpine\nCOPY fixture.conf /etc/nginx/conf.d/default.conf\n"
            f"COPY asset /app/.next/static/chunks/asset-{number}.js\n"
        )
        command("docker", "build", "--quiet", "-t", deployment.image(payload(number), kind),
                "--label", "org.opencontainers.image.revision=" + payload(number)["sha"], str(temp), capture=True)


def request_sequence(port, cert, stop, timings, failures):
    context = ssl.create_default_context(cafile=str(cert))
    while not stop.is_set():
        started = time.monotonic()
        try:
            with urllib.request.urlopen(f"https://localhost:{port}/", context=context, timeout=4) as response:
                if b"frontend-" not in response.read():
                    failures.append("body")
        except OSError as error:
            failures.append(type(error).__name__)
        timings.append((time.monotonic() - started) * 1000)
        stop.wait(0.08)


def pause_after_switch(root):
    class PausedSwitch(LocalImages):
        def verify_https(self, release, local):
            super().verify_https(release, local)
            if not local and release["generation"] == 3:
                (root / "switched").touch()
                time.sleep(120)

    with (root / "lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        with patch("sys.stdin", io.StringIO(json.dumps(payload(3)))):
            PausedSwitch(root).run("deploy")


def main():
    with tempfile.TemporaryDirectory(dir=REPO.parent, prefix="sz-bg-") as directory, contextlib.ExitStack() as cleanup:
        root = Path(directory)
        name = root.name.lower().replace("_", "-").rstrip("-")
        with socket.socket() as server:
            server.bind(("127.0.0.1", 0))
            port = server.getsockname()[1]
        os.environ["CURL_CA_BUNDLE"] = str(root / "fullchain.pem")
        os.environ["NO_PROXY"] = "localhost,127.0.0.1"
        os.environ["no_proxy"] = os.environ["NO_PROXY"]
        (root / "proxy").mkdir()
        (root / "backend.env").touch()
        platform = command("docker", "image", "inspect", "nginx:alpine", "--format", "{{.Architecture}}", capture=True).strip()
        cfg = {"host": "localhost", "network": name, "nginx": name,
               "project_prefix": name, "backend_env": str(root / "backend.env"),
               "image_prefix": "ghcr.io/ki-sd/sakezuki", "min_memory_mib": 1, "min_disk_mib": 1,
               "drain_seconds": 10, "https_port": port, "platform": platform}
        (root / "config.json").write_text(json.dumps(cfg))
        deployment = LocalImages(root)
        command("docker", "network", "create", name, capture=True)
        cleanup.callback(command, "docker", "network", "rm", name, capture=True)
        volume = name + "-shared-sentinel"
        command("docker", "volume", "create", volume, capture=True)
        cleanup.callback(command, "docker", "volume", "rm", volume, capture=True)
        def sentinel(mode):
            return command("docker", "run", "--rm", "-v", f"{volume}:/sentinel", "nginx:alpine",
                           "sh", "-c", mode, capture=True).strip()
        sentinel("printf shared-data > /sentinel/value")
        command("docker", "run", "-d", "--name", name, "--network", name, "nginx:alpine", capture=True)
        cleanup.callback(command, "docker", "rm", "-f", name, capture=True)
        for number in (1, 2, 3):
            for kind in ("backend", "frontend"):
                cleanup.callback(subprocess.run, ("docker", "image", "rm", deployment.image(payload(number), kind)),
                                 stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            build_fixture(root, deployment, number)
        for slot in ("blue", "green"):
            cleanup.callback(deployment.compose, {**payload(1), "slot": slot}, "down", "--timeout", "5")

        def apply(action, number=None):
            state = LocalImages(root)
            body = io.StringIO(json.dumps(payload(number))) if number else sys.stdin
            with patch("sys.stdin", body):
                state.run(action)
            return state

        apply("seed", 1)
        assert json.loads((root / "state.json").read_text())["active"]["slot"] == "blue"
        for kind in ("backend", "frontend"):
            identifier = deployment.compose({**payload(1), "slot": "blue"}, "ps", "-q", "slot-" + kind,
                                            capture=True).strip()
            info = json.loads(command("docker", "container", "inspect", identifier, capture=True))[0]
            aliases = info["NetworkSettings"]["Networks"][name]["Aliases"]
            assert f"sakezuki-{kind}-blue" in aliases and kind not in aliases, aliases
        command("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
                "-subj", "/CN=localhost", "-addext", "subjectAltName=DNS:localhost",
                "-keyout", str(root / "privkey.pem"), "-out", str(root / "fullchain.pem"), quiet=True)
        command(sys.executable, str(REPO / "deploy/blue-green/prepare_proxy.py"), str(REPO), str(root / "tls.template"))
        command("docker", "rm", "-f", name, capture=True)
        command("docker", "run", "-d", "--name", name, "--network", name, "-p", f"127.0.0.1:{port}:443",
                "-e", "PUBLIC_HOST=localhost", "-e", "NGINX_ENVSUBST_FILTER=^PUBLIC_HOST$",
                "-v", f"{root}/tls.template:/etc/nginx/templates/default.conf.template:ro",
                "-v", f"{root}/proxy:/etc/nginx/blue-green:ro", "-v", f"{root}:/etc/nginx/tls:ro",
                "-v", f"{REPO}/nginx/policies.conf:/etc/nginx/sakezuki/policies.conf:ro",
                "nginx:alpine", capture=True)
        deployment.wait(lambda: apply("status"), "Isolated proxy startup")
        deployment.maintenance(True)
        deployment.reload()
        deployment.maintenance(True)
        deployment.maintenance(False)
        deployment.wait(lambda: apply("status"), "Isolated proxy reopened after maintenance")

        # 정지 슬롯에서는 503이 계속 동작해도 static upstream 설정 검사가 실패한다.
        active = apply("status").state["active"]
        deployment.maintenance(True)
        deployment.compose(active, "stop", timeout=90)
        missing = subprocess.run(["docker", "exec", name, "nginx", "-t"],
                                 text=True, capture_output=True, timeout=10)
        assert missing.returncode != 0 and "host not found in upstream" in missing.stderr
        deployment.maintenance(True)
        deployment.compose(active, "start", timeout=90)
        deployment.refresh_slot(active)
        deployment.maintenance(False)
        deployment.wait(lambda: deployment.verify_https(active, True), "Restarted loopback slot")
        deployment.wait(lambda: deployment.verify_https(active, False), "Restarted public slot")
        print("PASS: stopped Docker DNS, maintenance 503, direct readiness and Nginx reload/drain on restart", flush=True)

        finished = threading.Event()
        timings, failures = [], []
        sampler = threading.Thread(target=request_sequence,
                                   args=(port, root / "fullchain.pem", finished, timings, failures))
        sampler.start()
        try:
            green = apply("deploy", 2)
            assert green.state["active"]["slot"] == "green"
            assert "frontend-2" in green.https("/", True)
            assert json.loads(green.https("/api/sake/list", True))["version"] == 2
            assert green.https("/_next/static/chunks/asset-1.js", True) == "static for 1"
            assert green.https("/_next/static/chunks/asset-2.js", True) == "static for 2"
            with urllib.request.urlopen(f"https://localhost:{port}/_next/static/chunks/asset-1.js",
                                        context=ssl.create_default_context(cafile=str(root / "fullchain.pem"))) as response:
                assert response.headers["X-Content-Type-Options"] == "nosniff"
                assert response.headers["Referrer-Policy"] == "no-referrer"
                assert "immutable" in response.headers["Cache-Control"]
            check = LocalImages.verify_https

            def injected(state, release, local):
                if release["generation"] == 3 and not local:
                    raise DeployError("Injected failure after real Nginx reload")
                return check(state, release, local)

            with patch.object(LocalImages, "verify_https", injected):
                try:
                    apply("deploy", 3)
                except DeployError as error:
                    assert "Injected failure" in str(error)
                else:
                    raise AssertionError("Failed public probe did not roll back")
            assert "frontend-2" in apply("status").https("/", True)
            child = subprocess.Popen([sys.executable, "-B", __file__, "--pause-switch", str(root)])
            try:
                deadline = time.monotonic() + 35
                while not (root / "switched").exists() and child.poll() is None and time.monotonic() < deadline:
                    time.sleep(0.2)
                assert (root / "switched").exists(), "Child did not reach the post-switch checkpoint"
                assert "frontend-3" in deployment.https("/", True)
            finally:
                if child.poll() is None:
                    child.kill()
                child.wait(timeout=5)
            assert child.returncode == -9
            apply("recover")
            assert "frontend-2" in apply("status").https("/", True)
            assert sentinel("cat /sentinel/value") == "shared-data"
            blue = apply("deploy", 3)
            assert blue.state["active"]["slot"] == "blue"
            assert json.loads(blue.https("/api/sake/list", True))["version"] == 3
            assert apply("rollback").state["active"]["generation"] == 2
        finally:
            finished.set()
            sampler.join()
        assert sentinel("cat /sentinel/value") == "shared-data"
        assert timings and not failures, failures
        p95 = statistics.quantiles(timings, n=20, method="inclusive")[18]
        print(f"HTTP samples={len(timings)} failures={len(failures)} "
              f"median_ms={statistics.median(timings):.1f} p95_ms={p95:.1f} max_ms={max(timings):.1f}")


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "--pause-switch":
        pause_after_switch(Path(sys.argv[2]))
    else:
        main()
