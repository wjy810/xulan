"""AT-04 / BT-01, 09, 19, 32 / Q01, Q03. Assignees are authorized for this object and action."""
from scenario import Scenario
from test_client import Client
from test_support import new_member, policy, update_member


def ids(options):
    return {p["id"] for p in options}


def run():
    f=Scenario()
    admin=Client("admin")
    docs=f.option("departments","DOC")
    ops=f.option("departments","OPS")
    root=f.option("departments","HQ")
    code="DEPT_"+f.run_id.upper()
    admin.post("/roles",{"code":code,"name":"限域审批"+f.run_id,"permissions":["approve","review","track"]})
    local=new_member(f,admin,roles=(code,),scope=docs)
    parent=new_member(f,admin,roles=("APPROVER",),scope=root)
    wrong=new_member(f,admin,roles=("APPROVER","REVIEWER"),scope=ops)
    applicant=f.owner.user["id"]
    lid,pid,wid=[user.user["id"] for user in (local,parent,wrong)]
    lead=f.lead.user["id"]
    reader=new_member(f,admin)
    mid=reader.user["id"]
    aid=f.new_asset()
    rid=f.freeze(aid)
    candidates=f.owner.get(f"/assets/{aid}")["assignees"]
    assert {lid,lead}<=ids(candidates["review"])
    assert not {pid,wid,applicant,admin.user["id"]}&ids(candidates["review"])
    assert f.translator.user["id"] in ids(candidates["translate"])
    assert f.translator.user["id"] not in ids(candidates["proofread"])
    f.owner.post(f"/revisions/{rid}/submit",{"reviewerId":wid},expected=400)
    ap=f.submit_source(rid)
    assigned=f.owner.get(f"/approvals/{ap}")["replacements"]
    assert lid in ids(assigned) and not {lead,wid,pid,applicant}&ids(assigned)
    assert "replacements" not in f.lead.get(f"/approvals/{ap}")
    assert f.approve(ap)["status"]=="APPROVED"
    print("BT-01/32 scoped source, translator and replacement choices checked including a custom role")
    policy_id,_=policy(f)
    def rules(*members, responsible=lead):
        return f.rules(rid,memberIds=list(members),departmentIds=[],policyId=policy_id,responsibleId=responsible)
    outside=f.by_no["E001"]
    f.owner.post("/batches",rules(mid,outside,responsible=lid),expected=400)
    mixed=f.preview(rules(mid,outside))
    assert {lead,pid}<=ids(mixed["approvers"])
    assert not {lid,wid,admin.user["id"]}&ids(mixed["approvers"])
    f.owner.post(f"/batches/{mixed['id']}/submit",{"previewId":mixed["previewId"],"reviewerId":lid},expected=403)
    draft=f.preview(rules(mid,responsible=lid))
    assert {lid,pid,lead}<=ids(draft["approvers"])
    submit={"previewId":draft["previewId"],"reviewerId":lid}
    approval=f.owner.post(f"/batches/{draft['id']}/submit",submit)["id"]
    route=f"/approvals/{approval}"
    assert local.get("/approvals?tab=pending")["total"]==1
    assert local.get(route)["snapshot"]["rows"][0]["memberId"]==mid
    assert local.get(f"/batches/{draft['id']}")["stats"]["candidates"]==1
    update_member(admin,mid,departmentId=ops)
    assert not local.get("/approvals?tab=pending")["total"]
    local.get(route,expected=403)
    local.post(route+"/decision",{"action":"APPROVE"},expected=403)
    assert local.get("/batches?q="+f.run_id)["total"]==0
    options=ids(f.owner.get(route)["replacements"])
    assert {lead,pid}<=options and not {wid,lid}&options
    f.owner.post(route+"/decision",{"action":"CANCEL"})
    print("AT-04/BT-09/Q01 limited scope, parent department, direct targets and moved employee rechecked for assignment, search, detail and approval")
    ja1=new_member(f,admin,language="ja")
    ja2=new_member(f,admin,language="ja",department=ops)
    team=[ja1.user["id"],ja2.user["id"]]
    # Need at least one initially deliverable source-language recipient.
    one=new_member(f,admin)
    batch=f.launch(rules(*team,one.user["id"]))
    assert batch["stats"]["held"]==2 and batch["stats"]["delivered"]==1
    f.approve(f.translate(f.assign(rid,"ja"),"ja"))
    bid=batch["id"]
    batch=f.batch(bid)
    candidates={p["id"]:p["rowIds"] for p in batch["supplementApprovers"]}
    targets={line["memberId"]:line["id"] for line in batch["rows"] if line["canSupplement"]}
    assert set(targets)==set(team) and candidates[lid]==[targets[team[0]]]
    assert candidates[pid] is None and candidates[lead] is None and wid not in candidates
    payload={"reviewerId":lid,"rowIds":list(targets.values())}
    f.owner.post(f"/batches/{bid}/supplement",payload,expected=403)
    single=f.owner.post(f"/batches/{bid}/supplement",dict(payload,rowIds=candidates[lid]))
    ap=single["id"]
    assert local.get("/approvals?tab=pending")["total"]==1
    assert local.post(f"/approvals/{ap}/decision",{"action":"APPROVE"})["status"]=="APPROVED"
    result=f.batch(bid)
    assert result["stats"]["held"]==1 and result["stats"]["delivered"]==2
    print("BT-19 only eligible supplement subset can be approved by a scoped reviewer")
    print("PASS assignments",f.run_id)


if __name__=="__main__":
    run()
