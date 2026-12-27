"""Real xulan_test boundary checks, including multi-tenant and multi-session authorization changes."""
from concurrent.futures import ThreadPoolExecutor
from io import BytesIO
import csv
import json
from io import StringIO
import secrets
from uuid import uuid4
import openpyxl
import requests
from check_a import asset, revision, upload, png
from scenario import Scenario
from test_client import BASE, Client
from test_support import database, inbox_for, new_member, policy, update_member
from make_templates import EXAMPLES, HEADER, TEMPLATES


def packaged_examples(f,admin):
    before=admin.get("/members")["total"]
    for ext in ("xlsx","csv"):
        url="/imports/template?format="+ext
        f.person(1).get(url,expected=403)
        response=admin.get(url,raw=True)
        assert response.content==(TEMPLATES/("members."+ext)).read_bytes()
        assert ext in response.headers["Content-Disposition"]
        if ext=="xlsx":
            wb=openpyxl.load_workbook(BytesIO(response.content))
            assert wb.active["A2"].number_format=="@" and len(wb.sheetnames)==2
            assert all(c.data_type not in ("f","e") for sheet in wb for row in sheet for c in row)
            rows=[v for v in wb.active.values if any(v)]
            wb.close()
        else:
            rows=list(map(tuple,csv.reader(StringIO(response.content.decode("utf-8-sig")))))
        assert rows==[HEADER,*EXAMPLES]
        data={"file":("示例."+ext,response.content,response.headers["Content-Type"])}
        check=admin.post("/imports",{"mode":"CREATE"},files=data)
        assert check["valid"] and [r["employeeNo"] for r in check["rows"]]==[x[0] for x in EXAMPLES]
    admin.get("/imports/template?format=txt",expected=400)
    assert before==admin.get("/members")["total"]
    print("AT-05/06/Q08 both packaged examples contain 3 multilingual text IDs, preflight only")


