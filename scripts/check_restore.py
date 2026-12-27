"""Q06. Consistent offline test-only dump, private restore, API replay and controlled migration."""
from contextlib import contextmanager
from datetime import datetime, timezone
from pathlib import Path
import hashlib
import json
import os
import re
import secrets
import shutil
import socket
import subprocess
import tempfile
import time
import uuid

import pymysql
import requests
import dev
from test_support import database


def assert_safe(expression):
    if not expression:
        raise RuntimeError("Safety check failed. Requires the launcher's private test environment.")


def connect(name,username,password):
    return pymysql.connect(host=dev.HOST,port=dev.PORTS["mysql"],database=name,user=username,
                           password=password,charset="utf8mb4",autocommit=True,
                           cursorclass=pymysql.cursors.DictCursor)


def duration(start):return round(time.perf_counter()-start,3)


@contextmanager
def fresh_schema():
    # Only drop objects created successfully by this run and owned by the dedicated local instance.
    name="xr"+uuid.uuid4().hex[:18]
    password=secrets.token_hex(24)
    assert_safe(re.fullmatch("xr[0-9a-f]{18}",name) and dev.our_pid("mysql") and dev.HOST=="127.0.0.1")
    with connect(None,"root",dev.config()["root"]) as admin,admin.cursor() as a:
        a.execute("SELECT @@port AS port,@@datadir AS data_path")
        server=a.fetchone()
        assert_safe(server["port"]==33179 and Path(server["data_path"]).resolve()==(dev.MY/"data").resolve())
        a.execute(f"CREATE DATABASE `{name}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci")
        try:
            a.execute("CREATE USER %s@'127.0.0.1' IDENTIFIED BY %s",(name,password))
            try:
                a.execute(f"GRANT ALL ON `{name}`.* TO %s@'127.0.0.1'",(name,))
                with connect(name,name,password) as db,db.cursor() as c:
                    c.execute("SELECT DATABASE() AS name")
                    assert_safe(c.fetchone()["name"]==name)
                    yield name,password,c
            finally:
                a.execute("DROP USER %s@'127.0.0.1'",(name,))
        finally:
            a.execute(f"DROP DATABASE `{name}`")


def mysql_program(tool,work,user,password,flags,**streams):
    client=Path(dev.MYSQL).with_name(tool+(".exe" if dev.WIN else ""))
    cfg=work/(tool+".cnf")
    assert_safe(client.is_file() and not cfg.exists() and work.parent==dev.MY.resolve())
    dev.secret_file(cfg,"[client]\nuser="+user+"\npassword="+password+"\n")
    try:
        command=[str(client),"--defaults-file="+str(cfg),"--protocol=tcp","-h",dev.HOST,
                 "-P",str(dev.PORTS["mysql"]),"--default-character-set=utf8mb4",*flags]
        run=subprocess.run(command,cwd=work,creationflags=dev.FLAGS,stderr=subprocess.PIPE,timeout=120,**streams)
        if run.returncode:
            codes=re.findall(r"(?:ERROR|Error|error)[: ]+(\d+)",run.stderr.decode("utf8","replace"))
            raise RuntimeError(f"{tool} failed with status {run.returncode}, MySQL codes {codes}")
    finally:
        cfg.unlink(missing_ok=True)


