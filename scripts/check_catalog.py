"""A05/A06, AT-09/12/13 and Q01/03. Test data only on the loopback test API."""
from io import BytesIO
from uuid import uuid4
from PIL import Image
from test_client import Client
from check_a import asset, option, revision, stamp


def main():
    run=uuid4().hex[:10]
    owner,editor,worker=Client("owner"),Client("editor"),Client("E001")
    admin,coast=Client("admin"),Client("admin","COAST")
    opts=owner.get("/options")
    media=option(opts,"categories","MEDIA")
    ids=[]
    for index,creator in enumerate((owner,owner,editor)):
        asset_id,info=asset(creator,opts,run+"-"+str(index))
        ids.append(asset_id)
    first,second,other=ids
    out=BytesIO()
    Image.new("RGB",(1920,1080),"#5277bc").save(out,"JPEG")
    file=owner.post("/files",files={"file":("示意图-"+run+".jpg",out.getvalue(),"image/jpeg")})["id"]
    rid,_=revision(owner,opts,first,file)
    owner.post(f"/revisions/{rid}/freeze",{"version":1})
    base=owner.get("/assets/"+str(first))
    path="/revisions/"+str(rid)+"/thumbnail"
    response=owner.get(path,raw=True)
    assert response.headers["Content-Type"]=="image/png" and "no-store" in response.headers["Cache-Control"]
    assert Image.open(BytesIO(response.content)).size==(480,270)
    for person in [admin,editor,worker]:person.get(path,expected=403)
    coast.get(path,expected=404)
    share=owner.post(f"/assets/{first}/shares",{"memberId":editor.user["id"],"comment":False,"edit":True,"download":False})
    assert editor.get(path,raw=True).content==response.content
    search={"q":run,"thumbnails":"true","revisionStatus":"FROZEN","ownerId":owner.user["id"],
            "departmentId":base["departmentId"],"language":"zh","updatedFrom":base["updatedAt"]}
    listed=editor.get("/assets",params=search)
    assert listed["total"]==1 and listed["items"][0]["thumbnailRevisionId"]==rid
    assert not editor.get("/assets",params=dict(search,updatedFrom=stamp(-1),updatedTo=base["updatedAt"]))["total"]
    owner.get("/assets",params={"updatedFrom":stamp(2),"updatedTo":stamp(1)},expected=400)
    owner.get("/assets?revisionStatus=INVALID",expected=400)
    assert "thumbnailRevisionId" not in owner.get("/assets?q="+run)["items"][0]
    owner.post("/shares/"+str(share["id"])+"/revoke",{"reason":"撤销测试共享"})
    editor.get(path,expected=403)
    assert not editor.get("/assets",params=search)["total"]
    print("Q01/03 no-store thumbnail, exact [from,to), owner/department/language filters and revocation OK")
    request={"items":[{"id":i,"version":1} for i in ids],"categoryId":media,"addTags":["售后","售后"],
             "mergeTags":["regression","旧标签"],"mergeInto":"交付"}
    preview="/assets/organize-preview"
    commit="/assets/organize"
    for url in (preview,commit):
        worker.post(url,request,expected=403)
        owner.post(url,dict(request,items=[]),expected=400)
        owner.post(url,dict(request,items=[request["items"][0]]*2),expected=400)
        owner.post(url,dict(request,categoryId=option(opts,"jobs","ENGINEER")),expected=400)
        owner.post(url,dict(request,ownerId=editor.user["id"]),expected=400)
    pre=owner.post(preview,request)
    assert pre["changed"]==2 and pre["skipped"]==1 and "title" not in pre["items"][2]
    assert pre["items"][0]["tags"]==["交付",run+"-0","售后"]
    assert owner.get(f"/assets/{first}")["version"]==1
    new=owner.get(f"/assets/{second}")
    fields={k:new[k] for k in ("code","title","categoryId","departmentId","type","level","tags","version")}
    owner.post(f"/assets/{second}",dict(fields,title="整理前更新 "+run))
    key=str(uuid4())
    result=owner.post(commit,request,key=key)
    assert result["changed"]==1 and [r["result"] for r in result["items"]]==["UPDATE","SKIP","SKIP"]
    assert owner.post(commit,request,key=key)==result
    assert owner.post(commit,dict(request,addTags=["新内容"]),expected=409,key=key)["code"]=="IDEMPOTENCY_CONFLICT"
    fresh=owner.get(f"/assets/{first}")
    assert fresh["categoryId"]==media and fresh["tags"]==pre["items"][0]["tags"]
    assert fresh["revisions"]==base["revisions"] and fresh["version"]==2
    assert len([e for e in fresh["events"] if e["action"]=="批量整理资产"])==1
    assert owner.get(f"/assets/{second}")["tags"]==fields["tags"]
    assert editor.get(f"/assets/{other}")["version"]==1
    assert owner.post(preview,dict(request,items=[{"id":first,"version":2}]))["items"][0]["result"]=="SAME"
    print("AT-09/12/13 selective catalogue edits, skipped owner, stale record, immutable snapshot, idempotency and audit OK")
    print("PASS catalog",run)


if __name__=="__main__":main()
