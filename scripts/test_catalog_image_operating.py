"""Offline operational guard checks; no Docker daemon or real credentials."""
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from catalog_image_pilot_run import assert_no_operating_worker, assert_no_pilot_ui
from manage_catalog_image_operating import Operating, exports, locked, pressured, write_json


class OperatingTest(unittest.TestCase):
    def test_shared_lock_excludes_ui_and_worker(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "shared.lock"
            with locked(path):
                with self.assertRaises(BlockingIOError), locked(path):
                    self.fail("exclusive lock was granted twice")
            with locked(path):
                self.assertTrue(path.is_file())

    def test_only_active_isolated_ui_blocks_worker(self):
        queries = []
        assert_no_pilot_ui(lambda args: queries.append(args))
        self.assertEqual(len(queries), 3)
        self.assertTrue(all("label=com.docker.compose.project=sakezuki-img03c-it" in q for q in queries))
        with self.assertRaisesRegex(RuntimeError, "isolated pilot UI"):
            assert_no_pilot_ui(lambda args: "container" if args[-1].endswith("pilot-backend") else "")

    def test_worker_container_blocks_pilot_after_controller_exit(self):
        assert_no_operating_worker(lambda args: "")
        with self.assertRaisesRegex(RuntimeError, "operating catalog migration"):
            assert_no_operating_worker(lambda args: "live-container" if args[-1] == "name=^/sakezuki-img03d-worker$" else "")

    def test_resource_guard_and_atomic_progress(self):
        self.assertFalse(pressured(786432, False, True))
        self.assertTrue(pressured(786431, False, True))
        self.assertTrue(pressured(4000000, True, True))
        self.assertTrue(pressured(4000000, False, False))
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "progress.json"
            write_json(path, {"done": 1})
            write_json(path, {"done": 2})
            self.assertEqual(json.loads(path.read_text()), {"done": 2})
            self.assertEqual(list(path.parent.iterdir()), [path])

    def test_configure_uses_bash_for_the_non_executable_gradle_wrapper(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            classpath = root / "tools/build/ugc-operational-classpath.txt"
            classpath.parent.mkdir(parents=True)
            classpath.write_text("/workspace/repo/tools/build/classes/java/main\n")
            ca = root / "synthetic-ca.pem"
            ca.write_text("fixture")
            state = root / "state"
            with patch("manage_catalog_image_operating.ROOT", root), patch(
                    "manage_catalog_image_operating.run"), patch("manage_catalog_image_operating.revision", return_value="fixture"):
                operator = Operating(state, False)
                with patch.object(operator, "docker") as docker:
                    operator.configure("sakezuki_synthetic", 8, ca)
                shell_command = docker.call_args.args[0][-1]
                self.assertIn("bash ./gradlew --no-daemon", shell_command)
                self.assertTrue((state / "build.json").is_file())

    def test_shell_values_are_literal(self):
        import subprocess
        value = "synthetic ' quote $(exit 88)"
        child = subprocess.run(["bash", "-ec", 'source /dev/stdin; printf %s "$TEST"'],
                               env={"PATH": os.environ["PATH"]}, input=exports({"TEST": value}),
                               text=True, capture_output=True, check=True)
        self.assertEqual(child.stdout, value)


if __name__ == "__main__":
    unittest.main()
