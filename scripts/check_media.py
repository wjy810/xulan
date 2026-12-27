"""Q02/Q03/Q05. Large Range reads and dispatch during a department change.
All generated people, files and process state live in a fresh, disposable schema.
"""
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Barrier
from time import perf_counter
from unittest.mock import patch
import hashlib
import os
import struct
import subprocess

import check_a
import check_b
import dev
import test_client
import test_support
from check_business import selected
from check_restore import fresh_schema, private_api
from scenario import Scenario
from test_client import Client
from test_support import inbox_for, update_member

SIZE = 100 * 1024 * 1024
PEOPLE, MOVES, READERS = 200, 20, 20


def create_movie(path, size=SIZE):
    # A playable MP4 followed by a standard free-space box gives a reproducible exact file size.
    subprocess.run(["ffmpeg", "-nostdin", "-loglevel", "error", "-f", "lavfi", "-i",
                    "testsrc2=size=320x180:rate=15", "-t", "3", "-an", "-c:v", "libx264",
                    "-preset", "ultrafast", "-movflags", "+faststart", str(path)],
                   check=True, timeout=45, creationflags=dev.FLAGS)
    before = path.stat().st_size
    assert size - before > 8
    with path.open("ab") as handle:
        handle.write(struct.pack(">I4s", size - before, b"free"))
        handle.truncate(size)


def employees(db, f):
    db.execute("SELECT DATABASE() n")
    assert db.fetchone()["n"].startswith("xr")
    db.execute("""SELECT tenant_id,department_id,job_id,region_id,password_hash
                  INTO @t,@dept,@job,@region,@password FROM member WHERE id=%s""", (f.by_no["E001"],))
    db.executemany("""INSERT INTO member(tenant_id,employee_no,name,department_id,job_id,region_id,
        language,status,employed,password_hash)
        VALUES(@t,%s,%s,@dept,@job,@region,'zh','ACTIVE',1,@password)""",
        [(f"QA{i:04d}", f"负载样本{i:04d}") for i in range(PEOPLE)])
    db.execute("""INSERT INTO service_device(tenant_id,member_id,device_id)
                  SELECT tenant_id,id,%s FROM member WHERE tenant_id=@t AND employee_no LIKE 'QA%%'""",
               (f.option("devices","C200-B"),))
    db.execute("""INSERT INTO role_grant(tenant_id,member_id,role_id)
                  SELECT m.tenant_id,m.id,r.id FROM member m JOIN app_role r
                  ON r.tenant_id=m.tenant_id AND r.code='EMPLOYEE'
                  WHERE m.tenant_id=@t AND m.employee_no LIKE 'QA%'""")
    db.execute("SELECT id,employee_no FROM member WHERE tenant_id=@t AND employee_no LIKE 'QA%' ORDER BY id")
    rows = db.fetchall()
    assert len(rows) == PEOPLE
    return rows


