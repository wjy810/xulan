"""Real HTTP regression on the dedicated test database. Uses only synthetic records."""
import io
import uuid
import secrets
import datetime as dt
from concurrent.futures import ThreadPoolExecutor
from PIL import Image
import requests
from test_client import Client, BASE


def stamp(hours=-1):
    return (dt.datetime.now(dt.timezone.utc)+dt.timedelta(hours=hours)).isoformat(timespec="milliseconds").replace("+00:00","Z")


def png(color="#295dc0"):
    out = io.BytesIO()
    Image.new("RGB",(180,120),color).save(out,"PNG")
    return out.getvalue()


def option(options,kind,code):
    return next(v['id'] for v in options[kind] if v['code']==code)


def upload(client, color="#295dc0", name="检查示意图.png"):
    return client.post("/files",files={"file":(name,png(color),"image/png")})["id"]


def asset(client, options, prefix, code=None):
    info={"code":code or "T-"+prefix,"title":"回归检查 "+prefix,"type":"MANUAL","level":"RESTRICTED",
          "categoryId": option(options,"categories","MANUAL"),"tags":["regression",prefix]}
    return client.post("/assets",info)["id"],info


def revision(client,options,asset_id,file_id,devices=("C200-B",),parent=None):
    payload={"language":"zh","deviceIds":[option(options,"devices",d) for d in devices],
             "general":False,"changeNote":"复核操作说明","startsAt":stamp(),"sourceId":file_id,"readingId":file_id,
             "parentId":parent}
    return client.post(f"/assets/{asset_id}/revisions",payload)["id"],payload


