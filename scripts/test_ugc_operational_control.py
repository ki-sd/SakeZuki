"""Exercise stop delivery at the rehearsal's executor startup boundary without Docker."""
from pathlib import Path
import signal
import selectors
import subprocess
import sys
import unittest


@unittest.skipUnless(sys.platform.startswith("linux"), "Linux rehearsal signal handling")
class OperationalStopTests(unittest.TestCase):
    def test_sigterm_during_executor_startup_requests_cooperative_stop(self):
        source = """
from concurrent.futures import ThreadPoolExecutor
import test_ugc_operational as ops

def startup(_fixture, _durations, stopped):
    print('SUBMITTING', flush=True)
    with ThreadPoolExecutor() as executor:
        assert executor.submit(stopped.wait, 5).result()

ops.exercise_load = startup
try:
    ops.load(None, ())
except KeyboardInterrupt:
    raise SystemExit(130)
"""
        with subprocess.Popen([sys.executable, "-B", "-c", source],
                              cwd=Path(__file__).resolve().parent,
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True) as child:
            try:
                with selectors.DefaultSelector() as ready:
                    ready.register(child.stdout, selectors.EVENT_READ)
                    self.assertTrue(ready.select(timeout=8), "startup marker timed out")
                    self.assertEqual(child.stdout.readline().strip(), "SUBMITTING")
                child.send_signal(signal.SIGTERM)
                _, errors = child.communicate(timeout=8)
                self.assertEqual(child.returncode, 130, errors)
            finally:
                if child.poll() is None:
                    child.kill()
                    child.wait(timeout=5)


if __name__ == "__main__":
    unittest.main()
