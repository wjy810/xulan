"""AT-03/04/07, BT-04/10/11/20/24/27/28/32/33/35. Enable XULAN_SCHEDULE_TEST."""
import csv
import io
import time
import sys
from uuid import uuid4
from check_a import asset, revision, upload
from check_b import assert_stats, row_ids, until
from scenario import Scenario
from test_client import Client
from test_support import database, future, inbox_for, new_member, policy, update_member


def organization(f,admin):
    root=f.option("departments","DOC")
    child=admin.post("/dict/departments",{"code":"C"+f.run_id,"name":"验收组"+f.run_id,"parentId":root})["id"]
    admin.post(f"/dict/departments/{root}",{"code":"DOC","name":"技术资料组","parentId":child},expected=400)
    device=f.option("devices","C200-B")
    failure=admin.post(f"/dict/devices/{device}",{"code":"C200-B","name":"C200 B 型","active":False,"reason":"占用检查"},expected=400)
    assert failure["message"]
    assert next(x for x in admin.get("/dict/devices") if x["id"]==device)["active"]
    assert next(x for x in admin.get("/dict/departments") if x["id"]==root)["parentId"]!=child
    regional=Client("region")
    assert {m["department"] for m in regional.get("/options")["people"]}=={"售后技术部"}
    regional.post(f"/members/{f.by_no['owner']}/roles",{"roles":["EMPLOYEE"],"reason":"不可越权"},expected=403)
    regional.get(f"/members/{f.by_no['owner']}",expected=403)
    print("AT-03/04 cyclic move, in-use device and cross-department access refused")
    departed=new_member(f,admin,roles=("OWNER",),job="EDITOR")
    uid=departed.user["id"]
    aid=asset(departed,f.opts,"handover-"+f.run_id)[0]
    rid=revision(departed,f.opts,aid,upload(departed))[0]
    admin.post(f"/members/{uid}/status",{"action":"LEAVE","reason":"离职，待接管"})
    departed.get(f"/assets/{aid}",expected=401)
    assert admin.get(f"/members/{uid}/impact")["assets"]==1
    admin.get(f"/assets/{aid}",expected=403)
    admin.post(f"/members/{uid}/handover",{"successorId":f.by_no["E001"],"reason":"不能接管"},expected=400)
    admin.post(f"/members/{uid}/handover",{"successorId":f.owner.user["id"],"reason":"核实移交"})
    assert admin.get(f"/members/{uid}/impact")["assets"]==0
    assert f.owner.get(f"/assets/{aid}")["ownerId"]==f.owner.user["id"]
    with database() as cur:
        cur.execute("SELECT author_id FROM revision WHERE id=%s AND asset_id=%s",(rid,aid))
        assert cur.fetchone()["author_id"]==uid
    print("AT-07 immediate logout and later handover kept draft author and protected content")


def transfer(f,admin):
    aid=f.new_asset()
    rid=f.reviewed(aid,languages=("en",))
    plan=f.preview(f.rules(rid,startsAt=future(6)))
    bid=plan["id"]
    approval=f.submit_batch(plan)
    f.approve(approval,confirmGaps=True)
    assert f.batch(bid,False)["status"]=="SCHEDULED"
    staff=f.by_no["E001"]
    try:
        update_member(admin,staff,jobId=f.option("jobs","SALES"))
        result=f.batch(bid)
        assert_stats(result,delivered=6,held=2,cancelled=1,original=9,current=8)
        line=next(r for r in result["rows"] if r["memberId"]==staff)
        assert line["access"]=="NONE" and line["delivery"]=="CANCELLED" and line["reason"]
    finally:
        update_member(admin,staff,jobId=f.option("jobs","ENGINEER"))
    assert_stats(f.batch(bid),delivered=6,active=6,cancelled=1)
    print("BT-10 scheduled job rechecked a transfer: 6 delivered, 2 held, 1 cancelled, 9 original / 8 current")


