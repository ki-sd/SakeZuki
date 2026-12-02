"""Offline regressions for the OCI UI verification boundary."""
from email.message import Message
from hashlib import sha256
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import catalog_image_pilot_ui as ui


class PilotUiTest(unittest.TestCase):
    def test_checks_authenticated_jpeg_and_cache_integrity(self):
        body = b"synthetic image transport"
        expected = {"stored_bytes": len(body), "stored_sha256": sha256(body).hexdigest()}
        headers = Message()
        headers["Content-Type"] = "image/jpeg"
        headers["Cache-Control"] = "private, no-store"
        ui.verify_jpeg((200, headers, body), expected)
        for status, payload in ((404, body), (200, b"x" * len(body))):
            with self.assertRaisesRegex(RuntimeError, "verified JPEG"):
                ui.verify_jpeg((status, headers, payload), expected)
        headers.replace_header("Cache-Control", "public, max-age=300")
        with self.assertRaisesRegex(RuntimeError, "verified JPEG"):
            ui.verify_jpeg((200, headers, body), expected)

    def test_keeps_only_private_delivery_settings(self):
        with patch.object(ui, "secret_input", side_effect=[
            "https://" + "d"*32 + ".r2.cloudflarestorage.com", "a"*32, "b"*64
        ]):
            env = ui.credentials()
        self.assertIn("JWT_SECRET", env)
        self.assertEqual({key for key in env if key.startswith("IMAGE_")}, {
            "IMAGE_PRIVATE_DELIVERY_R2_" + name for name in (
                "ENDPOINT", "BUCKET", "REGION", "ACCESS_KEY_ID", "SECRET_ACCESS_KEY"
            )
        })

    def test_db_role_file_allows_only_isolated_tls_endpoint(self):
        with tempfile.TemporaryDirectory() as directory:
            state = Path(directory)
            role = state / "pilot-backend.env"
            settings = ("export MYSQL_USER=pilot_backend\nexport MYSQL_PASSWORD=" + "d"*48 + "\n"
                        "export SPRING_DATASOURCE_URL='jdbc:mysql://pilot-db:3306/"
                        "sakezuki_img03c_it?sslMode=VERIFY_IDENTITY'\n")
            role.write_text(settings + "export IMAGE_STAGING_R2_ACCESS_KEY_ID=ignored\n")
            env = ui.backend_settings(SimpleNamespace(state=state))
            self.assertEqual(env["MYSQL_USER"], "pilot_backend")
            self.assertNotIn("IMAGE_STAGING_R2_ACCESS_KEY_ID", env)
            role.write_text(settings.replace("pilot-db", "production-db"))
            with self.assertRaisesRegex(RuntimeError, "JDBC TLS"):
                ui.backend_settings(SimpleNamespace(state=state))

    def test_preflight_cross_checks_live_keys_and_rejects_drift(self):
        with tempfile.TemporaryDirectory() as directory:
            state = Path(directory)
            digest = "a" * 64
            rows, live = [], []
            for no in map(int, ui.SCOPE.split(",")):
                asset = f"01234567-89ab-cdef-0123-{no:012}"
                key = f"asset/{asset}/image-v2/{digest}.jpg"
                for area in ("STAGING", "DELIVERY"):
                    rows.append(dict(sake_no=no, source_id=no + 100, asset_id=asset, object_key=key,
                                     state="SUCCEEDED", storage_area=area, storage_state="VERIFIED",
                                     transformed_mime="image/jpeg", transform_version="image-v2",
                                     transformed_sha256=digest, stored_sha256=digest, transformed_bytes=5,
                                     stored_bytes=5, verified_at="test", public_link=False, live_lease=False))
                live.append(f"{no}\t{asset}\t{no + 100}\t{key}\t{digest}\t5")
            run = dict(id=ui.RUN, owner_no=1, state="ACTIVE", use_scope="PERSONAL",
                       plan_sha=ui.PLAN_SHA, scope_sha=ui.SCOPE_SHA)
            manifest = state / "pilot-manifest.json"
            manifest.write_text(json.dumps(dict(run_uuid=ui.RUN, run=[run], objects=rows)))
            pilot = SimpleNamespace(state=state, sql=lambda statement: "\n".join(live))
            self.assertEqual(len(ui.completed_manifest(pilot)), 20)
            live[0] = live[0].replace(digest, "b" * 64)
            with self.assertRaisesRegex(RuntimeError, "Live pilot ledger"):
                ui.completed_manifest(pilot)

    def test_stop_targets_only_overlay_apps(self):
        calls = []
        ui.stop(SimpleNamespace(assert_owner=lambda: None, stop_services=lambda *services: calls.extend(services)))
        self.assertEqual(set(calls), {"pilot-backend", "pilot-frontend", "pilot-edge"})


if __name__ == "__main__":
    unittest.main()
