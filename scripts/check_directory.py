"""A02/AT-03/04. Managed tree, stable references, rechecked impact and scoped member filters."""
from uuid import uuid4
from test_client import Client
from scenario import Scenario
from test_support import inbox_for, new_member, policy


def filters():
    region=Client("region")
    service=next(x for x in region.get("/options")["departments"] if x["code"]=="SERVICE")
    direct=region.get(f"/members?departmentId={service['id']}&includeChildren=false")
    assert direct["total"] and all(x["departmentId"]==service["id"] for x in direct["items"])
    outside=next(x for x in Client("admin").get("/dict/departments") if x["code"]=="DOC")
    assert region.get(f"/members?departmentId={outside['id']}&includeChildren=false")["total"]==0
    print("AT-04 direct-only and out-of-scope department filters verified")


def tree():
    f=Scenario()
    admin=Client("admin")
    service=f.option("departments","SERVICE")
    root=f.option("departments","HQ")
    endpoint="/dict/departments"
    def node(parent):
        key=uuid4().hex[:9]
        data={"code":"T"+key,"name":"目录验证"+key,"parentId":parent,"active":True}
        return admin.post(endpoint,data)["id"],data
    before=admin.get(endpoint+"/overview")
    assert before["canCreate"] and before["global"] and before["version"]>0
    assert any(i["id"]==service and i["people"]>=11 for i in before["items"])
    left,source=node(root)
    right,target=node(root)
    sub,original=node(left)
    kid,leaf=node(sub)
    team=new_member(f,admin,department=right,roles=("ORG","SUPERVISOR"),scope=right)
    person=new_member(f,admin,department=kid)
    uid=person.user["id"]
    rid=f.reviewed(f.new_asset(),devices=("C200-B",),languages=())
    batch=f.launch(f.rules(rid,policyId=policy(f)[0],departmentIds=[left]))
    assert batch["stats"]["delivered"]==1
    inbox="/inbox/"+str(inbox_for(person,batch["id"])["id"])
    assert person.get(inbox)["access"]=="ACTIVE"
    limited=team.get(endpoint+"/overview")
    assert {d["id"] for d in limited["items"]}=={right} and not limited["global"]
    team.get(f"/members/{uid}",expected=403)
    path=f"{endpoint}/{sub}"
    move=dict(original,parentId=right,reason="跨部门合并",leaderId=uid)
    team.post(path+"/impact",move,expected=403)
    person.get(endpoint+"/overview",expected=403)
    admin.post(path+"/impact",dict(move,parentId=kid),expected=400)
    admin.post(path+"/impact",dict(move,code="MUTATED"),expected=400)
    admin.post(path+"/impact",dict(move,reason=""),expected=400)
    admin.post(path,move,expected=409)
    preview=admin.post(path+"/impact",move)
    assert source["name"] in preview["fromPath"] and target["name"] in preview["toPath"]
    assert preview["members"]==1 and preview["grantsGained"]>=1 and preview["grantsLost"]==0
    assert preview["affectedBatches"]==preview["affectedDeliveries"]==1
    assert preview["impactHash"] and preview["leader"]==person.user["name"]
    second=new_member(f,admin,department=sub)
    stale=admin.post(path,dict(move,impactHash=preview["impactHash"]),expected=409)
    assert stale["code"]=="STALE_SNAPSHOT"
    assert next(x for x in admin.get(endpoint) if x["id"]==sub)["parentId"]==left
    current=admin.post(path+"/impact",move)
    assert current["members"]==2
    key=str(uuid4())
    command=dict(move,impactHash=current["impactHash"])
    assert admin.post(path,command,key=key)["id"]==admin.post(path,command,key=key)["id"]==sub
    assert person.get(inbox)["access"]=="REVOKED"
    person.get(inbox+"/content",expected=409)
    visible=team.get(endpoint+"/overview")
    assert {x["id"] for x in visible["items"]}=={right,sub,kid}
    assert next(x for x in visible["items"] if x["id"]==sub)["leaderId"]==uid
    assert team.get(f"/members/{uid}")["id"]==uid
    assert team.get(f"/members?departmentId={sub}&includeChildren=false")["total"]==1
    assert team.get(f"/members?departmentId={sub}&includeChildren=true")["total"]==2
    team.post(path+"/impact",dict(original,reason="范围外"),expected=403)
    back=dict(original,reason="恢复组织关系",leaderId=0)
    check=admin.post(path+"/impact",back)
    assert check["grantsLost"]>=1 and check["grantsGained"]==0
    admin.post(path,dict(back,impactHash=check["impactHash"]))
    assert person.get(inbox)["access"]=="REVOKED"
    assert f.batch(batch["id"])["stats"]["original"]==1
    assert all(i["batchId"]!=batch["id"] for i in second.get("/inbox")["items"])
    team.get(f"/members/{uid}",expected=403)
    assert team.get(f"/members?departmentId={kid}&includeChildren=false")["total"]==0
    admin.post(path,dict(original,active=False,reason="仍有下级"),expected=400)
    print("AT-03/04 hierarchy, leader, role deltas, preview invalidation and current access verified")


def references():
    f=Scenario()
    admin=Client("admin")
    region=Client("region")
    device=f.option("devices","C200-B")
    def row(obj,item):return next(x for x in obj["items"] if x["id"]==item)
    info=admin.get("/dict/devices/overview")
    assert row(info,device)["people"]>0 and row(info,device)["revisions"]>0
    info=region.get("/dict/devices/overview")
    assert not info["canCreate"] and row(info,device)["revisions"] is None
    path=f"/dict/devices/{device}"
    data={"name":"C200 B 型","code":"C200-B","active":False,"reason":"检查停用"}
    region.post(path+"/impact",data,expected=403)
    region.post(path,data,expected=403)
    preview=admin.post(path+"/impact",data)
    assert preview["blockers"] and preview["members"]>0
    admin.post(path,dict(data,impactHash=preview["impactHash"]),expected=400)
    old=f.run_id
    family={"name":"测试系列"+old,"code":"SER"+old,"active":True}
    fid=admin.post("/dict/products",family)["id"]
    item={"name":"系列机型"+old,"code":"VAR"+old,"parentId":fid,"active":True}
    model=admin.post("/dict/devices",item)["id"]
    assert row(admin.get("/dict/devices/overview"),model)["parentId"]==fid
    parent=f"/dict/products/{fid}"
    off=dict(family,active=False,reason="系列退出")
    assert admin.post(parent+"/impact",off)["blockers"]
    admin.post(parent,off,expected=400)
    device_path=f"/dict/devices/{model}"
    admin.post(device_path+"/impact",dict(item,code="CHANGE"),expected=400)
    admin.post(device_path+"/impact",dict(item,parentId=f.option("departments","HQ")),expected=400)
    off_item=dict(item,active=False,reason="机型退出")
    p=admin.post(device_path+"/impact",off_item)
    assert not p["blockers"]
    admin.post(device_path,dict(off_item,impactHash=p["impactHash"]))
    p=admin.post(parent+"/impact",off)
    assert not p["blockers"]
    admin.post(parent,dict(off,impactHash=p["impactHash"]))
    admin.post("/dict/devices",dict(item,code="N"+old,name="新机型"+old),expected=400)
    print("A02 product family and device references, stable codes and retirement blockers verified")


if __name__=="__main__":
    filters()
    tree()
    references()
    print("PASS directory")