def run(db, root, movie):
    f = Scenario()
    people = employees(db, f)
    owner, admin = f.owner, Client("admin")
    with movie.open("rb") as handle:
        ref = owner.post("/files",files={"file": ("range.mp4", handle,"video/mp4")})
    assert ref["size"] == SIZE and ref["mime"] == "video/mp4"
    aid = f.new_asset()
    rid, _ = check_a.revision(owner, f.opts, aid, ref["id"])
    owner.post(f"/revisions/{rid}/freeze", {"version":1})
    assert f.approve(f.submit_source(rid))["status"] == "APPROVED"
    batch = f.preview(selected(f, rid, *(p["id"] for p in people)))
    check_b.assert_stats(batch, ready=PEOPLE, original=PEOPLE)
    approval = f.submit_batch(batch)
    bid = batch["id"]
    start = perf_counter()
    assert f.approve(approval,confirmGaps=True)["status"] == "APPROVED"
    # Change the last twenty in descending ID order while the earlier recipients are in flight.
    for person in reversed(people[-MOVES:]):
        update_member(admin, person["id"], jobId=f.option("jobs","EDITOR"))
    db.execute("SELECT COUNT(*) n FROM delivery WHERE batch_id=%s AND status='PENDING'",(bid,))
    pending=db.fetchone()["n"]
    final = check_b.until(lambda: f.batch(bid,wait=False),
        lambda b:b["status"] not in ("SCHEDULED","RUNNING"), seconds=90)
    check_b.assert_stats(final,original=PEOPLE,active=PEOPLE-MOVES,failed=0)
    moved = {person["id"] for person in people[-MOVES:]}
    assert all(row["access"] != "ACTIVE" if row["memberId"] in moved else row["access"] == "ACTIVE"
               for row in final["rows"])
    assert final["stats"]["delivered"]+final["stats"]["cancelled"]==PEOPLE
    print("Q02 dispatch 200 with 20 job changes", {k:final["stats"][k] for k in ("delivered","active","cancelled","failed")},
          "in-flight when edits completed",pending,"seconds",round(perf_counter()-start,2))
    db.execute("""SELECT COUNT(*) n,COUNT(DISTINCT d.member_id) people FROM delivery d JOIN access_grant g
                  ON g.tenant_id=d.tenant_id AND g.delivery_id=d.id WHERE d.batch_id=%s AND g.status='ACTIVE'""",(bid,))
    assert db.fetchone()=={"n":PEOPLE-MOVES,"people":PEOPLE-MOVES}
    clients = [Client(p["employee_no"]) for p in people[:READERS]]
    urls = [test_client.BASE+f"/inbox/{inbox_for(c,bid)['id']}/content" for c in clients]
    def requests(i):
        c = clients[i]
        gate.wait(timeout=20)
        offset = (SIZE-65536)*i//(READERS-1)
        headers = {"Range": f"bytes={offset}-{offset+65535}"}
        start=perf_counter()
        with c.s.get(urls[i],headers=headers,stream=True,timeout=15) as resp:
            first=resp.raw.read(1)
            elapsed=(perf_counter()-start)*1000
            assert resp.status_code==206 and resp.headers["Content-Range"]==f"bytes {offset}-{offset+65535}/{SIZE}"
            assert "no-store" in resp.headers["Cache-Control"]
            with movie.open("rb") as handle:
                handle.seek(offset)
                assert first+resp.raw.read()==handle.read(65536)
            return elapsed
    samples=[]
    with ThreadPoolExecutor(max_workers=READERS) as pool:
        for _ in range(5):
            gate=Barrier(READERS)
            samples.extend(pool.map(requests,range(READERS)))
    print("Q03 Range",len(samples),"x 64 KiB in 100 MiB, concurrency",READERS,
          "first byte p95 ms",round(sorted(samples)[94],2),"max ms",round(max(samples),2))
    assert sorted(samples)[94]<2000
    check_b.recall(f, final, check_b.row_ids(final,lambda r:r["memberId"]==people[0]["id"]), "WRONG_TARGET")
    r=clients[0].s.get(urls[0],headers={"Range":"bytes=0-1"},timeout=5)
    assert r.status_code==409 and r.json()["code"]=="GRANT_EXPIRED"
    assert clients[1].s.get(urls[1],headers={"Range":"bytes=0-1"},timeout=5).status_code==206
    db.execute("""SELECT b.location FROM blob_object b JOIN upload u ON b.tenant_id=u.tenant_id AND b.id=u.blob_id
                  WHERE u.id=%s""",(ref["id"],))
    key=db.fetchone()["location"]
    obj=(root/"objects"/key[:2]/key).resolve()
    assert obj.is_relative_to(root.resolve()) and obj.stat().st_size==SIZE
    stamp=obj.stat()
    with obj.open("r+b") as handle:
        handle.seek(SIZE//2)
        handle.write(b"X")
    os.utime(obj, ns=(stamp.st_atime_ns,stamp.st_mtime_ns))
    corrupt=clients[1].s.get(urls[1],headers={"Range":"bytes=16-48"},timeout=10)
    assert corrupt.status_code in (409,503) and corrupt.json()["code"]=="FILE_UNAVAILABLE"
    with obj.open("r+b") as handle:
        handle.seek(SIZE//2)
        handle.write(bytes(1))
    with obj.open("rb") as handle:
        assert hashlib.file_digest(handle,"sha256").hexdigest()==ref["sha256"]
    assert clients[1].s.get(urls[1],headers={"Range":"bytes=0-1"},timeout=5).status_code==206
    print("Q03/Q05 revoked Range rejected, unaffected reader retained, same-length/mtime damage rejected and repaired")


if __name__=="__main__":
    dev.need(__debug__ and dev.current_build() and dev.our_pid("redis"), "Build backend and start project MySQL/Redis first")
    with ExitStack() as stack:
        folder=Path(stack.enter_context(TemporaryDirectory(dir=dev.HOME,prefix="media-")))
        movie=folder/"fixture.mp4"
        create_movie(movie)
        name,key,db=stack.enter_context(fresh_schema())
        url=stack.enter_context(private_api(name,key,folder/"files",sample=True))
        for module in (test_client,test_support,check_a):
            stack.enter_context(patch.object(module,"BASE",url))
        run(db,folder/"files",movie)
