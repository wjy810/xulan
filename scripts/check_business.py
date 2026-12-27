"""Cross-module regressions on an empty, disposable MySQL schema and real local HTTP API."""
import tempfile
import unittest
from contextlib import ExitStack
from pathlib import Path
from unittest.mock import patch
from uuid import uuid4

import check_a
import check_b
import dev
import test_client
import test_support
from check_b import assert_stats, until
from check_restore import fresh_schema, private_api
from scenario import Scenario
from test_client import Client
from test_support import future, inbox_for, new_member, policy, update_member, set_roles


def selected(f, rid, *members, **options):
    return f.rules(rid, departmentIds=[], memberIds=list(members), **options)


class BusinessChecks(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        dev.need(__debug__ and dev.current_build() and dev.our_pid("redis"),
                 "Build the backend first. Use the project MySQL and Redis instances.")
        stack = ExitStack()
        cls.addClassCleanup(stack.close)
        name, key, cls.db = stack.enter_context(fresh_schema())
        folder = stack.enter_context(tempfile.TemporaryDirectory(dir=dev.HOME, prefix="business-"))
        url = stack.enter_context(private_api(name, key, Path(folder)/"files", sample=True))
        for module in (test_client, test_support, check_a):
            stack.enter_context(patch.object(module, "BASE", url))
        cls.db.execute("SELECT COUNT(*) n FROM asset")
        assert cls.db.fetchone()["n"] == 0

    def setUp(self):
        self.f = Scenario()
        self.admin = Client("admin")

    def query(self, sql, *args):
        self.db.execute(sql, args)
        return self.db.fetchall()

    def test_BT29_stopping_dispatch_preserves_followup_for_active_recipients(self):
        f = self.f
        rid = f.reviewed(f.new_asset(), languages=())
        b = f.launch(selected(f, rid, f.by_no["E001"], f.by_no["E008"], hours=1))
        assert_stats(b, delivered=1, held=1)
        bid = b["id"]
        prefix = f"/batches/{bid}/"
        f.owner.post(prefix+"stop", dict(reason="不再补发，已发继续跟进"))
        stopped = f.batch(bid)
        assert_stats(stopped, active=1, cancelled=1, remindNow=1)
        lines = check_b.row_ids(stopped)
        self.assertEqual(f.lead.post(prefix+"remind", dict(rowIds=lines))["count"], 1)
        f.owner.post(prefix+"retry", dict(type="DELIVERY", rowIds=lines), expected=400)
        row = f.inbox(bid, 1)
        self.backdate(bid, 61)
        until(lambda: self.query("SELECT id FROM notice WHERE unique_key=%s AND status='SENT'",
                                 "overdue:"+str(row["id"])), bool)
        f.read(bid, 1)
        assert_stats(f.batch(bid), signed=1, toRemind=0)

    def test_BT32_admin_reassignment_metadata_without_manuscript(self):
        f = self.f
        old = new_member(f, self.admin, roles=("REVIEWER",))
        rid = f.freeze(f.new_asset())
        pid = f.owner.post(f"/revisions/{rid}/submit", dict(reviewerId=old.user["id"], note="保密意见"))["id"]
        self.admin.post(f"/members/{old.user['id']}/status", dict(action="LEAVE", reason="离任"))
        page = self.admin.get("/approvals?tab=reassign")
        self.assertIn(pid, [p["id"] for p in page["items"]])
        f.person(1).get("/approvals?tab=reassign", expected=403)
        info = self.admin.get(f"/approvals/{pid}")
        self.assertTrue(info["assignmentOnly"])
        self.assertFalse(info.get("snapshot") or info.get("note") or info.get("opinion"))
        self.assertIn(f.lead.user["id"], [person["id"] for person in info["replacements"]])
        self.admin.post(f"/approvals/{pid}/decision", dict(action="APPROVE"), expected=403)
        self.admin.post(f"/approvals/{pid}/decision", dict(action="REASSIGN", reviewerId=f.lead.user["id"],
                                                          reason="审核人离职", previousReviewerId=old.user["id"]))
        self.assertNotIn(pid, [p["id"] for p in self.admin.get("/approvals?tab=reassign")["items"]])
        self.assertEqual(f.approve(pid)["status"], "APPROVED")

    def test_AT08_viewer_cannot_upload_or_see_tenant_quota(self):
        f = self.f
        reader = f.person(3)
        aid = f.new_asset()
        rev, _ = check_a.revision(f.owner, f.opts, aid, check_a.upload(f.owner))
        shared = dict(memberId=reader.user["id"], comment=False, download=False, edit=False)
        route = f"/assets/{aid}/shares"
        f.owner.post(route, shared)
        self.assertEqual(reader.get(f"/assets/{aid}")["revisions"][0]["id"], rev)
        with self.subTest(action="upload"):
            reader.post("/files", files={"file": ("viewer.png", check_a.png("#513185"), "image/png")}, expected=403)
        with self.subTest(action="quota"):
            reader.get("/storage", expected=403)
        ref = f.owner.post(route, dict(shared, edit=True))
        self.assertGreater(check_a.upload(reader), 0)
        f.owner.post(f"/shares/{ref['id']}/revoke", dict(reason="协作结束"))
        reader.post("/files", files={"file": ("editor.png", check_a.png("#513185"), "image/png")}, expected=403)

    def test_AT05_member_edits_require_version_and_current_employment(self):
        f = self.f
        employee = new_member(f, self.admin)
        path = f"/members/{employee.user['id']}"
        profile = self.admin.get(path)
        data = {k: profile[k] for k in ("employeeNo", "name", "departmentId", "jobId", "regionId",
                                        "managerId", "language", "deviceIds")}
        with self.subTest(state="no version"):
            self.admin.post(path, dict(data, name="无版本覆盖"), expected=400)
        self.admin.post(path+"/status", dict(action="LEAVE", reason="保留档案"))
        left = self.admin.get(path)
        self.admin.post(path, dict(data, version=left["version"], name="离职后修改"), expected=400)

    def test_AT12_search_by_approved_language_and_visible_older_file(self):
        f = self.f
        aid = f.new_asset()
        name = "history-"+f.run_id+".png"
        rid, _ = check_a.revision(f.owner, f.opts, aid, check_a.upload(f.owner, name=name))
        f.owner.post(f"/revisions/{rid}/freeze", dict(version=1))
        f.approve(f.submit_source(rid))
        f.approve(f.translate(f.assign(rid, "ja"), "ja"))
        check_a.revision(f.owner, f.opts, aid, check_a.upload(f.owner), parent=rid)
        for q in ("language=ja&q="+f.run_id, "q="+name):
            with self.subTest(query=q):
                found = f.owner.get("/assets?"+q)
                self.assertEqual(found["total"], 1)
                self.assertEqual(found["items"][0]["matchedRevision"], rid)
        self.assertEqual(f.person(1).get("/assets?q="+name)["total"], 0)

    def test_AT11_replaying_upload_does_not_create_extra_rows(self):
        f = self.f
        name = "replay-"+f.run_id+".png"
        payload = {"file": (name, check_a.png("#351610"), "image/png")}
        key = str(uuid4())
        first = f.owner.post("/files", files=payload, key=key)
        for _ in range(2):
            self.assertEqual(first["id"], f.owner.post("/files", files=payload, key=key)["id"])
        self.assertEqual(f.owner.get("/files?q="+name+"&status=ALL")["total"], 1)

    def test_BT19_system_notice_retries_after_transient_failure(self):
        from check_recovery import trigger
        f = self.f
        rid = f.freeze(f.new_asset())
        with trigger(self.db, "notice", "UPDATE", "NEW.status='SENT' AND NEW.unique_key LIKE 'approval:%'"):
            pid = f.submit_source(rid)
            def notice():
                return self.query("SELECT status,attempts FROM notice WHERE unique_key=%s", "approval:"+str(pid))
            until(notice, lambda rows: rows and rows[0]["attempts"] > 0)
        seen = until(notice, lambda rows: rows[0]["status"] == "SENT", seconds=15)
        self.assertEqual(len(seen), 1)
        self.assertGreaterEqual(seen[0]["attempts"], 2)

    def test_AT12_file_name_follows_current_work_permissions(self):
        f = self.f
        aid = f.new_asset()
        secret, visible = ("hidden-"+f.run_id+".png", "visible-"+f.run_id+".png")
        rid, payload = check_a.revision(f.owner, f.opts, aid, check_a.upload(f.owner, name=secret))
        payload.update(version=1, readingId=check_a.upload(f.owner, name=visible))
        f.owner.post(f"/revisions/{rid}", payload)
        reader = f.person(1)
        share = dict(memberId=reader.user["id"], comment=False, download=False, edit=False)
        route = f"/assets/{aid}/shares"
        f.owner.post(route, share)
        for name, count in [(visible, 1), (secret, 0)]:
            with self.subTest(file=name):
                self.assertEqual(reader.get("/assets?q="+name)["total"], count)
        ref = f.owner.post(route, dict(share, download=True))
        self.assertEqual(reader.get("/assets?q="+secret)["total"], 1)
        f.owner.post(f"/shares/{ref['id']}/revoke", dict(reason="工作结束"))
        self.assertEqual(reader.get("/assets?q="+visible)["total"], 0)

    def test_AT11_concurrent_upload_replay_and_conflict(self):
        from concurrent.futures import ThreadPoolExecutor
        f = self.f
        name = "concurrent-"+f.run_id+".png"
        key = str(uuid4())
        content = {"file": (name, check_a.png("#895623"), "image/png")}
        clients = [f.owner, Client("owner"), Client("owner")]
        with ThreadPoolExecutor(3) as pool:
            ids = list(pool.map(lambda c: c.post("/files", files=content, key=key)["id"], clients))
        self.assertEqual(len(set(ids)), 1)
        conflict = f.owner.post("/files", key=key, expected=409,
                                 files={"file": (name, check_a.png("#895624"), "image/png")})
        self.assertEqual(conflict["code"], "IDEMPOTENCY_CONFLICT")
        self.assertEqual(f.owner.get("/files?q="+name+"&status=ALL")["total"], 1)
        self.assertEqual(f.owner.get("/storage")["reserved"], 0)

    def test_BT14_head_and_invalid_range_do_not_create_open_evidence(self):
        f = self.f
        rid = f.reviewed(f.new_asset(), languages=())
        batch = f.launch(selected(f, rid, f.by_no["E002"], policyId=policy(f, download=True)[0], allowDownload=True))
        item = f.inbox(batch["id"], 2)
        url = f"/inbox/{item['id']}"
        client = f.person(2)
        for method, suffix, args, expected in (("HEAD","",{},200), ("HEAD","?download=true",{},200),
                                              ("GET","",{"Range":"bytes=999999999-"},416)):
            with self.subTest(method=method, suffix=suffix, headers=args):
                resp = client.s.request(method, test_client.BASE+url+"/content"+suffix, headers=args, timeout=10)
                self.assertEqual(resp.status_code, expected)
                facts = self.query("SELECT served_scope,downloaded_at FROM inbox_item WHERE id=%s", item["id"])[0]
                self.assertEqual(facts, {"served_scope": None, "downloaded_at": None})
        client.post(url+"/open", expected=409)
        client.post(url+"/sign", expected=400)
        resp = client.s.get(test_client.BASE+url+"/content", headers={"Range":"bytes=0-63"}, timeout=10)
        self.assertEqual((resp.status_code,len(resp.content)), (206,64))
        client.post(url+"/open")
        client.post(url+"/sign")

    def test_BT23_inactive_receipt_discloses_evidence_but_not_content(self):
        f = self.f
        aid = f.new_asset()
        rid = f.reviewed(aid, languages=())
        batch = f.launch(selected(f, rid, f.by_no["E001"]))
        path = f"/inbox/{f.inbox(batch['id'], 1)['id']}"
        person = f.person(1)
        file = person.get(path)["reading"]
        receipt = f.read(batch["id"], 1)
        p = f"/batches/{batch['id']}/recall"
        body = dict(type="WRONG_TARGET", rowIds=check_b.row_ids(batch))
        impact = f.owner.post(p+"-preview", body)
        f.owner.post(p, dict(body, previewId=impact["id"], reason="收件人纠错"))
        record = person.get(path)
        self.assertFalse(record.get("reading") or record.get("allowDownload"))
        self.assertEqual(record["receiptId"], receipt["id"])
        self.assertEqual(record.get("receiptFile"), {key:file[key] for key in ("name","sha256")})
        self.assertEqual(person.get(path+"/content",expected=409)["code"], "GRANT_EXPIRED")
        f.person(2).get(path, expected=404)

    def test_AT04_independent_role_scopes_expiry_and_optimistic_review(self):
        f, admin = self.f, self.admin
        member = new_member(f, admin)
        uid = member.user["id"]
        path = f"/members/{uid}/roles"
        dept = lambda code: f.option("departments", code)
        f.person(2).get(path, expected=403)
        original = admin.get(path)
        expiry = future(1800)
        grants = [dict(code="EMPLOYEE", scopeId=0), dict(code="ORG", scopeId=dept("DOC")),
                  dict(code="ORG", scopeId=dept("OPS"), expiresAt=expiry),
                  dict(code="OWNER", scopeId=dept("SERVICE"))]
        request = dict(grants=grants+[grants[1]], baseline=original["baseline"], reason="跨部门值班")
        impact = admin.post(path+"/preview", request)
        self.assertEqual(impact["duplicates"], 1)
        self.assertGreater(impact["addedMembers"], 0)
        self.assertEqual(admin.get(path)["baseline"], original["baseline"])
        member.get("/members",expected=403)
        admin.post(path, dict(request, impactHash="incorrect"), expected=409)
        key = str(uuid4())
        posted = dict(request, impactHash=impact["impactHash"])
        result = admin.post(path,posted,key=key)
        self.assertEqual(result,admin.post(path,posted,key=key))
        actual = admin.get(path)
        self.assertEqual(len(actual["grants"]), 4)
        self.assertNotEqual(actual["baseline"], original["baseline"])
        admin.post(path,posted,expected=409)
        admin.post(path,dict(roles=["EMPLOYEE"],scopeId=0,reason="旧表单覆盖"),expected=409)
        self.assertEqual({m["departmentId"] for m in member.get("/members?size=100")["items"]},
                         {dept("DOC"),dept("OPS")})
        data = dict(title="独立角色检查", type="MANUAL", tags=[],level="RESTRICTED",
                    categoryId=f.option("categories","MANUAL"))
        member.post("/assets",dict(data,departmentId=dept("DOC")),expected=403)
        member.post("/assets",dict(data,departmentId=dept("SERVICE")))
        # Simulate reaching the end of one of two equivalent roles. Existing session must see it.
        self.query("UPDATE role_grant SET expires_at=UTC_TIMESTAMP(3) WHERE member_id=%s AND scope_id=%s",uid,dept("OPS"))
        self.assertEqual({m["departmentId"] for m in member.get("/members?size=100")["items"]},{dept("DOC")})
        self.assertEqual(len(admin.get(path)["grants"]),3)
        wrong = [dict(code="ADMIN",scopeId=dept("DOC"))]
        admin.post(path+"/preview", dict(grants=wrong,baseline=admin.get(path)["baseline"]),expected=400)

    def test_AT18_temporary_admin_cannot_replace_last_permanent_one(self):
        f, admin = self.f, self.admin
        temp = new_member(f,admin)
        uid = admin.user["id"]
        set_roles(admin,temp.user["id"],["ADMIN"],"临时代班",expires=future(1800))
        try:
            for suffix,data in [("roles",dict(roles=["EMPLOYEE"])),("status",dict(action="DISABLE"))]:
                with self.subTest(operation=suffix):
                    error=temp.post(f"/members/{uid}/"+suffix,dict(data,reason="保护永久管理员"),expected=409)
                    self.assertEqual(error["code"],"LAST_ADMIN")
        finally:
            # Restore only if a regression left the synthetic admin unable to manage the fixture.
            if self.query("SELECT status FROM member WHERE id=%s",uid)[0]["status"]!="ACTIVE":
                temp.post(f"/members/{uid}/status",dict(action="ENABLE",reason="还原测试账号"))
                admin=Client("admin")
            if "admin" not in admin.get("/me").get("permissions",[]):
                set_roles(temp,uid,["ADMIN","EMPLOYEE"],"还原测试人员")
            set_roles(admin,temp.user["id"],["EMPLOYEE"],"轮岗结束")

    def test_AT03_department_and_region_reference_guards(self):
        f,admin=self.f,self.admin
        def make(kind):
            args=dict(code="Q"+uuid4().hex[:10],name="核对"+uuid4().hex[:6],active=True)
            if kind=="departments":args["parentId"]=f.option("departments","HQ")
            did=admin.post("/dict/"+kind,args)["id"]
            return did, f"/dict/{kind}/{did}",dict(args,active=False,reason="停用前检查")
        did,url,off=make("departments")
        scoped=new_member(f,admin,roles=("ORG",),scope=did)
        def prevented(url,args):
            evaluation=admin.post(url+"/impact",args)
            self.assertTrue(evaluation["blockers"])
            version=admin.get(url.rsplit("/",1)[0]+"/overview")["version"]
            admin.post(url,dict(args,impactHash=evaluation["impactHash"],version=version),expected=400)
        with self.subTest(source="role"):prevented(url,off)
        set_roles(admin,scoped.user["id"],["EMPLOYEE"],"移除授权")
        _,model=policy(f)
        f.owner.post("/policies",dict(model,name="规则"+f.run_id,departmentId=did))
        with self.subTest(source="policy"):prevented(url,off)
        region,url,off=make("regions")
        rid=f.reviewed(f.new_asset(),languages=())
        draft=f.owner.post("/batches",f.rules(rid,regionIds=[region]))
        with self.subTest(source="draft"):prevented(url,off)
        b=f.batch(draft["id"])
        f.owner.post(f"/batches/{b['id']}/discard",dict(version=b["version"],reason="取消空计划"))
        self.assertFalse(admin.post(url+"/impact",off)["blockers"])

    def test_AT07_transfer_reviews_actual_authority_before_removing_one_source(self):
        f, admin = self.f, self.admin
        member, rules = self.restricted()
        original = f.launch(rules)
        permanent = f.launch(dict(rules, policyId=policy(f)[0], repeat=True, repeatReason="独立来源"))
        uid = member.user["id"]
        path = f"/members/{uid}"
        payload = {k:v for k,v in admin.get(path).items() if k in
                   ("employeeNo","name","departmentId","jobId","regionId","language","deviceIds","managerId","version")}
        payload["departmentId"] = f.option("departments","OPS")
        review = admin.post(path+"/impact",payload)
        self.assertEqual((review["grants"],review["revoked"],review["unsigned"]),(2,1,2))
        self.assertEqual(review["shares"],0)
        self.assertEqual(review["fromDepartmentId"],f.option("departments","DOC"))
        self.assertEqual(review["toDepartmentId"],payload["departmentId"])
        self.assertTrue(review["changes"])
        self.assertEqual(member.get("/assets")["total"],0)
        admin.post(path,dict(payload,reason="未核对影响"),expected=409)
        # An independent direct share appears after preview. The old decision cannot be reused.
        item = f.new_asset()
        member.get(f"/assets/{item}",expected=403)
        f.owner.post(f"/assets/{item}/shares",dict(memberId=uid,comment=False,edit=False,download=False))
        stale = dict(payload,reason="调岗",impactHash=review["impactHash"])
        admin.post(path,stale,expected=409)
        self.assertEqual(admin.get(path)["version"],payload["version"])
        review = admin.post(path+"/impact",payload)
        self.assertEqual(review["shares"],1)
        admin.post(path,dict(payload,impactHash=review["impactHash"]),expected=400)
        admin.post(path,dict(payload,impactHash=review["impactHash"],reason="跨部门调配"))
        self.assertEqual(inbox_for(member,original["id"])["access"],"REVOKED")
        self.assertEqual(inbox_for(member,permanent["id"])["access"],"ACTIVE")
        self.assertEqual(member.get(f"/assets/{item}")["id"],item)
        self.assertEqual(admin.get(path)["departmentId"],payload["departmentId"])
        self.assertTrue(self.query("SELECT id FROM audit_event WHERE object_type='MEMBER' AND object_id=%s AND reason=%s",uid,"跨部门调配"))

    def test_AT06_import_reviews_transfer_with_stale_grants(self):
        import json
        f,admin=self.f,self.admin
        person,rules=self.restricted()
        batch=f.launch(rules)
        info=admin.get("/members/"+str(person.user["id"]))
        csv=("employeeNo,departmentCode\n"+person.no+",OPS\n").encode()
        source={"file":("staff.csv",csv,"text/csv")}
        header=admin.post("/imports/columns",files=source)
        data={"mode":"UPDATE","mapping":json.dumps({"employeeNo":0,"departmentCode":1}),
              "sourceHash":header["sourceHash"],"updateFields":"departmentCode"}
        def preview():
            result=admin.post("/imports",data,files=source)
            self.assertTrue(result["valid"],result["rows"])
            return result
        first=preview()
        self.assertIn("撤回 1 项"," ".join(first["rows"][0]["changes"]))
        # Independent new role, with no change to member.version.
        set_roles(admin,person.user["id"],["EMPLOYEE","REVIEWER"],"临时复核")
        admin.post(f"/imports/{first['id']}/commit",expected=409)
        self.assertEqual(admin.get("/members/"+str(person.user["id"]))["version"],info["version"])
        self.assertEqual(inbox_for(person,batch["id"])["access"],"ACTIVE")
        next_job=preview()
        self.assertEqual(admin.post(f"/imports/{next_job['id']}/commit")["updated"],1)
        self.assertEqual(inbox_for(person,batch["id"])["access"],"REVOKED")
        self.assertIn("REVIEWER",admin.get("/members/"+str(person.user["id"]))["roles"])

    def test_AT01_limited_sign_in_and_activation_recover(self):
        person=new_member(self.f,self.admin)
        base=dict(tenantCode="HAILAN",employeeNo=person.no,password="Invalid-"+uuid4().hex)
        for i in range(5):
            data=dict(base,employeeNo=person.no.upper() if i%2 else person.no)
            self.assertEqual(person.post("/login",data,expected=401)["code"],"BAD_CREDENTIALS")
        r=person.post("/login",base,expected=429,raw=True)
        self.assertEqual(r.json()["code"],"TOO_MANY_ATTEMPTS")
        self.assertGreater(int(r.headers["Retry-After"]),0)
        self.assertEqual(person.get("/me")["id"],person.user["id"])
        other=new_member(self.f,self.admin)
        for _ in range(5):
            other.post("/activate",dict(base,token=uuid4().hex),expected=400)
        other.post("/activate",dict(base,token=uuid4().hex),expected=429)
        self.query("UPDATE auth_attempt SET resets_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND")
        person.post("/login",base,expected=401)
        other.post("/activate",dict(base,token=uuid4().hex),expected=400)

    def test_AT04_replay_after_scope_loss_and_ownership_transfer(self):
        f,admin=self.f,self.admin
        operator=new_member(f,admin,roles=("ORG","OWNER"))
        uid=operator.user["id"]
        request=dict(employeeNo="S"+uuid4().hex[:8],name="受限记录",departmentId=f.option("departments","DOC"),
                     jobId=f.option("jobs","ENGINEER"),regionId=None,language=None,deviceIds=[])
        key=str(uuid4())
        mid=operator.post("/members",request,key=key)["id"]
        result=operator.get("/requests/"+key)["result"]
        self.assertEqual(result,dict(id=mid,issued=True))
        set_roles(admin,uid,["ORG","OWNER"],"缩小管理范围",f.option("departments","SERVICE"))
        with self.subTest(when="org"):
            operator.get("/requests/"+key,expected=403)
            operator.post("/members",request,key=key,expected=403)
        aid=operator.post("/assets",dict(title="移交复核",departmentId=f.option("departments","SERVICE"),
                       categoryId=f.option("categories","MANUAL"),type="MANUAL"))["id"]
        rid,_=check_a.revision(operator,f.opts,aid,check_a.upload(operator))
        key=str(uuid4())
        url=f"/revisions/{rid}/freeze"
        frozen=operator.post(url,dict(version=1),key=key)
        self.assertEqual(operator.get("/requests/"+key)["result"],frozen)
        operator.post(f"/assets/{aid}/transfer",dict(ownerId=f.owner.user["id"],reason="责任变化"))
        operator.get("/requests/"+key,expected=403)
        operator.post(url,dict(version=1),key=key,expected=403)

    def test_AT04_replay_after_business_roles_removed(self):
        f,admin=self.f,self.admin
        actor=new_member(f,admin,roles=("REVIEWER","SUPERVISOR"))
        uid=actor.user["id"]
        rid=f.freeze(f.new_asset())
        ap=f.owner.post(f"/revisions/{rid}/submit",dict(reviewerId=uid))["id"]
        commands=[]
        def record(path,data):
            key=str(uuid4())
            response=actor.post(path,data,key=key)
            self.assertEqual(actor.get("/requests/"+key)["result"],response)
            commands.append((path,data,key))
        record(f"/approvals/{ap}/decision",dict(action="APPROVE"))
        batch=f.launch(selected(f,rid,f.by_no["E001"],policyId=policy(f)[0]))
        prefix=f"/batches/{batch['id']}"
        record(prefix+"/exports",dict(previewId=batch["previewId"],filters=dict(unit="people"),metric="delivered"))
        record(prefix+"/remind",dict(rowIds=check_b.row_ids(batch)))
        set_roles(admin,uid,["EMPLOYEE"],"调离审核与管理岗位")
        for url,data,key in commands:
            with self.subTest(operation=url):
                actor.get("/requests/"+key,expected=403)
                actor.post(url,data,key=key,expected=403)
        self.assertEqual(self.query("SELECT COUNT(*) n FROM batch_export WHERE batch_id=%s AND actor_id=%s",
                                    batch["id"],uid)[0]["n"],1)
        self.assertEqual(self.query("SELECT COUNT(*) n FROM notice WHERE unique_key LIKE %s",
                                    "manual:%:"+commands[-1][2])[0]["n"],1)

    def test_BT22_receipt_replay_returns_only_my_evidence_after_recall(self):
        f=self.f
        person=new_member(f,self.admin)
        rid=f.reviewed(f.new_asset(),languages=())
        batch=f.launch(selected(f,rid,person.user["id"],policyId=policy(f)[0]))
        path="/inbox/"+str(inbox_for(person,batch["id"])["id"])
        person.get(path+"/content",raw=True)
        person.post(path+"/open")
        key=str(uuid4())
        receipt=person.post(path+"/sign",key=key)
        root=f"/batches/{batch['id']}/recall"
        body=dict(type="WRONG_TARGET",rowIds=check_b.row_ids(batch))
        impact=f.owner.post(root+"-preview",body)
        f.owner.post(root,dict(body,previewId=impact["id"],reason="纠正分发"))
        self.assertEqual(person.post(path+"/sign",key=key),receipt)
        self.assertEqual(person.get("/requests/"+key)["result"],receipt)
        self.assertEqual(set(receipt),{"id","signedAt"})
        f.person(2).get("/requests/"+key,expected=404)
        person.get(path+"/content",expected=409)

    def test_Q10_home_page_totals_and_scoped_drafts(self):
        f,admin=self.f,self.admin
        dept=f.option("departments","DOC")
        actor=new_member(f,admin,roles=("DISTRIBUTOR","ORG"),scope=dept)
        rid=f.reviewed(f.new_asset(),languages=())
        rules=selected(f,rid,actor.user["id"],policyId=policy(f,department=dept)[0])
        bid=actor.post("/batches",rules)["id"]
        path=f"/distribution/batches/{bid}"
        self.assertEqual(actor.get(f"/batches/{bid}")["status"],"DRAFT")
        with self.subTest(case="draft"):
            self.assertIn(path,[r["path"] for r in actor.get("/home")["tasks"]])
        uid=actor.user["id"]
        t=self.query("SELECT tenant_id FROM member WHERE id=%s",uid)[0]["tenant_id"]
        self.db.executemany("INSERT INTO member_change(tenant_id,member_id,reason,created_at) VALUES(%s,%s,%s,UTC_TIMESTAMP(3))",
                            [(t,uid,f"归属变化 {i}") for i in range(205)]+[(t,f.by_no["E001"],"不得出现的范围外变动")])
        home=actor.get("/home")
        actual=self.query("""SELECT COUNT(*) n FROM member_change c JOIN member m ON m.tenant_id=c.tenant_id AND m.id=c.member_id
            WHERE c.tenant_id=%s AND m.department_id=%s AND c.status='OPEN'""",t,dept)[0]["n"]
        self.assertEqual(home["stats"]["changeCount"],actual)
        self.assertEqual(len(home["tasks"]),8)
        self.assertGreaterEqual(home["taskCount"],actual+1)
        all_pages=[]
        for p in range(1,(home["taskCount"]+34)//35+1):
            page=actor.get(f"/tasks?page={p}&size=35")
            self.assertEqual(page["total"],home["taskCount"])
            self.assertLessEqual(len(page["items"]),35)
            all_pages+=page["items"]
        self.assertEqual(len({i["id"] for i in all_pages}),home["taskCount"])
        self.assertEqual(home["tasks"],all_pages[:8])
        self.assertEqual(actor.get("/tasks"),all_pages)
        self.assertNotIn("不得出现的范围外变动",str(all_pages))
        self.assertEqual(sum(i["path"]==path for i in all_pages),1)
        actor.post(f"/batches/{bid}/discard",dict(version=1,reason="验收清单已核对"))
        self.assertNotIn(path,[i["path"] for i in actor.get("/tasks")])

    def test_Q10_personal_deadline_order_and_complete_totals(self):
        f=self.f
        reader=new_member(f,self.admin)
        rid=f.reviewed(f.new_asset(),languages=())
        payload=selected(f,rid,reader.user["id"],policyId=policy(f)[0])
        first=f.launch(dict(payload,hours=2))
        second=f.launch(dict(payload,hours=10,repeat=True,repeatReason="独立期限"))
        home=reader.get("/home")
        self.assertEqual((home["taskCount"],home["stats"]["signCount"]),(2,2))
        for idx,batch in enumerate([first,second],1):
            page=reader.get(f"/tasks?page={idx}&size=1")
            self.assertEqual(page["items"],[home["tasks"][idx-1]])
            expected=inbox_for(reader,batch["id"])["id"]
            self.assertEqual(page["items"][0]["path"],f"/inbox/{expected}/read")

    def test_Q10_batch_page_matches_evidence_and_scopes(self):
        f=self.f
        dept=f.option("departments","DOC")
        regional=new_member(f,self.admin,roles=("SUPERVISOR",),scope=dept)
        both=new_member(f,self.admin,devices=("C200-A","C200-B"))
        rid=f.reviewed(f.new_asset(),languages=())
        rules=selected(f,rid,both.user["id"],f.by_no["E001"],f.by_no["E008"],devices=("C200-A","C200-B"),
                       policyId=policy(f)[0],hours=1)
        bid=f.owner.post("/batches",rules)["id"]
        root=f"/batches/{bid}"
        def verify(actor,expected=None):
            detail=actor.get(root)
            summary=next(b for b in actor.get("/batches?size=100&q="+detail["code"])["items"] if b["id"]==bid)
            self.assertEqual(summary["stats"],detail["obligationStats"])
            self.assertNotIn("rows",summary)
            if expected is not None:
                self.assertEqual(summary["stats"]["candidates"],expected)
            return detail
        verify(f.owner,0)
        pre=f.owner.post(root+"/preview")
        self.assertEqual(pre["stats"]["candidates"],3)
        draft=verify(f.owner,3)
        local=verify(regional,1)
        self.assertEqual(len(local["rows"]),2)
        self.assertEqual(local["stats"]["original"],2)
        path=root+f"/preview?previewId={pre['previewId']}&unit=people&size=1"
        pages=[regional.get(path+f"&page={n}") for n in range(1,4)]
        self.assertEqual([r["memberId"] for p in pages for r in p["items"]],[both.user["id"]]*2)
        self.assertTrue(all(p["stats"]==local["personStats"] and p["total"]==2 for p in pages))
        f.approve(f.submit_batch(draft),confirmGaps=True)
        b=f.batch(bid)
        self.assertEqual(b["stats"]["held"],1)
        verify(regional,1)
        f.read(bid,1)
        self.backdate(bid,61)
        self.db.execute("""UPDATE notice n JOIN inbox_item i ON n.id=i.notice_id AND n.tenant_id=i.tenant_id
            SET n.status='FAILED' WHERE i.batch_id=%s AND i.member_id=%s""",(bid,both.user["id"]))
        result=verify(f.owner,3)
        self.assertEqual(result["stats"]["noticeFailed"],2)
        self.assertGreaterEqual(result["stats"]["overdue"],2)
        self.assertGreaterEqual(result["stats"]["signed"],1)
        verify(f.lead,3)
        check_b.recall(f,b,[r["id"] for r in b["rows"] if r["memberId"]==both.user["id"]],"WRONG_TARGET")
        verify(regional,1)
        f.owner.post(root+"/stop",dict(reason="终止缺译部分"))
        result=verify(f.owner,3)
        self.assertEqual(result["stats"]["cancelled"],1)
        self.assertEqual(result["stats"]["recalled"],2)
        entries=self.query("""SELECT line_no,member_id FROM preview_entry
            WHERE preview_id=%s ORDER BY line_no""",pre["previewId"])
        self.assertEqual([r["member_id"] for r in entries],[r["memberId"] for r in draft["rows"]])

    def test_Q10_batch_scoped_issue_and_progress(self):
        f=self.f
        doc=f.option("departments","DOC")
        region=new_member(f,self.admin,roles=("SUPERVISOR",),scope=doc)
        inside=new_member(f,self.admin)
        outside=new_member(f,self.admin,department=f.option("departments","SERVICE"))
        rid=f.reviewed(f.new_asset(),languages=())
        b=f.launch(selected(f,rid,inside.user["id"],outside.user["id"],policyId=policy(f)[0]))
        root=f"/batches/{b['id']}"
        changed=outside.user["id"]
        self.db.execute("""INSERT INTO issue(tenant_id,batch_id,member_id,type,title,detail,created_at)
            SELECT tenant_id,id,%s,'ERROR','范围外','说明',UTC_TIMESTAMP(3) FROM distribution_batch WHERE id=%s""",
                        (changed,b["id"]))
        issue=self.db.lastrowid
        self.assertEqual(region.get(root)["openIssues"],0)
        update_member(self.admin,changed,departmentId=doc)
        self.assertEqual(f.owner.get(root)["openIssues"],1)
        self.assertEqual(region.get(root)["openIssues"],0)
        self.assertEqual(region.get(f"/issues?batchId={b['id']}")["total"],0)
        region.post(f"/issues/{issue}/resolve",dict(reason="越范围操作"),expected=403)
        version=region.get(root+"/progress")
        self.assertEqual(version,region.get(root+"/progress"))
        self.assertEqual(set(version),{"id","token","status"})
        self.assertEqual(region.get(root)["progressToken"],version["token"])
        self.assertNotIn(str(outside.user["name"]),str(version))
        box=inbox_for(inside,b["id"])
        path=f"/inbox/{box['id']}"
        inside.get(path+"/content",raw=True)
        inside.post(path+"/open")
        self.assertNotEqual(version["token"],region.get(root+"/progress")["token"])
        inside.get(root+"/progress",expected=404)
        update_member(self.admin,inside.user["id"],departmentId=f.option("departments","SERVICE"))
        region.get(root+"/progress",expected=404)

    def metadata(self,aid,**changes):
        a=self.f.owner.get(f"/assets/{aid}")
        return dict({k:a[k] for k in ("code","title","type","categoryId","departmentId","level","tags","summary","version")},**changes)

    def test_AT09_asset_impact_is_bound_to_current_sources(self):
        f=self.f
        aid=f.new_asset()
        root=f"/assets/{aid}"
        data=self.metadata(aid,level="INTERNAL")
        f.owner.post(root,data)
        rid=f.reviewed(aid,languages=())
        initial=f.launch(selected(f,rid,f.by_no["E001"]))
        shared=dict(memberId=f.by_no["E001"],edit=True,comment=True,download=False)
        f.owner.post(root+"/shares",shared)
        data=self.metadata(aid,level="RESTRICTED")
        self.assertEqual(f.owner.post(root,data,expected=409)["code"],"STALE_SNAPSHOT")
        f.person(1).post(root+"/impact",data,expected=403)
        impact=f.owner.post(root+"/impact",data)
        self.assertEqual([x["memberId"] for x in impact["revokedShares"]],[f.by_no["E001"]])
        self.assertEqual(impact["activeDeliveries"],1)
        self.assertEqual(f.person(1).get(root)["id"],aid)
        f.owner.post(root+"/shares",dict(shared,memberId=f.by_no["E002"]))
        f.owner.post(root,dict(data,impactHash=impact["impactHash"]),expected=409)
        self.assertEqual(f.person(1).get(root)["id"],aid)
        fresh=f.owner.post(root+"/impact",data)
        self.assertEqual(len(fresh["revokedShares"]),2)
        saved=f.owner.post(root,dict(data,impactHash=fresh["impactHash"],reason="提升密级"))
        self.assertEqual(saved["revoked"],2)
        f.person(1).get(root,expected=403)
        self.assertTrue(f.read(initial["id"],1)["signedAt"])
        f.owner.post(root,self.metadata(aid,level="INTERNAL"))
        f.person(1).get(root,expected=403)

    def test_AT09_move_routes_newly_ineligible_assignments(self):
        f=self.f
        aid=f.new_asset()
        root=f"/assets/{aid}"
        doc=f.option("departments","DOC")
        dst=f.option("departments","SERVICE")
        translator=new_member(f,self.admin,roles=("TRANSLATOR","REVIEWER"),scope=doc)
        rid=f.reviewed(aid,languages=())
        task=f.owner.post(f"/revisions/{rid}/translations",dict(language="ja",translatorId=translator.user["id"],
              proofreaderId=f.lead.user["id"],dueAt=future(7200)))["id"]
        newer=f.freeze(aid,rid)
        pending=f.owner.post(f"/revisions/{newer}/submit",dict(reviewerId=translator.user["id"]))["id"]
        data=self.metadata(aid,departmentId=dst)
        impact=f.owner.post(root+"/impact",data)
        self.assertEqual([r["id"] for r in impact["reassignTranslations"]],[task])
        self.assertEqual([r["id"] for r in impact["reassignApprovals"]],[pending])
        f.owner.post(root,dict(data,impactHash=impact["impactHash"],reason="归属调整"))
        self.assertFalse(translator.get(f"/translations?id={task}")["items"])
        self.assertIn(pending,[p["id"] for p in self.admin.get("/approvals?tab=reassign")["items"]])
        self.assertIn(f"/translations?task={task}",[x["path"] for x in f.owner.get("/tasks") if x["type"]=="REASSIGN"])
        taskrow=f.owner.get(f"/translations?id={task}")["items"][0]
        f.owner.post(f"/translations/{task}/reassign",dict(version=taskrow["version"],translatorId=f.by_no["translator"],
                     proofreaderId=f.lead.user["id"],dueAt=future(7200),reason="改派"))
        self.assertNotIn(f"/translations?task={task}",[x["path"] for x in f.owner.get("/tasks") if x["type"]=="REASSIGN"])

    def test_AT16_asset_transition_summary_blocks_unfinished_work(self):
        f=self.f
        aid=f.new_asset()
        root=f"/assets/{aid}"
        rid=f.reviewed(aid,languages=())
        f.assign(rid,"ja")
        b=f.launch(selected(f,rid,f.by_no["E001"],f.by_no["E008"]))
        work=f.owner.get(root+"/workload")
        self.assertEqual(work["openTranslations"],1)
        self.assertEqual(work["openBatches"],1)
        self.assertGreater(len(work["activeScopes"]),0)
        self.assertFalse(work["canArchive"])
        f.person(1).get(root+"/workload",expected=403)
        f.owner.post(root+"/archive",dict(reason="不可归档"),expected=400)
        self.assertEqual(f.batch(b["id"])["stats"]["active"],1)

    def test_BT10_nonrecipient_does_not_reset_approval_but_eligibility_still_does(self):
        f=self.f
        included=new_member(f,self.admin)
        excluded=new_member(f,self.admin)
        aid=f.new_asset()
        rev=f.reviewed(aid,languages=())
        uid,skip=included.user["id"],excluded.user["id"]
        rules=selected(f,rev,uid,skip,policyId=policy(f)[0],excludeIds=[skip])
        draft=f.preview(rules)
        assert_stats(draft,ready=1,excluded=1)
        pid=f.submit_batch(draft)
        update_member(self.admin,skip,language="ja",deviceIds=[f.option("devices","C200-A")],managerId=None)
        self.assertEqual(f.approve(pid)["status"],"APPROVED")
        live=f.batch(draft["id"])
        assert_stats(live,active=1,excluded=1)
        self.assertEqual([r["memberId"] for r in live["rows"] if r["access"]=="ACTIVE"],[uid])
        rev=f.reviewed(f.new_asset(),languages=())
        draft=f.preview(dict(rules,revisionId=rev))
        pid=f.submit_batch(draft)
        update_member(self.admin,uid,language="ja")
        self.assertEqual(f.approve(pid)["status"],"STALE")
        self.assertEqual(self.query("SELECT id FROM delivery WHERE batch_id=%s",draft["id"]),())

    def test_BT13_retry_must_recheck_approved_asset_scope(self):
        from check_recovery import trigger
        f=self.f
        aid=f.new_asset()
        rid=f.reviewed(aid,languages=())
        draft=f.preview(selected(f,rid,f.by_no["E001"]))
        bid=draft["id"]
        with trigger(self.db,"inbox_item","INSERT",f"NEW.batch_id={bid}"):
            f.approve(f.submit_batch(draft))
            failed=f.batch(bid)
            assert_stats(failed,failed=1)
        root=f"/assets/{aid}"
        data=self.metadata(aid,departmentId=f.option("departments","SERVICE"))
        impact=f.owner.post(root+"/impact",data)
        f.owner.post(root,dict(data,reason="归属变化",impactHash=impact["impactHash"]))
        response=f.owner.post(f"/batches/{bid}/retry",dict(rowIds=check_b.row_ids(failed),type="DELIVERY"))
        self.assertEqual(response["count"],0)
        self.assertFalse(f.batch(bid)["rows"][0]["canRetry"])
        self.assertEqual(len(self.query("SELECT id FROM inbox_item WHERE batch_id=%s",bid)),0)

    def test_Q10_async_preview_is_resumable_scoped_and_idempotent(self):
        f=self.f
        rid=f.reviewed(f.new_asset(),languages=())
        rules=selected(f,rid,f.by_no["E001"],f.by_no["E008"])
        created=f.owner.post("/batches",rules)
        bid=created["id"]
        root=f"/batches/{bid}"
        key=uuid4().hex
        request=dict(background=True,version=created["version"])
        task=f.owner.post(root+"/preview",request,key=key)
        self.assertIn("jobId",task)
        self.assertEqual(task,f.owner.post(root+"/preview",request,key=key))
        path=root+f"/preview-jobs/{task['jobId']}"
        f.person(1).get(path,expected=404)
        f.lead.get(path,expected=403)
        done=until(lambda:f.owner.get(path),lambda j:j["status"]=="READY")
        self.assertEqual(done["candidates"],2)
        self.assertEqual(done["id"],task["jobId"])
        for _ in range(3):
            current=f.owner.get(root)
            self.assertEqual(current["previewJob"],done)
            self.assertEqual(current["previewId"],done["previewId"])
            self.assertTrue(current["canSubmit"])
        for table in ("preview_job","impact_preview","delivery","batch_member"):
            n=self.query(f"SELECT COUNT(*) n FROM {table} WHERE batch_id=%s",bid)[0]["n"]
            self.assertEqual(n,{"preview_job":1,"impact_preview":1,"delivery":0,"batch_member":2}[table])
        f.owner.post(root,dict(rules,version=created["version"],title="另一个方案"))
        f.owner.post(root+"/preview",request,expected=409)
        self.assertIsNone(f.owner.get(root).get("previewJob"))
        self.assertEqual(f.owner.get(path)["status"],"STALE")

    def test_BT04_policy_draft_validation_usage_and_retained_schedule(self):
        f=self.f
        doc=f.option("departments","DOC")
        data=dict(name="受控模板"+f.run_id,required=True,hours=48,allowDownload=False,partial=True,description="维护流程")
        f.owner.post("/policies",data,expected=400)
        draft=f.owner.post("/policies",dict(data,draft=True))
        self.assertEqual(draft["status"],"DRAFT")
        rid=f.reviewed(f.new_asset(),languages=())
        employee=new_member(f,self.admin)
        sel=selected(f,rid,employee.user["id"],policyId=draft["id"])
        f.owner.post("/batches",sel,expected=400)
        path=f"/policies/{draft['id']}"
        body=dict(data,departmentId=doc,rowVersion=draft["rowVersion"])
        self.assertTrue(f.owner.post(path+"/validate",body)["valid"])
        saved=f.owner.post(path,dict(body,draft=True))
        f.owner.post(path,body,expected=409)
        enabled=f.owner.post(path,dict(body,rowVersion=saved["rowVersion"]))
        self.assertEqual(enabled["status"],"ACTIVE")
        self.assertEqual(draft["id"],enabled["id"])
        change=dict(body,name=data["name"]+"新版",draft=True,allowDownload=True,rowVersion=enabled["rowVersion"])
        nextv=f.owner.post(path,change)
        self.assertEqual(nextv["version"],2)
        self.assertNotEqual(nextv["id"],draft["id"])
        first=f.preview(sel)
        self.assertEqual(first["policyVersion"],1)
        usage=f.owner.get(path+"/usage")
        self.assertEqual([b["id"] for b in usage["pending"]],[first["id"]])
        self.assertEqual(usage["total"],1)
        second=f.owner.post("/batches",sel)
        f.owner.post(path+"/disable",dict(reason="范围调整",impactHash=usage["impactHash"]),expected=409)
        self.assertEqual(f.owner.get(f"/batches/{second['id']}")["status"],"DRAFT")
        approval=f.submit_batch(first)
        current=f.owner.get(path+"/usage")
        self.assertEqual(current["total"],2)
        f.owner.post(path+"/disable",dict(reason="范围调整",impactHash=current["impactHash"]))
        f.owner.post("/batches",sel,expected=400)
        self.assertEqual(f.approve(approval)["status"],"APPROVED")
        assert_stats(f.batch(first["id"]),delivered=1)
        self.assertEqual(f.owner.get(path+"/usage")["total"],2)
        f.person(1).get(path+"/usage",expected=403)
        self.assertEqual(f.owner.post(f"/policies/{nextv['id']}",dict(change,draft=False,
            rowVersion=nextv["rowVersion"]))["status"],"ACTIVE")
        self.assertFalse(f.batch(first["id"])["allowDownload"])

    def test_AT04_role_definition_changes_require_member_impact(self):
        f,admin=self.f,self.admin
        code="QA"+f.run_id.upper()
        role=admin.post("/roles",dict(code=code,name="部门复核",permissions=["review"]))
        root=f"/roles/{role['id']}"
        doc=f.option("departments","DOC")
        user=new_member(f,admin,roles=(code,),scope=doc)
        state=next(r for r in admin.get("/roles") if r["code"]==code)
        self.assertEqual(state["memberCount"],1)
        self.assertEqual([m["id"] for m in admin.get(root+"/members")["items"]],[user.user["id"]])
        f.owner.get(root+"/members",expected=403)
        user.post(root+"/impact",dict(name="自助提权",permissions=["org"]),expected=403)
        payload=dict(name="部门维护",code=code,permissions=["review","org"],version=state["version"])
        admin.post(root+"/impact",dict(payload,permissions=["review","audit"]),expected=400)
        admin.post(root+"/impact",dict(payload,permissions=["admin"]),expected=400)
        builtin=next(r for r in admin.get("/roles") if r["code"]=="OWNER")
        admin.post(f"/roles/{builtin['id']}/impact",dict(payload,code="OWNER"),expected=400)
        impact=admin.post(root+"/impact",payload)
        self.assertEqual(impact["added"],["org"])
        self.assertEqual(impact["removed"],[])
        self.assertEqual(impact["affectedMembers"],1)
        self.assertEqual([d["id"] for d in impact["departments"]],[doc])
        user.get("/members",expected=403)
        second=new_member(f,admin,roles=(code,),scope=doc)
        proposed=dict(payload,reason="部门维护工作",impactHash=impact["impactHash"])
        admin.post(root,proposed,expected=409)
        latest=admin.post(root+"/impact",payload)
        self.assertEqual(latest["affectedMembers"],2)
        key=uuid4().hex
        save=dict(proposed,impactHash=latest["impactHash"])
        success=admin.post(root,save,key=key)
        self.assertEqual(admin.post(root,save,key=key),success)
        self.assertEqual(success["version"],state["version"]+1)
        self.assertEqual({u["departmentId"] for u in user.get("/members")["items"]},{doc})
        admin.post(root,save,expected=409)
        revoke=dict(payload,version=success["version"],permissions=["review"])
        confirm=admin.post(root+"/impact",revoke)
        self.assertEqual(confirm["removed"],["org"])
        admin.post(root,dict(revoke,impactHash=confirm["impactHash"],reason="临时任务结束"))
        second.get("/members",expected=403)

    def test_AT04_old_role_form_cannot_bypass_impact(self):
        member=new_member(self.f,self.admin)
        url=f"/members/{member.user['id']}/roles"
        self.admin.post(url,dict(roles=["ADMIN"],reason="不可跳过复核"),expected=409)
        self.assertNotIn("admin",member.get("/me")["permissions"])

    def test_AT08_explain_separates_workspace_and_formal_sources(self):
        f,admin=self.f,self.admin
        aid,info=check_a.asset(f.owner,f.opts,f.run_id)
        rid=f.reviewed(aid,languages=())
        uid=f.by_no["E001"]
        path=f"/members/{uid}/access"
        url=f"{path}?revisionId={rid}&action="
        options=admin.get(path+"/revisions?q="+info["code"])
        self.assertEqual([r["id"] for r in options["items"]],[rid])
        self.assertNotIn("title",options["items"][0])
        f.person(1).get(url+"WORK_READ",expected=403)
        f.owner.get(path+"/revisions",expected=403)
        Client("region").get(url+"FORMAL_READ",expected=403)
        Client("admin","COAST").get(url+"WORK_READ",expected=404)
        admin.get(url+"PRETEND",expected=400)
        self.assertFalse(admin.get(url+"WORK_READ")["allowed"])
        share=f.owner.post(f"/assets/{aid}/shares",dict(memberId=uid,comment=True,edit=False,download=False))
        self.assertTrue(admin.get(url+"WORK_READ")["allowed"])
        self.assertTrue(admin.get(url+"COMMENT")["allowed"])
        for action in ("SOURCE_DOWNLOAD","EDIT","FORMAL_READ"):
            self.assertFalse(admin.get(url+action)["allowed"])
        batch=f.launch(selected(f,rid,uid))
        f.owner.post(f"/shares/{share['id']}/revoke",dict(reason="工作区结束"))
        self.assertFalse(admin.get(url+"WORK_READ")["allowed"])
        result=admin.get(url+"FORMAL_READ")
        self.assertTrue(result["allowed"])
        self.assertEqual(result["formal"][0]["batchId"],batch["id"])
        self.assertFalse(result["formal"][0]["canVisit"])
        self.assertEqual(result["share"]["status"],"REVOKED")
        for hidden in ("fileId","fileHash","changeNote","title","servedScope","readingId","sourceId"):
            self.assertNotIn("'"+hidden+"'",str(result))
        self.assertFalse(admin.get(url+"FORMAL_DOWNLOAD")["allowed"])
        self.assertIsNone(f.inbox(batch["id"],1).get("openedAt"))
        root=f"/batches/{batch['id']}/recall"
        body=dict(type="WRONG_TARGET",rowIds=check_b.row_ids(batch))
        impact=f.owner.post(root+"-preview",body)
        f.owner.post(root,dict(body,previewId=impact["id"],reason="纠正发放"))
        self.assertFalse(admin.get(url+"FORMAL_READ")["allowed"])

    def test_AT04_access_explanation_checks_scope_and_member_history(self):
        f,admin=self.f,self.admin
        aid=f.new_asset()
        rid=f.freeze(aid)
        dept=f.option("departments","DOC")
        user=new_member(f,admin,roles=("REVIEWER",),scope=dept)
        uid=user.user["id"]
        path=f"/members/{uid}"
        url=path+f"/access?revisionId={rid}&action=WORK_READ"
        self.assertFalse(admin.get(url)["allowed"])
        f.owner.post(f"/revisions/{rid}/submit",dict(reviewerId=uid))
        self.assertTrue(admin.get(url)["allowed"])
        set_roles(admin,uid,["REVIEWER"],"改为服务部",scope=f.option("departments","SERVICE"))
        result=admin.get(url)
        self.assertFalse(result["allowed"])
        self.assertFalse(result["roles"][0]["coversAsset"])
        regional=Client("region")
        regional.get(path+"/history",expected=403)
        user.get(path+"/history",expected=403)
        self.assertIn("改为服务部",str(admin.get(path+"/history?size=1")["items"]))
        self.assertGreater(admin.get(path+"/history")["total"],1)
        admin.post(path+"/status",dict(action="DISABLE",reason="暂停账号"))
        self.assertFalse(admin.get(url)["active"])
        self.assertFalse(admin.get(url)["allowed"])

    def test_BT03_old_translation_is_only_a_controlled_reference(self):
        f=self.f
        asset=f.new_asset()
        prev=f.reviewed(asset,languages=("en",))
        old=f.owner.get(f"/assets/{asset}")["revisions"][0]["translations"][0]
        rev=f.reviewed(asset,prev,languages=())
        path=f"/revisions/{rev}/translations"
        translator=new_member(f,self.admin,roles=("TRANSLATOR",))
        assign=dict(language="en",translatorId=translator.user["id"],proofreaderId=f.lead.user["id"],
            dueAt=future(7200),referenceTaskId=old["id"],referenceNumber=old["number"])
        f.owner.post(path,dict(assign,language="ja"),expected=400)
        other=f.reviewed(f.new_asset(),languages=())
        f.owner.post(f"/revisions/{other}/translations",assign,expected=400)
        f.owner.post(path,dict(assign,referenceNumber=old["number"]+1),expected=409)
        tid=f.owner.post(path,assign)["id"]
        info=translator.get(f"/translations?id={tid}")["items"][0]
        self.assertEqual((info["status"],info["number"],info["referenceRevisionNo"]),("OPEN",0,1))
        fid=info["draft"]["id"]
        self.assertEqual(fid,old["reading"]["id"])
        self.assertIsNone(info.get("reading"))
        link=f"/files/{fid}/content?revisionId={rev}&purpose=TRANSLATION"
        translator.get(link,raw=True)
        f.lead.get(link,expected=403)
        f.translator.get(link,expected=403)
        self.assertEqual(self.query("SELECT COUNT(*) n FROM approval WHERE type='TRANSLATION' AND target_id=%s",tid)[0]["n"],0)
        pid=translator.post(f"/translations/{tid}/submit",dict(fileId=fid,note="逐项核对本版",version=info["version"]))["id"]
        self.assertEqual(translator.get(f"/translations?id={tid}")["items"][0]["status"],"REVIEW")
        self.assertEqual(f.approve(pid)["status"],"APPROVED")
        later=f.reviewed(asset,rev,languages=())
        follow=f.owner.post(f"/revisions/{later}/translations",assign)["id"]
        draft=translator.get(f"/translations?id={follow}")["items"][0]
        disable=f"/assets/{asset}/files/{fid}/disable"
        params=dict(revisionId=prev,language="en")
        impact=f.owner.post(disable+"-preview",params)
        f.owner.post(disable,dict(params,previewId=impact["id"],reason="旧稿内容错误"))
        translator.get(f"/files/{fid}/content?revisionId={later}&purpose=TRANSLATION",expected=403)
        self.assertFalse(translator.get(f"/translations?id={follow}")["items"][0].get("draft"))
        translator.post(f"/translations/{follow}/submit",dict(fileId=fid,version=draft["version"]),expected=409)
        replacement=check_a.upload(translator)
        body=dict(fileId=replacement,version=draft["version"])
        translator.post(f"/translations/{follow}/draft",body)
        translator.post(f"/translations/{follow}/draft",body,expected=409)
        translator.get(link,raw=True)  # the other revision was independently proofread

    def test_BT17_issue_assignment_append_and_close_are_independent_of_receipts(self):
        f=self.f
        rid=f.reviewed(f.new_asset(),languages=())
        actor=f.person(1)
        batch=f.launch(selected(f,rid,actor.user["id"]))
        bid=batch["id"]
        entry=f"/inbox/{f.inbox(bid,1)['id']}"
        opened=actor.post(entry+"/issue",dict(type="DEVICE",detail="服务设备范围有疑问"))
        ticket=opened["id"]
        path=f"/issues/{ticket}"
        listing=f"/issues?issueId={ticket}&type=DEVICE&batchId={bid}"
        row=f.owner.get(listing)["items"][0]
        self.assertEqual((row["version"],row["status"]),(1,"OPEN"))
        self.assertEqual(f.owner.get(listing+"&assigneeId="+str(f.lead.user["id"]))["total"],0)
        candidates=f.owner.get(path+"/handling")["candidates"]
        self.assertIn(f.lead.user["id"],[m["id"] for m in candidates])
        self.assertNotIn(actor.user["id"],[m["id"] for m in candidates])
        actor.get(path+"/handling",expected=403)
        Client("admin","COAST").get(path+"/handling",expected=404)
        accept=dict(version=1,reason="核对机型",dueAt=future(3600))
        key=uuid4().hex
        first=f.owner.post(path+"/accept",accept,key=key)
        self.assertEqual(first,f.owner.post(path+"/accept",accept,key=key))
        self.assertEqual(first["status"],"PROCESSING")
        self.assertEqual(f.owner.get(f"/batches/{bid}")["openIssues"],1)
        self.assertTrue(any(t["type"]=="ISSUE" and t["path"].endswith("="+str(ticket)) for t in f.owner.get("/tasks")))
        self.assertEqual(f.owner.get(listing+"&overdue=true")["total"],0)
        self.db.execute("UPDATE issue SET due_at=UTC_TIMESTAMP(3)-INTERVAL 1 MINUTE WHERE id=%s",(ticket,))
        self.assertEqual(f.owner.get(listing+"&overdue=true")["total"],1)
        extra=actor.post(entry+"/issue",dict(type="DEVICE",detail="补充我的设备信息"))
        self.assertEqual((extra["id"],extra["status"]),(ticket,"PROCESSING"))
        self.assertFalse(actor.get(entry).get("signedAt"))
        self.assertEqual(actor.get(entry)["issues"][0]["assignee"],f.owner.user["name"])
        current=f.owner.get(listing)["items"][0]
        self.assertIn("补充我的设备信息",current["detail"])
        transfer=dict(version=first["version"],assigneeId=f.lead.user["id"],reason="请售后复核",dueAt=future(3600))
        f.owner.post(path+"/transfer",transfer,expected=409)
        transfer["version"]=current["version"]
        f.owner.post(path+"/transfer",dict(transfer,assigneeId=actor.user["id"]),expected=400)
        moved=f.owner.post(path+"/transfer",transfer)
        f.owner.post(path+"/resolve",dict(version=moved["version"],reason="不可代处理"),expected=403)
        f.lead.post(path+"/resolve",dict(reason="未复核版本"),expected=409)
        f.read(bid,1)
        f.owner.post(f"/batches/{bid}/close",dict(exception=False),expected=400)
        resolved=f.lead.post(path+"/resolve",dict(version=moved["version"],reason="核实后可用"))
        self.assertEqual(resolved["status"],"RESOLVED")
        self.assertEqual(f.owner.get(f"/batches/{bid}")["openIssues"],0)
        f.owner.post(path+"/close",dict(version=resolved["version"],reason=""),expected=400)
        closed=f.owner.post(path+"/close",dict(version=resolved["version"],reason="复核结果无误"))
        self.assertEqual(closed["status"],"CLOSED")
        self.assertEqual(actor.get(entry)["issues"][0]["resolution"],"核实后可用")
        self.assertNotIn("closeReason",actor.get(entry)["issues"][0])
        self.assertGreaterEqual(len(f.owner.get(path+"/handling")["events"]),4)
        self.assertEqual(f.owner.get(listing+"&status=CLOSED")["total"],1)
        self.assertEqual(f.owner.get(f"/batches/{bid}")["stats"]["signed"],1)
        f.owner.post(f"/batches/{bid}/close",dict(exception=False))
        self.assertEqual(self.query("SELECT COUNT(*) n FROM notice WHERE unique_key=%s",f"resolve:{ticket}")[0]["n"],1)

    def test_BT04_multi_policy_constrains_batch_and_keeps_original_authority(self):
        f,admin=self.f,self.admin
        hq,doc,ops,service=[f.option("departments",key) for key in ("HQ","DOC","OPS","SERVICE")]
        eng,editor,sales=[f.option("jobs",key) for key in ("ENGINEER","EDITOR","SALES")]
        china,japan,eu=[f.option("regions",key) for key in ("CN","JP","EU")]
        model=f.option("devices","C200-B")
        reader=new_member(f,admin)
        other=new_member(f,admin,job="EDITOR",department=ops)
        skip=new_member(f,admin)
        # Keep the canonical SERVICE population untouched for the independent B-031 examples.
        named=new_member(f,admin,department=hq)
        uid,second,excluded,special=[p.user["id"] for p in (reader,other,skip,named)]
        group=dict(departmentIds=[ops,doc,doc],includeChildren=False,memberIds=[special],excludeIds=[excluded],
                   jobIds=[editor,eng],regionIds=[china,japan],deviceIds=[model])
        payload=dict(name="复合模板"+f.run_id,departmentId=hq,required=True,hours=48,partial=True,allowDownload=False,
                     audience=group)
        f.owner.post("/policies/validate",dict(payload,audience={}),expected=400)
        f.owner.post("/policies/validate",dict(payload,audience=dict(group,memberIds=[999999])),expected=403)
        f.owner.post("/policies/validate",dict(payload,audience=dict(group,regionIds=[model])),expected=400)
        f.owner.post("/policies/validate",dict(payload,audience=dict(group,memberIds=[special],excludeIds=[special])),expected=400)
        pid=f.owner.post("/policies",payload)["id"]
        stored=next(p for p in f.owner.get("/policies") if p["id"]==pid)
        self.assertEqual(stored["audience"]["departmentIds"],sorted((ops,doc)))
        self.assertEqual(stored["audience"]["excludeIds"],[excluded])
        rid=f.reviewed(f.new_asset(),languages=())
        rules=selected(f,rid,uid,second,excluded,special,policyId=pid,excludeIds=[excluded],
                       jobIds=[eng,editor],regionIds=[china],includeChildren=False)
        for change in (dict(jobIds=[]),dict(jobIds=[sales]),dict(regionIds=[]),dict(regionIds=[eu]),
                       dict(excludeIds=[]),dict(memberIds=[f.by_no["E001"]]),dict(departmentIds=[service]),
                       dict(departmentIds=[hq])):
            with self.subTest(change=change):
                f.owner.post("/batches",dict(rules,**change),expected=400)
        first=f.launch(rules)
        assert_stats(first,delivered=3,excluded=1)
        self.assertFalse(any(row["batchId"]==first["id"] for row in skip.get("/inbox")["items"]))
        f.owner.post(f"/policies/{pid}",dict(payload,audience=dict(group,departmentIds=[doc],memberIds=[]),
            rowVersion=stored["rowVersion"]))
        self.assertEqual(inbox_for(other,first["id"])["access"],"ACTIVE")
        update_member(admin,second,departmentId=hq)
        update_member(admin,special,regionId=eu)
        self.assertEqual(inbox_for(other,first["id"])["access"],"REVOKED")
        self.assertEqual(inbox_for(named,first["id"])["access"],"REVOKED")
        self.assertEqual(inbox_for(reader,first["id"])["access"],"ACTIVE")

    def test_BT05_named_only_policy_and_region_dictionary_guard(self):
        f,admin=self.f,self.admin
        doc=f.option("departments","DOC")
        one,two=new_member(f,admin),new_member(f,admin)
        uid=one.user["id"]
        args=dict(code="R"+uuid4().hex[:10],name="测试地区"+uuid4().hex[:6],active=True)
        region=admin.post("/dict/regions",args)["id"]
        group=dict(departmentIds=[],memberIds=[uid],regionIds=[f.option("regions","CN"),region])
        payload=dict(name="指定人员"+f.run_id,departmentId=doc,partial=True,hours=48,required=True,audience=group)
        pid=f.owner.post("/policies",payload)["id"]
        off=dict(args,active=False,reason="核查地区引用")
        self.assertTrue(admin.post(f"/dict/regions/{region}/impact",off)["blockers"])
        rid=f.reviewed(f.new_asset(),languages=())
        rules=selected(f,rid,uid,regionIds=[f.option("regions","CN")],policyId=pid)
        f.owner.post("/batches",dict(rules,memberIds=[two.user["id"]]),expected=400)
        f.owner.post("/batches",dict(rules,departmentIds=[doc]),expected=400)
        picked=f.launch(rules)
        assert_stats(picked,delivered=1)
        update_member(admin,uid,departmentId=f.option("departments","OPS"))
        self.assertEqual(inbox_for(one,picked["id"])["access"],"REVOKED")

    def test_BT04_scoped_policy_list_and_discarded_draft_version(self):
        f,admin=self.f,self.admin
        doc=f.option("departments","DOC")
        sender=new_member(f,admin,roles=("DISTRIBUTOR",),scope=doc)
        person=new_member(f,admin)
        data=dict(name="局部策略"+f.run_id,departmentId=doc,partial=True,hours=48,required=True,
                  audience=dict(departmentIds=[doc],memberIds=[person.user["id"]]))
        key=uuid4().hex
        saved=sender.post("/policies",data,key=key)
        path=f"/policies/{saved['id']}"
        self.assertIn(saved["id"],[p["id"] for p in sender.get("/policies")])
        next_draft=sender.post(path,dict(data,rowVersion=saved["rowVersion"],draft=True))
        draft_url=f"/policies/{next_draft['id']}"
        impact=sender.get(draft_url+"/usage")
        sender.post(draft_url+"/disable",dict(reason="作废新版",impactHash=impact["impactHash"]))
        replacement=sender.post(path,dict(data,rowVersion=saved["rowVersion"],draft=True))
        self.assertEqual(replacement["version"],3)
        update_member(admin,person.user["id"],departmentId=f.option("departments","OPS"))
        self.assertNotIn(saved["id"],[p["id"] for p in sender.get("/policies")])
        sender.get(path+"/usage",expected=403)
        sender.post("/policies",data,key=key,expected=403)
        sender.post("/policies/validate",data,expected=403)

    def test_BT35_paused_device_keeps_old_entry_and_held_evidence(self):
        f=self.f
        asset=f.new_asset()
        people=[f.by_no[n] for n in ("E001","E006","E008")]
        old=f.reviewed(asset,languages=("en","ja"))
        initial=f.launch(selected(f,old,*people))
        assert_stats(initial,active=3)
        rid=f.reviewed(asset,old,languages=("en",))
        draft=f.preview(selected(f,rid,*people,startsAt=future(7)))
        bid=draft["id"]
        f.approve(f.submit_batch(draft),confirmGaps=True)
        rev=next(r for r in f.owner.get(f"/assets/{asset}")["revisions"] if r["id"]==rid)
        tr=next(row for row in rev["translations"] if row["language"]=="en")
        path=f"/assets/{asset}/files/{tr['reading']['id']}/disable"
        payload=dict(revisionId=rid,language="en")
        pre=f.owner.post(path+"-preview",payload)
        why="切换前停用英文阅读件"
        f.owner.post(path,dict(payload,reason=why,previewId=pre["id"]))
        final=f.batch(bid)
        assert_stats(final,delivered=0,active=0,failed=2,held=1)
        assert_stats(f.batch(initial["id"]),active=3,replaced=0)
        self.assertIsNone(self.query("SELECT activated_at FROM distribution_batch WHERE id=%s",bid)[0]["activated_at"])
        self.assertEqual(self.query("SELECT reason FROM delivery WHERE batch_id=%s AND language='en'",bid)[0]["reason"],why)
        self.assertFalse(any(r["canRetry"] for r in final["rows"]))

    def test_AT04_audit_requires_explicit_enterprise_scope(self):
        f,admin=self.f,self.admin
        code="LOG"+f.run_id.upper()
        doc=f.option("departments","DOC")
        role=admin.post("/roles",dict(code=code,name="审计范围验证",permissions=["org","audit"]))
        member=new_member(f,admin)
        uid=member.user["id"]
        path=f"/members/{uid}/roles"
        admin.post(path+"/preview",dict(baseline=admin.get(path)["baseline"],
            grants=[dict(code=code,scopeId=doc)],reason="局部不可获取完整日志"),expected=400)
        set_roles(admin,uid,[code],"明确授予企业审计权限")
        self.assertTrue(member.get("/audit")["items"])
        self.db.execute("UPDATE role_grant SET scope_id=%s WHERE member_id=%s AND role_id=%s",(doc,uid,role["id"]))
        member.get("/audit",expected=403)
        self.assertTrue(member.get("/members")["items"])
        self.assertNotIn("audit",member.get("/me")["permissions"])
        set_roles(admin,uid,[],"清理旧授权")

    def restricted(self):
        f = self.f
        dept = f.option("departments", "DOC")
        reader = new_member(f, self.admin, department=dept)
        pid = f.owner.post("/policies", dict(name="Scope-"+f.run_id, departmentId=dept,
                          required=True, allowDownload=False, partial=True, hours=48))["id"]
        rid = f.reviewed(f.new_asset(), languages=())
        return reader, selected(f, rid, reader.user["id"], policyId=pid)

    def test_BT10_name_change_keeps_snapshot_and_identity(self):
        f = self.f
        person = new_member(f, self.admin)
        rid = f.reviewed(f.new_asset(), languages=())
        batch = f.preview(selected(f, rid, person.user["id"], policyId=policy(f)[0]))
        approval = f.submit_batch(batch)
        old = batch["rows"][0]["name"]
        update_member(self.admin, person.user["id"], name="变更显示名")
        self.assertEqual(f.approve(approval)["status"], "APPROVED")
        after = f.batch(batch["id"])
        assert_stats(after, delivered=1)
        self.assertEqual(after["rows"][0]["name"], old)

    def test_BT10_empty_device_does_not_switch_when_other_device_proceeds(self):
        f = self.f
        asset = f.new_asset()
        a, b = f.by_no["E010"], f.by_no["E001"]
        devices = ("C200-A", "C200-B")
        prev = f.reviewed(asset, languages=())
        before = f.launch(selected(f, prev, a, b, devices=devices))
        assert_stats(before, active=2)
        v = f.reviewed(asset, prev, languages=())
        draft = f.preview(selected(f, v, a, b, devices=devices, startsAt=future(6)))
        f.approve(f.submit_batch(draft))
        original = self.admin.get(f"/members/{b}")
        try:
            update_member(self.admin, b, deviceIds=[f.option("devices", "C200-A")])
            result = f.batch(draft["id"])
            assert_stats(result, delivered=1, cancelled=1)
            actual = {r["device_id"]: r["revision_id"] for r in self.query(
                "SELECT device_id,revision_id FROM revision_scope WHERE asset_id=%s", asset)}
            self.assertEqual(actual, {f.option("devices", "C200-A"): v, f.option("devices", "C200-B"): prev})
        finally:
            update_member(self.admin, b, deviceIds=original["deviceIds"])

    def test_BT10_named_employee_must_still_satisfy_policy_at_activation(self):
        f = self.f
        person, rules = self.restricted()
        other = new_member(f, self.admin)
        rules["memberIds"].append(other.user["id"])
        draft = f.preview(dict(rules, startsAt=future(6)))
        f.approve(f.submit_batch(draft))
        update_member(self.admin, person.user["id"], departmentId=f.option("departments", "OPS"))
        self.assertEqual(f.batch(draft["id"], False)["status"], "SCHEDULED")
        batch = f.batch(draft["id"])
        assert_stats(batch, original=2, current=1, cancelled=1, delivered=1)
        self.assertEqual(inbox_for(other, batch["id"])["access"], "ACTIVE")
        self.assertFalse(any(i["batchId"] == draft["id"] for i in person.get("/inbox")["items"]))

    def test_BT24_move_revokes_only_out_of_policy_source(self):
        f = self.f
        person, rules = self.restricted()
        first = f.launch(rules)
        second = f.launch(dict(rules, policyId=policy(f)[0], repeat=True, repeatReason="独立来源"))
        assert_stats(second, active=1)
        path = "/inbox/"+str(inbox_for(person, first["id"])["id"])
        keep = "/inbox/"+str(inbox_for(person, second["id"])["id"])
        update_member(self.admin, person.user["id"], departmentId=f.option("departments", "OPS"))
        self.assertEqual(person.get(path)["access"], "REVOKED")
        person.get(path+"/content", expected=409)
        self.assertTrue(person.get(keep+"/content", raw=True).content)
        assert_stats(f.batch(first["id"]), active=0)
        f.owner.post("/batches", rules, expected=400)

    def test_BT31_excluded_old_holder_cannot_disappear_from_switch(self):
        f = self.f
        asset = f.new_asset()
        prev = f.reviewed(asset, devices=("C200-B",))
        before = f.launch(f.rules(prev))
        assert_stats(before, active=9)
        v = f.reviewed(asset, prev, devices=("C200-B",))
        who = f.by_no["E001"]
        draft = f.preview(f.rules(v, excludeIds=[who]))
        self.assertFalse(draft["canSubmit"])
        row = next(r for r in draft["rows"] if r["memberId"] == who)
        self.assertEqual((row["result"], row["previous"], row["gap"]), ("BLOCK", "V1", True))
        self.assertTrue(row["retiring"])
        assert_stats(draft, retiredLinks=9, blocked=1, gaps=1)
        error = f.owner.post(f"/batches/{draft['id']}/submit", dict(previewId=draft["previewId"],
                             reviewerId=f.lead.user["id"], confirmGaps=True), expected=409)
        self.assertEqual(error["code"], "PREVIEW_BLOCKED")
        assert_stats(f.batch(before["id"]), active=9)
        narrow = f.preview(selected(f, v, f.by_no["E002"]))
        self.assertFalse(narrow["canSubmit"])
        self.assertEqual(len(narrow["impact"]["external"]), 8)

    def test_BT31_new_old_source_after_approval_is_not_silently_replaced(self):
        f = self.f
        asset = f.new_asset()
        prev = f.reviewed(asset, languages=())
        one, two = f.by_no["E001"], f.by_no["E002"]
        old = f.launch(selected(f, prev, one))
        v = f.reviewed(asset, prev, devices=("C200-B",), languages=())
        draft = f.preview(selected(f, v, one, two, startsAt=future(7)))
        f.approve(f.submit_batch(draft))
        added = f.launch(selected(f, prev, two))
        assert_stats(added, active=1)
        self.assertEqual(f.batch(draft["id"], False)["status"], "SCHEDULED")
        assert_stats(f.batch(draft["id"]), delivered=0, failed=2)
        assert_stats(f.batch(old["id"]), active=1)
        assert_stats(f.batch(added["id"]), active=1)

    def test_BT23_past_download_after_replacement_still_needs_disposal(self):
        f = self.f
        asset = f.new_asset()
        prev = f.reviewed(asset, devices=("C200-B",), languages=("en",))
        pid = policy(f, download=True)[0]
        people = [f.by_no["E006"], f.by_no["E007"]]
        old = f.launch(selected(f, prev, *people, policyId=pid, allowDownload=True))
        bid = old["id"]
        path = f"/inbox/{f.inbox(bid, 6)['id']}"
        self.assertTrue(f.person(6).get(path+"/content?download=true", raw=True).content)
        for i in (6, 7):
            f.read(bid, i)
        f.owner.post(f"/batches/{bid}/close", {"exception": False})
        tr = f.owner.get(f"/assets/{asset}")["revisions"][0]["translations"][0]
        url = f"/assets/{asset}/files/{tr['reading']['id']}/disable"
        args = {"revisionId": prev, "language": "en"}
        original = f.owner.post(url+"-preview", args)
        self.assertEqual((original["downloaded"], original["signed"]), (1, 2))
        new = f.reviewed(asset, prev, devices=("C200-B",), languages=("en",))
        current = f.launch(selected(f, new, *people, policyId=pid, allowDownload=True))
        assert_stats(f.batch(bid), signed=2, downloaded=1, active=0, replaced=2)
        f.owner.post(url, dict(args, previewId=original["id"], reason="已过期影响预览"), expected=409)
        p = f.owner.post(url+"-preview", args)
        self.assertEqual((p["count"], p["downloaded"], p["signed"]), (2, 1, 2))
        self.assertEqual(p["historical"], 2)
        request = dict(args, previewId=p["id"], reason="旧译本纠错")
        key = str(uuid4())
        done = f.owner.post(url, request, key=key)
        self.assertEqual(done, f.owner.post(url, request, key=key))
        copies = self.query("SELECT id FROM issue WHERE recall_id=%s AND type='COPY'", done["id"])
        self.assertEqual(len(copies), 1)
        internal = self.query("SELECT id,version,type FROM issue WHERE recall_id=%s",done["id"])
        self.assertEqual({i["type"] for i in internal},{"COPY","CORRECTION"})
        for ticket in internal:
            f.owner.post(f"/issues/{ticket['id']}/resolve",dict(version=ticket["version"],reason="内部复核处置记录"))
            self.assertFalse(self.query("SELECT id FROM notice WHERE unique_key=%s",f"resolve:{ticket['id']}"))
        self.assertEqual(len(self.query("SELECT delivery_id FROM recall_line WHERE recall_id=%s", done["id"])), 2)
        assert_stats(f.batch(current["id"]), active=2)
        assert_stats(f.batch(bid), signed=2, replaced=2)
        self.assertTrue(f.person(6).get(f"/inbox/{f.inbox(current['id'], 6)['id']}/content", raw=True).content)

    def test_BT11_download_expansion_does_not_create_another_signature(self):
        f = self.f
        rid = f.reviewed(f.new_asset(), languages=())
        rules = selected(f, rid, f.by_no["E003"], policyId=policy(f, download=True)[0])
        first = f.launch(rules)
        f.read(first["id"], 3)
        self.assertEqual(f.preview(rules)["rows"][0]["result"], "KEEP")
        draft = f.preview(dict(rules, allowDownload=True))
        self.assertTrue(draft["canSubmit"])
        self.assertFalse(draft["rows"][0]["required"])
        p = f.submit_batch(draft)
        self.assertFalse(f.lead.get(f"/approvals/{p}")["snapshot"]["rows"][0]["required"])
        f.approve(p)
        result = f.batch(draft["id"])
        assert_stats(result, delivered=1, requiredSent=0, toRemind=0, signed=0)
        item = f.inbox(draft["id"], 3)
        self.assertFalse(item["required"])
        self.assertIsNone(item.get("dueAt"))
        self.assertTrue(f.person(3).get(f"/inbox/{item['id']}/content?download=true", raw=True).content)
        assert_stats(f.batch(first["id"]), signed=1)
        again = f.launch(dict(rules, repeat=True, repeatReason="年度安全复核"))
        assert_stats(again, requiredSent=1, toRemind=1)

    def test_AT05_missing_region_blocks_even_with_no_region_filter(self):
        f = self.f
        person = new_member(f, self.admin)
        mid = person.user["id"]
        update_member(self.admin, mid, regionId=None)
        rid = f.reviewed(f.new_asset(), languages=())
        rules = selected(f, rid, mid, policyId=policy(f)[0])
        for regions in ([], [f.option("regions", "CN")]):
            item = f.preview(dict(rules, regionIds=regions))
            self.assertEqual(item["rows"][0]["result"], "BLOCK")
            self.assertFalse(item["canSubmit"])
        update_member(self.admin, mid, regionId=f.option("regions", "CN"))
        batch = f.launch(rules)
        assert_stats(batch, active=1)
        update_member(self.admin, mid, regionId=None)
        assert_stats(f.batch(batch["id"]), active=0)

    def test_AT16_restore_never_frozen_draft_with_files(self):
        f = self.f
        aid = f.new_asset()
        file_id = check_a.upload(f.owner)
        version, _ = check_a.revision(f.owner, f.opts, aid, file_id)
        f.owner.post(f"/assets/{aid}/archive", {"reason": "暂停编写"})
        f.owner.post(f"/assets/{aid}/restore", {"reason": "继续更新"})
        revisions = f.owner.get(f"/assets/{aid}")["revisions"]
        self.assertEqual(len(revisions), 2)
        draft, = [r for r in revisions if r["status"] == "DRAFT"]
        self.assertNotEqual(draft["id"], version)
        self.assertEqual(draft["reading"]["id"], file_id)
        self.assertEqual(draft["changeNote"], "复核操作说明")
        f.owner.post(f"/revisions/{draft['id']}/freeze", {"version": draft["version"]})

    def test_AT16_abandon_unsubmitted_batch_with_history(self):
        f = self.f
        aid = f.new_asset()
        rid = f.reviewed(aid, languages=())
        draft = f.preview(selected(f, rid, f.by_no["E001"]))
        path = f"/batches/{draft['id']}"
        f.owner.post(f"/assets/{aid}/archive", {"reason": "未处理批次"}, expected=400)
        req = {"version": draft["version"], "reason": "本次不再发放"}
        f.owner.post(path+"/discard", dict(req, version=0), expected=409)
        f.person(1).post(path+"/discard", req, expected=403)
        key = str(uuid4())
        result = f.owner.post(path+"/discard", req, key=key)
        self.assertEqual(result, f.owner.post(path+"/discard", req, key=key))
        discarded = f.batch(draft["id"])
        self.assertEqual(discarded["status"], "DISCARDED")
        self.assertFalse(discarded["canSubmit"])
        self.assertEqual(discarded["closeReason"], req["reason"])
        self.assertEqual(discarded["previewId"], draft["previewId"])
        f.owner.post(path+"/preview", expected=400)
        f.owner.post(f"/assets/{aid}/archive", {"reason": "已取消计划"})

    def test_BT03_explicit_translator_handover_keeps_draft(self):
        f = self.f
        previous = new_member(f, self.admin, roles=("TRANSLATOR",))
        new = new_member(f, self.admin, roles=("TRANSLATOR",))
        rid = f.reviewed(f.new_asset(), languages=())
        setup = dict(language="ja", translatorId=previous.user["id"], proofreaderId=f.lead.user["id"],
                     dueAt=future(7200), note="术语保持一致")
        task = f.owner.post(f"/revisions/{rid}/translations", setup)["id"]
        path = f"/translations/{task}"
        file = check_a.upload(previous)
        previous.post(path+"/draft", dict(fileId=file, note="交接草稿",version=1))
        self.admin.post(f"/members/{previous.user['id']}/status", dict(action="LEAVE", reason="离职"))
        duplicate = f.owner.post(f"/revisions/{rid}/translations", dict(setup, translatorId=new.user["id"]))
        self.assertTrue(duplicate["existing"])
        self.assertEqual(duplicate["id"], task)
        query = "/translations?id="+str(task)
        self.assertEqual(new.get(query)["total"], 0)
        current = f.owner.get(query)["items"][0]
        req = dict(translatorId=new.user["id"], proofreaderId=f.lead.user["id"], dueAt=future(7200),
                   version=current.get("version", 1), reason="承接离职员工未完译稿")
        f.owner.post(path+"/reassign", req)
        f.owner.post(path+"/reassign", req, expected=409)
        task_row = new.get(query)["items"][0]
        self.assertEqual(task_row["draft"]["id"], file)
        self.assertEqual(task_row["draftNote"], "交接草稿")
        self.assertEqual(task_row["translatorId"], new.user["id"])
        approval = new.post(path+"/submit", dict(fileId=file, note="复核交接稿",version=task_row["version"]))
        self.assertEqual(f.approve(approval["id"])["status"], "APPROVED")
        f.owner.post(path+"/reassign", dict(req, version=task_row["version"]+1), expected=400)

    def test_BT18_missing_manager_escalates_to_department_leader_once(self):
        f = self.f
        dept = f.option("departments", "DOC")
        lead = new_member(f, self.admin, department=dept, roles=("SUPERVISOR",), scope=dept)
        reader = new_member(f, self.admin, department=dept)
        update_member(self.admin, reader.user["id"], managerId=None)
        entry = next(r for r in self.admin.get("/dict/departments") if r["id"] == dept)
        data = {k: entry[k] for k in ("code", "name", "parentId", "active")}
        data.update(leaderId=lead.user["id"], reason="部门负责人接收逾期提醒")
        route = "/dict/departments/"+str(dept)
        impact = self.admin.post(route+"/impact", data)
        self.admin.post(route, dict(data, impactHash=impact["impactHash"]))
        rid = f.reviewed(f.new_asset(), languages=())
        b = f.launch(selected(f, rid, reader.user["id"], policyId=policy(f)[0], hours=1))
        item = inbox_for(reader, b["id"])
        self.backdate(b["id"], 61)
        records = until(lambda: self.query("SELECT member_id FROM notice WHERE unique_key=%s AND status='SENT'",
                        "overdue:"+str(item["id"])), bool)
        self.assertEqual(records, [{"member_id": lead.user["id"]}])

    def backdate(self, batch, minutes):
        # Move only test evidence in this one-use database. Keep a one-hour signing window.
        for table in ("delivery", "inbox_item"):
            self.db.execute(f"UPDATE {table} SET delivered_at=UTC_TIMESTAMP(3)-INTERVAL %s MINUTE,"
                            "due_at=delivered_at+INTERVAL 1 HOUR WHERE batch_id=%s", (minutes, batch))
            self.assertGreater(self.db.rowcount, 0)

    def test_BT34_no_new_overdue_after_revocation_but_keep_existing_lateness(self):
        f = self.f
        rid = f.reviewed(f.new_asset(), languages=())
        for i, already_late in ((2, False), (3, True)):
            b = f.launch(selected(f, rid, f.by_no[f"E{i:03d}"], hours=1))
            if already_late:
                self.backdate(b["id"], 61)
            check_b.recall(f, b, check_b.row_ids(b), "WRONG_TARGET")
            if not already_late:
                self.backdate(b["id"], 61)
                self.db.execute("UPDATE access_grant g JOIN delivery d ON g.delivery_id=d.id AND g.tenant_id=d.tenant_id "
                                "SET g.starts_at=d.delivered_at,g.ended_at=d.due_at-INTERVAL 1 MINUTE WHERE d.batch_id=%s",
                                (b["id"],))
            assert_stats(f.batch(b["id"]), overdue=int(already_late), active=0, toRemind=0, recalled=1, delivered=1)

    def test_BT20_cancellation_closes_current_work_without_changing_denominator(self):
        f = self.f
        jp = new_member(f, self.admin, language="ja")
        rid = f.reviewed(f.new_asset(), languages=())
        b = f.launch(selected(f, rid, jp.user["id"], f.by_no["E001"], policyId=policy(f)[0]))
        assert_stats(b, delivered=1, held=1)
        f.read(b["id"], 1)
        self.admin.post(f"/members/{jp.user['id']}/status", dict(action="LEAVE", reason="离职"))
        f.owner.post(f"/batches/{b['id']}/close", dict(exception=False))
        closed = f.batch(b["id"])
        assert_stats(closed, original=2, cancelled=1, current=1, delivered=1, signed=1, held=0, completion=100.0)
        self.assertEqual((closed["status"], closed["followup"]), ("DELIVERED", "CLOSED"))
        self.assertEqual(closed["snapshot"]["stats"]["original"], 2)


if __name__ == "__main__":
    unittest.main(verbosity=2)
