"""Q09/Q10. Reusable synthetic tenant, generated only in the launcher's xulan_test."""
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import json
import math
import os
import platform
import threading
import time
import uuid
from check_a import asset, option, revision, stamp, upload
from test_client import Client
from test_support import database
import dev

TENANT="QA1000"
USERS=1000
ASSETS=10000
WORKERS=20
PAIRS=5


def one(c,sql,args=()):
    c.execute(sql,args)
    row=c.fetchone()
    assert row is not None
    return next(iter(row.values()))


def fixture():
    with database() as c:
        c.execute("SELECT id,name FROM tenant WHERE code=%s",(TENANT,))
        row=c.fetchone()
        if row:
            assert row["name"]=="千人负载样本"
            return row["id"]
        c.connection.begin()
        try:
            c.execute("INSERT INTO tenant(code,name,languages) VALUES(%s,'千人负载样本','[\"zh\",\"en\",\"ja\"]')",(TENANT,))
            t=c.lastrowid
            c.execute("""INSERT INTO app_role(tenant_id,code,name,permissions,builtin)
                         SELECT %s,code,name,permissions,1 FROM app_role WHERE tenant_id=(SELECT id FROM tenant WHERE code='HAILAN')
                         AND builtin=1""",(t,))
            def dic(kind,code,name,parent=0):
                c.execute("INSERT INTO dictionary(tenant_id,kind,code,name,parent_id) VALUES(%s,%s,%s,%s,%s)",(t,kind,code,name,parent))
                return c.lastrowid
            top=dic("departments","HQ","售后中心")
            depts=[dic("departments",n,n+"区",top) for n in ("A","B","C")]
            job=dic("jobs","ENGINEER","工程师")
            region=dic("regions","CN","中国")
            device=dic("devices","C200-B","C200 B 型")
            dic("categories","MANUAL","技术手册")
            for lang in ("zh","en","ja"):dic("languages",lang,lang)
            # Only a synthetic test password hash is reused, entirely inside the test schema.
            c.execute("SELECT password_hash INTO @test_login FROM member JOIN tenant ON tenant.id=member.tenant_id WHERE tenant.code='HAILAN' AND member.employee_no='owner'")
            rows=[(t,f"{i:05d}",f"样本工程师 {i:04d}",depts[i%3],job,region,
                   "zh" if i%10<5 else "en" if i%10<8 else "ja") for i in range(1,USERS+1)]
            c.executemany("""INSERT INTO member(tenant_id,employee_no,name,department_id,job_id,region_id,language,status,employed,password_hash)
                             VALUES(%s,%s,%s,%s,%s,%s,%s,'ACTIVE',1,@test_login)""",rows)
            lead=one(c,"SELECT id FROM member WHERE tenant_id=%s AND employee_no='01000'",(t,))
            c.execute("UPDATE member SET manager_id=%s WHERE tenant_id=%s AND id<>%s",(lead,t,lead))
            c.execute("INSERT INTO service_device(tenant_id,member_id,device_id) SELECT tenant_id,id,%s FROM member WHERE tenant_id=%s",(device,t))
            c.execute("""INSERT INTO role_grant(tenant_id,member_id,role_id)
                         SELECT m.tenant_id,m.id,r.id FROM member m JOIN app_role r ON r.tenant_id=m.tenant_id
                         WHERE m.tenant_id=%s AND (r.code='EMPLOYEE' OR
                           (m.employee_no<='00020' AND r.code IN ('OWNER','DISTRIBUTOR')) OR
                           (m.employee_no='01000' AND r.code IN ('SUPERVISOR','APPROVER','PROOFREADER','REVIEWER','ADMIN')) OR
                           (m.employee_no='00999' AND r.code='TRANSLATOR'))""",(t,))
            c.execute("""INSERT INTO role_grant(tenant_id,member_id,role_id,scope_id)
                         SELECT m.tenant_id,m.id,r.id,%s FROM member m JOIN app_role r ON r.tenant_id=m.tenant_id
                         WHERE m.tenant_id=%s AND m.employee_no='00998' AND r.code='SUPERVISOR'""",(depts[0],t))
            c.execute("""INSERT INTO policy(tenant_id,family,name,version,required,allow_download,partial,hours,department_id,job_id,owner_id,created_at)
                         VALUES(%s,UUID(),'千人混合语言',1,1,0,1,48,%s,%s,%s,UTC_TIMESTAMP(3))""",(t,top,job,lead))
            c.connection.commit()
            return t
        except Exception:
            c.connection.rollback()
            raise


