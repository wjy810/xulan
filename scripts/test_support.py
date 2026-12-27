"""Disposable synthetic users and narrowly scoped fixtures for xulan_test only."""
from contextlib import contextmanager
import secrets
from datetime import datetime,timedelta,timezone
from uuid import uuid4
import pymysql
import requests
import dev
from test_client import Client,BASE


def future(seconds):
    return (datetime.now(timezone.utc)+timedelta(seconds=seconds)).isoformat(timespec="milliseconds").replace("+00:00","Z")


@contextmanager
def database():
    env=dev.environment(True)
    if env["DB_USER"]!="xulan_test" or dev.HOST!="127.0.0.1" or not dev.our_pid("mysql"):
        raise RuntimeError("Requires the isolated, launcher-owned xulan_test instance")
    with pymysql.connect(host=dev.HOST,port=dev.PORTS["mysql"],user="xulan_test",
                         password=env["DB_PASSWORD"],database="xulan_test",charset="utf8mb4",
                         cursorclass=pymysql.cursors.DictCursor,autocommit=True) as conn, conn.cursor() as cursor:
        cursor.execute("SELECT DATABASE() db")
        assert cursor.fetchone()["db"]=="xulan_test"
        yield cursor


def set_roles(admin,uid,roles,reason,scope=0,expires=None):
    url=f"/members/{uid}/roles"
    request=dict(baseline=admin.get(url)["baseline"],reason=reason,
        grants=[dict(code=code,scopeId=scope,expiresAt=expires) for code in roles])
    impact=admin.post(url+"/preview",request)
    return admin.post(url,dict(request,impactHash=impact["impactHash"]))


def new_member(f,admin,language="zh",devices=("C200-B",),roles=(),scope=0,department=None,job="ENGINEER",employee_no=None):
    no=employee_no or "00"+uuid4().hex[:10]
    profile={"employeeNo":no,"name":"测试成员"+no[-4:],"departmentId":department or f.option("departments","DOC"),
        "jobId":f.option("jobs",job),"regionId":f.option("regions","CN"),"language":language,
        "deviceIds":[f.option("devices",d) for d in devices],"managerId":f.lead.user["id"]}
    member=admin.post("/members",profile)
    password=secrets.token_hex(16)+"Z1"
    body={"tenantCode":"HAILAN","employeeNo":no,"token":member["token"],"password":password}
    assert requests.post(BASE+"/activate",json=body,timeout=10).status_code==200
    if roles:
        set_roles(admin,member["id"],[*roles,"EMPLOYEE"],"隔离试点权限验证",scope)
    return Client(no,password=password)


def update_member(admin,member_id,**changes):
    record=admin.get(f"/members/{member_id}")
    payload={k:record[k] for k in ("employeeNo","name","departmentId","jobId","regionId","managerId","language","deviceIds","version")}
    data = dict(payload,**changes)
    preview = admin.post(f"/members/{member_id}/impact", data)
    return admin.post(f"/members/{member_id}",dict(data,impactHash=preview["impactHash"],reason="隔离验收变动"))


def policy(f,required=True,download=False,department=None):
    payload={"name":"验收-"+uuid4().hex[:8],"required":required,"allowDownload":download,
             "partial":True,"hours":48,"description":"隔离试点",
             "departmentId":department or f.option("departments","HQ")}
    return f.owner.post("/policies",payload)["id"],payload


def inbox_for(member,batch):
    page=1
    while True:
        response=member.get(f"/inbox?page={page}&size=100")
        for item in response["items"]:
            if item["batchId"]==batch:return item
        if page*100>=response["total"]:raise AssertionError("Missing inbox for batch "+str(batch))
        page+=1