def supplement(f,admin):
    ja=new_member(f,admin,"ja")
    target=ja.user["id"]
    aid=f.new_asset()
    rid=f.reviewed(aid,languages=("en",))
    pid,_=policy(f)
    ids=[f.by_no["E%03d"%i] for i in range(1,9)]+[target]
    rules=f.rules(rid,departmentIds=[],memberIds=ids,policyId=pid)
    b=f.launch(rules)
    assert_stats(b,delivered=7,held=2,original=9)
    f.approve(f.translate(f.assign(rid,"ja"),"ja"))
    admin.post(f"/members/{target}/status",{"action":"LEAVE","reason":"补发前离职"})
    b=f.batch(b["id"])
    assert_stats(b,current=8,held=1,cancelled=1,original=9)
    held=row_ids(b,lambda r:r["canSupplement"])
    assert len(held)==1
    request={"rowIds":held,"reviewerId":f.lead.user["id"]}
    approval=f.owner.post(f"/batches/{b['id']}/supplement",request)["id"]
    f.approve(approval)
    assert_stats(f.batch(b["id"]),delivered=8,current=8,held=0,cancelled=1,original=9)
    ja.get("/inbox",expected=401)
    print("BT-20 one replacement after a departure, 8/9 delivered, no grant for the leaver")


def scopes(f,admin):
    dual=new_member(f,admin,devices=("C200-A","C200-B"))
    staff=dual.user["id"]
    pid,_=policy(f)
    aid=f.new_asset()
    old=f.reviewed(aid,languages=())
    single=f.rules(old,devices=("C200-A","C200-B"),policyId=pid,memberIds=[staff],departmentIds=[])
    b=f.launch(single)
    assert_stats(b,delivered=2,active=2,original=2)
    assert b["personStats"]["original"]==1
    entry=inbox_for(dual,b["id"])
    assert len({r['inboxId'] for r in b["rows"]})==1
    assert len([t for t in dual.get("/tasks") if t["type"]=="SIGN"])==1
    link=f"/inbox/{entry['id']}"
    dual.get(link+"/content",raw=True)
    dual.post(link+"/open")
    update_member(admin,staff,deviceIds=[f.option("devices","C200-A")])
    dual.post(link+"/sign",expected=409)
    refreshed=dual.get(link)
    assert "A 型" in refreshed["device"] and "B 型" not in refreshed["device"]
    dual.get(link+"/content",raw=True)
    dual.post(link+"/open")
    dual.post(link+"/sign")
    after=f.batch(b['id'])
    assert_stats(after,active=1,delivered=2,signed=1,recalled=1)
    assert next(r for r in after["rows"] if r["access"]=="REVOKED")["signedAt"] is None
    print("BT-33 one inbox for two scopes, stale signature refused, signed only the remaining device")

    update_member(admin,staff,deviceIds=single["deviceIds"])
    aid2=f.new_asset()
    v2=f.reviewed(aid2,languages=())
    base=f.launch(dict(single,revisionId=v2))
    v3=f.reviewed(aid2,v2,devices=("C200-B",),languages=())
    latest=f.launch(dict(single,revisionId=v3,deviceIds=[f.option("devices","C200-B")]))
    assert_stats(f.batch(base["id"]),active=1,replaced=1)
    assert_stats(latest,active=1)
    assert "A 型" in inbox_for(dual,base["id"])["device"]
    b_link=f"/inbox/{inbox_for(dual,latest['id'])['id']}"
    dual.get(b_link+"/content",raw=True)
    update_member(admin,staff,deviceIds=[f.option("devices","C200-A")])
    dual.get(b_link+"/content",expected=409)
    assert inbox_for(dual,base["id"])["access"]=="ACTIVE"
    assert_stats(f.batch(latest["id"]),active=0,recalled=1)
    print("BT-24 independent A and B versions, loss of B service stopped only B")


