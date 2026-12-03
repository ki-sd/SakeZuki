"""Offline regression tests for scripts/install-impeccable.sh without network access."""
from hashlib import sha256
import os
from pathlib import Path
import platform
import re
import subprocess
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[1]
INSTALLER = ROOT / "scripts/install-impeccable.sh"
SKILL_VERSION = "4.13.0"
ENGINE_VERSION = "0.1.34"
TARGET_NAME = f"skill-{SKILL_VERSION}-engine-{ENGINE_VERSION}"


def platform_asset():
    system = platform.system()
    machine = platform.machine()
    return {
        ("Linux", "x86_64"): "impeccable-linux-x64",
        ("Linux", "aarch64"): "impeccable-linux-arm64",
        ("Linux", "arm64"): "impeccable-linux-arm64",
        ("Darwin", "x86_64"): "impeccable-darwin-x64",
        ("Darwin", "arm64"): "impeccable-darwin-arm64",
    }.get((system, machine))


def sha256_bytes(data: bytes) -> str:
    return sha256(data).hexdigest()


class InstallImpeccableTest(unittest.TestCase):
    def setUp(self):
        self.asset = platform_asset()
        if self.asset is None:
            self.skipTest(f"Unsupported platform for installer test: {platform.system()}/{platform.machine()}")

    def make_mock_environment(self, temp: Path):
        fixtures = temp / "fixtures"
        fixtures.mkdir()
        bin_dir = temp / "bin"
        bin_dir.mkdir()

        engine_bytes = (
            f"#!/usr/bin/env bash\n"
            f"if [[ \"${{1:-}}\" == \"engine-probe\" ]]; then\n"
            f"  echo \"impeccable-engine {ENGINE_VERSION}\"\n"
            f"  exit 0\n"
            f"fi\n"
            f"exit 0\n"
        ).encode("utf-8")
        engine_sha = sha256_bytes(engine_bytes)
        (fixtures / self.asset).write_bytes(engine_bytes)

        impeccable_script = (
            "#!/usr/bin/env bash\n"
            "set -euo pipefail\n"
            "if [[ \"${1:-}\" == \"engine-probe\" ]]; then\n"
            "  exec \"$IMPECCABLE_BIN\" engine-probe\n"
            "fi\n"
            "mkdir -p \"$IMPECCABLE_HOME\"\n"
            "printf 'ran\\n' > \"$IMPECCABLE_HOME/session.log\"\n"
        ).encode("utf-8")

        zip_path = fixtures / "universal.zip"
        with zipfile.ZipFile(zip_path, "w") as archive:
            archive.writestr(".agents/skills/impeccable/SKILL.md", f"name: impeccable\n  version: {SKILL_VERSION}\n")
            archive.writestr(".agents/skills/impeccable/scripts/VERSION", f"{ENGINE_VERSION}\n")
            archive.writestr(
                ".agents/skills/impeccable/scripts/engine-checksums.txt",
                f"{ENGINE_VERSION} {self.asset} {engine_sha}\n",
            )
            archive.writestr(".agents/skills/impeccable/scripts/impeccable", impeccable_script)
        skill_sha = sha256_bytes(zip_path.read_bytes())

        curl_log = temp / "curl.log"
        mock_curl = bin_dir / "curl"
        mock_curl.write_text(
            "#!/usr/bin/env bash\n"
            "set -euo pipefail\n"
            "url=\"\"\n"
            "out=\"\"\n"
            "while (( $# > 0 )); do\n"
            "  case \"$1\" in\n"
            "    -o) out=$2; shift 2 ;;\n"
            "    --proto|--proto-redir|--retry|--connect-timeout|--max-time) shift 2 ;;\n"
            "    --fail|--silent|--show-error|--location) shift ;;\n"
            "    *) url=$1; shift ;;\n"
            "  esac\n"
            "done\n"
            f"printf '%s\\n' \"$url\" >> {curl_log}\n"
            f"cp \"{fixtures}/$(basename \"$url\")\" \"$out\"\n",
            encoding="utf-8",
        )
        mock_curl.chmod(0o755)

        script_text = INSTALLER.read_text(encoding="utf-8")
        script_text = re.sub(r"^skill_sha=.*$", f"skill_sha={skill_sha}", script_text, flags=re.MULTILINE)
        script_text = re.sub(
            r"engine_sha=[0-9a-f]{64}",
            f"engine_sha={engine_sha}",
            script_text,
        )
        test_installer = temp / "install-impeccable-mock.sh"
        test_installer.write_text(script_text, encoding="utf-8")
        test_installer.chmod(0o755)

        env = os.environ.copy()
        env["PATH"] = f"{bin_dir}:{env['PATH']}"
        return test_installer, env, curl_log

    def run_installer(self, script: Path, cache: Path, env=None):
        return subprocess.run(
            ["bash", str(script), str(cache), str(ROOT)],
            capture_output=True,
            text=True,
            env=env,
        )

    def test_bash_syntax(self):
        result = subprocess.run(["bash", "-n", str(INSTALLER)], capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_rejects_cache_inside_repo(self):
        for bad_cache in (ROOT, ROOT / "scripts/impeccable-cache-test"):
            result = self.run_installer(INSTALLER, bad_cache)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("outside the repository", result.stderr)

    def test_rejects_checksum_mismatch_with_unmodified_installer(self):
        with tempfile.TemporaryDirectory() as raw:
            temp = Path(raw)
            bin_dir = temp / "bin"
            bin_dir.mkdir()
            mock_curl = bin_dir / "curl"
            mock_curl.write_text(
                "#!/usr/bin/env bash\n"
                "while (( $# > 0 )); do\n"
                "  if [[ \"$1\" == \"-o\" ]]; then printf 'bad-bytes' > \"$2\"; exit 0; fi\n"
                "  shift\n"
                "done\n",
                encoding="utf-8",
            )
            mock_curl.chmod(0o755)
            env = os.environ.copy()
            env["PATH"] = f"{bin_dir}:{env['PATH']}"
            cache = temp / "cache"
            result = self.run_installer(INSTALLER, cache, env=env)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("SHA-256 mismatch", result.stderr)
            self.assertFalse((cache / TARGET_NAME).exists())
            self.assertEqual(list(cache.glob(".install.*")), [])

    def test_mock_install_reuse_and_runtime_state(self):
        with tempfile.TemporaryDirectory() as raw:
            temp = Path(raw)
            installer, env, curl_log = self.make_mock_environment(temp)
            cache = temp / "cache"

            first = self.run_installer(installer, cache, env=env)
            self.assertEqual(first.returncode, 0, first.stderr)
            runner = Path(first.stdout.strip())
            self.assertEqual(runner, cache / TARGET_NAME / "run")
            self.assertEqual(len(curl_log.read_text().splitlines()), 2)

            # Simulate normal tool execution writing into IMPECCABLE_HOME ($target/state).
            exec_result = subprocess.run([str(runner), "context"], capture_output=True, text=True)
            self.assertEqual(exec_result.returncode, 0, exec_result.stderr)
            self.assertTrue((cache / TARGET_NAME / "state/session.log").is_file())

            # Rerun must reuse the cache without invoking curl.
            curl_log.unlink()
            second = self.run_installer(installer, cache, env=env)
            self.assertEqual(second.returncode, 0, second.stderr)
            self.assertEqual(second.stdout.strip(), str(runner))
            self.assertFalse(curl_log.exists())

    def test_blocks_tampering_extra_files_and_symlinks_without_deleting(self):
        with tempfile.TemporaryDirectory() as raw:
            temp = Path(raw)
            installer, env, _ = self.make_mock_environment(temp)
            cache = temp / "cache"
            self.assertEqual(self.run_installer(installer, cache, env=env).returncode, 0)
            target = cache / TARGET_NAME

            # 1. Unexpected file in skill/ must fail and NOT be auto-deleted.
            extra_skill = target / "skill/unexpected.txt"
            extra_skill.write_text("extra", encoding="utf-8")
            res = self.run_installer(installer, cache, env=env)
            self.assertNotEqual(res.returncode, 0)
            self.assertIn("Unexpected file", res.stderr)
            self.assertTrue(extra_skill.exists())
            extra_skill.unlink()

            # 2. Unexpected directory in skill/ must fail and NOT be auto-deleted.
            extra_dir = target / "skill/extra-dir"
            extra_dir.mkdir()
            res = self.run_installer(installer, cache, env=env)
            self.assertNotEqual(res.returncode, 0)
            self.assertIn("Unexpected directory", res.stderr)
            self.assertTrue(extra_dir.exists())
            extra_dir.rmdir()

            # 3. Unexpected top-level entry in target must fail and NOT be auto-deleted.
            extra_top = target / "stray.txt"
            extra_top.write_text("stray", encoding="utf-8")
            res = self.run_installer(installer, cache, env=env)
            self.assertNotEqual(res.returncode, 0)
            self.assertIn("Unexpected entry", res.stderr)
            self.assertTrue(extra_top.exists())
            extra_top.unlink()

            # 4. Symlink inside skill/ must fail.
            skill_md = target / "skill/SKILL.md"
            original_skill = skill_md.read_bytes()
            moved = temp / "real-skill.md"
            moved.write_bytes(original_skill)
            skill_md.unlink()
            skill_md.symlink_to(moved)
            res = self.run_installer(installer, cache, env=env)
            self.assertNotEqual(res.returncode, 0)
            skill_md.unlink()
            skill_md.write_bytes(original_skill)

            # 5. Tampered skill file, engine, and runner must all fail.
            skill_md.write_bytes(original_skill + b"tamper\n")
            self.assertNotEqual(self.run_installer(installer, cache, env=env).returncode, 0)
            skill_md.write_bytes(original_skill)

            original_engine = (target / "engine").read_bytes()
            (target / "engine").write_bytes(original_engine + b"#tamper\n")
            self.assertNotEqual(self.run_installer(installer, cache, env=env).returncode, 0)
            (target / "engine").write_bytes(original_engine)

            original_run = (target / "run").read_bytes()
            (target / "run").write_bytes(original_run + b"#tamper\n")
            self.assertNotEqual(self.run_installer(installer, cache, env=env).returncode, 0)

    def test_concurrent_installation_and_interrupted_rerun(self):
        with tempfile.TemporaryDirectory() as raw:
            temp = Path(raw)
            installer, env, _ = self.make_mock_environment(temp)
            cache = temp / "cache"
            cache.mkdir()
            # Simulate a leftover staging directory from a SIGKILLed previous run.
            leftover = cache / ".install.aborted"
            leftover.mkdir()
            (leftover / "partial").write_text("incomplete", encoding="utf-8")

            p1 = subprocess.Popen(
                ["bash", str(installer), str(cache), str(ROOT)],
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
                env=env,
            )
            p2 = subprocess.Popen(
                ["bash", str(installer), str(cache), str(ROOT)],
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
                env=env,
            )
            out1, err1 = p1.communicate(timeout=30)
            out2, err2 = p2.communicate(timeout=30)
            self.assertEqual(p1.returncode, 0, err1)
            self.assertEqual(p2.returncode, 0, err2)
            self.assertEqual(out1.strip(), out2.strip())
            self.assertEqual(out1.strip(), str(cache / TARGET_NAME / "run"))


if __name__ == "__main__":
    unittest.main()