def tree_digest(c,root):
    # Never rely on a count alone. Compare every row in a stable key order and every registered file.
    c.execute("""SELECT table_name AS t,GROUP_CONCAT(column_name ORDER BY seq_in_index) AS pk
                 FROM information_schema.statistics WHERE table_schema=database() AND index_name='PRIMARY'
                 GROUP BY table_name ORDER BY table_name""")
    tables=c.fetchall()
    c.execute("SELECT COUNT(*) AS n FROM information_schema.tables WHERE table_schema=database() AND table_type='BASE TABLE'")
    assert len(tables)==c.fetchone()["n"]
    state={}
    for table in tables:
        assert_safe(re.fullmatch(r"[a-zA-Z0-9_]+",table["t"]) and re.fullmatch(r"[a-zA-Z0-9_,]+",table["pk"]))
        t=table["t"]
        c.execute(f"SELECT * FROM `{t}` ORDER BY "+table["pk"])
        digest=hashlib.sha256()
        count=0
        for row in c:
            digest.update(json.dumps(row,default=str,ensure_ascii=False,sort_keys=True,separators=(",",":")).encode())
            digest.update(b"\n")
            count+=1
        state[t]=(count,digest.hexdigest())
    c.execute("SELECT location,size,sha256 FROM blob_object")
    for row in c.fetchall():
        key=row["location"]
        assert_safe(re.fullmatch("[0-9a-f-]{36}",key))
        path=root/"objects"/key[:2]/key
        assert_safe(path.resolve().is_relative_to(root.resolve()) and not path.is_symlink())
        with path.open("rb") as handle:
            assert hashlib.file_digest(handle,"sha256").hexdigest()==row["sha256"] and path.stat().st_size==row["size"]
    c.execute("""SELECT COUNT(*) AS n FROM delivery d LEFT JOIN upload u ON u.tenant_id=d.tenant_id AND u.id=d.file_id
                 LEFT JOIN blob_object b ON b.tenant_id=u.tenant_id AND b.id=u.blob_id
                 WHERE d.status='DELIVERED' AND (b.id IS NULL OR b.sha256<>d.file_hash OR u.status<>'BOUND')""")
    assert c.fetchone()["n"]==0
    c.execute("""SELECT COUNT(*) AS n FROM disabled_file f JOIN delivery d ON f.tenant_id=d.tenant_id AND f.revision_id=d.revision_id
                 AND f.file_id=d.file_id AND f.language=d.language JOIN access_grant g ON g.tenant_id=d.tenant_id AND g.delivery_id=d.id
                 WHERE g.status='ACTIVE'""")
    assert c.fetchone()["n"]==0
    return state


@contextmanager
def private_api(name,password,store,target=None,offline_redis=None,*,sample=False,instance=""):
    jar=dev.BACK/"target"/"xulan.jar"
    assert_safe(jar.is_file() and re.fullmatch("xr[0-9a-f]{18}",name))
    env=dev.environment(True)
    with socket.socket() as probe:
        probe.bind((dev.HOST,0))
        port=probe.getsockname()[1]
    base=f"http://{dev.HOST}:{port}/api"
    db_url=env["DB_URL"].replace("/xulan_test?","/"+name+"?")
    assert_safe(f"/{name}?" in db_url and str(port) not in {str(v) for v in dev.PORTS.values()})
    env.update(DB_USER=name,DB_PASSWORD=password,DB_URL=db_url,FILE_ROOT=str(store),
               CACHE_NAMESPACE=name,PORT=str(port),BOOTSTRAP_CODE="",SPRING_FLYWAY_TARGET=target or "latest")
    if sample:
        assert_safe(target is None and offline_redis is None)
        env.update(DEMO_ENABLED="true",SCHEDULER_ENABLED="true",APP_DISPATCH_POLL="600",
                   APP_DEADLINE_POLL="900",APP_NOTICE_POLL="600")
    else:
        env.update(DEMO_ENABLED="false",DEMO_PASSWORD="",SCHEDULER_ENABLED="false")
    if offline_redis:
        env.update(REDIS_HOST=dev.HOST,REDIS_PORT=str(offline_redis.getsockname()[1]),REDIS_PASSWORD="")
    assert_safe(re.fullmatch("[a-z0-9-]{0,20}",instance))
    log_path=dev.HOME/("recovery-server"+instance+".log")
    with log_path.open("wb") as log:
        child=subprocess.Popen(["java","-Xmx320m","-Djava.awt.headless=true","-Dfile.encoding=UTF-8","-jar",str(jar)],
                               cwd=dev.BACK,env=env,creationflags=dev.FLAGS,stdout=log,stderr=subprocess.STDOUT)
        try:
            with requests.Session() as client:
                client.trust_env=False
                for _ in range(360):
                    if child.poll() is not None:raise RuntimeError(f"Restore API exited. Inspect {log_path.name}")
                    try:
                        if client.get(base+"/health",timeout=.8).ok:break
                    except requests.RequestException:pass
                    time.sleep(.25)
                else:raise TimeoutError("Restore startup timed out")
            yield base
        finally:
            if child.poll() is None:child.terminate()
            child.wait(timeout=25)


