"""Exercise the actual deployment JAR on loopback HTTPS against an isolated MySQL schema."""
from contextlib import contextmanager
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch
import hashlib
import os
import re
import secrets
import socket
import subprocess
import time
import requests
import dev
import test_client
from test_client import Client
from check_restore import fresh_schema, assert_safe
from test_support import set_roles, inbox_for
from check_a import upload, stamp
from build_deploy import OUTPUT
from check_b import until
from playwright.sync_api import sync_playwright,expect
from browser_smoke import browser_launch, observe

TENANT="QA-BLANK"


def ports():
    with socket.socket() as ui, socket.socket() as ops:
        for s in (ui,ops):
            s.bind((dev.HOST,0))
            assert_safe(s.getsockname()[1] not in dev.PORTS.values())
        return ui.getsockname()[1],ops.getsockname()[1]


def certificate(work):
    password=secrets.token_urlsafe(27)
    store=work/"check.p12"
    cert=work/"loopback.pem"
    env=dict(os.environ,XULAN_KEYTOOL_PASSWORD=password)
    common=["-keystore",str(store),"-storetype","PKCS12","-storepass:env","XULAN_KEYTOOL_PASSWORD","-alias","loopback"]
    for args in (["-genkeypair","-keyalg","EC","-groupname","secp256r1","-dname","CN=127.0.0.1",
                   "-validity","2","-ext","SAN=IP:127.0.0.1","-noprompt"],
                  ["-exportcert","-rfc","-file",str(cert)]):
        subprocess.run(["keytool",*common,*args],cwd=work,env=env,check=True,timeout=30,
                       creationflags=dev.FLAGS,capture_output=True)
    return store,cert,password


@contextmanager
def deployed(work,name,key,tls,bootstrap=None,unsafe=False):
    assert_safe(re.fullmatch("xr[0-9a-f]{18}",name) and dev.our_pid("mysql") and dev.HOST=="127.0.0.1")
    port,ops=ports()
    store,cert,secret=tls
    env=dev.environment(True)
    env={k:v for k,v in env.items() if not k.upper().startswith(("SPRING_","SERVER_","MANAGEMENT_","BOOTSTRAP_","APP_"))}
    db_url=f"jdbc:mysql://127.0.0.1:{dev.PORTS['mysql']}/{name}?sslMode=REQUIRED&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&characterEncoding=UTF-8"
    env.update(DB_URL=db_url,DB_USER=name,DB_PASSWORD=key,CACHE_NAMESPACE=name,PORT=str(port),OPS_PORT=str(ops),
               FILE_ROOT=str(work/"storage"),SECURE_COOKIE="true",REDIS_TLS="false",REDIS_USERNAME="",
               DEMO_PASSWORD="",DEMO_ENABLED="true" if unsafe else "false",SCHEDULER_ENABLED="true",
               SERVER_SSL_ENABLED="true",SERVER_SSL_KEY_STORE=store.as_uri(),SERVER_SSL_KEY_STORE_PASSWORD=secret,
               SERVER_SSL_KEY_STORE_TYPE="PKCS12",APP_DISPATCH_POLL="500",APP_NOTICE_POLL="500")
    if bootstrap:
        env.update(BOOTSTRAP_CODE=TENANT,BOOTSTRAP_NAME="空库验证企业",BOOTSTRAP_PASSWORD=bootstrap)
    origin=f"https://127.0.0.1:{port}"
    internal=f"http://127.0.0.1:{ops}/actuator"
    file=dev.HOME/("deployment-rejected.log" if unsafe else "deployment-acceptance.log")
    with file.open("wb") as log:
        child=subprocess.Popen(["java","-Xmx420m","-Djava.awt.headless=true","-Dfile.encoding=UTF-8","-jar",str(OUTPUT)],
            cwd=work,env=env,creationflags=dev.FLAGS,stdout=log,stderr=subprocess.STDOUT)
        try:
            if unsafe:
                assert child.wait(timeout=45)!=0
                assert b"DEMO_ENABLED" in file.read_bytes()
                yield None
                return
            with requests.Session() as s:
                s.trust_env=False
                s.verify=str(cert)
                for _ in range(320):
                    if child.poll() is not None:raise RuntimeError("Deployment failed; inspect "+file.name)
                    try:
                        if s.get(origin+"/api/health",timeout=1).status_code==200:break
                    except requests.exceptions.SSLError:raise
                    except requests.RequestException:pass
                    time.sleep(.25)
                else:raise TimeoutError("HTTPS startup timed out")
                with patch.object(test_client,"BASE",origin+"/api"),patch.object(test_client,"VERIFY",str(cert)):
                    yield s,origin,internal
        finally:
            if child.poll() is None:child.terminate()
            child.wait(timeout=30)
            body=file.read_bytes()
            for value in (bootstrap,key,env["REDIS_PASSWORD"],secret):
                if value:assert value.encode() not in body,"Credential in deployment logs"


