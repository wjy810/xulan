"""Read-only reconciliation of Xulan's local object store and a consistent MySQL snapshot.

Use a matching offline backup or stop writers. Repeat the audit before any manual
remediation. No path, password, document title or binary content appears in output.
"""
from collections import Counter
from datetime import datetime,timezone,timedelta
from pathlib import Path
from urllib.parse import urlsplit
import argparse
import hashlib
import json
import os
import re
import stat
import sys

import pymysql

OBJECT=re.compile(r"[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
BUCKET=re.compile(r"[0-9a-f]{2}")
BINDINGS=(("revision","source_id"),("revision","reading_id"),("revision_attachment","upload_id"),
          ("translation","draft_id"),("translation","reading_id"),("translation_revision","file_id"),
          ("delivery","file_id"),("inbox_item","file_id"),("receipt","file_id"),("disabled_file","file_id"))


def link(path):
    return path.is_symlink() or (hasattr(path,"is_junction") and path.is_junction())


def fingerprint(name):
    return hashlib.sha256(name.encode()).hexdigest()[:24]


def audit(c,root,grace_hours=24):
    if not isinstance(grace_hours,int) or grace_hours<24:raise ValueError("At least 24 hours of grace required")
    root=Path(root).absolute()
    stage,store=root/"stage",root/"objects"
    if any(link(p) or not p.is_dir() for p in (root,stage,store)):
        raise ValueError("An existing local store is required")
    results=Counter()
    evidence=[]
    def flag(code,**keys):
        results[code]+=1
        if results[code]<=50:evidence.append(dict(kind=code,**keys))
    c.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ")
    c.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY")
    try:
        c.execute("SELECT UTC_TIMESTAMP(3) dbtime")
        cutoff=c.fetchone()["dbtime"]-timedelta(hours=grace_hours)
        stamp=cutoff.replace(tzinfo=timezone.utc).timestamp()
        c.execute("""SELECT t.id,t.capacity,
            COALESCE((SELECT SUM(size) FROM blob_object b WHERE b.tenant_id=t.id),0) used,
            COALESCE((SELECT SUM(reserved) FROM upload u WHERE u.tenant_id=t.id),0) reserved
            FROM tenant t ORDER BY t.id""")
        tenants=[{k:int(v) for k,v in row.items()} for row in c.fetchall()]
        for t in tenants:
            if t["used"]+t["reserved"]>t["capacity"]:flag("CAPACITY_EXCEEDED",tenant=t["id"])
        c.execute("""SELECT tenant_id,id,status,updated_at,reserved,input_size,blob_id FROM upload
                     WHERE (status IN ('PROCESSING','READY') AND updated_at<%s) OR reserved<>0
                        OR (status IN ('READY','BOUND') AND blob_id IS NULL)
                        OR (status IN ('FAILED','CANCELLED') AND blob_id IS NOT NULL)
                     ORDER BY tenant_id,id""",(cutoff,))
        for u in c.fetchall():
            info=dict(tenant=u["tenant_id"],upload=u["id"])
            if u["status"] in ("PROCESSING","READY") and u["updated_at"]<cutoff:flag("STALE_"+u["status"],**info)
            if u["reserved"]<0 or (u["reserved"] and
               (u["status"]!="PROCESSING" or u["input_size"] is not None and u["reserved"]!=u["input_size"])):
                flag("INVALID_RESERVATION",**info)
            if (u["status"] in ("READY","BOUND") and not u["blob_id"]) or (u["status"] in ("FAILED","CANCELLED") and u["blob_id"]):
                flag("INVALID_UPLOAD",**info)
        # Include historical and revoked bindings. An old receipt is still evidence.
        refs=" UNION ALL ".join(f"SELECT tenant_id,{field} upload_id FROM {table} WHERE {field} IS NOT NULL"
                                for table,field in BINDINGS)
        c.execute(f"""SELECT DISTINCT r.tenant_id,r.upload_id FROM ({refs}) r
            LEFT JOIN upload u ON u.tenant_id=r.tenant_id AND u.id=r.upload_id
            LEFT JOIN blob_object b ON b.tenant_id=u.tenant_id AND b.id=u.blob_id
            WHERE u.id IS NULL OR b.id IS NULL OR u.status<>'BOUND' ORDER BY r.tenant_id,r.upload_id""")
        for r in c.fetchall():flag("INVALID_BINDING",tenant=r["tenant_id"],upload=r["upload_id"])
        c.execute("""SELECT d.tenant_id,d.id FROM delivery d
            LEFT JOIN upload u ON u.tenant_id=d.tenant_id AND u.id=d.file_id
            LEFT JOIN blob_object b ON b.tenant_id=u.tenant_id AND b.id=u.blob_id
            WHERE d.status='DELIVERED' AND (b.id IS NULL OR d.file_hash IS NULL OR d.file_hash<>b.sha256)
            ORDER BY d.tenant_id,d.id""")
        for r in c.fetchall():flag("DELIVERY_DIGEST",tenant=r["tenant_id"],delivery=r["id"])
        c.execute("""SELECT b.tenant_id,b.id,b.location,b.size,b.sha256,b.created_at,
                 EXISTS(SELECT 1 FROM upload u WHERE u.tenant_id=b.tenant_id AND u.blob_id=b.id) linked
                 FROM blob_object b ORDER BY b.tenant_id,b.id""")
        objects=c.fetchall()
    finally:
        c.connection.rollback()
    known=set()
    for obj in objects:
        key=obj["location"]
        info=dict(tenant=obj["tenant_id"],object=obj["id"])
        if not obj["linked"] and obj["created_at"]<cutoff:flag("UNLINKED_OBJECT",**info)
        if not OBJECT.fullmatch(key):
            flag("INVALID_LOCATOR",**info)
            continue
        known.add(key)
        path=store/key[:2]/key
        try:
            if link(path.parent) or link(path) or not path.resolve().is_relative_to(store.resolve()):
                flag("UNSAFE_ENTRY",**info)
                continue
            meta=path.stat()
            if not stat.S_ISREG(meta.st_mode):flag("UNSAFE_ENTRY",**info)
            elif meta.st_size!=obj["size"]:flag("SIZE_MISMATCH",**info)
            else:
                with path.open("rb") as handle:
                    digest=hashlib.file_digest(handle,"sha256").hexdigest()
                    after=os.fstat(handle.fileno())
                if (after.st_mtime_ns,after.st_size,after.st_ino)!=(meta.st_mtime_ns,meta.st_size,meta.st_ino):
                    flag("CHANGED_DURING_SCAN",**info)
                elif digest!=obj["sha256"]:flag("DIGEST_MISMATCH",**info)
        except FileNotFoundError:flag("MISSING",**info)
        except OSError:flag("UNREADABLE",**info)

    def inspect(path,staged):
        token=fingerprint(path.relative_to(root).as_posix())
        try:
            if link(path) or not path.is_file():
                flag("UNSAFE_ENTRY",reference=token)
                return
            if path.stat().st_mtime>=stamp:return
            if path.name.endswith(".part") and path.name.startswith("up-" if staged else "install-"):
                flag("STALE_PART",reference=token)
            elif staged or not OBJECT.fullmatch(path.name) or path.name[:2]!=path.parent.name:
                flag("UNEXPECTED_ENTRY",reference=token)
            elif path.name not in known:flag("ORPHAN",reference=token)
        except OSError:flag("UNREADABLE",reference=token)
    for p in sorted(stage.iterdir()):inspect(p,True)
    for folder in sorted(store.iterdir()):
        if link(folder) or not folder.is_dir() or not BUCKET.fullmatch(folder.name):
            flag("UNSAFE_ENTRY",reference=fingerprint(folder.relative_to(root).as_posix()))
            continue
        for p in sorted(folder.iterdir()):inspect(p,False)
    return dict(objects=len(objects),tenants=tenants,graceHours=grace_hours,findings=dict(sorted(results.items())),examples=evidence)


def database_from_environment():
    url=urlsplit(os.environ["DB_URL"].removeprefix("jdbc:"))
    if (url.scheme!="mysql" or not url.hostname or url.username or url.password or
            not re.fullmatch("/[A-Za-z0-9_-]+",url.path)):
        raise ValueError("Unsupported connection")
    ca=os.getenv("DB_SSL_CA")
    if url.hostname not in ("127.0.0.1","localhost","::1") and not ca:raise ValueError("Require TLS trust root")
    return pymysql.connect(host=url.hostname,port=url.port or 3306,database=url.path[1:],
            user=os.environ["DB_USER"],password=os.environ["DB_PASSWORD"],
            ssl_ca=ca,ssl_verify_cert=bool(ca),ssl_verify_identity=bool(ca),local_infile=False,
            autocommit=True,charset="utf8mb4",cursorclass=pymysql.cursors.DictCursor)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--grace-hours",type=int,default=24)
    args=parser.parse_args()
    try:
        with database_from_environment() as db,db.cursor() as c:
            result=audit(c,Path(os.environ["FILE_ROOT"]),args.grace_hours)
        print(json.dumps(result,ensure_ascii=False))
        return int(bool(result["findings"]))
    except (OSError,KeyError,ValueError,pymysql.Error) as exc:
        print("存储对账未完成。请核对只读数据库连接、证书、保护期和存储目录。",type(exc).__name__,file=sys.stderr)
        return 2


if __name__=="__main__":sys.exit(main())