def run():
    run_id=uuid.uuid4().hex[:8]
    admin=Client("admin")
    owner=Client("owner")
    editor=Client("editor")
    worker=Client("E001")
    coast=Client("admin","COAST")
    regional=Client("region")
    opts=owner.get("/options")
    assert not worker.get("/options")["people"]
    assert coast.get("/members")["total"]==1
    assert all(row["departmentId"]==option(opts,"departments","SERVICE")
               for row in regional.get("/members?size=100")["items"])
    assert admin.get("/members?q=E001")["items"][0]["id"]==worker.user["id"]
    worker.get("/members",expected=403)
    print("AT-04 / Q01 scope verified")

    employee_no="0"+run_id
    payload={"employeeNo":employee_no,"name":"试点验证员","departmentId":option(opts,"departments","DOC"),
             "jobId":option(opts,"jobs","EDITOR"),"language":"zh","deviceIds":[],"regionId":option(opts,"regions","CN")}
    key=str(uuid.uuid4())
    member=admin.post("/members",payload,key=key)
    assert "token" not in admin.post("/members",payload,key=key)
    password=secrets.token_hex(12)+"Az1"
    body={"tenantCode":"HAILAN","employeeNo":employee_no,"token":member["token"],"password":password}
    assert requests.post(BASE+"/activate",json=body,timeout=8).status_code==200
    assert requests.post(BASE+"/activate",json=body,timeout=8).status_code==400
    user=Client(employee_no,password=password)
    admin.post(f"/members/{member['id']}/status",{"action":"DISABLE","reason":"试点停用"})
    user.get("/me",expected=401)
    admin.post(f"/members/{member['id']}/status",{"action":"ENABLE","reason":"试点恢复"})
    admin.post(f"/members/{member['id']}/status",{"action":"REISSUE","reason":"重发"})
    assert requests.post(BASE+"/activate",json=body,timeout=8).status_code==400
    r=admin.s.post(BASE+f"/members/{admin.user['id']}/status",json={"action":"DISABLE","reason":"保护验证"},
                   headers={"X-CSRF-Token":admin.csrf,"X-Request-Id":str(uuid.uuid4())},timeout=8)
    assert r.status_code in (400,409,403) and admin.get("/me")["id"]==admin.user["id"]
    print("AT-01/02/18/19 activation, revocation, last admin verified")

    header=admin.get("/imports/template",raw=True).content.decode("utf-8-sig").splitlines()[0]+"\r\n"
    no="000"+run_id
    data=f'{no},测试人员,DOC,EDITOR,CN,zh,lead,"C200-A,C200-B"\r\n'
    def preview(rows):
        return admin.post("/imports",{"mode":"CREATE"},files={"file":("test.csv",(header+rows).encode(),"text/csv")})
    invalid=preview(data+data)
    assert not invalid["valid"] and admin.get("/members?q="+no)["total"]==0
    pre=preview(data)
    assert pre["valid"],pre["rows"]
    admin.post(f"/imports/{pre['id']}/commit")
    assert admin.get("/members?q="+no)["items"][0]["employeeNo"]==no
    assert preview(data)["rows"][0]["result"]=="SAME"
    print("AT-05/06 CSV import verified")

    owner.post("/files",files={"file":("invalid.png",b"broken","image/png")},expected=400)
    before=owner.get("/storage")["reserved"]
    file=upload(owner)
    same=upload(owner)
    assert file!=same
    owner.post(f"/files/{same}/discard")
    assert before==owner.get("/storage")["reserved"]==0
    aid,info=asset(owner,opts,run_id)
    owner.post("/assets",info,expected=409)
    owner.post(f"/assets/{aid}",dict(info,version=1,title="资料 "+run_id))
    owner.post(f"/assets/{aid}",dict(info,version=1),expected=409)
    rid,rev=revision(owner,opts,aid,file)
    assert owner.get("/assets?q="+run_id)["total"]==1
    assert admin.get("/assets?q="+run_id)["total"]==0
    assert coast.get("/assets?q="+run_id)["total"]==0
    path=f"/files/{file}/content?revisionId={rid}"
    worker.get(path,expected=403)
    admin.get(path,expected=403)
    assert owner.get(path,raw=True).content==png()
    share=owner.post(f"/assets/{aid}/shares",{"memberId":editor.user["id"],"comment":True,"edit":False,"download":False})
    assert editor.get(path,raw=True).content==png()
    editor.get(path+"&download=true",expected=403)
    editor.get(path+"&purpose=SOURCE",expected=403)
    folders=[]
    for ix in range(2):
        folder=editor.post("/folders",{"name":f"目录 {run_id} {ix}"})["id"]
        folders.append(folder)
        editor.post(f"/folders/{folder}/items",{"assetId":aid})
        assert editor.get(f"/assets?folderId={folder}")["total"]==1
    editor.post(f"/folders/{folders[0]}/items",{"assetId":aid,"remove":True})
    assert editor.get(f"/assets?folderId={folders[0]}")["total"]==0
    assert editor.get(f"/assets?folderId={folders[1]}")["items"][0]["id"]==aid
    assert editor.get(path,raw=True).content==png()
    comment=owner.post(f"/assets/{aid}/comments",{"revisionId":rid,"body":"补充型号","required":True})
    owner.post(f"/revisions/{rid}/freeze",{"version":1},expected=400)
    owner.post(f"/comments/{comment['id']}/resolve",{"resolved":True})
    key=str(uuid.uuid4())
    def freeze(_):
        return owner.post(f"/revisions/{rid}/freeze",{"version":1},key=key)
    with ThreadPoolExecutor(max_workers=3) as pool:
        assert all(x["number"]==1 for x in pool.map(freeze,range(3)))
    owner.post(f"/revisions/{rid}",dict(rev,version=2),expected=400)
    assert editor.get(f"/assets/{aid}")["revisions"][0]["status"]=="FROZEN"
    owner.post(f"/shares/{share['id']}/revoke",{"reason":"完成"})
    editor.get(path,expected=403)
    for folder in folders:
        listing=editor.get(f"/assets?folderId={folder}")
        assert listing["total"]==0 and listing["items"]==[]
    owner.post(f"/assets/{aid}/archive",{"reason":"项目结束"})
    assert owner.get("/assets?q="+run_id)["total"]==0
    owner.post(f"/assets/{aid}/restore",{"reason":"继续修订"})
    detail=owner.get(f"/assets/{aid}")
    assert detail["revisions"][0]["status"]=="DRAFT" and len(detail["events"])>3
    assert not any(row["objectId"]==aid and row["objectType"]=="ASSET" for row in coast.get("/audit")["items"])
    print("AT-09..17/21 upload, collaboration, version, archives, tenant and folders verified")
    print("PASS stage A HTTP",run_id)


if __name__=="__main__":
    run()
