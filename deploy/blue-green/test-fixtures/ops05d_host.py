"""Persistent synthetic host for subprocess tests. No Docker or DB connection."""
from contextlib import ExitStack, nullcontext
import json
import os
from pathlib import Path
import signal
import sys
from types import SimpleNamespace
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import install_ops05c as runner
from migration import fingerprint


SHA = "a" * 40
KEY = b"subprocess-fixture-signing-key"
ACTIVE = {"sha": SHA, "slot": "green"}
PREVIOUS = {"FIRST_VIEW": ["old-first"], "SECOND_VIEW": ["old-second"]}
TARGET = {"FIRST_VIEW": ["new-first"], "SECOND_VIEW": ["new-second"]}
HISTORY = [[32, "32", "V32__fixture.sql", 1, 1]]
WRITERS = [["app", "localhost", "N"]]


class Host:
    def __init__(self, root, fault):
        self.root = root
        self.fault = fault
        self.proxy = root
        self.work = root / "work"
        self.installed = root / "runner"
        self.generation = self.work / "generation-fixture"
        self.stage = self.work / "verification-stage"
        self.config = {"writers": []}
        self.db = {"uuid": "fixture", "schema": "fixture"}
        self.storage = root
        self.approval_key = root / "key"
        self.transaction = runner.InstallTransaction(self.installed, self.work, self.verify_runner)

    def checkpoint(self, name):
        if name == self.fault:
            os.kill(os.getpid(), signal.SIGKILL)

    def setup(self):
        self.installed.mkdir()
        self.generation.mkdir(parents=True)
        self.put(self.installed / "migration_driver.py", "old")
        self.put(self.generation / "migration_driver.py", "new")
        self.approval_key.write_bytes(KEY)
        self.put(self.root / "deployment.json", {"active": ACTIVE})
        self.put(self.root / "host.json", {"views": PREVIOUS, "ddl": [], "grants": [], "account": False,
                                          "locked": False, "running": True})
        backup = self.backup("prepare")[1]
        plan = {"sha": SHA, "database": "fixture", "history": HISTORY, "admin_seal": "seal", "admin": "fixture-dba",
                "settings": "settings", "previous": PREVIOUS, "target": TARGET, "tables": "tables",
                "relations": [], "acl": "acl", "accounts": {"dedicated": "absent"}, "backup": backup,
                "independent": "independent", "expires": 4_000_000_000}
        print(runner.protected_plan(self.work / "view-plan.json", KEY, plan))

    def put(self, path, value):
        runner.write_record(path, value)

    def deployment(self, _):
        self.state = self.read("deployment.json")
        return self

    def save(self):
        self.put(self.root / "deployment.json", self.state)

    def read(self, name="host.json"):
        return json.loads((self.root / name).read_bytes())

    def update(self, **fields):
        self.put(self.root / "host.json", self.read() | fields)

    def maintenance(self, enabled):
        path = self.root / "maintenance.flag"
        if enabled:
            if self.fault == "https-maintenance-failure" and not path.exists() and self.read().get("https_failed"):
                raise RuntimeError("synthetic private maintenance details")
            path.touch()
            if self.read().get("https_failed"):
                self.checkpoint("https-recovery")
        else:
            path.unlink(missing_ok=True)

    def workers(self):
        return [1]

    def reload(self):
        pass

    def drain(self, _):
        pass

    def compose(self, active, operation, timeout):
        self.update(running=operation == "start")
        if operation == "start":
            self.checkpoint("service-restore")
            if self.fault in ("pre-restore-failure", "post-refence-failure", "post-recovered"):
                raise runner.InstallError("WRITER_RESTART_FAILED: synthetic private original details")
        elif self.fault == "post-refence-failure" and self.read()["running"] is False and self.read().get("unfenced"):
            raise runner.InstallError("WRITER_STATE_DRIFT: synthetic private fence details")

    def wait(self, operation, _):
        operation()

    def refresh_slot(self, active):
        runner.require(self.read()["running"], "Synthetic slot is stopped")

    def slot_ready(self, _):
        pass

    def verify_https(self, active, local):
        if not local and self.fault in ("https-failure", "https-maintenance-failure", "https-recovery"):
            self.update(https_failed=True)
            raise runner.InstallError("Restored public verification: synthetic private HTTPS details")

    def preconditions(self):
        return "settings"

    def fenced_accounts(self):
        return [["app", "localhost", "Y" if self.read()["locked"] else "N"]]

    def mysql(self, role, sql):
        self.update(locked=sql.endswith("ACCOUNT LOCK"), unfenced=sql.endswith("ACCOUNT UNLOCK"))
        if sql.endswith("ACCOUNT LOCK"):
            self.checkpoint("fencing")

    def drained(self, request):
        runner.require(self.read()["locked"] and not self.read()["running"], "WRITER_STATE_DRIFT")
        if self.fault in ("pre-recovered", "pre-restore-failure"):
            raise runner.InstallError("NGINX_DRAIN_UNAVAILABLE: synthetic private drain details")

    def invariant(self, query):
        pass

    def backup(self, name):
        path = self.root / (name + ".sql")
        path.write_text("synthetic backup")
        return path, {"name": name, "sha256": runner.digest_file(path)}, None

    def query(self, sql):
        state = self.read()
        if sql.startswith("CREATE USER"):
            self.update(account=True)
            return b""
        if sql.startswith("GRANT "):
            self.update(grants=[*state["grants"], sql])
            self.checkpoint("account-grant")
            return b""
        if sql.startswith("SELECT Host"):
            return b"localhost\tY\n" if state["account"] else b""
        if sql.startswith("SHOW GRANTS"):
            return json.dumps(state["grants"]).encode()
        if sql == "SELECT @@GLOBAL.mandatory_roles":
            return b"\n"
        raise AssertionError("Unexpected fixture query")

    def grants(self, _schema, _user):
        return ("GRANT first", "GRANT second")

    def check_grants(self, _query, _schema, _user):
        runner.require(self.read()["grants"] == list(self.grants(None, None)), "VIEW_AUTHORITY_UNEXPECTED_GRANT")

    def apply_view(self, _query, view):
        state = self.read()
        name = "FIRST_VIEW" if view[0].endswith("first") else "SECOND_VIEW"
        state["views"][name] = view
        self.update(views=state["views"], ddl=[*state["ddl"], [name, view]])
        self.checkpoint("first-alter")

    def verify_runner(self, directory, expected):
        label = "new" if expected == runner.UPGRADE else "old"
        runner.require(json.loads((directory / "migration_driver.py").read_bytes()) == label,
                       "Unexpected fixture checksum")

    def pins(self):
        return runner.UPGRADE if json.loads((self.installed / "migration_driver.py").read_bytes()) == "new" else runner.LEGACY

    def anchor_proof(self, history):
        return {"history": fingerprint(history), "schema": "schema", "tables": "tables", "view_authority": "views"}

    def install(self, work, transaction, config, sha, *, transitioning):
        self.checkpoint("before-exchange")
        transaction.begin(self.generation)
        self.checkpoint("after-exchange")
        evidence = runner.observation(self.anchor_proof(HISTORY), HISTORY, SimpleNamespace(fingerprint=fingerprint))
        self.put(self.work / "review.json", {"evidence": evidence})
        transaction.finish()
        return evidence

    def stage_release(self, *_):
        self.stage.mkdir(exist_ok=True)
        return self.stage

    def run(self, action, signature):
        module = SimpleNamespace(VIEW_OWNERS={name: "dedicated" for name in PREVIOUS},
                                 VIEW_DEPENDENCIES=PREVIOUS, fingerprint=fingerprint,
                                 definer_account=lambda _: "'dedicated'@'localhost'",
                                 definer_grant_statements=self.grants, check_dedicated_definer=self.check_grants)
        with ExitStack() as stack:
            replacements = {"protected": lambda path, **_: path, "sources": lambda path, pins: self.verify_runner(path, pins) if path != self.stage else None,
                            "current_pins": self.pins, "stage_release": self.stage_release,
                            "api": lambda *_: nullcontext(
                                (SimpleNamespace(Deployment=self.deployment), module, module, None, None)),
                            "driver_session": lambda *_: nullcontext(self),
                            "query_db_admin": lambda *_: (self.query, "seal"), "approved_release": lambda *_, **__: HISTORY,
                            "admin_identity": lambda _: "fixture-dba", "caller_acl": lambda *_: "acl",
                            "verify_views": lambda *_: (self.read()["views"], "tables", []),
                            "view_record": lambda _query, name: self.read()["views"][name],
                            "alter_view": self.apply_view, "install": self.install, "INSTALL": self.installed}
            for name, value in replacements.items():
                stack.enter_context(patch.object(runner, name, value))
            # apply_transition suspends the loaded installer modules around the atomic exchange.
            stack.enter_context(patch.object(runner, "MODULES", ()))
            args = SimpleNamespace(action=action, sha=SHA, approved_transition=signature, dba_defaults=None)
            try:
                return runner.transition(self.work, self.transaction, {}, args)
            except Exception as error:
                report = runner.failure_report(error, action, self.work)
                if isinstance(error, runner.RecoveryFailure):
                    assert error.__cause__ is error.primary
                print(json.dumps(report), file=sys.stderr)
                raise SystemExit(1) from None


root, action, fault, signature = sys.argv[1:]
host = Host(Path(root), fault)
if action == "setup":
    host.setup()
else:
    print(json.dumps(host.run(action, signature)))
