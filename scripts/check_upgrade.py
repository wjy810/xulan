"""Q06. Copy a stopped, untouched V11 launcher pilot into a private schema. Never start it in place."""
from datetime import datetime,timezone
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch
import json
import shutil
import subprocess
import time

import dev
import test_client
from check_restore import assert_safe,connect,duration,fresh_schema,mysql_program,private_api,tree_digest
from storage_audit import audit,link
from test_client import Client


def one(c,sql):
    c.execute(sql)
    return c.fetchone()["n"]


def verify_pilot(base,password):
    with patch.object(test_client,"BASE",base):
        owner=Client("owner",password=password)
        found={b["code"]:b["id"] for b in owner.get("/batches")["items"]}
        assert set(found)=={"B-030","B-031"}
        complete=owner.get("/batches/"+str(found["B-030"]))
        plan=owner.get("/batches/"+str(found["B-031"]))
        assert complete["followup"]=="CLOSED" and complete["status"]=="DELIVERED"
        assert all(complete["stats"][k]==10 for k in ("delivered","signed","active"))
        assert plan["status"]=="DRAFT" and plan["stats"]["delivered"]==0
        counts={k:plan["stats"][k] for k in ("candidates","original","ready","held","kept","excluded")}
        assert list(counts.values())==[12,9,7,2,1,2],counts
        for number in (1,6,8,10):
            member=Client(f"E{number:03d}",password=password)
            inbox=member.get("/inbox")["items"]
            assert len(inbox)==1 and inbox[0]["batchId"]==complete["id"]
            detail=member.get("/inbox/"+str(inbox[0]["id"]))
            assert detail["signedAt"] and detail["access"]=="ACTIVE" and detail["receiptId"]
            assert detail["receiptFile"]["sha256"]==detail["reading"]["sha256"]
        return counts


def main():
    assert_safe(__debug__ and dev.current_build() and dev.TOKEN_FILE.is_file() and dev.our_pid("mysql")
                and dev.our_pid("redis") and not dev.open_port("backend"))
    e=dev.environment()
    user=e["DB_USER"]
    root=Path(e["FILE_ROOT"])
    assert_safe(user=="xulan_dev" and root.resolve()==(dev.HOME/"files-dev").resolve()
                and root.is_dir() and not link(root))
    with connect(user,user,e["DB_PASSWORD"]) as db,db.cursor() as src:
        assert_safe(one(src,"SELECT DATABASE() n")==user and one(src,"SELECT @@port n")==dev.PORTS["mysql"])
        assert_safe(one(src,"SELECT MAX(CAST(version AS UNSIGNED)) n FROM flyway_schema_history WHERE success=1")==11)
        assert_safe(one(src,"SELECT COUNT(*) n FROM distribution_batch WHERE code IN ('B-030','B-031')")==2)
        assert_safe(one(src,"SELECT COUNT(*) n FROM upload WHERE status='PROCESSING'")==0)
        assert_safe(one(src,"SELECT COUNT(*) n FROM information_schema.triggers WHERE trigger_schema=DATABASE()")==0)
        original=tree_digest(src,root)
        assert original["receipt"][0]==10 and original["access_grant"][0]==10
        record={"time":datetime.now(timezone.utc).isoformat(),"from":11,"tables":len(original),
                "objects":original["blob_object"][0],"receipts":10,"grants":10}
        with TemporaryDirectory(dir=dev.MY.resolve(),prefix="pilot-upgrade-") as folder:
            work=Path(folder).resolve()
            assert_safe(work.parent==dev.MY.resolve() and work.name.startswith("pilot-upgrade-"))
            dump=work/"v11.sql"
            files=work/"copy"
            start=time.perf_counter()
            with dump.open("xb") as stream:
                mysql_program("mysqldump",work,user,e["DB_PASSWORD"],[
                    "--single-transaction","--no-tablespaces","--quick","--set-gtid-purged=OFF","--hex-blob",
                    "--skip-lock-tables","--skip-add-drop-table","--skip-add-locks",user],stdout=stream)
            assert_safe(not any(link(p) for p in root.rglob("*")))
            shutil.copytree(root/"objects",files/"objects")
            record["backupSeconds"]=duration(start)
            with fresh_schema() as (name,key,c):
                start=time.perf_counter()
                with dump.open("rb") as stream:
                    mysql_program("mysql",work,name,key,["--binary-mode",name],stdin=stream,stdout=subprocess.DEVNULL)
                assert tree_digest(c,files)==original
                record["restoreWithVerificationSeconds"]=duration(start)
                print("Restored V11 database and files. Every table and object matches.")
                c.execute("DELETE FROM session_token")
                start=time.perf_counter()
                with private_api(name,key,files,instance="-upgrade") as base:
                    record["upgradeSeconds"]=duration(start)
                    latest=len(list((dev.BACK/"src/main/resources/db/migration").glob("V*__*.sql")))
                    assert one(c,"SELECT COUNT(*) n FROM flyway_schema_history WHERE success=1 AND version IS NOT NULL")==latest
                    record["to"]=latest
                    migrated=tree_digest(c,files)
                    for table in ("receipt","access_grant","approval","audit_event","blob_object","inbox_item","inbox_detail"):
                        assert migrated[table]==original[table],table
                    assert one(c,"""SELECT COUNT(*) n FROM impact_preview p WHERE JSON_LENGTH(rows_json)<>
                        (SELECT COUNT(*) FROM preview_entry e WHERE e.tenant_id=p.tenant_id AND e.preview_id=p.id)""")==0
                    assert not audit(c,files)["findings"]
                    record["preview"]=verify_pilot(base,e["DEMO_PASSWORD"])
                    assert one(c,"SELECT COUNT(*) n FROM receipt")==10
                    assert one(c,"SELECT COUNT(*) n FROM delivery d JOIN distribution_batch b ON b.tenant_id=d.tenant_id AND b.id=d.batch_id WHERE b.code='B-031'")==0
        assert not dev.open_port("backend") and tree_digest(src,root)==original
        record["sourceUnchanged"]=True
        (dev.HOME/"upgrade-result.json").write_text(json.dumps(record,indent=2),encoding="utf8")
        print("PASS Q06 upgrade copy only",record)


if __name__=="__main__":
    main()