def notification(f,admin):
    aid=f.new_asset()
    rid=f.reviewed(aid,languages=())
    specific=new_member(f,admin,language="zh")
    supervisor=new_member(f,admin,roles=("SUPERVISOR",),scope=f.option("departments","SERVICE"))
    pid,payload=policy(f,required=False,download=True)
    people=[f.by_no['E001'],specific.user['id']]
    rules=f.rules(rid,departmentIds=[],memberIds=people,required=False,allowDownload=True,policyId=pid,endsAt=future(7*86400))
    b=f.launch(rules)
    bid=b['id']
    assert_stats(b,original=2,delivered=2,active=2,toRemind=0,requiredSent=0,signRate=None,completion=None)
    assert not [t for t in specific.get("/tasks") if t["type"]=="SIGN"]
    path=f"/inbox/{inbox_for(specific,bid)['id']}"
    specific.get(path+"/content?download=true",raw=True)
    specific.post(path+"/sign",expected=400)
    assert f.lead.post(f"/batches/{bid}/remind",{"rowIds":row_ids(b)})["count"]==0
    assert f.owner.get(f"/expiring?q={b['code']}&days=30")["items"][0]["people"]==2
    assert supervisor.get(f"/expiring?q={b['code']}&days=30")["items"][0]["people"]==1
    print("BT-28 ordinary notice, zero signing denominator, no reminders and scoped expiry totals")
    ap=b["approvalId"]
    snap=f.owner.get(f"/approvals/{ap}")["snapshot"]
    updated=f.owner.post(f"/policies/{pid}",dict(payload,allowDownload=False))
    assert updated["version"]==2
    assert f.owner.get(f"/approvals/{ap}")["snapshot"]==snap
    assert f.batch(bid)["allowDownload"] and f.batch(bid)["policyId"]==pid
    clone=f.owner.post("/batches",dict(rules,relatedId=bid,policyId=updated["id"],allowDownload=False))
    copied=f.batch(clone["id"])
    assert copied["status"]=="DRAFT" and not copied["rows"] and not copied["approvalId"] and not copied["previewId"]
    assert_stats(copied,candidates=0,delivered=0,signed=0)
    print("BT-04 independent policy versions and new draft with no old preview, approval or receipts")
    assert supervisor.get(f"/batches/{bid}")["stats"]["original"]==1
    file=f"/batches/{bid}/export"
    data=supervisor.get(file,raw=True).content.decode("utf-8-sig")
    assert specific.no not in data and "E001" in data
    assert len(list(csv.reader(io.StringIO(data))))==2
    assert not supervisor.get(f"/batches/{bid}")["canViewApproval"]
    supervisor.get(f"/approvals/{ap}",expected=403)
    endpoint=f"/batches/{bid}/exports"
    selection={"previewId":b["previewId"],"filters":{"unit":"people","language":"zh"},"metric":"delivered","keyword":"E00"}
    key=str(uuid4())
    ticket=supervisor.post(endpoint,selection,key=key)
    assert supervisor.post(endpoint,selection,key=key)==ticket
    assert supervisor.post(endpoint,dict(selection,metric="active"),key=key,expected=409)["code"]=="IDEMPOTENCY_CONFLICT"
    assert [r["id"] for r in supervisor.get(endpoint)]==[ticket["id"]]
    t=f"/exports/{ticket['id']}"
    meta=supervisor.get(t)
    assert meta["rowCount"]==meta["people"]==1 and "领取" not in str(ticket)
    assert "阅读件 SHA-256" in meta["fields"] and meta["selection"]["metric"]=="delivered"
    assert data==supervisor.get(t+"/download",raw=True).content.decode("utf-8-sig")
    for stranger in (f.lead,f.owner,Client("admin","COAST"),specific):
        stranger.get(t,expected=404)
        stranger.get(t+"/download",expected=404)
    supervisor.post(endpoint,dict(selection,keyword=specific.no),expected=400)
    supervisor.post(endpoint,dict(selection,metric="secret"),expected=400)
    supervisor.post(endpoint,dict(selection,previewId=b["previewId"]+1),expected=409)
    # Opening the file changes the evidence. A previously generated document must not silently change.
    f.read(bid,1,sign=False)
    assert supervisor.get(t+"/download",expected=409)["code"]=="STALE_SNAPSHOT"
    expired=supervisor.post(endpoint,selection)["id"]
    with database() as c:
        c.execute("UPDATE batch_export SET expires_at=UTC_TIMESTAMP(3) WHERE id=%s AND actor_id=%s",(expired,supervisor.user["id"]))
    assert supervisor.get(f"/exports/{expired}/download",expected=410)["code"]=="EXPORT_EXPIRED"
    fresh=supervisor.post(endpoint,selection)["id"]
    assert supervisor.get(f"/exports/{fresh}")["rowCount"]==1
    admin.post(f"/members/{supervisor.user['id']}/status",{"action":"DISABLE","reason":"地区导出收权"})
    supervisor.get(file,expected=401)
    supervisor.get(f"/exports/{fresh}/download",expected=401)
    events=f.batch(bid)["events"]
    assert any(e["action"]=="导出核对清单" for e in events)
    assert len([e for e in events if e["action"]=="生成核对清单"])==3
    assert len([e for e in events if e["action"]=="领取核对清单"])==1
    print("BT-27 one of two departments exported, replay stable, other user/tenant, changed data, expired ticket and disabled account denied")


