"""Q05/Q06: inject offline storage and reference drift only in a private disposable copy."""
from contextlib import ExitStack
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch
from uuid import uuid4
import hashlib
import os
import time

import check_a
import dev
import test_client
import test_support
from check_restore import fresh_schema,private_api
from scenario import Scenario
from storage_audit import audit


def snapshot(root):
    files={}
    for p in root.rglob("*"):
        if p.is_file():
            with p.open("rb") as handle:files[p.relative_to(root)]=hashlib.file_digest(handle,"sha256").hexdigest()
    return files


def main():
    dev.need(__debug__ and dev.current_build() and dev.our_pid("redis"),"Build the backend and start local infrastructure first.")
    with ExitStack() as stack:
        name,key,c=stack.enter_context(fresh_schema())
        root=Path(stack.enter_context(TemporaryDirectory(dir=dev.HOME,prefix="storage-")))/"files"
        with private_api(name,key,root,sample=True) as base, ExitStack() as http:
            for mod in (test_client,test_support,check_a):http.enter_context(patch.object(mod,"BASE",base))
            f=Scenario()
            rid=f.reviewed(f.new_asset(),languages=("en",))
            f.launch(f.rules(rid))
            check_a.upload(f.owner,"#522877","temporary.png")
            check_a.upload(f.owner,"#522877","temporary-copy.png")
        initial=audit(c,root)
        assert not initial["findings"],initial
        assert initial["objects"]==3 and sum(t["used"] for t in initial["tenants"])==sum(
            p.stat().st_size for p in (root/"objects").rglob("*") if p.is_file())
        c.execute("SELECT tenant_id,id,location FROM blob_object ORDER BY id")
        objects=c.fetchall()
        def get(row):
            k=row["location"]
            return root/"objects"/k[:2]/k
        first,second,third=objects
        get(first).unlink()
        file=get(second)
        size=file.stat().st_size
        file.write_bytes(b"!"*size)
        get(third).write_bytes(b"x")
        c.execute("UPDATE tenant SET capacity=1 WHERE id=%s",(first["tenant_id"],))
        c.execute("UPDATE upload SET reserved=30,updated_at=UTC_TIMESTAMP()-INTERVAL 30 HOUR WHERE status='READY'")
        c.execute("UPDATE delivery SET file_hash=REPEAT('b',64) WHERE status='DELIVERED'")
        c.execute("UPDATE upload SET status='READY' WHERE blob_id=%s",(first["id"],))
        now=time.time()
        def old(p):
            p.write_bytes(b"orphan")
            os.utime(p,(now-30*3600,now-30*3600))
        orphan=get({"location":str(uuid4())})
        orphan.parent.mkdir(exist_ok=True)
        old(orphan)
        old(root/"stage"/"up-123.part")
        old(orphan.parent/"install-234.part")
        recent=get({"location":str(uuid4())})
        recent.parent.mkdir(exist_ok=True)
        recent.write_bytes(b"not yet committed")
        (root/"stage"/"up-new.part").write_bytes(b"pending")
        before=snapshot(root)
        report=audit(c,root)
        assert snapshot(root)==before
        assert report==audit(c,root)
        expected={"MISSING","DIGEST_MISMATCH","SIZE_MISMATCH","ORPHAN","STALE_PART","STALE_READY",
                  "CAPACITY_EXCEEDED","INVALID_RESERVATION","DELIVERY_DIGEST","INVALID_BINDING"}
        assert set(report["findings"])==expected,report
        assert report["findings"]["ORPHAN"]==1 and report["findings"]["STALE_PART"]==2
        assert str(root) not in str(report) and all(r["location"] not in str(report) for r in objects)
        assert all(k not in str(report) for k in ("temporary.png","temporary-copy.png",key))
        c.execute("SELECT COUNT(*) n FROM upload WHERE reserved=30")
        assert c.fetchone()["n"]==2
        print("Q05/Q06 healthy reference and deduplicated quota pass, detected",len(expected),
              "fault types, new files protected, disk and DB unchanged")


if __name__=="__main__":main()