def xlsx_import(f,admin):
    header=admin.get("/imports/template",raw=True).content.decode("utf-8-sig").splitlines()[0].split(",")
    prefix="000"+f.run_id
    first,second,third=[prefix+str(i) for i in (1,2,3)]
    def row(no,manager,job="EDITOR"):
        return [no,"試験 員工 "+no[-1],"DOC",job,"JP","ja",manager,"C200-A,C200-B"]
    def preview(rows):
        wb=openpyxl.Workbook()
        sheet=wb.active
        sheet.append(header)
        for cells in rows:sheet.append(cells)
        wb.create_sheet("不导入").append(["ignore"])
        blob=BytesIO()
        wb.save(blob)
        return admin.post("/imports",{"mode":"CREATE"},files={"file":("人员.xlsx",blob.getvalue(),
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")})
    invalid=preview([row(first,second),row(second,first),row(third,"lead","JOB-UNKNOWN"),row(third,"lead")])
    assert not invalid["valid"] and len(invalid["rows"])==4
    report=" ".join(item["message"] for item in invalid["rows"])
    assert all(s in report for s in ("重复工号","岗位","循环")),report
    admin.post(f"/imports/{invalid['id']}/commit",expected=400)
    assert not admin.get("/members?q="+prefix)["total"]
    good=[row(first,second),row(second,"lead"),row(third,"lead")]
    valid=preview(good)
    assert valid["valid"],valid["rows"]
    key=uuid4().hex
    commit=lambda:admin.post(f"/imports/{valid['id']}/commit",key=key)
    result=commit()
    assert result["created"]==3 and result==commit()
    listed=admin.get("/members?q="+prefix)["items"]
    assert {item["employeeNo"] for item in listed}=={first,second,third}
    rows={item["employeeNo"]:admin.get(f"/members/{item['id']}") for item in listed}
    assert rows[first]["managerId"]==rows[second]["id"] and len(rows[first]["deviceIds"])==2
    again=preview(good)
    assert again["valid"] and all(x["result"]=="SAME" for x in again["rows"])
    assert admin.post(f"/imports/{again['id']}/commit")["same"]==3
    print("AT-05/06 XLSX bad rows, cycle, unknown job, duplicate, no partial commit, corrected references and unchanged reimport")


def mapped_import(f,admin):
    emp=new_member(f,admin,devices=("C200-A","C200-B"))
    get=lambda:admin.get("/members/"+str(emp.user["id"]))
    old=get()
    key=emp.no
    def file(row):
        return {"file":("地区表.csv",("人员编号,新姓名,母语,设备清单,上级,非法列\r\n"+row+"\r\n").encode(),"text/csv")}
    source=file(f'{key},新姓名,ja,"C200-B,M500-S",lead,ADMIN')
    header=admin.post("/imports/columns",files=source)
    assert len(header["headers"])==6 and header["mapping"]=={} and len(header["sourceHash"])==64
    fields={"employeeNo":0,"name":1,"language":2,"deviceCodes":3,"managerNo":4}
    data={"mode":"UPDATE","sourceHash":header["sourceHash"],"mapping":json.dumps(fields),"updateFields":"language,deviceCodes"}
    def preview(data=data,source=source,status=200):return admin.post("/imports",data,expected=status,files=source)
    f.person(1).post("/imports/columns",files=source,expected=403)
    preview(dict(data,updateFields=""),status=400)
    preview(dict(data,updateFields="roles"),status=400)
    preview(dict(data,mapping=json.dumps(dict(fields,status=5))),status=400)
    preview(dict(data,mapping=json.dumps(dict(fields,name=0))),status=400)
    preview(source=file(f'{key},新姓名,en,C200-A,lead,ADMIN'),status=409)
    assert not Client("region").post("/imports",data,files=source)["valid"]
    pre=preview()
    assert pre["valid"] and pre["rows"][0]["result"]=="UPDATE"
    delta=" ".join(pre["rows"][0]["changes"])
    assert all(x in delta for x in ("工作语言","新增机型 M500-S","保留机型 C200-B","移除机型 C200-A")) and "新姓名" not in delta
    assert get()["version"]==old["version"]
    update_member(admin,old["id"],name="预检后改名")
    assert admin.post(f"/imports/{pre['id']}/commit",expected=409)["code"]=="STALE_SNAPSHOT"
    assert get()["language"]==old["language"]
    fresh=preview()
    assert admin.post(f"/imports/{fresh['id']}/commit")["updated"]==1
    actual=get()
    assert actual["name"]=="预检后改名" and actual["language"]=="ja" and actual["roles"]==old["roles"]
    assert sorted(actual["deviceIds"])==sorted(f.option("devices",d) for d in ("C200-B","M500-S"))
    assert actual["departmentId"]==old["departmentId"] and actual["managerId"]==old["managerId"]
    def custom(row,columns):
        src=file(row)
        h=admin.post("/imports/columns",files=src)
        return preview(dict(data,sourceHash=h["sourceHash"],updateFields=columns),src)
    assert custom(f"{key},忽略,zz,,unknown,ADMIN","deviceCodes")["rows"][0]["result"]=="SAME"
    bad=custom(f"{key},中文,zz,NOT-A-DEVICE,lead,ADMIN","language,deviceCodes")
    assert not bad["valid"]
    err=f"/imports/{bad['id']}/errors"
    raw=admin.get(err,raw=True)
    records=list(csv.reader(StringIO(raw.content.decode("utf-8-sig"))))
    assert len(records)==2 and records[1][1]==key and all(x in records[1][2] for x in ("语言","设备"))
    Client("region").get(err,expected=404)
    f.owner.get(err,expected=403)
    assert not custom("=100,未登记,zh,C200-B,lead,ADMIN","name")["valid"]
    unknown=custom("=100,未登记,zh,C200-B,lead,ADMIN","name")
    assert "'=100" in admin.get(f"/imports/{unknown['id']}/errors",raw=True).content.decode("utf-8-sig")
    assert not admin.get("/members?q=%3D100")["total"]
    second=new_member(f,admin)
    links=custom(f"{key},,,,{second.no},","managerNo")
    assert links["valid"]
    update_member(admin,second.user["id"],managerId=emp.user["id"])
    assert admin.post(f"/imports/{links['id']}/commit",expected=409)["code"]=="STALE_SNAPSHOT"
    assert get()["managerId"]==old["managerId"]
    print("A03 mapped updates only touched selected fields, empty device cell kept bindings, source and manager conflicts rolled back, error CSV owner-scoped")


def two_admins(code):
    # Independent tenant with two synthetic administrators and an empty asset catalog.
    with database() as c:
        c.connection.begin()
        try:
            c.execute("INSERT INTO tenant(code,name,languages) VALUES(%s,'管理员保护样本','[\"zh\"]')",(code,))
            t=c.lastrowid
            c.execute("""INSERT INTO app_role(tenant_id,code,name,permissions,builtin)
                  SELECT %s,code,name,permissions,builtin FROM app_role WHERE tenant_id=(SELECT id FROM tenant WHERE code='HAILAN')
                  AND code IN ('OWNER','ADMIN','EMPLOYEE')""",(t,))
            def item(kind,name):
                c.execute("INSERT INTO dictionary(tenant_id,kind,code,name) VALUES(%s,%s,%s,%s)",(t,kind,name,name))
                return c.lastrowid
            dept=item("departments","DOC")
            job=item("jobs","EDITOR")
            item("categories","MANUAL")
            item("devices","C200-B")
            item("languages","zh")
            for employee in ("A01","A02"):
                c.execute("""INSERT INTO member(tenant_id,employee_no,name,department_id,job_id,language,status,employed,password_hash)
                      SELECT %s,%s,%s,%s,%s,'zh','ACTIVE',1,m.password_hash FROM member m JOIN tenant x ON x.id=m.tenant_id
                      WHERE x.code='HAILAN' AND m.employee_no='owner'""",(t,employee,"管理员"+employee,dept,job))
            c.execute("""INSERT INTO role_grant(tenant_id,member_id,role_id)
                    SELECT m.tenant_id,m.id,r.id FROM member m JOIN app_role r ON r.tenant_id=m.tenant_id WHERE m.tenant_id=%s""",(t,))
            c.connection.commit()
        except Exception:
            c.connection.rollback()
            raise
    return Client("A01",code),Client("A02",code)


def isolation(f,admin):
    code="S"+f.run_id.upper()
    one,two=two_admins(code)
    target=one.get("/options")
    shown="BOTH-"+f.run_id
    mine,_=asset(f.owner,f.opts,"本企业-"+f.run_id,shown)
    other,_=asset(one,target,"其他企业-"+f.run_id,shown)
    assert other!=mine
    for person,own,hidden,auditor in ((f.owner,mine,other,admin),(one,other,mine,one)):
        page=person.get("/assets?q="+shown)
        assert page["total"]==1 and page["items"][0]["id"]==own
        person.get(f"/assets/{hidden}",expected=404)
        events=auditor.get("/audit?objectType=ASSET&q="+shown)
        assert events["total"]==1 and events["items"][0]["objectId"]==own
    file=upload(one)
    rv,_=revision(one,target,other,file)
    url=f"/files/{file}/content?revisionId={rv}"
    assert one.get(url,raw=True).content==png()
    f.owner.get(url,expected=404)
    f.owner.get(url+"&download=true",expected=404)
    print("AT-17 Q01 identical code in two tenants: restricted search, count, audit, detail, preview and download")
    def disable(which):
        actor,other=which
        res=actor.s.post(BASE+f"/members/{other.user['id']}/status",json={"action":"DISABLE","reason":"并发验证"},
                     headers={"X-CSRF-Token":actor.csrf,"X-Request-Id":uuid4().hex},timeout=15)
        return res.status_code
    with ThreadPoolExecutor(max_workers=2) as pool:
        statuses=sorted(pool.map(disable,((one,two),(two,one))))
    assert statuses[0]==200 and statuses[1] in (401,409),statuses
    with database() as c:
        c.execute("""SELECT employee_no FROM member m JOIN tenant t ON t.id=m.tenant_id
                     WHERE t.code=%s AND m.status='ACTIVE' AND m.employed=1""",(code,))
        possible=c.fetchall()
        assert len(possible)==1
    remaining=one if possible[0]["employee_no"]=="A01" else two
    assert remaining.get("/me")["id"]==remaining.user["id"]
    response=remaining.post(f"/members/{remaining.user['id']}/status",{"action":"DISABLE","reason":"保护最后管理员"},expected=409)
    assert response["code"]=="LAST_ADMIN"
    print("AT-18 concurrent mutual disable: exactly one active administrator, last one protected")


def access_changes(f,admin):
    docs=f.option("departments","DOC")
    owner=new_member(f,admin,roles=("OWNER",),scope=docs)
    opts=owner.get("/options")
    aid,_=asset(owner,opts,"移交-"+f.run_id)
    file=upload(owner)
    rid,_=revision(owner,opts,aid,file)
    owner.post(f"/assets/{aid}/shares",{"memberId":f.by_no["E001"],"edit":True},expected=403)
    assert all(not p["canShareWith"] for p in opts["people"] if p["id"] in (f.lead.user["id"],owner.user["id"]))
    assert any(p["canShareWith"] and p["id"]==f.owner.user["id"] for p in opts["people"])
    key=uuid4().hex
    payload={"version":1}
    endpoint=f"/revisions/{rid}/freeze"
    frozen=owner.post(endpoint,payload,key=key)
    assert owner.get("/requests/"+key)["result"]==frozen
    admin.get("/requests/"+key,expected=404)
    assert owner.post(endpoint,{"version":2},key=key,expected=409)["code"]=="IDEMPOTENCY_CONFLICT"
    ap=owner.post(f"/revisions/{rid}/submit",{"reviewerId":f.lead.user["id"]})["id"]
    assert owner.get(f"/approvals/{ap}")["snapshot"]["reading"]["id"]==file
    assert owner.get("/approvals?tab=mine")["total"]==1
    owner.post(f"/assets/{aid}/transfer",{"ownerId":f.owner.user["id"],"reason":"权限复核移交"})
    owner.get(f"/approvals/{ap}",expected=403)
    assert owner.get("/approvals?tab=mine")["total"]==0
    owner.get(f"/files/{file}/content?revisionId={rid}",expected=403)
    owner.post(f"/approvals/{ap}/decision",{"action":"REASSIGN","reason":"移交后改派","reviewerId":f.owner.user["id"]},expected=403)
    owner.post(f"/approvals/{ap}/decision",{"action":"CANCEL"},expected=403)
    assert f.approve(ap)["status"]=="STALE"
    assert f.owner.get(f"/assets/{aid}")["revisions"][0]["status"]=="RETURNED"
    print("A07 / Q01-03 scoped share, idempotency conflict, role and transfer checks block prior work access and decisions")


def offboard(f,admin):
    reader=new_member(f,admin)
    mid=reader.user["id"]
    asset_id=f.new_asset()
    rid=f.reviewed(asset_id,devices=("C200-B",),languages=())
    pid,_=policy(f)
    b=f.launch(f.rules(rid,policyId=pid,memberIds=[mid],departmentIds=[]))
    receipt=inbox_for(reader,b["id"])
    link=f"/inbox/{receipt['id']}"
    assert reader.get(link+"/content",raw=True).content
    for what in ("DISABLE","ENABLE"):
        admin.post(f"/members/{mid}/status",{"action":what,"reason":"隔离验证"})
        reader.get(link+"/content",expected=401)
    key=uuid4().hex
    first=admin.post(f"/members/{mid}/status",{"action":"REISSUE","reason":"首次重发"},key=key)
    second=admin.post(f"/members/{mid}/status",{"action":"REISSUE","reason":"旧凭据失效"})
    assert "token" not in admin.get("/requests/"+key)["result"]
    password=secrets.token_hex(14)+"Ab1"
    def activate(input):
        return requests.post(BASE+"/activate",json={"tenantCode":"HAILAN","employeeNo":reader.no,"token":input["token"],"password":password},timeout=12).status_code
    assert activate(first)==400 and activate(second)==200 and activate(second)==400
    renewed=Client(reader.no,password=password)
    assert renewed.get(link)["access"]=="REVOKED"
    renewed.get(link+"/content",expected=409)
    renewed.post(link+"/sign",expected=409)
    print("AT-02/19 two activation issues invalidate the old credential; staff recovery does not restore withdrawn access")


def run():
    f=Scenario()
    admin=Client("admin")
    for fn in (packaged_examples,xlsx_import,mapped_import,isolation,access_changes,offboard):fn(f,admin)
    print("PASS boundaries",f.run_id)


if __name__=="__main__":run()