def reassign(f,admin):
    actor=new_member(f,admin,roles=("APPROVER",))
    aid=f.new_asset()
    rid=f.reviewed(aid,languages=())
    rules=f.rules(rid,departmentIds=[],memberIds=[f.by_no["E001"]],startsAt=future(4))
    b=f.preview(rules)
    p=f.submit_batch(b)
    path=f"/approvals/{p}"
    f.owner.post(path+"/decision",{"action":"REASSIGN","reviewerId":actor.user["id"],"reason":"审批人轮班"})
    f.lead.get(path,expected=403)
    f.lead.post(path+"/decision",{"action":"APPROVE"},expected=403)
    assert not f.lead.get(f"/batches/{b['id']}")["canViewApproval"]
    assert actor.get(path)["reviewerId"]==actor.user["id"]
    time.sleep(4.1)
    assert actor.post(path+"/decision",{"action":"APPROVE"})["status"]=="STALE"
    latest=f.batch(b["id"])
    assert latest["status"]=="RESCHEDULE" and latest["stats"]["delivered"]==0
    f.owner.post(f"/batches/{b['id']}",dict(rules,startsAt=None,version=latest["version"]))
    f.owner.post(f"/batches/{b['id']}/preview")
    fresh=f.submit_batch(f.batch(b["id"]))
    assert fresh!=p
    f.approve(fresh)
    assert_stats(f.batch(b["id"]),delivered=1)
    print("BT-32 reassignment removed old access, stale plan rejected, new approval released one")