def verify_access(c,base):
    c.execute("""SELECT d.language,g.status,d.file_hash,i.id,m.employee_no,rc.id AS receipt,
                    f.file_id AS disabled,r.recall_id AS recalled,rc.signed_at
                 FROM delivery d JOIN tenant t ON t.id=d.tenant_id AND t.code='HAILAN'
                 JOIN access_grant g ON g.tenant_id=d.tenant_id AND g.delivery_id=d.id
                 JOIN member m ON m.id=d.member_id AND m.tenant_id=d.tenant_id
                 JOIN inbox_detail di ON di.tenant_id=d.tenant_id AND di.delivery_id=d.id
                 JOIN inbox_item i ON i.tenant_id=di.tenant_id AND i.id=di.inbox_id
                 LEFT JOIN receipt rc ON rc.tenant_id=d.tenant_id AND rc.delivery_id=d.id
                 LEFT JOIN disabled_file f ON f.tenant_id=d.tenant_id AND f.file_id=d.file_id
                   AND f.language=d.language AND f.revision_id=d.revision_id
                 LEFT JOIN recall_line r ON r.tenant_id=d.tenant_id AND r.delivery_id=d.id
                 WHERE m.employee_no REGEXP '^E0(0[1-9]|10)$' AND m.employed=1 AND m.status='ACTIVE'
                    AND (g.ends_at IS NULL OR g.ends_at>UTC_TIMESTAMP(3))
                    AND (SELECT count(*) FROM inbox_detail j WHERE j.inbox_id=i.id AND j.tenant_id=i.tenant_id)=1
                 ORDER BY i.id DESC""")
    rows=c.fetchall()
    def probe_entry(row,active):
        with requests.Session() as client:
            client.trust_env=False
            auth=client.post(base+"/login",json={"tenantCode":"HAILAN","employeeNo":row["employee_no"],
                             "password":dev.environment(True)["DEMO_PASSWORD"]},timeout=10)
            assert auth.ok
            url=base+"/inbox/"+str(row["id"])
            data=client.get(url,timeout=10).json()
            content=client.get(url+"/content",timeout=10)
            if active:
                assert data["access"]=="ACTIVE" and content.status_code==200
                assert hashlib.sha256(content.content).hexdigest()==row["file_hash"]
            else:
                assert data["access"]=="REVOKED" and not data["reading"]
                assert content.status_code==409 and content.json()["code"]=="GRANT_EXPIRED"
                denied=client.post(url+"/sign",json={},headers={"X-CSRF-Token":auth.json()["csrf"]},timeout=10)
                assert denied.status_code==409 and denied.json()["code"]=="GRANT_EXPIRED"
            if row["receipt"]:
                assert data["signedAt"] and row["signed_at"]==datetime.fromisoformat(data["signedAt"]).replace(tzinfo=None)
    for lang in ("zh","en","ja"):
        probe_entry(next(row for row in rows if row["language"]==lang and row["status"]=="ACTIVE"),True)
    revoked=[r for r in rows if r["status"]=="REVOKED" and r["recalled"]]
    probe_entry(next(r for r in revoked if r["disabled"]),False)
    probe_entry(next(r for r in revoked if r["receipt"]),False)
    print("API replay verified: zh, en, ja bytes; disabled and withdrawn access denied; historical receipt preserved.")


