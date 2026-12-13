"""Targeted offline checks for the UGC stop recovery bundle."""
import hashlib
import json
import unittest

from replay_ugc_image_stops import statements

CAPTURED = 1_735_689_600
HEADER = {"format": "sakezuki-ugc-image-stops", "version": 2, "captured": CAPTURED}
STOP = {"asset": "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", "sakeNo": 42,
        "reason": "RIGHTS", "stoppedAt": "2024-12-31 23:59:59.123456"}


def bundle(header=HEADER, rows=(STOP,)):
    data = "\n".join(json.dumps(row) for row in (header, *rows)).encode()
    return data, hashlib.sha256(data).hexdigest()


class StopBundleTest(unittest.TestCase):
    def test_valid_bundle_generates_repeatable_statements(self):
        sql = statements(*bundle(), CAPTURED)
        self.assertEqual(sql, statements(*bundle(), CAPTURED))
        self.assertIn("ON DUPLICATE KEY UPDATE stopped_at=LEAST", sql)
        self.assertIn(STOP["asset"], sql)

    def test_rejects_untrusted_or_stale_bytes(self):
        raw, digest = bundle()
        with self.assertRaisesRegex(ValueError, "checksum"):
            statements(raw, "0" * 64, CAPTURED)
        with self.assertRaisesRegex(ValueError, "watermark"):
            statements(raw, digest, CAPTURED + 1)

    def test_rejects_malformed_format_and_capture(self):
        for header in ([], {**HEADER, "version": 1}, {**HEADER, "version": 2.0},
                       {**HEADER, "captured": "1735689600"}, {**HEADER, "captured": True},
                       {**HEADER, "captured": 0}, {**HEADER, "captured": 2**63}):
            with self.subTest(header=header), self.assertRaises(ValueError):
                statements(*bundle(header), CAPTURED)

    def test_rejects_malformed_or_duplicate_stop(self):
        for rows in ((STOP, STOP), ({**STOP, "stoppedAt": "2024-02-30 00:00:00.000000"},), ([],)):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                statements(*bundle(rows=rows), CAPTURED)


if __name__ == "__main__":
    unittest.main()
