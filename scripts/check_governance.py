"""AT-08, AT-14, B10/B11, BT-16/22 and Q02/03. Dedicated test profile only."""
from scenario import Scenario
from check_b import row_ids, recall, assert_stats
from test_client import Client
from concurrent.futures import ThreadPoolExecutor
from uuid import uuid4


def run():
    f=Scenario()
    owner,lead=f.owner,f.lead
    aid=f.new_asset()
    rid=f.freeze(aid)
    review=f.submit_source(rid)
    link=f"/assets/{aid}"
    current=lambda:owner.get(link)["revisions"][0]
    reviewer=lead.get(link)["revisions"][0]
    assert reviewer["canReview"] and not reviewer["disabled"] and not reviewer["activeDevices"]
    msg={"revisionId":rid,"required":True,"body":"核对设备警示标志","location":"第 1 页"}
    note=lead.post(link+"/comments",msg)["id"]
    assert any(c["id"]==note for c in lead.get(link)["comments"])
    lead.post(f"/approvals/{review}/decision",{"action":"APPROVE"},expected=400)
    owner.post(f"/comments/{note}/resolve",{"resolved":True})
    c=next(c for c in lead.get(link)["comments"] if c["id"]==note)
    assert c["resolved"] and c["resolvedAt"] and c["resolvedBy"]==owner.user["name"]
    f.approve(review)
    assert current()["activeDevices"]==[] and current()["retiredDevices"]==[]
    lead.get(link,expected=403)
    for lang in ("en","ja"):
        f.approve(f.translate(f.assign(rid,lang),lang))
    print("AT-14 reviewer access, blocking annotation and timestamp verified")
    batch=f.launch(f.rules(rid,devices=("C200-A","C200-B")))
    bid=batch["id"]
    a,b=[f.option("devices",d) for d in ("C200-A","C200-B")]
    assert {d["id"] for d in current()["activeDevices"]}=={a,b}
    assert_stats(batch,active=10)
    path=f"/revisions/{rid}/retire"
    selection={"deviceIds":[b]}
    lead.post(path+"-preview",selection,expected=403)
    owner.post(path+"-preview",{"deviceIds":[]},expected=400)
    old=owner.post(path+"-preview",selection)
    assert old["active"]==9 and old["unsigned"]==9 and len(old["remaining"])==1
    receipt=f.read(bid,1)
    f.read(bid,2,False)
    owner.post(path,dict(selection,previewId=old["id"],reason="保留 A 型"),expected=409)
    preview=owner.post(path+"-preview",selection)
    assert preview["unsigned"]==8
    key=uuid4().hex
    retire=lambda _:owner.post(path,dict(selection,previewId=preview["id"],reason="保留 A 型"),key=key)
    with ThreadPoolExecutor(max_workers=2) as pool:
        results=list(pool.map(retire,range(2)))
    assert results[0]==results[1] and results[0]["active"]==9
    assert [d["id"] for d in current()["activeDevices"]]==[a]
    assert [d["id"] for d in current()["retiredDevices"]]==[b]
    assert_stats(f.batch(bid),active=1,signed=1,recalled=9)
    for i in (1,2):
        expired=f.inbox(bid,i)
        f.person(i).get(f"/inbox/{expired['id']}/content",expected=409)
        if i==1: assert expired["signedAt"]==receipt["signedAt"]
        else: f.person(i).post(f"/inbox/{expired['id']}/sign",expected=409)
    assert f.inbox(bid,10)["access"]=="ACTIVE"
    owner.post("/batches",f.rules(rid),expected=409)
    print("B11 / BT-16 stale and parallel retirements, 9 closed, 1 retained, receipt intact")
    aid2=f.new_asset()
    rid2=f.reviewed(aid2)
    rules=f.rules(rid2,departmentIds=[],memberIds=[f.by_no["E001"]])
    first=f.launch(rules)
    second=f.launch(dict(rules,repeat=True,repeatReason="年度复训需再次确认"))
    assert_stats(first,active=1)
    assert_stats(second,active=1)
    result=recall(f,first,row_ids(first),"WRONG_TARGET")
    assert result["retained"]==1
    link1=f"/inbox/{f.inbox(first['id'],1)['id']}"
    link2=f"/inbox/{f.inbox(second['id'],1)['id']}"
    f.person(1).get(link1+"/content",expected=409)
    f.person(1).get(link2+"/content",raw=True)
    f.person(1).post(link2+"/open")
    file=owner.get(f"/assets/{aid2}")["revisions"][0]["reading"]["id"]
    disable=f"/assets/{aid2}/files/{file}/disable"
    request={"revisionId":rid2,"language":"zh"}
    lead.post(disable+"-preview",request,expected=403)
    owner.post(disable+"-preview",dict(request,language="ja"),expected=400)
    pre=owner.post(disable+"-preview",request)
    # The first, already revoked source is still part of a global file correction.
    assert pre["count"]==2 and pre["active"]==1 and pre["historical"]==1 and pre["opened"]==1
    owner.post(disable,dict(request,previewId=pre["id"],reason="停止使用当前文件"))
    f.person(1).get(link2+"/content",expected=409)
    f.person(1).post(link2+"/sign",expected=409)
    assert owner.get(f"/assets/{aid2}")["revisions"][0]["disabled"]
    assert f.preview(rules)["stats"]["blocked"]==1
    assert f.person(10).get(f"/inbox/{f.inbox(bid,10)['id']}/content",raw=True).content
    print("AT-08 / BT-22 separate grant retained until disable, independent asset with identical bytes preserved")
    print("PASS governance",f.run_id)


if __name__=="__main__":run()
