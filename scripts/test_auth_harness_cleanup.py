"""Exercise owned-process cleanup without a database or test server."""
import os
from pathlib import Path
import signal
import socket
import subprocess
import sys
import tempfile
import time
import unittest

from test_auth_integration import run_owned

LISTENER = """
import pathlib, signal, socket, sys, time
if sys.argv[2] == 'stubborn':
    signal.signal(signal.SIGTERM, signal.SIG_IGN)
with socket.socket() as listener:
    listener.bind(('127.0.0.1', 0))
    listener.listen()
    pathlib.Path(sys.argv[1]).write_text(str(listener.getsockname()[1]))
    time.sleep(120)
"""
PARENT = """
import pathlib, subprocess, sys, time
subprocess.Popen([sys.executable, '-c', sys.argv[1], *sys.argv[2:4]])
marker = pathlib.Path(sys.argv[2])
while not marker.exists() or not marker.read_text().strip():
    time.sleep(.01)
if sys.argv[4] == 'wait':
    time.sleep(120)
sys.exit(int(sys.argv[4]))
"""


class ProcessCleanupTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.marker = Path(self.temp.name) / "port"

    def command(self, exit_code, stubborn=False):
        # An empty string keeps the parent's argv stable without requesting stubborn shutdown.
        return [sys.executable, "-c", PARENT, LISTENER, str(self.marker),
                "stubborn" if stubborn else "", str(exit_code)]

    def port(self):
        deadline = time.monotonic() + 6
        while time.monotonic() < deadline:
            try:
                return int(self.marker.read_text())
            except (OSError, ValueError):
                time.sleep(.01)
        self.fail("fixture grandchild did not open its socket")

    def assert_stopped(self):
        deadline = time.monotonic() + 3
        port = self.port()
        while time.monotonic() < deadline:
            try:
                with socket.create_connection(("127.0.0.1", port), timeout=.2):
                    pass
            except ConnectionRefusedError:
                return
            except ConnectionResetError:
                pass
            time.sleep(.01)
        self.fail("the test grandchild still owns its listening socket")

    def test_success_reaps_orphan(self):
        self.assertEqual(0, run_owned(self.command(0)))
        self.assert_stopped()

    def test_failure_reaps_orphan(self):
        self.assertEqual(7, run_owned(self.command(7)))
        self.assert_stopped()

    def test_timeout_kills_stubborn_grandchild_without_touching_unrelated_listener(self):
        with socket.socket() as unrelated:
            unrelated.bind(("127.0.0.1", 0))
            unrelated.listen()
            with self.assertRaises(subprocess.TimeoutExpired):
                run_owned(self.command("wait", stubborn=True), timeout=4)
            self.assert_stopped()
            with socket.create_connection(unrelated.getsockname(), timeout=1):
                pass

    @unittest.skipIf(os.name == "nt", "POSIX SIGTERM handling")
    def test_interrupt_removes_descendants(self):
        wrapper = """
import signal, sys
from test_auth_integration import interrupt, run_owned
signal.signal(signal.SIGTERM, interrupt)
try:
    run_owned(sys.argv[1:])
except KeyboardInterrupt:
    sys.exit(130)
"""
        driver = subprocess.Popen([sys.executable, "-c", wrapper, *self.command("wait")],
                                  cwd=Path(__file__).resolve().parent)
        try:
            self.port()
            driver.send_signal(signal.SIGTERM)
            self.assertEqual(130, driver.wait(timeout=10))
            self.assert_stopped()
        finally:
            if driver.poll() is None:
                driver.send_signal(signal.SIGTERM)
                driver.wait(timeout=10)


if __name__ == "__main__":
    unittest.main()
