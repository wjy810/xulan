"""Validate the trusted source ZIP in an empty directory and a one-run schema."""
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZipFile
import os
import re
import socket
import subprocess
import sys
import dev
import package_release as package


def run(command, folder, extra=None, timeout=600):
    subprocess.run(command, cwd=folder, check=True, env=dict(os.environ, **(extra or {})),
                   creationflags=dev.FLAGS, timeout=timeout)


def install():
    from check_restore import fresh_schema
    dev.need(dev.our_pid("mysql") and dev.our_pid("redis"), "Start the project's local infrastructure first.")
    sources = package.inputs()
    package.inspect_sources(sources)
    digest = package.verify(package.ARCHIVE, sources)
    dev.need(package.CHECKSUM.read_text("utf-8").split()[0] == digest, "Bad ZIP checksum")
    with TemporaryDirectory(dir=dev.HOME, prefix="xulan-release-") as folder:
        work = Path(folder).resolve()
        dev.need(work.parent == dev.HOME.resolve(), "Unsafe test directory")
        with ZipFile(package.ARCHIVE) as archive:
            archive.extractall(work)
        print("Clean install, verified source ZIP", digest, flush=True)
        if not dev.WIN:
            (work/"backend/mvnw").chmod(0o755)
        run([str(work/"backend"/dev.MVN.name), "-B", "-ntp", "-DskipTests", "package"], work/"backend")
        run([dev.NPM,"ci","--no-audit","--no-fund","--prefer-offline"], work/"frontend")
        run([dev.NPM,"run","build"], work/"frontend")
        html=(work/"frontend/dist/index.html").read_text(encoding="utf-8")
        entries=re.findall(r'(?:src|href)="/(assets/[^"]+)"',html)
        dev.need(entries and all((work/"frontend/dist"/entry).is_file() for entry in entries), "Missing build entries")
        with fresh_schema() as (name,password,cur):
            run([sys.executable,"-X","utf8","-u","scripts/check_release.py","--isolated"],work,
                {"XULAN_EPHEMERAL_DB":name, "XULAN_EPHEMERAL_PASSWORD":password, "XULAN_EPHEMERAL_CACHE":dev.config()["redis"]}, timeout=240)
            cur.execute("SELECT COUNT(*) n FROM flyway_schema_history WHERE success=1 AND version IS NOT NULL")
            count=cur.fetchone()["n"]
            dev.need(count == len(list((work/"backend/src/main/resources/db/migration").glob("V*__*.sql"))),
                     "Migrations incomplete")
            cur.execute("SELECT COUNT(*) n FROM receipt")
            dev.need(cur.fetchone()["n"] == 10, "Initial demo must have exactly ten receipts")
    print("PASS clean package: frontend build, backend build, empty database through V"+str(count)+", sample walkthrough")


def isolated():
    import seed_demo
    import test_client
    name=os.environ.pop("XULAN_EPHEMERAL_DB","")
    key=os.environ.pop("XULAN_EPHEMERAL_PASSWORD","")
    dev.need(dev.ROOT.name.startswith("xulan-release-") and dev.ROOT.parent.name==".runtime"
             and not dev.HOME.exists() and re.fullmatch(r"xr[0-9a-f]{18}",name)
             and re.fullmatch(r"[0-9a-f]{48}",key),"Only the clean install checker can run this mode.")
    with socket.socket() as probe:
        probe.bind((dev.HOST,0))
        port=probe.getsockname()[1]
    dev.need(port not in dev.PORTS.values(),"Ephemeral port conflicts with a fixed port")
    dev.PORTS["backend"]=port
    env=dev.environment()
    uri=env["DB_URL"].replace("/xulan_dev?", "/"+name+"?")
    dev.need("/"+name+"?" in uri, "Unsafe schema name")
    env.update(DB_URL=uri, DB_USER=name, DB_PASSWORD=key, CACHE_NAMESPACE=name,
               REDIS_PASSWORD=os.environ["XULAN_EPHEMERAL_CACHE"])
    os.environ.pop("XULAN_EPHEMERAL_CACHE")
    env.pop("XULAN_EPHEMERAL_CACHE",None)
    try:
        dev.spawn("backend",["java","-Xmx512m","-Dfile.encoding=UTF-8","-Djava.awt.headless=true",
                  "-Dxulan.launch=dev-backend","-jar",str(dev.BACK/"target/xulan.jar")],dev.BACK,env,120)
        seed_demo.main()
        seed_demo.main()
        test_client.BASE=f"http://{dev.HOST}:{port}/api"
        user=test_client.Client("owner",password=env["DEMO_PASSWORD"])
        try:
            items=user.get("/batches")["items"]
            dev.need(len(items)==2,"Unexpected new batch")
            batches={b["code"]:user.get("/batches/"+str(b["id"])) for b in items}
            current=batches["B-031"]
            stats=current["stats"]
            dev.need(batches["B-030"]["stats"]["signed"]==10 and current["status"]=="DRAFT" and
                     [stats[k] for k in ("candidates","original","ready","held","kept","excluded")]==[12,9,7,2,1,2],
                     "Unexpected initial sample")
            products={v["code"]:v["id"] for v in user.get("/dict/products")}
            assigned={v["code"]:v["parentId"] for v in user.get("/dict/devices")}
            dev.need(assigned=={"C200-A":products["C200"],"C200-B":products["C200"],"M500-S":products["M500"]},
                     "Product family setup failed")
            dev.need(user.get("/assets")["total"]==6, "Expected six demo assets")
        finally:
            user.post("/logout")
    finally:
        dev.stop("backend")


if __name__=="__main__":
    if sys.argv[1:]==["--isolated"]:
        isolated()
    else:
        install()
