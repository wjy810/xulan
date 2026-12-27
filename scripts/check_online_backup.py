"""Q06: change business state and upload after the database snapshot starts. Restore into another private schema."""
from contextlib import ExitStack
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch
import hashlib
import json
import shutil
import subprocess
import time
import check_a
import check_b
import dev
import test_client
import test_support
from check_restore import fresh_schema,private_api,tree_digest,mysql_program
from scenario import Scenario
from storage_audit import audit
import backup


def one(c,sql):
    c.execute(sql)
    return c.fetchone()["n"]


def exercise(folder):
    source=folder/"source"
    out=folder/"snapshot"
    restored=folder/"restored"
    with fresh_schema() as (name,key,c):
        with private_api(name,key,source,sample=True,instance="-writing") as base, ExitStack() as http:
            for mod in (test_client,test_support,check_a):http.enter_context(patch.object(mod,"BASE",base))
            f=Scenario()
            aid,metadata=check_a.asset(f.owner,f.opts,f.run_id)
            original=f.owner.get(f"/assets/{aid}")
            note="车间 O'Reilly · 🏭 \\ 反斜线\n第二行，含制表符\t与分隔符 ;"
            f.owner.post(f"/assets/{aid}",dict(metadata,summary=note,version=original["version"]))
            rid=f.reviewed(aid,languages=("en",))
            first=f.launch(f.rules(rid,departmentIds=[],memberIds=[f.by_no["E001"],f.by_no["E006"]]))
            for i in (1,6):f.read(first["id"],i)
            revoked=f.inbox(first["id"],6)["id"]
            active=f.inbox(first["id"],1)["id"]
            root=f"/batches/{first['id']}/recall"
            req=dict(type="WRONG_TARGET",rowIds=check_b.row_ids(first,lambda x:x["employeeNo"]=="E006"))
            impact=f.owner.post(root+"-preview",req)
            f.owner.post(root,dict(req,previewId=impact["id"],reason="验证撤回后恢复"))
            before=tree_digest(c,source)
            write=backup.write_database
            def concurrent_changes(*args):
                other=f.reviewed(f.new_asset(),languages=())
                check_a.upload(f.owner,"#901234","arrived-after-snapshot.png")
                later=f.launch(f.rules(other,departmentIds=[],memberIds=[f.by_no["E002"]]))
                f.read(later["id"],2)
                return write(*args)
            start=time.perf_counter()
            with patch.object(backup,"write_database",side_effect=concurrent_changes) as writer:
                result=backup.create(c,source,out)
                assert writer.call_count==1
            seconds=round(time.perf_counter()-start,3)
            assert one(c,"SELECT COUNT(*) n FROM receipt")==3
            assert result["tables"]["receipt"]==2
            assert one(c,"SELECT COUNT(*) n FROM blob_object")>len(result["objects"])
            print("Concurrent upload, second distribution and signing completed after snapshot; snapshot preserved two receipts.")
    start=time.perf_counter()
    assert backup.verify(out)==result
    with fresh_schema() as (name,key,c):
        with (out/"database.sql").open("rb") as stream:
            mysql_program("mysql",folder,name,key,["--binary-mode",name],stdin=stream,stdout=subprocess.DEVNULL)
        shutil.copytree(out/"files",restored)
        after=tree_digest(c,restored)
        for table in ("receipt","access_grant","delivery","inbox_item","asset","impact_preview","approval","blob_object","recall"):
            assert after[table]==before[table],table
        assert one(c,"SELECT COUNT(*) n FROM session_token")==0
        assert one(c,"SELECT COUNT(*) n FROM work_lease")==0
        assert not audit(c,restored)["findings"]
        with private_api(name,key,restored,instance="-readback") as base,patch.object(test_client,"BASE",base):
            owner=test_client.Client("owner")
            person=test_client.Client("E001")
            former=test_client.Client("E006")
            assert owner.get(f"/assets/{aid}")["summary"]==note
            assert owner.get("/batches")["total"]==1
            copy=person.get(f"/inbox/{active}")
            assert hashlib.sha256(person.get(f"/inbox/{active}/content",raw=True).content).hexdigest()==copy["receiptFile"]["sha256"]
            assert former.get(f"/inbox/{revoked}")["receiptId"]
            former.get(f"/inbox/{revoked}/content",expected=409)
        restore_seconds=round(time.perf_counter()-start,3)
        obj=result["objects"][0]
        k=obj["location"]
        path=out/"files/objects"/k[:2]/k
        data=path.read_bytes()
        path.write_bytes(bytes([data[0]^1])+data[1:])
        try:backup.verify(out)
        except ValueError:pass
        else:raise AssertionError("Corrupt backup accepted")
        path.write_bytes(data)
        path.unlink()
        try:backup.verify(out)
        except (OSError,ValueError):pass
        else:raise AssertionError("Incomplete backup accepted")
        k=result["objects"][0]["location"]
        (restored/"objects"/k[:2]/k).unlink()
        try:backup.create(c,restored,folder/"incomplete")
        except (OSError,ValueError):pass
        else:raise AssertionError("Backup of missing object accepted")
        assert not (folder/"incomplete").exists()
    return {"version":result["schema"],"tables":len(result["tables"]),"objects":len(result["objects"]),
            "onlineSecondsIncludingConcurrentWork":seconds,"restoreWithApiSeconds":restore_seconds,
            "snapshotReceipts":2,"laterReceipts":3,"withdrawalPreserved":True,"incompleteRejected":True}


if __name__=="__main__":
    dev.need(__debug__ and dev.current_build() and dev.our_pid("redis"),"Build the backend and start local infrastructure first.")
    with TemporaryDirectory(dir=dev.MY.resolve(),prefix="online-copy-") as tmp:
        record=exercise(Path(tmp))
        (dev.HOME/"online-backup-result.json").write_text(json.dumps(record,indent=2),encoding="utf8")
        print("PASS Q06 online backup",record)
