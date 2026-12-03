"""Build a Studio VSIX and run its registered commands inside an isolated editor profile."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import runpy
import shutil
import sys
import subprocess
import tempfile
import time
import zipfile

ROOT = Path(__file__).resolve().parents[1]


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def validate_install(archive, result, manifest):
    with zipfile.ZipFile(archive) as z:
        for name, expected in result["installedCommandFiles"].items():
            packed = z.read("extension/" + name)
            if name == "package.json":
                assert sha(manifest) == expected
                actual = json.loads(manifest.read_text())
                actual.pop("__metadata", None)  # installation-specific editor metadata
                assert actual == json.loads(packed), "Installed extension manifest changed"
            else:
                assert hashlib.sha256(packed).hexdigest() == expected, name


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--code-cli", required=True, type=Path, help="Studio's bin/codium or a compatible editor CLI")
    p.add_argument("--editor", required=True, type=Path, help="Editor application executable for the extension-test host")
    p.add_argument("--python", required=True, type=Path, help="Interpreter with the supplied HyperL wheel and NumPy installed")
    p.add_argument("--wheel", required=True, type=Path)
    p.add_argument("--vsix", type=Path, help="Qualify this existing archive in place of building one")
    p.add_argument("--fixture", required=True, type=Path, help="HyperL qualify_littlebit_accuracy.py work directory")
    p.add_argument("--output", required=True, type=Path, help="Directory for new VSIX and receipt")
    args = p.parse_args()
    # Keep a venv interpreter's symlink path so Python finds the matching pyvenv.cfg.
    python = args.python.absolute()
    runtime = json.loads(subprocess.check_output([python, "-I", "-c",
        "import json,platform,numpy; from importlib.metadata import distribution; d=distribution('hyperl');"
        "print(json.dumps(dict(hyperl=d.version,python=platform.python_version(),numpy=numpy.__version__,"
        "wheelSha256=json.loads(d.read_text('direct_url.json'))['archive_info']['hashes']['sha256'])))"]))
    if runtime["wheelSha256"] != sha(args.wheel):
        raise RuntimeError("Installed HyperL distribution differs from the supplied wheel")
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    receipt = output / "studio-littlebit-vsix.json"
    if receipt.exists():
        p.error("Choose an output directory without an existing receipt")
    if args.vsix:
        archive = args.vsix.resolve(strict=True)
    else:
        runpy.run_path(str(ROOT / "scripts/package-studio-suite.py"))["package_extension"](output, args.wheel)
        archive = output / "meshlit-native.vsix"
    env = dict(os.environ, VECLIB_MAXIMUM_THREADS="1", OPENBLAS_NUM_THREADS="1", OMP_NUM_THREADS="1")
    env.pop("VSCODE_IPC_HOOK_CLI", None)
    with tempfile.TemporaryDirectory(prefix="studio-qualification-", ignore_cleanup_errors=True) as tmp:
        work = Path(tmp)
        suite = work / "suite"
        (suite / "inference").mkdir(parents=True)
        shutil.copyfile(ROOT / "desktopApp/distribution/bundled-model.json", suite / "inference/model.json")
        profile = work / "profile"
        (profile / "User").mkdir(parents=True)
        (profile / "User/settings.json").write_text(json.dumps({
            "meshlit.littleBit.enabled": True, "meshlit.littleBit.python": str(python),
            "meshlit.littleBit.memoryMiB": 192, "meshlit.littleBit.initialization": "LittleBit-2",
            "extensions.autoCheckUpdates": False, "extensions.autoUpdate": False,
            "telemetry.telemetryLevel": "off", "update.mode": "none", "security.workspace.trust.enabled": False}))
        # Register an empty test-driver extension. The Studio extension is installed from the VSIX.
        driver = work / "driver"
        driver.mkdir()
        (driver / "package.json").write_text(json.dumps(dict(name="studio-qualification-driver", publisher="local",
            version="0.0.1", engines={"vscode": "^1.95.0"})))
        workspace = work / "workspace"
        workspace.mkdir()
        env.update(MESHLIT_SUITE_ROOT=str(suite), MESHLIT_TEST_FIXTURE=str(args.fixture.resolve()),
                   MESHLIT_TEST_WORK=str(work))
        cli = [str(args.code_cli.absolute()), "--user-data-dir", str(profile), "--extensions-dir", str(work / "extensions")]
        subprocess.run([*cli, "--install-extension", str(archive)], env=env, check=True, timeout=180)
        launch_flags = ["--force-disable-user-env", "--use-inmemory-secretstorage", "--disable-gpu"]
        if sys.platform == "darwin":
            launch_flags.append("--use-mock-keychain")
        proc = subprocess.Popen([str(args.editor.absolute()), *cli[1:], *launch_flags, "--new-window",
            "--skip-welcome", "--skip-release-notes", "--extensionDevelopmentPath=" + str(driver),
            "--extensionTestsPath=" + str(ROOT / "companions/native-studio/workbench-tests/littlebit.cjs"),
            str(workspace)], env=env)
        observed = work / "receipt.json"
        deadline = time.monotonic() + 1950
        try:
            while not observed.exists() and proc.poll() is None and time.monotonic() < deadline:
                time.sleep(0.5)
            if not observed.exists():
                raise RuntimeError(f"Editor qualification ended without a receipt (exit {proc.poll()})")
            result = json.loads(observed.read_text())
        finally:
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait()
        installed = next((work / "extensions").glob("meshlit.native-studio-*/package.json"))
        validate_install(archive, result, installed)

    result["vsix"] = {"name": archive.name, "sha256": sha(archive), "bytes": archive.stat().st_size}
    result["runtime"] = runtime
    receipt.write_text(json.dumps(result, indent=2, allow_nan=False) + "\n")
    print(receipt)


if __name__ == "__main__":
    main()