def wait_all(f,admin):
    aid=f.new_asset()
    old=f.reviewed(aid)
    first=f.launch(f.rules(old))
    new=f.reviewed(aid,old,devices=("C200-B",))
    rules=f.rules(new,partial=False,startsAt=future(6))
    draft=f.preview(rules)
    pid=f.submit_batch(draft)
    f.approve(pid)
    bid=draft["id"]
    assert f.batch(bid,False)["status"]=="SCHEDULED"
    rev=f.owner.get(f"/assets/{aid}")["revisions"][0]
    en=next(t for t in rev["translations"] if t["language"]=="en")
    path=f"/assets/{aid}/files/{en['reading']['id']}/disable"
    payload={"revisionId":new,"language":"en"}
    pre=f.owner.post(path+"-preview",payload)
    assert pre["count"]==pre["pending"]==2
    f.owner.post(path,dict(payload,reason="预定前发现术语错误",previewId=pre["id"]))
    result=f.batch(bid)
    assert_stats(result,delivered=0,active=0,failed=9)
    assert_stats(f.batch(first["id"]),active=9,replaced=0)
    assert not any(r["canRetry"] for r in result["rows"])
    print("BT-35 one file disabled before schedule: no new access, all 9 prior grants intact")
    # Correct only the disabled translation. Confirm both review gates before the second cutover.
    failed=f"/batches/{bid}"
    reason="终止错误译本计划，负责人跟进英文重译与关联批次"
    f.owner.post(failed+"/close",{"exception":False},expected=400)
    f.owner.post(failed+"/close",{"exception":True,"reason":" "},expected=400)
    f.owner.post(failed+"/close",{"exception":True,"reason":reason})
    closed=f.batch(bid)
    evidence=closed["snapshot"]
    assert closed["followup"]=="EXCEPTION" and evidence["reason"]==reason
    assert evidence["stats"]["failed"]==9 and evidence["responsibleId"]==f.lead.user["id"]
    assert evidence["closedBy"]==f.owner.user["id"] and evidence["openIssues"]==result["openIssues"]
    print("BT-30 exception snapshot preserved nine failures, unresolved count, reason, operator and responsible reviewer")
    task=f.assign(new,"en")
    assert task==en["id"]
    corrected=upload(f.translator,"#225a88","说明-en-修正.png")
    version=f.translator.get(f"/translations?id={task}")["items"][0]["version"]
    edit=f.translator.post(f"/translations/{task}/submit",{"fileId":corrected,"note":"已纠正触发术语","version":version})
    assert edit["number"]==en["number"]+1
    changed=f.preview(dict(rules,startsAt=None,relatedId=bid))
    assert not changed["canSubmit"] and changed["stats"]["held"]==2
    pending_id=changed["id"]
    f.approve(edit["id"])
    submit={"previewId":changed["previewId"],"reviewerId":f.lead.user["id"]}
    assert f.owner.post(f"/batches/{pending_id}/submit",submit,expected=409)["code"]=="STALE_SNAPSHOT"
    f.owner.post(f"/batches/{pending_id}/preview")
    changed=f.batch(pending_id)
    assert changed["canSubmit"] and changed["previewId"]!=submit["previewId"]
    second=f.submit_batch(changed)
    assert second!=pid
    assert_stats(f.batch(first["id"]),active=9,replaced=0)
    assert_stats(f.batch(pending_id),delivered=0)
    before=f.lead.get(f"/approvals/{pid}")["snapshot"]
    after=f.lead.get(f"/approvals/{second}")["snapshot"]
    assert after["rules"]["relatedId"]==bid and before["stats"]["ready"]==after["stats"]["ready"]==9
    def bindings(snapshot):
        return {r["memberId"]:(r["language"],r["fileId"],r["sha256"]) for r in snapshot["rows"] if r.get("fileId")}
    previous,current=bindings(before),bindings(after)
    assert len(previous)==9 and previous.keys()==current.keys()
    assert {n for n in previous if previous[n]!=current[n]}=={f.by_no["E006"],f.by_no["E007"]}
    for no in ("E006","E007"):
        old_binding=previous[f.by_no[no]]
        new_binding=current[f.by_no[no]]
        assert old_binding[:2]==("en",en["reading"]["id"]) and new_binding[:2]==("en",corrected)
        assert old_binding[2]!=new_binding[2]
    f.approve(second)
    delivered=f.batch(pending_id)
    assert_stats(delivered,delivered=9,active=9,signed=0,failed=0)
    assert_stats(f.batch(first["id"]),active=0,replaced=9)
    assert f.batch(bid)["snapshot"]==evidence
    assert all(r["fileId"]==corrected and r["translationNo"]==edit["number"] for r in delivered["rows"]
               if r.get("delivery")=="DELIVERED" and r["language"]=="en")
    from hashlib import sha256
    for i in (6,7):
        path=f"/inbox/{f.inbox(pending_id,i)['id']}/content"
        assert sha256(f.person(i).get(path,raw=True).content).hexdigest()==current[f.by_no[f"E{i:03d}"]][2]
    print("BT-35 revised English, stale preview blocked, new linked approval changed only two bindings and released nine")


def newcomer(f,admin):
    department=admin.post("/dict/departments",{"code":"Q"+f.run_id,"name":"排期验证"+f.run_id,"parentId":f.option("departments","DOC")})["id"]
    first=new_member(f,admin,department=department)
    rid=f.reviewed(f.new_asset(),languages=())
    pid,_=policy(f,download=True)
    rules=f.rules(rid,departmentIds=[department],policyId=pid,startsAt=future(5))
    draft=f.preview(rules)
    f.approve(f.submit_batch(draft))
    second=new_member(f,admin,department=department)
    f.owner.post(f"/batches/{draft['id']}",dict(rules,allowDownload=True,version=draft["version"]),expected=400)
    b=f.batch(draft["id"])
    assert_stats(b,candidates=1,original=1,delivered=1)
    assert b["rows"][0]["memberId"]==first.user["id"]
    assert second.get("/inbox")["total"]==0
    print("BT-11 post-approval newcomer excluded and download escalation rejected")


if __name__=="__main__":
    f=Scenario()
    admin=Client("admin")
    tests=[organization,transfer,newcomer,supplement,scopes,notification,reassign,wait_all]
    for run in tests:
        if len(sys.argv)==1 or run.__name__ in sys.argv[1:]:
            run(f,admin)
    print("PASS edges",f.run_id)
