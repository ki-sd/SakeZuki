import copy
from pathlib import Path
import json
import tempfile
import unittest
import uuid

from recommend_quality_artifacts import ARMS, SCORING_FIELDS, verify_artifacts
from recommend_quality_catalog import build_fixture, fixture_bytes, SEED
from recommend_quality_live import expected_approval, stop_before_live, verify_approval


class ApprovalTests(unittest.TestCase):
    def test_bindings_and_final_block_even_with_complete_approval(self):
        manifest = {"runId": str(uuid.uuid4()), "codeSha": "a" * 40,
                    "fixtureSha256": "b" * 64, "foodInputSha256": "c" * 64}
        approval = {**expected_approval(manifest), "userApproval": "operator/review",
                    "dataProcessingReview": "privacy/review", "catalogTransferReview": "catalog/review",
                    "projectReview": "project/review", "qaReview": "qa/review"}
        verify_approval(approval, manifest)
        for field, value in (("codeSha", "d" * 40), ("fixtureSha256", "e" * 64), ("foodInputSha256", "f" * 64),
                             ("runId", str(uuid.uuid4())), ("model", "different-model"),
                             ("endpoint", "https://example.invalid"), ("limits", {}), ("rate", {}),
                             ("userApproval", "")):
            with self.subTest(field=field), self.assertRaisesRegex(ValueError, field):
                verify_approval({**approval, field: value}, manifest)
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / "approval.json"
            file.write_text(json.dumps(approval), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "tokens.*egress"):
                stop_before_live(file, manifest)
            file.write_text('{"mode":"LIVE","mode":"LIVE"}', encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Malformed"):
                stop_before_live(file, manifest)

    def test_v2_projection_is_repeatable_and_contains_only_product_fields(self):
        fixture = build_fixture()
        self.assertEqual(fixture_bytes(fixture), fixture_bytes(build_fixture(SEED)))
        self.assertEqual(72, len(fixture["products"]))
        self.assertEqual(72, len({row["no"] for row in fixture["products"]}))
        self.assertEqual({"sweet_signal": 4, "dry_signal": 12, "missing": 16, "other": 40},
                         fixture["distribution"]["byTasteEvidence"])
        self.assertTrue(all(set(row).isdisjoint({"email", "phone", "image_url", "source_id", "address", "ceo"})
                            for row in fixture["products"]))


class ArtifactTests(unittest.TestCase):
    def test_rows_and_private_mapping_preserve_failure_boundary_and_hide_warm(self):
        inputs = {"JP04": "야키토리 소금", "EDGE02": "방어회"}
        mapping, samples, rows = [], [], []
        for arm in sorted(ARMS) + ["unsupported"]:
            identity = "abcdabcd-1234-4567-8910-abcdefabcdef" if arm == "LEGACY" else str(uuid.uuid4())
            food = "JP04" if arm in ARMS else "EDGE02"
            row = {"id": identity, "arm": arm if arm in ARMS else "OFF", "foodId": food,
                   "phase": "MISS" if food == "JP04" else "INPUT_UNSUPPORTED"}
            mapping.append(row)
            samples.append({**row, "status": 200 if food == "JP04" else 400, "attempts": 0})
            if food == "JP04":
                rows.append({"id": identity, "food": inputs[food],
                             "top": [{"no": no, "reason": "합성 근거"} for no in (1, 2, 3)]})

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)

            def verify(entries, statuses=samples, arms=mapping, complete=True, scoring=SCORING_FIELDS):
                for name, data in {"blind": {"synthetic": True, "scoringFields": scoring, "rows": entries},
                                   "private-mapping": arms, "metrics": {"samples": statuses}}.items():
                    (root / f"{name}.json").write_text(json.dumps(data), encoding="utf-8")
                return verify_artifacts(root, inputs, ("JP04",), ("EDGE02",), require_complete=complete)

            counts, quality = verify(rows)
            self.assertEqual({"blindRows": 7, "qualityRows": 6, "warmRows": 1, "mappedRequests": 8}, counts)
            self.assertEqual(6, len(quality["rows"]))
            self.assertNotIn(mapping[-2]["id"], {row["id"] for row in quality["rows"]})
            failed = [{**sample, "status": 503} if sample["id"] == rows[0]["id"] else sample for sample in samples]
            self.assertEqual(6, verify(rows[1:], failed, complete=False)[0]["blindRows"])
            for invalid in (rows + rows[:1], rows[:-1], [{**rows[0], "arm": "OFF"}, *rows[1:]]):
                with self.assertRaises(ValueError):
                    verify(invalid)
            with self.assertRaisesRegex(ValueError, "Unexpected blind document"):
                verify(rows, scoring=["unexpected review metadata"])
            leaked = copy.deepcopy(rows)
            leaked[0]["top"][0]["reason"] = "example@example.invalid"
            with self.assertRaisesRegex(ValueError, "credential"):
                verify(leaked)


if __name__ == "__main__":
    unittest.main()
