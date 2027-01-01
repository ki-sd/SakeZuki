"""Focused tests for the declarative policy and the normalized MySQL comparison."""
import copy
import json
import unittest
from unittest.mock import patch

import migration_contract as contract
from migration_driver import Driver
from release import DeployError


def table(*columns):
    return {"options": ["InnoDB", "utf8mb4_0900_ai_ci", "Dynamic", ""],
            "columns": {col: [n, "int", "int", True, None, "", "", None, None]
                        for n, col in enumerate(columns, 1)},
            "indexes": {}, "constraints": []}


class MigrationContractTests(unittest.TestCase):
    def setUp(self):
        self.before = {"tables": {"ENTRY": table("id", "value")}, "views": {}}
        self.after = copy.deepcopy(self.before)
        self.hashes = {"ENTRY": ["a" * 64, 1]}

    def rule(self, risk="LOW", tables=None):
        return {"before": contract.digest(self.before), "after": contract.digest(self.after), "risk": risk,
                "max_rows": 1000000, "max_seconds": 60, "tables": tables or {}}

    def check(self, rule, before=None, after=None):
        data = self.hashes if before is None else before
        with patch.object(contract, "rows", side_effect=[data, data if after is None else after]):
            prepared = contract.prepare(lambda _: b"1", self.before, rule)
            return contract.verify(lambda _: b"1", self.before, self.after, rule, prepared)

    def test_metadata_is_normalized_and_semantic_changes_remain_visible(self):
        source = [
            ["table", "ENTRY", "InnoDB", "utf8mb4_0900_ai_ci", "Dynamic", ""],
            ["column", "ENTRY", "id", 1, "BIGINT", "bigint", "NO", None, "auto_increment", "", None, None],
            ["column", "ENTRY", "label", 2, "varchar", "varchar(12)", "YES", "x", "", "", "utf8mb4", "utf8mb4_0900_ai_ci"],
            ["column", "ENTRY", "created", 3, "timestamp", "timestamp", "NO", "CURRENT_TIMESTAMP()", "DEFAULT_GENERATED", "", None, None],
            ["column", "ENTRY", "converted", 4, "int", "int", "YES", None, "VIRTUAL GENERATED", "(`id` + 1)", None, None],
            ["index", "ENTRY", "PRIMARY", 1, 0, "id", None, "A", None, "BTREE", "YES"],
            ["index", "ENTRY", "label_idx", 1, 1, "label", None, "A", 4, "BTREE", "YES"],
            ["constraint", "ENTRY", "label_check", "CHECK", "YES"],
            ["check", "ENTRY", "label_check", "length(`label`) > 0"],
            ["foreign", "ENTRY", "label_fk", 1, "id", "local", "PARENT", "id", 1, "RESTRICT", "CASCADE", "NONE"],
        ]

        def digest(rows):
            result = contract.schema(lambda _: b"\n".join(json.dumps(item).encode().hex().encode() for item in rows))
            return contract.digest(result)

        before = digest(source)
        equivalent = list(reversed(copy.deepcopy(source)))
        next(row for row in equivalent if row[2] == "created")[7] = "current_timestamp(0)"
        self.assertEqual(before, digest(equivalent))
        for row, field, new in [(1, 6, "YES"), (1, 8, ""), (2, 7, "y"), (2, 10, "ascii"),
                                (2, 11, "utf8mb4_bin"), (4, 9, "(`id` + 2)"), (5, 4, 1),
                                (6, 8, 3), (7, 4, "NO"), (8, 3, "length(`label`) > 1"), (9, 10, "SET NULL")]:
            changed = copy.deepcopy(source)
            changed[row][field] = new
            with self.subTest(row=row, field=field):
                self.assertNotEqual(before, digest(changed))

    def test_v28_empty_literal_charset_is_stable_across_dump_and_restore(self):
        table_name = "SUBMISSION_IMAGE_EDIT"

        def capture(introducer, value=""):
            fixture = [
                ["table", table_name, "InnoDB", "utf8mb4_0900_ai_ci", "Dynamic", ""],
                ["column", table_name, "source_id", 1, "char", "char(36)", "YES", None, "", "", "ascii", "ascii_bin"],
                ["column", table_name, "source_key", 2, "char", "char(36)", "YES", None, "STORED GENERATED",
                 f"coalesce(`source_id`,_{introducer}\\'{value}\\')", "ascii", "ascii_bin"],
            ]
            return contract.schema(lambda _: b"\n".join(json.dumps(row).encode().hex().encode() for row in fixture))

        self.assertEqual(capture("utf8mb4"), capture("ascii"))
        self.assertNotEqual(capture("utf8mb4"), capture("ascii", "x"))

    def test_ordinary_index_and_large_table_index_have_different_risk(self):
        self.after["tables"]["ENTRY"]["indexes"]["lookup"] = [[1, 1, "value", None, "A", None, "BTREE", "YES"]]
        result, _ = self.check(self.rule())
        self.assertEqual("LOW", result["risk"])
        self.hashes["ENTRY"][1] = contract.LARGE_TABLE
        with self.assertRaisesRegex(DeployError, "observed risk"):
            self.check(self.rule())
        result, scope = self.check(self.rule("MEDIUM"))
        self.assertEqual("MEDIUM", result["risk"])
        self.assertEqual(self.hashes, scope)

    def test_low_review_allows_bounded_row_count_changes_but_not_risk_drift(self):
        review = {"risk": "LOW", "ddl_seconds": 1, "affected_rows": 100, "max_seconds": 30}
        static = Driver.reviewed_effects([review])
        self.assertEqual(static, Driver.reviewed_effects([review | {"affected_rows": 101, "ddl_seconds": 2}]))
        self.assertNotEqual(static, Driver.reviewed_effects([review | {"risk": "MEDIUM"}]))

    def test_schema_drift_fails_even_when_data_is_identical(self):
        rule = self.rule()
        self.after["tables"]["ENTRY"]["columns"]["value"][4] = "42"
        with self.assertRaisesRegex(DeployError, "schema after"):
            self.check(rule)

    def test_tables_intent_checks_full_table_shape_without_allowing_view_changes(self):
        rule = self.rule() | {"schema": "tables-v1", "before": contract.digest(self.before["tables"]),
                              "after": contract.digest(self.after["tables"])}
        contract.validate(rule)
        self.before["views"]["V"] = self.after["views"]["V"] = ["SELECT 1", "synthetic@%"]
        self.check(rule)
        self.after["views"]["V"] = ["SELECT 2", "synthetic@%"]
        with self.assertRaisesRegex(DeployError, "View changes"):
            self.check(rule)
        self.after["views"] = self.before["views"].copy()
        self.after["tables"]["ENTRY"]["columns"]["value"][4] = "42"
        with self.assertRaisesRegex(DeployError, "schema after"):
            self.check(rule)

    def test_constraints_change_is_medium_and_data_must_be_preserved(self):
        self.after["tables"]["ENTRY"]["constraints"].append(["constraint", "entry_value", "CHECK", "YES"])
        result, _ = self.check(self.rule("MEDIUM"))
        self.assertIn({"table": "ENTRY", "operation": "constraints"}, result["effects"])
        with self.assertRaisesRegex(DeployError, "Protected rows"):
            self.check(self.rule("MEDIUM"), after={"ENTRY": ["b" * 64, 1]})

    def test_value_preserving_type_change_and_loss(self):
        self.after["tables"]["ENTRY"]["columns"]["value"][1:3] = ["bigint", "bigint"]
        result, _ = self.check(self.rule("HIGH"))
        self.assertEqual("HIGH", result["risk"])
        with self.assertRaisesRegex(DeployError, "Protected rows"):
            self.check(self.rule("HIGH"), after={"ENTRY": ["0" * 64, 1]})
        self.after["tables"]["ENTRY"]["columns"]["value"][1:3] = ["float", "float"]
        with self.assertRaisesRegex(DeployError, "Unsupported type conversion"):
            self.check(self.rule("HIGH"))

    def test_drop_requires_explicit_scope_and_exact_row_count(self):
        self.after["tables"].clear()
        with self.assertRaisesRegex(DeployError, "Unexpected table"):
            contract.verify(lambda _: b"1", self.before, self.after, self.rule("HIGH"),
                            ({"ENTRY": ("ENTRY", {"id": "id"})}, self.hashes, self.hashes, {}))
        rule = self.rule("HIGH", {"ENTRY": {"drop": 1}})
        with patch.object(contract, "rows", side_effect=[self.hashes, {}, {}]):
            result, scope = contract.verify(lambda _: b"1", self.before, self.after, rule,
                                            contract.prepare(lambda _: b"1", self.before, rule))
        self.assertEqual({"ENTRY": 1}, result["declared_data_rows"])
        self.assertEqual(self.hashes, scope)
        with patch.object(contract, "rows", return_value={"ENTRY": ["a" * 64, 2]}):
            with self.assertRaisesRegex(DeployError, "affected-row count"):
                contract.prepare(lambda _: b"1", self.before, rule)

    def test_backfill_only_accepts_declared_predicate_and_post_image(self):
        rule = self.rule("MEDIUM", {"ENTRY": {"backfill": {
            "column": "value", "where": "id", "equals": "37", "value": "3130", "rows": 1}}})
        expected = {"ENTRY": ["b" * 64, 1]}
        with patch.object(contract, "rows", side_effect=[self.hashes, expected, expected]) as read:
            prepared = contract.prepare(lambda _: b"1", self.before, rule)
            contract.verify(lambda _: b"1", self.before, self.after, rule, prepared)
        expression = read.call_args_list[1].args[1]["ENTRY"][1][1]
        self.assertIn("HEX(CAST(`id` AS BINARY)) <=> '37'", expression)
        self.assertIn("THEN '3130'", expression)
        with self.assertRaisesRegex(DeployError, "Backfill affected"):
            contract.prepare(lambda _: b"0", self.before, rule)
        with patch.object(contract, "rows", return_value={"ENTRY": ["c" * 64, 1]}):
            with self.assertRaisesRegex(DeployError, "Protected rows"):
                contract.verify(lambda _: b"1", self.before, self.after, rule, prepared)

    def test_backfill_and_column_drop_report_independent_counts(self):
        self.before["tables"]["ENTRY"] = table("id", "value", "obsolete")
        self.hashes["ENTRY"][1] = 3
        rule = self.rule("HIGH", {"ENTRY": {
            "backfill": {"column": "value", "where": "id", "equals": "37", "value": "3130", "rows": 1},
            "drop_columns": ["obsolete"], "drop_rows": 3,
        }})
        expected = {"ENTRY": ["b" * 64, 3]}
        with patch.object(contract, "rows", side_effect=[self.hashes, expected, expected]):
            prepared = contract.prepare(lambda _: b"1", self.before, rule)
            result, scope = contract.verify(lambda _: b"1", self.before, self.after, rule, prepared)
        self.assertEqual([
            {"table": "ENTRY", "operation": "drop-columns", "columns": ["obsolete"], "rows": 3},
            {"table": "ENTRY", "operation": "backfill", "column": "value", "rows": 1},
        ], result["effects"])
        self.assertEqual({"ENTRY": 3}, result["declared_data_rows"])
        self.assertEqual(3, result["affected_rows"])
        self.assertEqual("HIGH", result["risk"])
        self.assertEqual(self.hashes, scope)
        incorrect = copy.deepcopy(result)
        incorrect["effects"][1]["rows"] = 3
        self.assertNotEqual(Driver.reviewed_effects([result]), Driver.reviewed_effects([incorrect]))

    def test_lexical_admission_blocks_session_and_out_of_scope_objects(self):
        contract.admit_sql(b"/* comment */ UPDATE `ENTRY` SET value='ALTER; TABLE'; ALTER TABLE ENTRY ADD id2 INT")
        for sql in (b"SET FOREIGN_KEY_CHECKS=0;", b"CREATE TRIGGER fixture", b"ALTER TABLE ENTRY /*! DROP x */",
                    b"ALTER TABLE ENTRY AUTO_INCREMENT = 42", b"UPDATE `flyway_schema_history` SET installed_rank=5",
                    b"UPDATE ENTRY SET value=1; DELIMITER //"):
            with self.subTest(sql=sql), self.assertRaises(DeployError):
                contract.admit_sql(sql)


if __name__ == "__main__":
    unittest.main()