def site(session,origin,internal):
    home=session.get(origin+"/",timeout=10)
    assert home.status_code==200 and 'id="app"' in home.text and "no-store" in home.headers["Cache-Control"]
    assert "frame-ancestors 'none'" in home.headers["Content-Security-Policy"]
    assert "Strict-Transport-Security" in home.headers
    for path in ("/login","/account/activate","/org/members/123","/assets/1","/distribution/batches/1/preview","/inbox/3/read"):
        page=session.get(origin+path,timeout=5)
        assert page.status_code==200 and page.content==home.content,(path,page.status_code)
    for path in ("/assets/missing.js","/actuator/prometheus","/api/unknown","/org/members/x","/does-not-exist"):
        r=session.get(origin+path,timeout=5)
        assert r.status_code in (401,404) and r.content!=home.content,(path,r.status_code)
    entries=re.findall(r'(?:src|href)="(/assets/[^"]+)"',home.text)
    assert entries
    for path in entries:
        resource=session.get(origin+path,timeout=5)
        assert resource.ok and "immutable" in resource.headers["Cache-Control"]
    assert session.get(internal+"/health/readiness",timeout=10).json()=={"status":"UP"}
    assert session.get(internal+"/env",timeout=5).status_code==404
    metrics=session.get(internal+"/prometheus",timeout=10)
    assert metrics.status_code==200 and all(x in metrics.text for x in
        ("jvm_memory_used_bytes","hikaricp_connections_active","http_server_requests_seconds"))
    assert all(key in metrics.text for key in ("xulan_redis_degradations_total","xulan_scheduler_errors_total",
        "xulan_scheduler_seconds_count","xulan_scheduler_seconds_sum","xulan_backlog_errors_total"))
    print("HTTPS, browser security headers, static assets, SPA refresh, private readiness and Prometheus OK")


def verify_backlog(session,internal):
    def scrape():
        response=session.get(internal+"/prometheus",timeout=5)
        response.raise_for_status()
        return response.text
    raw=until(scrape,lambda text: re.search(r"^xulan_backlog_last_success_timestamp_seconds [1-9]",text,re.M),seconds=30)
    queues={name:float(value) for name,value in re.findall(r'^xulan_backlog\{queue="(\w+)"\} (\S+)',raw,re.M)}
    assert set(queues)=={"notice_pending","notice_failed","notice_retry_overdue","delivery_failed","preview_stalled",
                        "dispatch_overdue","dispatch_stalled","expiry_overdue"},queues
    assert all(0<=n<=1000 for n in queues.values()),queues
    assert re.search(r"^xulan_backlog_errors_total 0(?:\.0+)?$",raw,re.M)
    print("PASS real MySQL backlog sample, eight bounded queues, no collection errors")


