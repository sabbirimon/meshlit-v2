"""Verify development entry points forward chat and IDE launches to the native suite."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCRIPTS = Path(__file__).resolve().parent


@unittest.skipIf(os.name == "nt", "POSIX test executable")
class NativeStudioLauncher(unittest.TestCase):
    def test_home_workspace_and_missing_stage(self):
        with tempfile.TemporaryDirectory(prefix="studio with spaces ") as folder:
            root = Path(folder)
            launcher = root / ("Meshlit.app/Contents/MacOS/Meshlit" if sys.platform == "darwin" else "Meshlit")
            launcher.parent.mkdir(parents=True, exist_ok=True)
            launcher.write_text("#!/usr/bin/env python3\nimport json,sys\nprint(json.dumps(sys.argv[1:]))\n")
            launcher.chmod(0o755)
            (root / "meshlit-native.vsix").write_bytes(b"test archive")
            marker = root / "extension.sha256"
            marker.write_text(hashlib.sha256(b"test archive").hexdigest())
            project = root / "a project"
            project.mkdir()
            env = dict(os.environ, MESHLIT_STUDIO_SUITE=str(root))
            for script in (["sh", SCRIPTS / "launch-studio-dev.sh"], [sys.executable, SCRIPTS / "launch-studio-macos.py"]):
                with self.subTest(script=script):
                    self.assertEqual(json.loads(subprocess.check_output(script, env=env)), [])
                    self.assertEqual(json.loads(subprocess.check_output([*script, "--workspace", project], env=env)),
                                     ["--workspace", str(project.resolve())])
                    self.assertEqual(json.loads(subprocess.check_output([*script, "--rollback-update"], env=env)), ["--rollback-update"])
                    bad = subprocess.run([*script, "--suite", project], env=env, capture_output=True, text=True)
                    self.assertNotEqual(bad.returncode, 0)
                    self.assertIn("package-studio-suite.py", bad.stderr)
            marker.write_text("stale")
            bad = subprocess.run([sys.executable, SCRIPTS / "launch-studio.py"], env=env, capture_output=True, text=True)
            self.assertNotEqual(bad.returncode, 0)
            self.assertIn("extension.sha256", bad.stderr)


if __name__ == "__main__":
    unittest.main()
