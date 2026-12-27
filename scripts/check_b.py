"""B-031 end-to-end replay. Every run uses a new asset in the isolated test enterprise."""
from concurrent.futures import ThreadPoolExecutor
from time import monotonic, sleep
from scenario import Scenario
from test_client import Client
from check_a import stamp
import csv
import io
import uuid
import datetime as dt


def assert_stats(batch, **expected):
    values={k:batch["stats"][k] for k in expected}
    assert values==expected,(expected,values)


def until(read, predicate, seconds=12):
    end=monotonic()+seconds
    while True:
        result=read()
        if predicate(result):
            return result
        if monotonic()>end:
            raise AssertionError("Expected state not reached")
        sleep(.15)


def row_ids(batch, predicate=lambda r: True):
    return [r["id"] for r in batch["rows"] if r["id"]>0 and predicate(r)]


def recall(f,batch,ids,kind="BAD_FILE"):
    req={"rowIds":ids,"type":kind}
    prefix=f"/batches/{batch['id']}/"
    preview=f.owner.post(prefix+"recall-preview",req)
    response=f.owner.post(prefix+"recall",dict(req,previewId=preview["id"],reason="纠错与副本处置"))
    assert preview["count"]==response["count"]
    return preview


def run():
    f=Scenario()
    owner,lead=f.owner,f.lead
    aid=f.new_asset()
    v1=f.freeze(aid)
    v2=f.reviewed(aid,v1)
    base=f.launch(f.rules(v2,devices=("C200-A","C200-B")))
    assert_stats(base,original=10,delivered=10,active=10)
    for i in range(1,11): f.read(base["id"],i)
    assert_stats(f.batch(base["id"]),signed=10,signRate=100.0)
    owner.post(f"/batches/{base['id']}/close",{"exception":False})
    print("V2 approved in three languages, 10 real receipts")
    v3=f.reviewed(aid,v2,("C200-B",),("en",))
    task=f.assign(v3,"ja")
    ja=f.translate(task,"ja")
    rules=f.rules(v3,memberIds=[f.by_no["E001"]])
    owner.post("/batches",dict(rules,departmentIds=[],memberIds=[]),expected=400)
    owner.post("/batches",dict(rules,startsAt=stamp(12),endsAt=stamp(6)),expected=400)
    owner.post("/batches",dict(rules,allowDownload=True),expected=400)
    small=f.preview(dict(rules,departmentIds=[]))
    assert not small["canSubmit"] and any("名单外" in note for note in small["blockers"])
    all_ready=f.preview(dict(rules,partial=False))
    assert not all_ready["canSubmit"] and all_ready["stats"]["held"]==2
    conflicting=f.reviewed(aid,v1,("C200-B",),())
    conflict=f.preview(f.rules(conflicting))
    assert conflict["stats"]["blocked"] and not conflict["canSubmit"]
    print("BT-05/08/09/11/31 policy, dates, conflicts, missing recipients and wait-all verified")

    n1=f.person(1).get("/messages")["total"]
    pending=f.person(1).get("/inbox?tab=pending")["total"]
    batch=f.preview(rules)
    bid=batch["id"]
    prefix=f"/batches/{bid}/"
    assert_stats(batch,candidates=12,original=9,ready=7,held=2,kept=1,excluded=2,delivered=0)
    assert any("单独指定" in r["source"] and "部门" in r["source"] for r in batch["rows"] if r["employeeNo"]=="E001")
    assert f.person(1).get("/inbox?tab=pending")["total"]==pending
    assert f.person(1).get("/messages")["total"]==n1
    assert not [r for r in f.person(1).get("/tasks") if r["path"].startswith(prefix)]
    assert {r.get("translationId") for r in batch["rows"] if r["result"]=="HELD"}=={task}
    assert not any(r.get("fileId") for r in batch["rows"] if r["result"]=="HELD")
    owner.post(prefix+"submit",{"previewId":batch["previewId"],"reviewerId":lead.user["id"]},expected=400)
    p=f.submit_batch(batch)
    original_approval=p
    snapshot=lead.get(f"/approvals/{p}")["snapshot"]
    assert snapshot["stats"]["original"]==9
    assert snapshot["personStats"]["ready"]==7 and snapshot["personStats"]["held"]==2
    assert sum(bool(r.get("sha256")) for r in snapshot["rows"])==7
    lead.post(f"/approvals/{p}/decision",{"action":"APPROVE"},expected=400)
    f.approve(p,confirmGaps=True)
    f.lead.post(f"/approvals/{p}/decision",{"action":"APPROVE","confirmGaps":True},expected=409)
    batch=f.batch(bid)
    assert_stats(batch,original=9,current=9,active=7,delivered=7,held=2,signed=0,gaps=2)
    assert_stats(f.batch(base["id"]),active=1,signed=10,replaced=9)
    assert any(g["batchId"]==bid for g in f.person(8).get("/inbox?tab=active")["gaps"])
    old=f.inbox(base["id"],8)
    f.person(8).get(f"/inbox/{old['id']}/content",expected=409)
    assert f.inbox(base["id"],10)["access"]=="ACTIVE"
    print("BT-06/07/09/25 B-031 preview + initial release matched 12/9/7/2/1/2")
    due={r["id"]:r["dueAt"] for r in batch["rows"] if r["delivery"]=="DELIVERED"}
    assert len(due)==7
    for row in batch["rows"]:
        if row.get("dueAt"):
            assert dt.datetime.fromisoformat(row["dueAt"])-dt.datetime.fromisoformat(row["deliveredAt"])==dt.timedelta(hours=48)

    client=f.person(1)
    item=f.inbox(bid,1)
    link=f"/inbox/{item['id']}"
    client.post(link+"/sign",expected=400)
    client.post(link+"/open",expected=409)
    client.get(link+"/content?download=true",expected=403)
    lead.post(link+"/sign",expected=404)
    f.person(2).get(link+"/content",expected=404)
    client.get(link+"/content",raw=True)
    client.post(link+"/open")
    key=str(uuid.uuid4())
    def sign(x): return client.post(link+"/sign",key=key if x<2 else str(uuid.uuid4()))
    with ThreadPoolExecutor(max_workers=4) as pool:
        receipts=list(pool.map(sign,range(4)))
    assert len({(r["id"],r["signedAt"]) for r in receipts})==1
    for i in range(2,8):f.read(bid,i,i<=5)
    batch=f.batch(bid)
    assert_stats(batch,signed=5,opened=7,held=2,toRemind=2,coverage=77.8,signRate=71.4,completion=55.6)
    assert_stats(batch,openedUnsigned=2,readyReplacing=7,remindNow=2)
    assert len([r for r in batch["rows"] if "signed" in r["obligationMetrics"]])==5
    first=min(due for due in (r.get("deliveredAt") for r in batch["rows"]) if due)
    assert_stats(lead.get(f"/batches/{bid}?deliveredFrom={first}"),original=7,current=7,delivered=7,held=0)
    assert_stats(lead.get(f"/batches/{bid}?deliveredTo={first}"),original=0,current=0,delivered=0)
    lead.get(f"/batches/{bid}?deliveredFrom={first}&deliveredTo={first}",expected=400)
    assert {x["employeeNo"] for x in batch["rows"] if x["canRemind"]}=={"E006","E007"}
    assert lead.post(prefix+"remind",{"rowIds":row_ids(batch)})["count"]==2
    assert lead.post(prefix+"remind",{"rowIds":row_ids(batch)})["count"]==0
    assert_stats(f.batch(bid),toRemind=2,remindNow=0,openedUnsigned=2)
    assert owner.post(prefix+"retry",{"rowIds":row_ids(batch),"type":"DELIVERY"})["count"]==0
    assert len(list(csv.reader(io.StringIO(lead.get(prefix+"export?language=en",raw=True).content.decode("utf-8-sig")))))==3
    f.person(2).get(prefix+"export",expected=403)
    print("BT-14/15/26 access and signature verified 77.8%, 71.4%, 55.6%, exactly two reminders")
    en=f.person(6)
    en_path=f"/inbox/{f.inbox(bid,6)['id']}"
    ticket=en.post(en_path+"/issue",{"type":"DEVICE","detail":"请核对适用范围"})
    assert en.post(en_path+"/issue",{"type":"DEVICE","detail":"补充设备编号"})["id"]==ticket["id"]
    assert not en.get(en_path)["signedAt"]
    issues=owner.get(f"/issues?batchId={bid}")["items"]
    issue=next(item for item in issues if item["id"]==ticket["id"])
    assert issue["inboxId"]==f.inbox(bid,6)["id"] and issue["revisionNo"]==3 and issue["type"]=="DEVICE"
    assert "B 型" in issue["detail"] and "补充设备编号" in issue["detail"]
    owner.post(prefix+"close",{"exception":False},expected=400)
    message="已复核服务设备 "+f.run_id
    resolution=f"/issues/{ticket['id']}/resolve"
    owner.post(resolution,{"reason":" "},expected=400)
    en.post(resolution,{"reason":message},expected=403)
    owner.post(resolution,{"reason":message},expected=409)
    owner.post(resolution,{"version":issue["version"],"reason":message})
    def notices(person):
        return person.get("/messages?q="+f.run_id+"&size=100")["items"]
    replies=until(lambda:[m for m in notices(en) if m["body"]==message],bool)
    assert len(replies)==1 and replies[0]["path"]==en_path+"/read"
    assert not any(m["body"]==message for m in notices(f.person(7)))
    en.post(f"/messages/{replies[0]['id']}/read")
    assert not en.get(en_path)["signedAt"]
    print("BT-17 issue bound to V3 and B, resolution visible only to reporter, read notice did not sign")
    supplement={"rowIds":row_ids(batch,lambda r:r["delivery"]=="HELD"),"reviewerId":lead.user["id"]}
    owner.post(prefix+"supplement",supplement,expected=409)
    f.approve(ja)
    batch=f.batch(bid)
    assert_stats(batch,delivered=7,held=2,signed=5)
    assert len([r for r in batch["rows"] if r["canSupplement"]])==2
    p=owner.post(prefix+"supplement",supplement)["id"]
    supplement_snapshot=lead.get(f"/approvals/{p}")["snapshot"]
    assert len(supplement_snapshot["rows"])==supplement_snapshot["personStats"]["ready"]==2
    f.approve(p)
    batch=f.batch(bid)
    assert_stats(batch,original=9,delivered=9,current=9,signed=5,held=0,toRemind=4)
    assert all(r["dueAt"]==due[r["id"]] for r in batch["rows"] if r["id"] in due)
    for i in range(6,10): f.read(bid,i)
    assert_stats(f.batch(bid),signed=9,completion=100.0)
    owner.post(prefix+"close",{"exception":False})
    print("BT-17/19/30 issue resolution, two supplements, unchanged first seven deadlines and close verified")
    cleared=f.batch(bid)
    assert cleared["followup"]=="CLOSED"
    bad=row_ids(cleared,lambda r:r["language"]=="en")
    lead.post(prefix+"recall-preview",{"rowIds":bad,"type":"BAD_FILE"},expected=403)
    result=recall(f,batch,bad[:1])
    assert result["count"]==result["opened"]==result["signed"]==2
    after=f.batch(bid)
    assert_stats(after,signed=9,delivered=9,active=7,recalled=2)
    assert_stats(after,opened=9,openedUnsigned=0,held=0)
    assert not any("held" in r["obligationMetrics"] for r in after["rows"])
    assert len([r for r in after["rows"] if "recalled" in r["personMetrics"]])==2
    assert after["postCloseRecalls"]==1 and after["openIssues"]>=1
    assert after["snapshot"]["stats"]["active"]==9
    report=lead.get(prefix+"export",raw=True)
    exported=list(csv.DictReader(io.StringIO(report.content.decode("utf-8-sig"))))
    evidence={r["employeeNo"]:r for r in after["rows"] if r["delivery"]=="DELIVERED"}
    assert len(exported)==12 and len(evidence)==9
    for item in exported:
        expected=evidence.get(item["工号"])
        if not expected:
            assert not item["发放审批编号"] and not item["回执编号"]
            continue
        assert int(item["原始审批编号"])==original_approval
        assert int(item["发放审批编号"])==(p if expected["language"]=="ja" else original_approval)
        assert int(item["回执编号"])==expected["receiptId"]
        assert item["阅读件 SHA-256"]==expected["sha256"] and item["阅读件文件名"]==expected["fileName"]
        assert item["当前授权"]==expected["access"]
    print("Q04 CSV reconciled 9 receipts with original approval, supplement approval, file hashes and post-close access")
    for i in (6,7):
        old=f.inbox(bid,i)
        assert old["signedAt"] and old["access"]=="REVOKED"
        f.person(i).get(f"/inbox/{old['id']}/content",expected=409)
        assert f.person(i).get(f"/inbox/{old['id']}")["reading"] is None
    for i in (1,8,10):
        active=f.inbox(base["id"] if i==10 else bid,i)
        assert active["access"]=="ACTIVE"
        assert f.person(i).get(f"/inbox/{active['id']}/content",raw=True).content
    print("BT-21 targeted English withdrawal preserved 9 receipts, Chinese/Japanese V3 and A V2")
    print("PASS B-031",f.run_id,"batch",bid)


if __name__=="__main__":run()