def prepare(t,owner):
    opts=owner.get("/options")
    lead=Client("01000",TENANT)
    found=owner.get("/assets?q=QA-MANUAL")["items"]
    if not found:aid=asset(owner,opts,"QA","QA-MANUAL")[0]
    else:aid=found[0]["id"]
    refs=owner.get(f"/assets/{aid}")["revisions"]
    if not refs:
        revision(owner,opts,aid,upload(owner,name="中文说明书.png"))
    v=owner.get(f"/assets/{aid}")["revisions"][0]
    rid=v["id"]
    if v["status"]=="DRAFT":
        owner.post(f"/revisions/{rid}/freeze",{"version":v["version"]})
        v=owner.get(f"/assets/{aid}")["revisions"][0]
    def approve(pid):lead.post(f"/approvals/{pid}/decision",{"action":"APPROVE"})
    if v["status"]!="APPROVED":
        if v["status"]=="REVIEW":
            with database() as c:pid=one(c,"SELECT id FROM approval WHERE tenant_id=%s AND revision_id=%s AND type='SOURCE' AND status='PENDING'",(t,rid))
        else:pid=owner.post(f"/revisions/{rid}/submit",{"reviewerId":lead.user["id"]})["id"]
        approve(pid)
    tr=owner.get(f"/assets/{aid}")["revisions"][0]["translations"]
    if not tr or tr[0]["status"]!="APPROVED":
        translator=Client("00999",TENANT)
        if not tr:
            tid=owner.post(f"/revisions/{rid}/translations",{"translatorId":translator.user["id"],"proofreaderId":lead.user["id"],
                            "language":"en","dueAt":stamp(24),"note":"翻译检查"})["id"]
        else:tid=tr[0]["id"]
        if not tr or tr[0]["status"]!="REVIEW":
            pid=translator.post(f"/translations/{tid}/submit",{"fileId":upload(translator,"#7f307c","Manual_en.png"),"note":"English","version":1})["id"]
        else:
            with database() as c:pid=one(c,"SELECT id FROM approval WHERE tenant_id=%s AND revision_id=%s AND type='TRANSLATION' AND status='PENDING'",(t,rid))
        approve(pid)
    with database() as c:
        total=one(c,"SELECT COUNT(*) FROM asset WHERE tenant_id=%s",(t,))
        if total==1:
            c.connection.begin()
            try:
                category=option(opts,"categories","MANUAL")
                dept=option(opts,"departments","B")
                rows=[(t,f"QA-{i:05d}",f"维护与拆装手册 {i:05d}",category,owner.user["id"],dept) for i in range(1,ASSETS)]
                c.executemany("""INSERT INTO asset(tenant_id,code,title,type,category_id,owner_id,department_id,level,tags,summary,created_at,updated_at)
                                 VALUES(%s,%s,%s,'MANUAL',%s,%s,%s,'RESTRICTED','["Q09"]','仅用于合成负载',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))""",rows)
                # These read-only volume fixtures reference one legitimate file. The actual preview uses the reviewed seed.
                c.execute("""INSERT INTO revision(tenant_id,asset_id,number,status,language,change_note,starts_at,reading_id,author_id,created_at,updated_at)
                             SELECT a.tenant_id,a.id,1,'APPROVED','zh','规模试验',UTC_TIMESTAMP(3),s.reading_id,a.owner_id,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)
                             FROM asset a JOIN revision s ON s.tenant_id=a.tenant_id AND s.id=%s
                             WHERE a.tenant_id=%s AND a.id<>%s""",(rid,t,aid))
                c.execute("""INSERT INTO revision_device(tenant_id,revision_id,device_id)
                             SELECT tenant_id,id,%s FROM revision WHERE tenant_id=%s AND id<>%s""",(option(opts,"devices","C200-B"),t,rid))
                c.connection.commit()
            except Exception:
                c.connection.rollback()
                raise
        assert one(c,"SELECT COUNT(*) FROM asset WHERE tenant_id=%s",(t,))==ASSETS
        assert one(c,"SELECT COUNT(*) FROM member WHERE tenant_id=%s",(t,))==USERS
        assert one(c,"SELECT COUNT(*) FROM revision WHERE tenant_id=%s AND status='APPROVED'",(t,))==ASSETS
        c.execute("SELECT id FROM asset WHERE tenant_id=%s ORDER BY id LIMIT 100",(t,))
        asset_ids=[r["id"] for r in c.fetchall()]
        c.execute("SELECT id FROM member WHERE tenant_id=%s ORDER BY id LIMIT 250",(t,))
        duplicate_ids=[r["id"] for r in c.fetchall()]
    rules={"title":"千人预览核对","policyId":owner.get("/policies")[0]["id"],"revisionId":rid,
           "deviceIds":[option(opts,"devices","C200-B")],"jobIds":[option(opts,"jobs","ENGINEER")],
           "departmentIds":[option(opts,"departments",k) for k in ("HQ","A","B","C")],"includeChildren":True,
           "memberIds":duplicate_ids,"required":True,"partial":True,"hours":48,"responsibleId":lead.user["id"]}
    return asset_ids,rules


