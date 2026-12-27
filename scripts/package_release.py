"""Build a source-only handoff and verify it byte-for-byte. No services are started."""
import argparse
import hashlib
import io
import json
from pathlib import Path, PurePosixPath
import posixpath
import re
import tempfile
from urllib.parse import unquote, urlsplit
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]
OUTPUT = ROOT / "交付"
ARCHIVE = OUTPUT / "序澜-业务工程版-V23-源码.zip"
CHECKSUM = ARCHIVE.with_suffix(".zip.sha256")
NAMES = (
    ".gitignore", ".gitattributes", "README.md", "AGENTS.md", "requirements.md",
    "启动序澜.cmd", "停止序澜.cmd",
    "backend/mvnw", "backend/mvnw.cmd", "backend/pom.xml",
    "backend/.mvn/wrapper/maven-wrapper.properties", "backend/src/main/resources/application.yml",
    "backend/src/release/resources/application-deployment.yml",
    "docs/部署与恢复.md", "docs/监控与告警.md", "deploy/prometheus-alerts.yml", "deploy/nginx.conf.example",
    "backend/src/main/resources/templates/members.csv", "backend/src/main/resources/templates/members.xlsx",
    "frontend/package.json", "frontend/package-lock.json", "frontend/index.html", "frontend/README.md",
    "frontend/.prettierignore", "frontend/.prettierrc.json", "frontend/tsconfig.json",
    "frontend/tsconfig.app.json", "frontend/tsconfig.node.json", "frontend/vite.config.ts",
    "frontend/vite.e2e.config.ts", "frontend/vitest.config.ts", "scripts/requirements.txt",
    "docs/api.md", "docs/试点手册.md", "docs/验收记录.md", "docs/企业数字资产管理与分发平台_产品规划.docx",
    "docs/验证/scale-result.json", "docs/验证/restore-result.json", "docs/验证/regression.json",
)
PATTERNS = (
    "backend/src/main/java/**/*.java", "backend/src/test/java/**/*.java",
    "backend/src/main/resources/db/migration/V*__*.sql",
    "frontend/src/**/*.ts", "frontend/src/**/*.vue", "frontend/src/**/*.css", "scripts/*.py",
)
EXCLUDED = {".runtime", ".git", ".ssh", "node_modules", "target", "dist", ".idea", "coverage",
            "logs", "__pycache__", ".env", "交付", "local.json", "登录信息.txt"}


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def inputs():
    paths = {ROOT / name for name in NAMES}
    for pattern in PATTERNS:
        paths.update(ROOT.glob(pattern))
    files = {}
    for path in sorted(paths):
        relative = path.relative_to(ROOT)
        require(path.resolve() == path and path.is_file() and not EXCLUDED.intersection(relative.parts),
                f"Missing or unsafe source file: {relative}")
        name = relative.as_posix()
        files[name] = path.read_bytes()
    require("scripts/package_release.py" in files and "frontend/src/App.vue" in files and
            "backend/src/main/java/cn/xulan/Application.java" in files, "Missing source entry point")
    numbers = sorted(int(m[1]) for n in files if (m := re.search(r"/V(\d+)__[^/]+\.sql$", n)))
    require(numbers and numbers == list(range(1, max(numbers)+1)), "Non-contiguous migration versions")
    require(len(files) == len({n.lower() for n in files}), "Duplicate names on Windows")
    return files


def inspect_sources(files):
    # Guard against accidentally copying an actual local credential into a document or source file.
    local = ROOT / ".runtime" / "local.json"
    sensitive = []
    if local.is_file():
        for value in json.loads(local.read_text("utf-8")).values():
            if isinstance(value, str) and len(value) >= 10:
                sensitive.extend([value.encode(), value.encode("utf-16le")])
    links = 0
    for name, body in files.items():
        parts = [body]
        if name.endswith((".docx", ".xlsx")):
            with ZipFile(io.BytesIO(body)) as office:
                require(office.testzip() is None, f"Corrupt document: {name}")
                parts.extend(office.read(member) for member in office.namelist())
        require(not any(secret in part for secret in sensitive for part in parts),
                f"Local credential found in {name}. No package written.")
        if name.endswith(".py"):
            compile(body, name, "exec")
        if name.endswith(".cmd") and "/" not in name:
            require(b"\r\n" in body and b"\n" not in body.replace(b"\r\n", b""), "Expected Windows CRLF")
        if not name.endswith(".md"):
            continue
        for dest in re.findall(r"\[[^\]\n]+\]\(([^)\n]+)\)", body.decode("utf-8-sig")):
            url = urlsplit(dest.strip())
            if url.scheme in ("https", "http", "mailto"):
                continue
            require(not url.scheme and not url.netloc and not url.path.startswith(("/", "\\")),
                    f"Non-relative local link in {name}")
            target = name if not url.path else posixpath.normpath(posixpath.join(posixpath.dirname(name), unquote(url.path)))
            require(target in files or any(n.startswith(target + "/") for n in files),
                    f"Broken source link: {name} -> {dest}")
            if url.fragment and target.endswith(".md"):
                page = files[target].decode("utf-8-sig")
                anchor = unquote(url.fragment)
                headings = [re.sub(r"[^\w\s-]", "", line.strip().lower()).replace(" ", "-")
                            for line in re.findall(r"^#+\s+(.+)$", page, re.M)]
                require(f'id="{anchor}"' in page or anchor.lower() in headings,
                        f"Missing anchor: {name} -> {dest}")
            links += 1
    return links


def verify(path, files):
    require(path.resolve() == path, "Unexpected archive path")
    with ZipFile(path) as package:
        names = package.namelist()
        require(not package.testzip() and names == sorted(files), "ZIP inventory or CRC mismatch")
        for name in names:
            entry = PurePosixPath(name)
            require(not entry.is_absolute() and ".." not in entry.parts and "\\" not in name and
                    not EXCLUDED.intersection(entry.parts), "Unexpected file path")
            require(package.read(name) == files[name], f"Package differs from source: {name}")
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="validate an existing archive only")
    args = parser.parse_args()
    files = inputs()
    links = inspect_sources(files)
    require(OUTPUT.resolve() == OUTPUT and ARCHIVE.resolve() == ARCHIVE and CHECKSUM.resolve() == CHECKSUM,
            "Output path points outside the delivery directory")
    if not args.check:
        OUTPUT.mkdir(exist_ok=True)
        with tempfile.TemporaryDirectory(dir=OUTPUT, prefix="source-") as folder:
            temp = Path(folder) / ARCHIVE.name
            with ZipFile(temp, "w", compression=ZIP_DEFLATED) as package:
                for name in sorted(files):
                    info = ZipInfo(name)
                    info.create_system = 3
                    info.external_attr = (0o100755 if name == "backend/mvnw" else 0o100644) << 16
                    package.writestr(info, files[name], compress_type=ZIP_DEFLATED, compresslevel=9)
            digest = verify(temp, files)
            checksum = Path(folder) / CHECKSUM.name
            checksum.write_text(f"{digest}  {ARCHIVE.name}\n", encoding="utf-8", newline="\n")
            temp.replace(ARCHIVE)
            checksum.replace(CHECKSUM)
    digest = verify(ARCHIVE, files)
    require(CHECKSUM.read_text("utf-8").strip() == f"{digest}  {ARCHIVE.name}", "SHA-256 mismatch")
    print(f"Verified {len(files)} source files and {links} local links. ZIP length {ARCHIVE.stat().st_size} bytes.")
    print(f"SHA-256 {digest}")
    print(ARCHIVE)


if __name__ == "__main__":
    main()
