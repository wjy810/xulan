"""Fault injection and safety checks. This never connects to a development or external database."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
from datetime import datetime,timezone
import io
import os
from pathlib import Path
import sys
import time
from uuid import uuid4
from PIL import Image
import requests
from scenario import Scenario
from test_client import BASE,Client
from test_support import database, future, policy
from check_a import png,upload,revision
from check_b import until,assert_stats,row_ids,recall
import dev


def one(db,sql,*args):
    db.execute(sql,args)
    result=db.fetchone()
    assert result is not None
    return result


@contextmanager
def trigger(db,table,event,condition,body="SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Synthetic test failure'"):
    assert (table,event) in (('inbox_item','INSERT'),('notice','UPDATE'))
    name="test_"+uuid4().hex
    db.execute(f"CREATE TRIGGER {name} BEFORE {event} ON {table} FOR EACH ROW BEGIN IF {condition} THEN {body}; END IF; END")
    try:
        yield
    finally:
        db.execute(f"DROP TRIGGER {name}")


def replay(f,db):
    rid=f.reviewed(f.new_asset(),languages=("en",))
    draft=f.preview(f.rules(rid))
    p=f.submit_batch(draft)
    bid=draft["id"]
    member=f.by_no["E001"]
    line=f"/batches/{bid}"
    req={"action":"APPROVE","confirmGaps":True}
    key=uuid4().hex
    with trigger(db,"notice","UPDATE",f"NEW.member_id={member} AND NEW.status='SENT' AND NEW.unique_key LIKE 'delivery:%'"):
        with ThreadPoolExecutor(max_workers=2) as pool:
            decisions=list(pool.map(lambda _:f.lead.post(f"/approvals/{p}/decision",req,key=key),range(2)))
            assert decisions[0]==decisions[1]
        b=until(lambda:f.batch(bid),lambda v:v['stats']['noticeFailed']==1)
    assert_stats(b,delivered=7,held=2,active=7)
    who=next(r for r in b['rows'] if r['memberId']==member)
    assert who["notice"]=="FAILED" and who["canRetry"]
    assert f.owner.post(line+"/retry",{"rowIds":[who["id"]],"type":"NOTICE"})["count"]==1
    after=until(lambda:f.batch(bid),lambda v:next(r for r in v['rows'] if r['memberId']==member)['notice']=="SENT")
    fixed=next(r for r in after['rows'] if r['memberId']==member)
    assert fixed["dueAt"]==who["dueAt"] and fixed["inboxId"]==who["inboxId"]
    assert f.owner.post(line+"/retry",{"rowIds":[who["id"]],"type":"NOTICE"})["count"]==0
    assert one(db,"SELECT COUNT(*) c FROM inbox_item WHERE batch_id=%s",bid)["c"]==7
    assert one(db,"SELECT COUNT(*) c FROM access_grant g JOIN delivery d ON d.id=g.delivery_id AND d.tenant_id=g.tenant_id WHERE d.batch_id=%s",bid)["c"]==7
    print("BT-12 concurrent duplicate approvals, injected notification outage, only notice retried; still 7 inboxes/grants")


def recovery(f,db):
    rid=f.reviewed(f.new_asset(),languages=("en",))
    draft=f.preview(f.rules(rid))
    bid=draft["id"]
    p=f.submit_batch(draft)
    fail=f.by_no["E002"]
    with trigger(db,"inbox_item","INSERT",f"NEW.batch_id={bid} AND NEW.member_id={fail}"):
        f.approve(p,confirmGaps=True)
        b=f.batch(bid)
        assert_stats(b,delivered=6,active=6,failed=1,held=2)
    lost=next(r for r in b["rows"] if r["memberId"]==fail)
    assert lost["canRetry"] and lost["access"]=="NONE" and lost.get("inboxId") is None
    assert one(db,"SELECT COUNT(*) c FROM access_grant WHERE delivery_id=%s",lost["id"])["c"]==0
    old=f.read(bid,1)
    # Exercise a real process restart with a committed queue entry sampled immediately before the worker.
    assert dev.our_pid("test")
    dev.stop("test")
    try:
        db.execute("UPDATE delivery SET status='PENDING' WHERE batch_id=%s AND id=%s AND status='FAILED' AND change_review=0",(bid,lost["id"]))
        assert db.rowcount==1
        db.execute("UPDATE distribution_batch SET status='RUNNING' WHERE id=%s AND status='PARTIAL'",(bid,))
        assert db.rowcount==1
    finally:
        os.environ['XULAN_SCHEDULE_TEST']='1'
        dev.backend(test=True,build=False)
    updated=f.batch(bid)
    assert_stats(updated,active=7,delivered=7,failed=0,held=2,signed=1)
    assert f.read(bid,1)==old
    assert one(db,"SELECT COUNT(*) c FROM inbox_item WHERE batch_id=%s AND member_id=%s",bid,fail)["c"]==1
    assert one(db,"SELECT COUNT(*) c FROM access_grant WHERE delivery_id=%s",lost["id"])["c"]==1
    assert len([t for t in f.person(2).get("/tasks") if t["path"]==f"/inbox/{f.inbox(bid,2)['id']}/read"])==1
    print("BT-13 injected inbox rollback, no orphan grant, restarted test API and resumed unfinished row exactly once")


def disposal(f,db):
    aid=f.new_asset()
    rid=f.reviewed(aid,languages=())
    pid,_=policy(f,download=True)
    member=f.by_no['E001']
    b=f.launch(f.rules(rid,departmentIds=[],memberIds=[member],allowDownload=True,policyId=pid))
    bid=b["id"]
    path=f"/inbox/{f.inbox(bid,1)['id']}"
    client=f.person(1)
    client.get(path+"/content?download=true",raw=True)
    f.read(bid,1,False)
    with trigger(db,"notice","UPDATE",f"NEW.member_id={member} AND NEW.status='SENT' AND NEW.unique_key LIKE 'recall:%'"):
        result=recall(f,b,row_ids(b))
        assert result["downloaded"]==1
        id=result["id"]
        record=until(lambda:f.owner.get(f"/recalls/{id}"),lambda v:v['noticeFailed']==1)
    client.get(path+"/content",expected=409)
    client.get(path+"/content?download=true",expected=409)
    client.post(path+"/sign",expected=409)
    assert record["openIssues"]==2 and record["downloaded"]==1
    line=record["lines"]["items"][0]
    assert line["access"]=="REVOKED" and line["canRetry"]
    endpoint=f"/recalls/{id}/lines/{line['id']}/retry"
    client.post(endpoint,expected=403)
    f.owner.post(endpoint)
    fixed=until(lambda:f.owner.get(f"/recalls/{id}"),lambda v:v["lines"]["items"][0]["notice"]=="SENT")
    assert fixed["noticeFailed"]==0 and fixed["openIssues"]==2
    assert_stats(f.batch(bid),recalled=1,delivered=1,signed=0,active=0)
    client.get(path+"/content",expected=409)
    f.owner.post(f"/batches/{bid}/close",{"exception":False},expected=400)
    for issue in line["issues"]:
        assert issue["canResolve"]
        f.owner.post(f"/issues/{issue['id']}/resolve",{"version":issue["version"],"reason":"已核实员工停止使用旧版，修订另行审批"})
    assert f.owner.get(f"/recalls/{id}")["openIssues"]==0
    f.owner.post(f"/batches/{bid}/close",{"exception":True,"reason":"原件停止使用，主管跟进重新审校"})
    final=f.batch(bid)
    assert final["followup"]=="EXCEPTION" and final["snapshot"]["responsibleId"]==f.lead.user["id"]
    print("BT-16/23/30 failed recall notice retried without reopening; copy and correction issues resolved with reasons")


def stop(f,db):
    rid=f.reviewed(f.new_asset())
    draft=f.preview(f.rules(rid))
    bid=draft["id"]
    p=f.submit_batch(draft)
    with trigger(db,"inbox_item","INSERT",f"NEW.batch_id={bid}","DO SLEEP(0.16)"):
        f.approve(p)
        until(lambda:one(db,"SELECT COUNT(*) n FROM inbox_item WHERE batch_id=%s",bid),lambda row:row['n']>0)
        halted=f.owner.post(f"/batches/{bid}/stop",{"reason":"终止待发明细"})
        stopped=f.batch(bid)
    assert stopped["status"]=="STOPPED" and 0<halted["count"]<9
    sent=stopped["stats"]["delivered"]
    assert_stats(stopped,active=sent,cancelled=9-sent)
    assert sent+halted["count"]==9
    affected=row_ids(stopped,lambda r:r['access']=="ACTIVE")
    recall(f,stopped,affected,"WRONG_TARGET")
    f.owner.post(f"/batches/{bid}/retry",{"type":"DELIVERY","rowIds":row_ids(stopped)},expected=400)
    f.lead.post(f"/approvals/{p}/decision",{"action":"APPROVE"},expected=409)
    time.sleep(1.2)
    assert_stats(f.batch(bid),active=0,recalled=sent,delivered=sent,cancelled=9-sent)
    print("BT-29 interrupted live dispatch; stopped",9-sent,"remaining, separately withdrew",sent,"delivered; no revival")


def quota(f,db):
    owner,editor=f.owner,Client("editor")
    tenant=one(db,"SELECT id,capacity FROM tenant WHERE code='HAILAN'")
    before=owner.get("/storage")
    assert before["reserved"]==0
    files=[png("#"+uuid4().hex[:6]) for _ in range(2)]
    allowed=before["used"]+max(map(len,files))
    def upload_one(i):
        c=(owner,editor)[i]
        return c.s.post(BASE+"/files",headers={"X-CSRF-Token":c.csrf,"X-Request-Id":uuid4().hex},
                        files={"file":("quota.png",files[i],"image/png")},timeout=14)
    try:
        db.execute("UPDATE tenant SET capacity=%s WHERE id=%s",(allowed,tenant["id"]))
        with ThreadPoolExecutor(max_workers=2) as pool:
            responses=list(pool.map(upload_one,range(2)))
        assert sorted(r.status_code for r in responses)==[200,409],[r.status_code for r in responses]
        win=next(i for i,r in enumerate(responses) if r.status_code==200)
        assert responses[1-win].json()["code"]=="QUOTA_EXCEEDED"
        (owner,editor)[win].post("/files/"+str(responses[win].json()["id"])+"/discard")
        retry=upload_one(1-win)
        assert retry.status_code==200
        (owner,editor)[1-win].post("/files/"+str(retry.json()["id"])+"/discard")
        assert owner.get("/storage")["used"]==before["used"]
    finally:
        db.execute("UPDATE tenant SET capacity=%s WHERE id=%s",(tenant["capacity"],tenant["id"]))
    print("AT-20 two members racing for one allocation: one accepted, one rejected, retry after release succeeded")


def integrity(f,db):
    aid=f.new_asset()
    data=png("#"+uuid4().hex[:6])
    owner=f.owner
    fid=owner.post("/files",files={"file":("手册-final.png",data,"image/png")})["id"]
    rid,_=revision(owner,f.opts,aid,fid)
    owner.post(f"/files/{fid}/discard",expected=404)
    owner.post(f"/revisions/{rid}/freeze",{"version":1})
    p=f.submit_source(rid)
    key=one(db,"SELECT b.location FROM blob_object b JOIN upload u ON u.tenant_id=b.tenant_id AND u.blob_id=b.id WHERE u.id=%s",fid)["location"]
    root=Path(dev.environment(True)["FILE_ROOT"])/"objects"
    path=(root/key[:2]/key).resolve()
    assert path.is_relative_to(root.resolve()) and path.read_bytes()==data
    try:
        path.write_bytes(bytes([data[0]^1])+data[1:])
        owner.get(f"/files/{fid}/content?revisionId={rid}",expected=503)
        assert f.approve(p)["status"]=="STALE"
    finally:
        path.write_bytes(data)
    assert owner.get(f"/files/{fid}/content?revisionId={rid}",raw=True).content==data
    assert not owner.get(f"/assets/{aid}")["canDistribute"]
    print("Q05 same-length object corruption blocked reading and approval, restored bytes verified")


def uploads(f,db):
    pdf=io.BytesIO()
    Image.new("RGB",(170,130),color="white").save(pdf,"PDF")
    owner=f.owner
    key=uuid4().hex
    def send(name,content,key=None,expected=200):
        return owner.post("/files",files={"file":(name,content,"application/octet-stream")},key=key,expected=expected)
    name=f"回执-日本語-{f.run_id}.pdf"
    good=send(name,pdf.getvalue(),key)
    same=send(name,pdf.getvalue(),key)
    assert same["id"]==good["id"] and good["previewable"]
    duplicate=send(name,pdf.getvalue())
    assert duplicate["duplicate"] and duplicate["id"]!=good["id"]
    send(name,b"%PDF-damaged",expected=400)
    second=io.BytesIO()
    Image.new("RGB",(180,140),color="orange").save(second,"PDF")
    different=send(name,second.getvalue())
    assert different["sha256"]!=good["sha256"]
    assert owner.get(f"/files/{good['id']}/content",raw=True).content==pdf.getvalue()
    assert owner.get("/storage")["reserved"]==0
    for obj in [good,duplicate,different]:owner.post(f"/files/{obj['id']}/discard")
    print("AT-10/11 bilingual PDF, corrupt file, identical retry and same-name distinct bytes verified")


if __name__=="__main__":
    f=Scenario()
    checks=[quota,uploads,integrity,replay,disposal,stop,recovery]
    with database() as db:
        for check in checks:
            if len(sys.argv)==1 or check.__name__ in sys.argv[1:]:
                check(f,db)
    print("PASS recovery",f.run_id)