def preview(t,owner,rules):
    bid=owner.post("/batches",rules)["id"]
    trace=str(uuid.uuid4())
    start=time.perf_counter()
    result=owner.post(f"/batches/{bid}/preview",key=trace)
    ms=round((time.perf_counter()-start)*1000,1)
    assert result["stats"]["candidates"]==USERS and result["stats"]["ready"]==800 and result["stats"]["held"]==200
    assert result==owner.post(f"/batches/{bid}/preview",key=trace)
    opened=time.perf_counter()
    detail=owner.get(f"/batches/{bid}")
    first_ms=round((time.perf_counter()-opened)*1000,1)
    assert owner.get(f"/batches/{bid}")["previewId"]==detail["previewId"]==result["previewId"]
    home=owner.get("/home")
    listing=owner.get("/batches?size=100")
    assert home["batches"][0]["id"]==listing["items"][0]["id"]==bid
    assert home["batches"][0]["stats"]["ready"]==800 and listing["items"][0]["stats"]["held"]==200
    rows=detail["rows"]
    assert len({r["memberId"] for r in rows})==len(rows)==USERS
    assert Counter((r["language"],r["result"]) for r in rows)=={("zh","READY"):500,("en","READY"):300,("ja","HELD"):200}
    assert sum("单独指定" in r["source"] and "部门" in r["source"] for r in rows)==250
    assert all((r["language"]=="ja")==("fileId" not in r or not r["fileId"]) for r in rows)
    key=f"/batches/{bid}/preview?previewId={result['previewId']}"
    pages=[owner.get(key+f"&page={p}&size=100") for p in range(1,11)]
    assert all(p["total"]==1000 and p["createdAt"]==detail["previewCreatedAt"] and p["stats"]["held"]==200 for p in pages)
    assert [x["id"] for page in pages for x in page["items"]]==[r["id"] for r in rows]
    assert owner.get(key+"&language=ja&size=50&page=4")["total"]==200
    owner.get(f"/batches/{bid}/preview?previewId=0",expected=409)
    supervisor=Client("00998",TENANT)
    region=supervisor.get(f"/batches/{bid}")
    assert region["stats"]["candidates"]==len(region["rows"])==333 and region["scoped"] and not region["canSubmit"]
    assert all(x["department"]=="A区" for x in region["rows"])
    assert supervisor.get(key+"&size=100&page=4")["total"]==333
    assert len(supervisor.get(key+"&size=100&page=4")["items"])==33
    supervisor.post(f"/batches/{bid}/preview",expected=403)
    with database() as c:
        assert one(c,"SELECT COUNT(*) FROM impact_preview WHERE tenant_id=%s AND batch_id=%s",(t,bid))==1
        for table in ("delivery","access_grant","inbox_item","receipt"):
            assert one(c,"SELECT COUNT(*) FROM "+table+" WHERE tenant_id=%s",(t,))==0
    return {"batch":bid,"preview":result["previewId"],"computeMs":ms,"detailMs":first_ms,
            "candidates":1000,"doubleSource":250,"ready":800,"held":200,"regionalVisible":333}


