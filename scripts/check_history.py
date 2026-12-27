"""Q09/Q10: a private 50,000-entry distribution history, including live dispatch and regional visibility."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack, nullcontext
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Barrier
from time import perf_counter, sleep
from unittest.mock import patch

import check_a
import check_scale
import dev
import test_client
import test_support
from check_restore import fresh_schema, private_api
from check_scale import TENANT, WORKERS, USERS, one
from test_client import Client

BATCHES=50


def workflow(c):
    tenant=check_scale.fixture()
    owner=Client("00001",TENANT)
    _,rules=check_scale.prepare(tenant,owner)
    reviewer=Client("01000",TENANT)
    regional=Client("00998",TENANT)
    started=perf_counter()
    for i in range(BATCHES):
        bid=owner.post("/batches",dict(rules,title=f"历史负载 {i+1}"))["id"]
        root=f"/batches/{bid}"
        prepared=owner.post(root+"/preview")
        stats=prepared["stats"]
        assert (stats["candidates"],stats["ready"],stats["held"])==(1000,800,200)
    print("Q10 prepared",BATCHES,"x",USERS,"entries in",round(perf_counter()-started,2),"s")
    assert one(c,"SELECT COUNT(*) FROM preview_entry WHERE tenant_id=%s",(tenant,))==USERS*BATCHES
    started=perf_counter()
    approval=owner.post(root+"/submit",dict(previewId=prepared["previewId"],reviewerId=reviewer.user["id"],confirmGaps=True))
    reviewer.post(f"/approvals/{approval['id']}/decision",dict(action="APPROVE",confirmGaps=True))
    while perf_counter()-started<150:
        if one(c,"SELECT status FROM distribution_batch WHERE id=%s",(bid,))=="PARTIAL":break
        sleep(.25)
    detail=owner.get(root)
    assert detail["stats"]["delivered"]==800 and detail["stats"]["held"]==200,detail["stats"]
    print("Q10 submitted, approved, delivered 800 and held 200 in",round(perf_counter()-started,2),"s")
    assert one(c,"SELECT COUNT(*) FROM access_grant WHERE tenant_id=%s",(tenant,))==800
    regional_detail=regional.get(root)
    assert regional_detail["stats"]["candidates"]==333
    started=perf_counter()
    listing=regional.get("/batches?size=20")
    assert listing["items"][0]["stats"]==regional_detail["obligationStats"]
    assert all(b["stats"]["candidates"]==333 and not b["memberIds"] for b in listing["items"])
    print("Q09 regional page of 20 batches ms",round((perf_counter()-started)*1000,2))
    assert owner.get("/batches?size=100")["items"][0]["stats"]==detail["obligationStats"]
    assert len(owner.get(root+"/progress",raw=True).content)<240
    page=root+f"/preview?previewId={prepared['previewId']}&size=20&page=25"
    assert owner.get(page)["items"][0]["memberId"]==detail["rows"][480]["memberId"]

    def login(i):return Client(f"{i:05d}",TENANT)
    with ThreadPoolExecutor(max_workers=4) as pool:
        clients=[owner]+list(pool.map(login,range(2,WORKERS+1)))
    gate=Barrier(WORKERS,timeout=40)
    def sample(client):
        result=[]
        for _ in range(5):
            for name,path in (("home","/home"),("list","/batches?size=20"),("progress",root+"/progress"),("page",page)):
                gate.wait()
                start=perf_counter()
                r=client.get(path)
                ms=(perf_counter()-start)*1000
                if name in ("home","list"):
                    items=r["batches"] if name=="home" else r["items"]
                    assert items[0]["id"]==bid and items[0]["stats"]==detail["obligationStats"]
                    if name=="list":assert len(items)==20 and r["total"]==BATCHES
                if name=="progress":assert r["id"]==bid and r["status"]=="PARTIAL"
                if name=="page":assert r["total"]==USERS and len(r["items"])==20
                result.append((name,ms))
        return result
    results=[]
    with ThreadPoolExecutor(max_workers=WORKERS) as pool:
        for part in pool.map(sample,clients):results.extend(part)
    for name in ("home","list","progress","page"):
        ms=sorted(m for k,m in results if k==name)
        print("Q09",name,"clients",WORKERS,"requests",len(ms),"p95 ms",round(ms[94],2),"max ms",round(ms[-1],2))
    assert all(sorted(m for k,m in results if k==name)[94]<2000 for name in ("home","list","progress","page"))


def main():
    dev.need(__debug__ and dev.current_build() and dev.our_pid("redis"),"Build the backend and start local infrastructure first.")
    with ExitStack() as stack:
        name,key,c=stack.enter_context(fresh_schema())
        temp=stack.enter_context(TemporaryDirectory(dir=dev.HOME,prefix="history-"))
        base=stack.enter_context(private_api(name,key,Path(temp)/"files",sample=True))
        for mod in (test_client,test_support,check_a):stack.enter_context(patch.object(mod,"BASE",base))
        stack.enter_context(patch.object(check_scale,"database",lambda:nullcontext(c)))
        workflow(c)


if __name__=="__main__":main()