def verify_dictionary(c,base,name,offline=False):
    """Use only the random restored namespace. No eviction of dev or main test keys."""
    assert_safe(re.fullmatch("xr[0-9a-f]{18}",name) and dev.our_pid("redis"))
    c.execute("SELECT id,catalog_version FROM tenant WHERE code='HAILAN'")
    tenant=c.fetchone()
    key=lambda n:f"asset:{name}:{tenant['id']}:dict:devices:v{tenant['catalog_version']+n}"
    c.execute("SELECT code FROM dictionary WHERE tenant_id=%s AND kind='devices'",(tenant["id"],))
    codes={d["code"] for d in c.fetchall()}
    with requests.Session() as client:
        client.trust_env=False
        auth=client.post(base+"/login",json={"tenantCode":"HAILAN","employeeNo":"admin",
                         "password":dev.environment(True)["DEMO_PASSWORD"]},timeout=10)
        assert auth.ok
        url=base+"/dict/devices"
        def listed():
            res=client.get(url,timeout=10)
            assert res.ok
            return {entry["code"] for entry in res.json()}
        if offline:
            assert listed()==codes
            print("Redis endpoint unavailable: restored API served the current MySQL dictionary.")
            return
        with socket.create_connection((dev.HOST,dev.PORTS["redis"]),timeout=4) as conn,conn.makefile("rb") as reply:
            def command(*args):
                data="*"+str(len(args))+"\r\n"+"".join("$"+str(len(arg))+"\r\n"+arg+"\r\n" for arg in args)
                conn.sendall(data.encode("ascii"))
                status=reply.readline().strip()
                assert status[:1] in (b":",b"+")
                return status[1:].decode("ascii")
            assert command("AUTH",dev.config()["redis"])=="OK"
            assert command("EXISTS",key(0))=="0"
            assert listed()==codes
            assert 0<int(command("TTL",key(0)))<=600
            assert command("PEXPIRE",key(0),"50")=="1"
            time.sleep(.1)
            assert command("EXISTS",key(0))=="0"
            assert listed()==codes and command("EXISTS",key(0))=="1"
            new="Q-"+uuid.uuid4().hex[:7].upper()
            saved=client.post(url,json={"code":new,"name":"缓存验证机型","active":True},timeout=10,
                headers={"X-CSRF-Token":auth.json()["csrf"],"X-Request-Id":str(uuid.uuid4())})
            assert saved.ok and command("EXISTS",key(0))=="0"
            assert listed()==codes|{new} and 0<int(command("TTL",key(1)))<=600
            assert command("DEL",key(1))=="1"
    print("Redis versioned keys, TTL expiry, MySQL fallback and eviction after commit verified in restored schema.")


def migration_check(work):
    with fresh_schema() as (name,key,c):
        directory=dev.BACK/"src/main/resources/db/migration"
        versions=sorted(int(path.name.split("__")[0][1:]) for path in directory.glob("V*__*.sql"))
        assert versions==list(range(1,max(versions)+1))
        with private_api(name,key,work/"upgrade","5"):
            c.execute("SELECT COUNT(*) n FROM flyway_schema_history WHERE success=1 AND version IS NOT NULL")
            assert c.fetchone()["n"]==5
            c.execute("INSERT INTO tenant(code,name,languages) VALUES('V5','迁移前的样本','[\"zh\",\"ja\"]')")
        with private_api(name,key,work/"upgrade"):
            c.execute("SELECT name FROM tenant WHERE code='V5'")
            assert c.fetchone()["name"]=="迁移前的样本"
            c.execute("SELECT version FROM flyway_schema_history WHERE success=1 AND version IS NOT NULL ORDER BY installed_rank")
            assert [int(r["version"]) for r in c.fetchall()]==versions
            c.execute("SELECT COUNT(*) FROM retired_scope")
            c.execute("SELECT resolved_at FROM annotation LIMIT 1")
            c.execute("SELECT input_size,failure_hint FROM upload LIMIT 1")
            c.execute("SELECT content_hash,expires_at FROM batch_export LIMIT 1")
            c.execute("SELECT source_hash,column_map,update_fields FROM import_job LIMIT 1")
            c.execute("SELECT upload_id,ordinal_no FROM revision_attachment LIMIT 1")
            c.execute("SELECT leader_id FROM dictionary LIMIT 1")
        print("Migration from empty database to V5 and then to V"+str(max(versions))+" preserved the existing tenant.")
        return max(versions)


