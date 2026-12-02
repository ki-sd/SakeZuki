"""Offline operational guard checks; no Docker daemon or real credentials."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from catalog_image_pilot_run import assert_no_operating_worker, assert_no_pilot_ui
from manage_catalog_image_operating import Operating, exports, locked, pressured, stream_worker, write_json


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

    def test_object_events_are_retained_and_reflected_in_manifest(self):
        run_id = "30000000-0000-0000-0000-000000000000"
        meta = {"id": run_id, "size": 3}
        sha = "a" * 64
        objects = []
        events = []
        expected = {}
        for sake_no, outcomes in enumerate(
            (("CREATED", "REUSED"), ("REUSED", "CREATED"), ("UNKNOWN", "UNKNOWN")), start=1
        ):
            asset_id = f"40000000-0000-0000-0000-{sake_no:012d}"
            key = f"asset/{asset_id}/image-v1/{sha}.jpg"
            for (area, event_area), outcome in zip(
                (("STAGING", "STAGING"), ("DELIVERY", "PRIVATE_DELIVERY")), outcomes
            ):
                objects.append({
                    "sake_no": sake_no, "state": "SUCCEEDED", "storage_area": area,
                    "asset_id": asset_id, "object_key": key, "transform_version": "image-v1",
                    "transformed_mime": "image/jpeg", "transformed_bytes": 512,
                    "transformed_sha256": sha, "storage_state": "VERIFIED", "stored_bytes": 512,
                    "stored_sha256": sha, "verified_at": "2026-12-02T00:00:00Z",
                })
                expected[(sake_no, area)] = outcome
                if outcome != "UNKNOWN":
                    events.append(f"pilot-object {run_id} {sake_no} {event_area} {key} {outcome}")

        with tempfile.TemporaryDirectory() as directory:
            state = Path(directory)
            operator = Operating(state, False)
            payload = "\n".join([*events, "unrecognized worker output"])
            command = [sys.executable, "-c", "import sys; sys.stdin.read(); sys.stdout.write(sys.argv[1])", payload]
            with patch("manage_catalog_image_operating.monitor"):
                self.assertEqual(stream_worker(operator, command, {}, meta), 0)
            with self.subTest("filtered progress log"):
                self.assertEqual((state / "progress.log").read_text().splitlines(), events)

            with patch.object(operator, "registered", return_value={"objects": objects}):
                operator.report(meta)
            manifest = json.loads((state / "operating-manifest.json").read_text())
            self.assertEqual(manifest["verified"], 3)
            self.assertEqual(
                {(row["sake_no"], row["storage_area"]): row["created"] for row in manifest["objects"]},
                expected,
            )

    def test_shell_values_are_literal(self):
        value = "synthetic ' quote $(exit 88)"
        child = subprocess.run(["bash", "-ec", 'source /dev/stdin; printf %s "$TEST"'],
                               env={"PATH": os.environ["PATH"]}, input=exports({"TEST": value}),
                               text=True, capture_output=True, check=True)
        self.assertEqual(child.stdout, value)


if __name__ == "__main__":
    unittest.main()
