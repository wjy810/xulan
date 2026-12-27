"""B08/B12 integration checks. Only the disposable schema and its dedicated API receive writes."""
import csv
import hashlib
import io
import tempfile
import unittest
from contextlib import ExitStack
from pathlib import Path
from unittest.mock import patch
from uuid import uuid4

import check_a
import dev
import test_client
import test_support
from check_b import assert_stats, until
from check_restore import fresh_schema, private_api
from scenario import Scenario
from test_client import Client
from test_support import inbox_for, new_member, policy, update_member


def csv_rows(response):
    return list(csv.DictReader(io.StringIO(response.content.decode("utf-8-sig"))))


class TrackingChecks(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        dev.need(__debug__ and dev.current_build() and dev.our_pid("redis"),
                 "Build the backend first. Use the project MySQL and Redis instances.")
        stack = ExitStack()
        cls.addClassCleanup(stack.close)
        name, key, cls.db = stack.enter_context(fresh_schema())
        folder = stack.enter_context(tempfile.TemporaryDirectory(dir=dev.HOME, prefix="tracking-"))
        url = stack.enter_context(private_api(name, key, Path(folder) / "files", sample=True, instance="-tracking"))
        for module in (test_client, test_support, check_a):
            stack.enter_context(patch.object(module, "BASE", url))
        cls.db.execute("SELECT DATABASE() db,COUNT(*) n FROM asset")
        assert cls.db.fetchone() == {"db": name, "n": 0}

    def setUp(self):
        self.f = Scenario()
        self.admin = Client("admin")

    def test_BT17_18_26_filter_drill_remind_and_ticket_follow_one_recipient(self):
        f = self.f
        rid = f.reviewed(f.new_asset(), languages=("en",))
        b = f.launch(f.rules(rid))
        root = f"/batches/{b['id']}"
        for index in range(1, 7):
            f.read(b["id"], index, sign=index <= 5)
        report = until(lambda: f.lead.get(root),
                       lambda data: sum(row["notice"] == "SENT" for row in data["rows"]) == 7)
        assert_stats(report, current=9, delivered=7, signed=5, held=2, coverage=77.8, signRate=71.4, completion=55.6)
        eu, job = f.option("regions", "EU"), f.option("jobs", "ENGINEER")
        scope = dict(regionId=eu, jobId=job)
        page = f.lead.get(root + "/preview", params=dict(scope, previewId=b["previewId"], size=1))
        self.assertEqual((page["total"], len(page["items"]), page["stats"]["original"]), (2, 1, 2))
        f.lead.get(root + "/preview", params=dict(scope, previewId=b["previewId"], notice="SENT"), expected=400)
        assert_stats(f.lead.get(root, params=dict(scope, receipt="UNOPENED")), delivered=1, toRemind=1)
        assert_stats(f.lead.get(root + "?receipt=NOT_SENT&exception=HELD"), held=2, delivered=0)
        assert_stats(f.lead.get(root + "?receipt=SIGNED&notice=SENT"), signed=5, delivered=5)
        for field in ("notice", "receipt", "exception"):
            f.lead.get(root, params={field: "INVALID"}, expected=400)
            f.lead.post(root + "/exports", dict(filters={field: "INVALID"}, previewId=b["previewId"]), expected=400)

        box = f.inbox(b["id"], 6)
        f.person(6).post(f"/inbox/{box['id']}/issue", dict(type="DEVICE", detail="需要核对我的服务机型"))
        filters = dict(scope, receipt="OPENED_UNSIGNED", notice="SENT", exception="DEVICE", unit="people")
        detail = f.lead.get(root, params=filters)
        row, = detail["rows"]
        self.assertEqual((row["employeeNo"], detail["openIssues"], detail["batchTotals"]["stats"]["current"]),
                         ("E006", 1, 9))
        self.assertIn("UNRESOLVED", row["exceptions"])
        assert_stats(detail, candidates=1, current=1, signed=0, remindNow=1)
        self.assertEqual(f.lead.get(root + "?language=zh")["openIssues"], 0)
        self.assertEqual(f.lead.get(root + "/progress")["token"], detail["progressToken"])
        request = dict(filters=filters, metric="openedUnsigned", keyword="e006", previewId=b["previewId"])
        key = str(uuid4())
        ticket = f.lead.post(root + "/exports", request, key=key)
        self.assertEqual(f.lead.post(root + "/exports", request, key=key), ticket)
        f.lead.post(root + "/exports", dict(request, filters=dict(filters, exception="NONE")), key=key, expected=409)
        url = f"/exports/{ticket['id']}"
        header = f.lead.get(url)
        self.assertEqual((header["people"], header["rowCount"]), (1, 1))
        self.assertIn("地区", header["fields"])
        direct = f.lead.get(root + "/export", params=filters, raw=True)
        self.assertEqual(direct.content, f.lead.get(url + "/download", raw=True).content)
        item, = csv_rows(direct)
        self.assertEqual((item["工号"], item["地区"], item["签收状态"]), ("E006", "欧洲", "OPENED_UNSIGNED"))
        self.assertIn("DEVICE", item["异常类型"])
        self.assertTrue(item["通知发送 UTC"])
        self.assertEqual(f.lead.post(root + "/remind", dict(rowIds=[row["id"]]))["count"], 1)
        self.assertEqual(f.lead.get(root, params=filters)["rows"][0]["remindSkip"], "RECENT")
        self.assertEqual(f.lead.get(root + "?receipt=UNOPENED")["rows"][0]["employeeNo"], "E007")
        assert_stats(f.lead.get(root), remindNow=1)
        f.read(b["id"], 6)
        f.lead.get(url + "/download", expected=409)
        assert_stats(f.lead.get(root, params=filters), candidates=0, signed=0)

    def test_BT27_scope_before_filter_historical_profile_and_legacy_export(self):
        f = self.f
        department = f.option("departments", "SERVICE")
        supervisor = new_member(f, self.admin, roles=("SUPERVISOR",), scope=department)
        outside = new_member(f, self.admin)
        jp = f.option("regions", "JP")
        update_member(self.admin, outside.user["id"], regionId=jp)
        rid = f.reviewed(f.new_asset(), languages=())
        b = f.launch(f.rules(rid, departmentIds=[], memberIds=[f.by_no["E001"], outside.user["id"]],
                             policyId=policy(f)[0]))
        root = f"/batches/{b['id']}"
        box = inbox_for(outside, b["id"])
        outside.post(f"/inbox/{box['id']}/issue", dict(type="ERROR", detail="范围外问题"))
        view = until(lambda: supervisor.get(root), lambda data: data["rows"][0]["notice"] == "SENT")
        self.assertTrue(view["scoped"])
        self.assertEqual([r["employeeNo"] for r in view["rows"]], ["E001"])
        self.assertEqual((view["openIssues"], view["batchTotals"]["stats"]["current"]), (0, 1))
        self.assertNotIn(jp, [r["id"] for r in view["filterOptions"]["regions"]])
        self.assertFalse(supervisor.get(root, params={"regionId": jp})["rows"])
        self.assertFalse(supervisor.get(root + "?exception=UNRESOLVED")["rows"])
        self.assertFalse(csv_rows(supervisor.get(root + "/export", params={"regionId": jp}, raw=True)))
        supervisor.post(root + "/exports", dict(previewId=b["previewId"], filters=dict(regionId=jp)), expected=400)
        request = dict(previewId=b["previewId"], filters=dict(unit="obligations"))
        ticket = supervisor.post(root + "/exports", request)["id"]
        url = f"/exports/{ticket}"
        f.owner.get(url, expected=404)
        Client("admin", "COAST").get(url + "/download", expected=404)
        # Recreate the pre-upgrade 30-column document and its original filter JSON on this disposable schema.
        current = supervisor.get(url + "/download", raw=True).content.decode("utf-8-sig")
        legacy = io.StringIO(newline="")
        writer = csv.writer(legacy, quoting=csv.QUOTE_ALL)
        for values in csv.reader(io.StringIO(current)):
            writer.writerow(values[:30])
        expected = legacy.getvalue().encode("utf-8-sig")
        self.db.execute("UPDATE batch_export SET selection_json=JSON_REMOVE(selection_json,'$.csvVersion'),"
                        " content_hash=%s WHERE id=%s AND actor_id=%s",
                        (hashlib.sha256(expected).hexdigest(), ticket, supervisor.user["id"]))
        self.assertEqual(len(supervisor.get(url)["fields"]), 30)
        self.assertEqual(supervisor.get(url + "/download", raw=True).content, expected)
        update_member(self.admin, outside.user["id"], departmentId=department, regionId=f.option("regions", "CN"))
        self.assertEqual(f.owner.get(root, params={"regionId": jp})["rows"][0]["employeeNo"], outside.no)
        self.assertEqual(supervisor.get(root)["openIssues"], 0)
        self.assertFalse(supervisor.get(root, params={"regionId": jp})["rows"])
        self.admin.post(f"/members/{supervisor.user['id']}/status", dict(action="DISABLE", reason="测试领取复核"))
        supervisor.get(url + "/download", expected=401)

    def test_BT17_26_33_shared_inbox_and_failed_notice_do_not_duplicate_obligations(self):
        f = self.f
        devices = ("C200-A", "C200-B")
        recipient = new_member(f, self.admin, devices=devices)
        rid = f.reviewed(f.new_asset(), languages=())
        b = f.launch(f.rules(rid, devices=devices, departmentIds=[], memberIds=[recipient.user["id"]],
                             policyId=policy(f)[0]))
        root = f"/batches/{b['id']}"
        box = inbox_for(recipient, b["id"])
        recipient.post(f"/inbox/{box['id']}/issue", dict(type="ERROR", detail="两种设备共用资料"))
        view = until(lambda: f.owner.get(root + "?unit=people&exception=ERROR"),
                     lambda data: len(data["rows"]) == 2 and all(r["notice"] == "SENT" for r in data["rows"]))
        self.assertEqual((view["stats"]["delivered"], view["obligationStats"]["delivered"], view["openIssues"]), (1, 2, 1))
        self.db.execute("UPDATE notice n JOIN inbox_item i ON i.tenant_id=n.tenant_id AND i.notice_id=n.id "
                        "SET n.status='FAILED',n.sent_at=NULL,n.next_attempt_at=NULL WHERE i.batch_id=%s AND i.id=%s",
                        (b["id"], box["id"]))
        self.assertEqual(self.db.rowcount, 1)
        failed = f.owner.get(root + "?notice=FAILED&exception=NOTICE_FAILED")
        assert_stats(failed, delivered=2, failed=0, noticeFailed=2, signed=0)
        ids = [r["id"] for r in failed["rows"]]
        self.assertEqual(f.owner.post(root + "/retry", dict(type="NOTICE", rowIds=ids))["count"], 1)
        sent = until(lambda: f.owner.get(root + "?notice=UNREAD"), lambda data: len(data["rows"]) == 2)
        self.assertEqual([r["id"] for r in sent["rows"]], ids)
        self.assertFalse(f.owner.get(root + "?exception=NOTICE_FAILED")["rows"])
        self.assertEqual(f.lead.post(root + "/remind", dict(rowIds=ids))["count"], 1)
        assert_stats(f.lead.get(root), remindNow=0, delivered=2, toRemind=2)


if __name__ == "__main__":
    unittest.main(verbosity=2)