def business(session,origin,password,db):
    admin=Client("admin",TENANT,password)
    cookie=next(iter(admin.s.cookies))
    assert cookie.secure and cookie.has_nonstandard_attr("HttpOnly") and cookie.get_nonstandard_attr("SameSite")=="Strict"
    assert admin.get("/members")["total"]==1
    assert admin.get("/assets")["total"]==0
    root=admin.get("/dict/departments")[0]["id"]
    region=admin.get("/dict/regions")[0]["id"]
    def add(kind,code,label,parent=0):
        return admin.post("/dict/"+kind,dict(code=code,name=label,parentId=parent,active=True))["id"]
    team=add("departments","SERVICE","现场服务组",root)
    role=add("jobs","ENGINEER","服务工程师")
    series=add("products","LINE-A","测试系列")
    device=add("devices","S-12","测试机型",series)
    category=add("categories","GUIDE","作业指导")
    def staff(no,name,roles,department=root):
        created=admin.post("/members",dict(employeeNo=no,name=name,departmentId=department,jobId=role,
            regionId=region,language="zh",deviceIds=[device] if department==team else []))
        credential=secrets.token_hex(15)+"J7"
        reply=session.post(origin+"/api/activate",json=dict(tenantCode=TENANT,employeeNo=no,token=created["token"],
            password=credential),timeout=12)
        assert reply.status_code==200,reply.status_code
        if roles:set_roles(admin,created["id"],[*roles,"EMPLOYEE"],"隔离部署验证职责分离")
        return Client(no,TENANT,credential),credential
    owner,owner_key=staff("0001","编写人",["OWNER","DISTRIBUTOR"])
    lead,_=staff("0002","审核负责人",["REVIEWER","APPROVER","SUPERVISOR"])
    person,person_key=staff("0003","现场员工",[],team)
    assert person.user["employeeNo"]=="0003"
    person.get("/members",expected=403)
    asset=owner.post("/assets",dict(code="QA-100",title="空库验证操作说明",departmentId=root,categoryId=category,
        type="MANUAL",level="RESTRICTED",tags=["隔离验证"]))["id"]
    file=upload(owner,name="业务检查.png")
    rev=owner.post(f"/assets/{asset}/revisions",dict(deviceIds=[device],language="zh",general=False,
        changeNote="首次建立",startsAt=stamp(),sourceId=file,readingId=file))["id"]
    owner.post(f"/revisions/{rev}/freeze",dict(version=1))
    reviewer=lead.user["id"]
    approval=owner.post(f"/revisions/{rev}/submit",dict(reviewerId=reviewer))["id"]
    assert lead.post(f"/approvals/{approval}/decision",dict(action="APPROVE"))["status"]=="APPROVED"
    admin.get(f"/files/{file}/content?revisionId={rev}&purpose=READ",expected=403)
    assert admin.get("/assets")["total"]==0
    admin.get(f"/assets/{asset}",expected=403)
    pid=owner.post("/policies",dict(name="现场必读",departmentId=team,jobId=role,partial=False,
        required=True,allowDownload=False,hours=24))["id"]
    payload=dict(title="首次发放",policyId=pid,revisionId=rev,deviceIds=[device],departmentIds=[team],
        memberIds=[],includeChildren=True,jobIds=[role],required=True,allowDownload=False,partial=False,
        hours=24,responsibleId=reviewer)
    created=owner.post("/batches",payload)
    batch=created["id"]
    path=f"/batches/{batch}"
    job=owner.post(path+"/preview",dict(background=True,version=created["version"]))
    done=until(lambda:owner.get(path+"/preview-jobs/"+str(job["jobId"])),lambda j:j["status"]=="READY")
    assert done["candidates"]==1 and person.get("/inbox")["total"]==0
    approval=owner.post(path+"/submit",dict(reviewerId=reviewer,previewId=done["previewId"],confirmGaps=True))["id"]
    assert lead.post(f"/approvals/{approval}/decision",dict(action="APPROVE",confirmGaps=True))["status"]=="APPROVED"
    current=until(lambda:owner.get(path),lambda b:b["stats"]["delivered"]==1)
    assert current["code"]=="B-001" and current["stats"]["active"]==1
    item=inbox_for(person,batch)
    entry=f"/inbox/{item['id']}"
    person.get(entry+"/content?download=true",expected=403)
    print("Separate active users, enterprise catalog, approved source, scoped policy, async preview, approved B-001 delivered")
    browsers(origin,password,person_key,person.user["id"],entry)
    receipt=person.get(entry)
    assert receipt["openedAt"] and receipt["signedAt"] and receipt["receiptId"]
    assert owner.get(path)["stats"]["signed"]==1
    owner.post(path+"/close",dict(exception=False))
    db.execute("SELECT COUNT(*) n FROM receipt")
    assert db.fetchone()["n"]==1
    return receipt["receiptId"]


