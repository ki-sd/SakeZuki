"""Offline regression checks for the guarded OCI runner."""
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import catalog_image_pilot_run as pilot


class PilotTest(unittest.TestCase):
    def test_batch_never_crosses_first_five_without_review(self):
        self.assertEqual(pilot.batch_limit("first", 0, False), 5)
        self.assertEqual(pilot.batch_limit("first", 3, False), 2)
        self.assertEqual(pilot.batch_limit("first", 5, False), 0)
        with self.assertRaisesRegex(RuntimeError, "First five"):
            pilot.batch_limit("remaining", 5, False)
        with self.assertRaisesRegex(RuntimeError, "First five"):
            pilot.batch_limit("remaining", 4, True)
        self.assertEqual(pilot.batch_limit("remaining", 5, True), 15)
        self.assertEqual(pilot.batch_limit("remaining", 17, True), 3)

    def test_plan_file_mismatch_fails_before_docker(self):
        with tempfile.TemporaryDirectory() as path:
            state = Path(path)
            (state / "setup-ready").touch()
            (state / "java-bootstrap").mkdir()
            (state / "java-bootstrap/catalog-pilot-plan.json").write_text("{}")
            with self.assertRaisesRegex(RuntimeError, "plan file SHA"):
                pilot.verify_plan(SimpleNamespace(state=state))

    def test_manifest_joins_exact_key_and_keeps_unknown_provenance(self):
        with tempfile.TemporaryDirectory() as path:
            state = Path(path)
            asset = "01234567-89ab-cdef-0123-456789abcdef"
            key = f"asset/{asset}/image-v2/{'a' * 64}.png"
            output = (f"pilot-object {pilot.RUN} 1 STAGING {key} CREATED\n"
                      f"pilot-object {pilot.RUN} 1 STAGING {key} REUSED\n"
                      f"pilot-attempt {pilot.RUN} 1 1 2 3 1 100\n"
                      "untrusted stdout including synthetic secret\n")
            pilot.record_events(state / "pilot-events.log", output)
            data = {"run": [], "objects": [
                {"sake_no": 1, "object_key": key, "storage_area": "STAGING"},
                {"sake_no": 1, "object_key": key, "storage_area": "DELIVERY"},
            ]}
            pilot.write_manifest(SimpleNamespace(state=state), data)
            manifest = json.loads((state / "pilot-manifest.json").read_text())
            self.assertEqual(manifest["objects"][0]["creation_observed"], "CREATED")
            self.assertEqual(manifest["objects"][1]["creation_observed"], "UNKNOWN")
            self.assertEqual(manifest["objects"][1]["bucket"], "sakezuki-images-private-delivery")
            self.assertEqual(manifest["observed_attempts"][0]["origin_attempts"], 2)
            self.assertNotIn("synthetic secret", (state / "pilot-events.log").read_text())

    def test_credential_roles_and_no_echo_fallback(self):
        endpoint = "https://" + "a" * 32 + ".r2.cloudflarestorage.com"
        with patch.object(pilot.sys.stdin, "isatty", return_value=True), patch.object(
                pilot, "getpass", side_effect=[endpoint, "b"*32, "c"*64, "d"*32, "e"*64]):
            env = pilot.read_credentials()
        self.assertEqual(env["IMAGE_DELIVERY_R2_BUCKET"], "sakezuki-images-delivery")
        self.assertNotIn("IMAGE_DELIVERY_R2_ACCESS_KEY_ID", env)
        self.assertEqual(env["IMAGE_PRIVATE_DELIVERY_R2_REGION"], "auto")
        with patch.object(pilot, "getpass", side_effect=pilot.GetPassWarning):
            with self.assertRaisesRegex(RuntimeError, "disable credential echo"):
                pilot.secret_input("test")


if __name__ == "__main__":
    unittest.main()
