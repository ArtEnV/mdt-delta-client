"""Build the independent MDT Delta desktop client and run its original offline tests."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parent

def tool(name):
    binary = name + (".exe" if os.name == "nt" else "")
    home = os.environ.get("JAVA_HOME")
    return str(Path(home) / "bin" / binary) if home else binary

def build(api, target):
    os.chdir(ROOT)
    target.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=target) as root:
        out = Path(root) / "client"
        out.mkdir()
        sources = sorted(str(f) for p in ("common", "client") for f in Path(p).rglob("*.java"))
        command = [tool("javac"), "--release", "8", "-Xlint:-options", "-encoding", "UTF-8", "-proc:none"]
        subprocess.run(command + ["-cp", str(api), "-d", str(out)] + sources, check=True)
        jar = target / "mdt-delta-client.jar"
        with zipfile.ZipFile(jar, "w") as z:
            for name, path in [("mod.json", Path("client/mod.json"))] + [(p.relative_to(out).as_posix(), p) for p in sorted(out.rglob("*.class"))]:
                z.writestr(zipfile.ZipInfo(name), path.read_bytes())
        with zipfile.ZipFile(jar) as z:
            assert not z.testzip() and json.loads(z.read("mod.json"))["main"].replace(".", "/") + ".class" in z.namelist()
        tests = Path(root) / "test"
        tests.mkdir()
        test_sources = sorted(str(f) for f in Path("test/mdt").rglob("*.java"))
        subprocess.run(command + ["-cp", os.pathsep.join([str(api), str(out)]), "-d", str(tests)] + test_sources, check=True)
        for name in ("FrameTest", "ClientModTest"):
            subprocess.run([tool("java"), "-Xmx128m", "-ea", "-cp", os.pathsep.join([str(tests), str(jar), str(api)]), "mdt.delta." + name], check=True, cwd=root)
        print(hashlib.sha256(jar.read_bytes()).hexdigest(), jar.name)

if __name__ == "__main__":
    build(Path(sys.argv[1]).resolve(strict=True), Path(sys.argv[2] if len(sys.argv) > 2 else "out").resolve())