def timed_reads(owner,asset_ids):
    def login(i):return Client(f"{i:05d}",TENANT)
    with ThreadPoolExecutor(max_workers=4) as pool:
        people=[owner]+list(pool.map(login,range(2,WORKERS+1)))
    for client in people:
        assert client.get(f"/assets/{asset_ids[0]}")["id"]==asset_ids[0]
    assert people[-1].get("/assets")["total"]==ASSETS
    ready=threading.Barrier(WORKERS,timeout=30)
    def worker(i):
        client=people[i]
        data=[]
        ready.wait()
        for k in range(PAIRS):
            ix=k*WORKERS+i
            page=1+(ix*43)%500
            aid=asset_ids[ix%len(asset_ids)]
            group=[("list",f"/assets?page={page}&size=20"),("detail",f"/assets/{aid}")]
            if i%2:group.reverse()
            for kind,path in group:
                start=time.perf_counter()
                try:
                    res=client.get(path)
                    duration=round((time.perf_counter()-start)*1000,1)
                    valid=(len(res["items"])==20 and res["page"]==page and res["total"]==ASSETS) if kind=="list" else (
                        res["id"]==aid and res["revisions"][0]["status"]=="APPROVED")
                    assert valid
                    data.append((kind,duration,None))
                except Exception as err:
                    data.append((kind,None,type(err).__name__))
        return data
    start=time.perf_counter()
    with ThreadPoolExecutor(max_workers=WORKERS) as pool:all_rows=[v for series in pool.map(worker,range(WORKERS)) for v in series]
    result={"workers":len(people),"seconds":round(time.perf_counter()-start,2),"failed":sum(r[2]!=None for r in all_rows)}
    for part in ("list","detail","all"):
        values=sorted(r[1] for r in all_rows if (part=="all" or part==r[0]) and not r[2])
        def quant(q):return values[math.ceil(len(values)*q)-1] if values else None
        result[part]={"n":len(values),"p50ms":quant(.5),"p95ms":quant(.95),"maxMs":quant(1)}
    return result


def main():
    assert dev.our_pid("test") and dev.healthy("test") and dev.our_pid("mysql")
    t=fixture()
    owner=Client("00001",TENANT)
    assets,rules=prepare(t,owner)
    print("Fixture ready. 1,000 users and 10,000 assets, test schema only.",flush=True)
    impact=preview(t,owner,rules)
    print("Q10",impact,flush=True)
    reads=timed_reads(owner,assets)
    print("Q09",reads,flush=True)
    with database() as c:version=one(c,"SELECT VERSION()")
    report={"time":datetime.now(timezone.utc).isoformat(),"system":platform.system()+" "+platform.release(),
            "logicalCpus":os.cpu_count(),"mysql":version,"users":USERS,"assets":ASSETS,"preview":impact,"reads":reads}
    (dev.HOME/"scale-result.json").write_text(json.dumps(report,indent=2),encoding="utf8")
    assert not reads["failed"] and reads["all"]["n"]==PAIRS*WORKERS*2
    assert max(reads[part]["p95ms"] for part in ("list","detail"))<=2000,"Q09 over target"
    assert impact["computeMs"]<=10000,"Q10 over target"
    print("PASS Q09 / Q10 local performance targets")


if __name__=="__main__":main()
