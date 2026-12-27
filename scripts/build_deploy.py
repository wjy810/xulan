"""Build a self-contained, same-origin deployment JAR in a private staging directory."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
BACK = ROOT / "backend"
FRONT = ROOT / "frontend"
OUTPUT = BACK / "target" / "xulan-deploy.jar"


def verify(jar, site):
    with ZipFile(jar) as package:
        names = set(package.namelist())
        prefix = "BOOT-INF/classes/"
        if prefix+"application-deployment.yml" not in names or package.testzip():
            raise RuntimeError("Invalid deployment JAR")
        bundled = {p.removeprefix(prefix+"static/") for p in names if p.startswith(prefix+"static/") and not p.endswith("/")}
        built = {p.relative_to(site).as_posix() for p in site.rglob("*") if p.is_file()}
        if not bundled or bundled != built or "index.html" not in bundled:
            raise RuntimeError("The UI does not match the release build")
        for entry in built:
            if entry.endswith((".map",".env",".key",".pem",".p12")) or (site/entry).is_symlink():
                raise RuntimeError("Unexpected public resource")
            if package.read(prefix+"static/"+entry)!=(site/entry).read_bytes():
                raise RuntimeError("Changed resource "+entry)
        html=package.read(prefix+"static/index.html").decode("utf8")
        assets=re.findall(r'(?:src|href)="/(assets/[^"]+)"',html)
        if not assets or not set(assets)<=bundled or not any("pdf.worker" in name for name in bundled):
            raise RuntimeError("Missing entry point or PDF worker")
        if not any("micrometer-registry-prometheus" in name for name in names):
            raise RuntimeError("Monitoring dependency absent")
        print("Verified UI resources",len(built),flush=True)


def build(install=False):
    npm=shutil.which("npm.cmd" if os.name=="nt" else "npm")
    if not npm:
        raise RuntimeError("npm unavailable")
    wrapper=BACK/("mvnw.cmd" if os.name=="nt" else "mvnw")
    target=OUTPUT.parent
    target.mkdir(exist_ok=True)
    if target.resolve()!=BACK.resolve()/"target":
        raise RuntimeError("Build target must be inside backend")
    if install or not (FRONT/"node_modules/.bin").is_dir():
        subprocess.run([npm,"ci","--no-audit","--no-fund"],cwd=FRONT,check=True)
    with tempfile.TemporaryDirectory(dir=target,prefix="package-") as tmp:
        work=Path(tmp)
        site=work/"web"
        maven=work/"maven"
        subprocess.run([npm,"run","build","--","--outDir",str(site)],cwd=FRONT,check=True)
        command=[str(wrapper)] if os.name=="nt" else ["sh",str(wrapper)]
        subprocess.run([*command,"-B","-ntp","-Prelease","-Drelease.site="+str(site),
            "-Drelease.target="+str(maven),"-DskipTests","package"],cwd=BACK,check=True)
        jar=maven/"xulan.jar"
        verify(jar,site)
        with jar.open("rb") as stream:
            checksum=hashlib.file_digest(stream,"sha256").hexdigest()
        os.replace(jar,OUTPUT)
        OUTPUT.with_suffix(".jar.sha256").write_text(checksum+"  "+OUTPUT.name+"\n",encoding="ascii")
        print("Deployment JAR",OUTPUT,checksum,flush=True)


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ci",action="store_true",help="Reinstall the frontend from package-lock.json")
    build(parser.parse_args().ci)
