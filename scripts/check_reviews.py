"""BT-01, BT-02, BT-03. Real approvals with role checks and immutable rounds."""
from scenario import Scenario
from concurrent.futures import ThreadPoolExecutor
from check_a import upload


def run():
    f=Scenario()
    o,l,tr=f.owner,f.lead,f.translator
    aid=f.new_asset()
    v1=f.freeze(aid)
    path=f"/revisions/{v1}/submit"
    o.post(path,{"reviewerId":o.user["id"]},expected=400)
    ap=f.submit_source(v1)
    assert ap==f.submit_source(v1)
    o.post(f"/approvals/{ap}/decision",{"action":"APPROVE"},expected=403)
    assert l.get("/approvals")["total"]>0
    assert l.get(f"/approvals/{ap}")["snapshot"]["number"]==1
    tr.get(f"/approvals/{ap}",expected=403)
    l.post(f"/approvals/{ap}/decision",{"action":"RETURN"},expected=400)
    l.post(f"/approvals/{ap}/decision",{"action":"RETURN","reason":"请完善操作顺序"})
    assert o.get(f"/approvals/{ap}")["opinion"]=="请完善操作顺序"
    v2=f.freeze(aid,v1)
    ap2=f.submit_source(v2)
    def decide(_):
        try:
            return f.approve(ap2)["status"]
        except AssertionError as e:
            assert "DECIDED" in str(e)
            return "CONFLICT"
    with ThreadPoolExecutor(max_workers=2) as pool:
        assert sorted(pool.map(decide,range(2)))==["APPROVED","CONFLICT"]
    assert o.get(f"/assets/{aid}")["revisions"][1]["status"]=="RETURNED"
    print("BT-01 independent decisions and concurrency verified")
    task=f.assign(v2,"ja")
    assert task==f.assign(v2,"ja")
    assert tr.get(f"/translations?id={task}")["items"][0]["status"]=="OPEN"
    file=upload(tr)
    tr.post(f"/translations/{task}/draft",{"fileId":file,"note":"初稿","version":1})
    assert tr.get(f"/translations?id={task}")["items"][0]["draft"]["id"]==file
    p=f.translate(task,"ja")
    snapshot=l.get(f"/approvals/{p}")["snapshot"]
    assert snapshot["number"]==1 and snapshot["language"]=="ja"
    for key,purpose in (("source","READ"),("reading","TRANSLATION")):
        file_path=f"/files/{snapshot[key]['id']}/content?revisionId={v2}&purpose={purpose}"
        assert l.get(file_path,raw=True).content
        f.person(1).get(file_path,expected=403)
    l.post(f"/approvals/{p}/decision",{"action":"RETURN","reason":"第二段术语需统一"})
    p2=f.translate(task,"ja")
    detail=l.get(f"/approvals/{p2}")
    assert detail["round"]==2 and len(detail["history"])==2
    f.approve(p2)
    assert o.get(f"/translations?id={task}")["items"][0]["status"]=="APPROVED"
    assert o.get(f"/assets/{aid}")["revisions"][0]["translations"][0]["number"]==2
    v3=f.reviewed(aid,v2,("C200-B",),())
    assert v3!=v2 and not o.get(f"/assets/{aid}")["revisions"][0]["translations"]
    print("BT-02/03 independent revisions and translator rounds verified",f.run_id)


if __name__=="__main__":
    run()