def browsers(origin,password,person_key,member,entry):
    errors=[]
    with sync_playwright() as playwright:
        browser=browser_launch(playwright)
        def login(no,key,width):
            # This isolated loopback certificate is trusted explicitly by requests. Chrome has a separate trust store.
            ctx=browser.new_context(ignore_https_errors=True,viewport={"width":width,"height":915})
            page=ctx.new_page()
            observe(page,errors)
            page.on("console",lambda msg:errors.append(("console",msg.text[:110])) if msg.type=="error" and "Content Security Policy" in msg.text else None)
            page.goto(origin+"/login",wait_until="networkidle")
            page.locator("#login-tenant").fill(TENANT)
            page.locator("#login-employee").fill(no)
            page.locator("#login-password").fill(key)
            page.locator("#login-password").press("Enter")
            page.wait_for_url("**/home",timeout=15000)
            return page
        admin=login("admin",password,1440)
        admin.goto(origin+f"/org/members/{member}",wait_until="networkidle")
        detail=admin.get_by_role("dialog")
        expect(detail).to_contain_text("现场员工")
        detail.get_by_role("button",name="查看权限解释").click()
        panel=detail.locator(".inspect")
        expect(panel.locator("option").filter(has_text="QA-100")).to_have_count(1)
        panel.locator("select").first.select_option(index=1)
        panel.get_by_role("button",name="核对权限").click()
        expect(panel.locator("[aria-live]")).to_contain_text("不允许")
        panel.locator("select").last.select_option("FORMAL_READ")
        expect(panel.locator("[aria-live]")).to_have_count(0)
        panel.get_by_role("button",name="核对权限").click()
        expect(panel.locator("[aria-live]")).to_contain_text("B-001")
        expect(panel.locator("[aria-live] a[href*='batches']")).to_have_count(0)
        admin.context.close()
        reader=login("0003",person_key,390)
        reader.goto(origin+entry+"/read",wait_until="networkidle")
        expect(reader.locator(".preview-image")).to_be_visible()
        reader.get_by_role("button",name="确认收到",exact=True).click()
        reader.get_by_role("button",name="本人确认收到",exact=True).click()
        expect(reader.get_by_text("已确认签收",exact=True)).to_be_visible()
        reader.reload(wait_until="networkidle")
        expect(reader.get_by_text("已确认签收",exact=True)).to_be_visible()
        assert not errors,errors
        browser.close()
    print("Deployed UI: admin evidence, denied work access, permitted receipt, 390px explicit confirmation and refresh")


def main():
    assert_safe(__debug__ and OUTPUT.is_file() and dev.our_pid("redis") and dev.our_pid("mysql"))
    with OUTPUT.open("rb") as handle:
        digest=hashlib.file_digest(handle,"sha256").hexdigest()
    assert digest==OUTPUT.with_suffix(".jar.sha256").read_text("ascii").split()[0]
    with TemporaryDirectory(prefix="deployment-",dir=dev.HOME) as folder,fresh_schema() as (name,key,db):
        work=Path(folder).resolve()
        assert_safe(work.parent==dev.HOME.resolve())
        tls=certificate(work)
        admin_password=secrets.token_hex(22)+"z7"
        with deployed(work,name,key,tls,admin_password,unsafe=True):
            db.execute("SELECT COUNT(*) n FROM information_schema.tables WHERE table_schema=DATABASE()")
            assert db.fetchone()["n"]==0
        print("Demo configuration rejected before migrations")
        with deployed(work,name,key,tls,admin_password) as (session,origin,internal):
            site(session,origin,internal)
            db.execute("SELECT code FROM tenant")
            assert [x["code"] for x in db.fetchall()]==[TENANT]
            for table,expected in (("member",1),("policy",0),("asset",0),("distribution_batch",0),("delivery",0)):
                db.execute(f"SELECT COUNT(*) n FROM {table}")
                assert db.fetchone()["n"]==expected,table
            print("Only the initial administrator exists. No sample business data.")
            result=business(session,origin,admin_password,db)
            verify_backlog(session,internal)
        with deployed(work,name,key,tls):
            admin=Client("admin",TENANT,admin_password)
            assert admin.get("/members")["total"]==4
            db.execute("SELECT COUNT(*) n FROM receipt WHERE id=%s",(result,))
            assert db.fetchone()["n"]==1
        print("PASS isolated clean deployment and restart without bootstrap secrets",digest)


if __name__=="__main__":
    main()