def main():
    assert_safe(__debug__ and dev.our_pid("mysql") and dev.MYSQL and dev.TOKEN_FILE.exists())
    cfg=dev.environment(True)
    source=Path(cfg["FILE_ROOT"])
    assert_safe(cfg["DB_USER"]=="xulan_test" and source.resolve()==(dev.HOME/"files-test").resolve() and source.is_dir())
    dev.stop("test")
    assert_safe(not dev.open_port("test"))
    with database() as c:
        c.execute("SELECT COUNT(*) n FROM information_schema.triggers WHERE trigger_schema=database()")
        assert_safe(c.fetchone()["n"]==0)
        c.execute("SELECT COUNT(*) n FROM upload WHERE status='PROCESSING'")
        assert_safe(c.fetchone()["n"]==0)
        original=tree_digest(c,source)
        if not all(original[t][0] for t in ("receipt","recall","disabled_file","retired_scope")):
            raise RuntimeError("Run check_b and check_governance first.")
    record={"time":datetime.now(timezone.utc).isoformat(),"tables":len(original),
            "rows":sum(x[0] for x in original.values()),**{k:original[k][0] for k in
            ("receipt","access_grant","disabled_file","retired_scope","recall","blob_object","asset","revision_attachment")}}
    with tempfile.TemporaryDirectory(prefix="restore-",dir=dev.MY.resolve()) as directory:
        work=Path(directory)
        assert_safe(work.resolve().parent==dev.MY.resolve() and work.name.startswith("restore-"))
        dump=work/"test.sql"
        start=time.perf_counter()
        with dump.open("xb") as stream:
            mysql_program("mysqldump",work,"xulan_test",cfg["DB_PASSWORD"],
                          ["--single-transaction","--no-tablespaces","--quick","--set-gtid-purged=OFF","--hex-blob",
                           "--skip-lock-tables","--skip-add-drop-table","--skip-add-locks","xulan_test"],stdout=stream)
        shutil.copytree(source/"objects",work/"copy"/"objects")
        record.update(backupSeconds=duration(start),dumpBytes=dump.stat().st_size)
        with fresh_schema() as (name,password,c):
            start=time.perf_counter()
            with dump.open("rb") as stream:
                mysql_program("mysql",work,name,password,["--binary-mode",name],stdin=stream,stdout=subprocess.DEVNULL)
            shutil.copytree(work/"copy",work/"restored")
            record["restoreSeconds"]=duration(start)
            restored=tree_digest(c,work/"restored")
            assert restored==original,["mismatch",sorted(k for k in original if original[k]!=restored.get(k))]
            record["restoreWithDigestSeconds"]=duration(start)
            c.execute("DELETE FROM session_token")  # This account has privileges only in its new disposable schema.
            with private_api(name,password,work/"restored") as base:
                verify_access(c,base)
                record["restoreWithApiSeconds"]=duration(start)
                verify_dictionary(c,base,name)
            # The bound but non-listening port simulates a failed Redis without stopping the live instance.
            with socket.socket() as offline:
                offline.bind((dev.HOST,0))
                with private_api(name,password,work/"restored",offline_redis=offline) as base:
                    verify_dictionary(c,base,name,True)
            record["redisChecks"]=True
        record["schemaVersion"]=migration_check(work)
    (dev.HOME/"restore-result.json").write_text(json.dumps(record,indent=2),encoding="utf8")
    print("PASS Q06",record)


if __name__=="__main__":main()
