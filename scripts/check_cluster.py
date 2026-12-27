"""Exercise durable recovery on two JVMs, one private schema and one private object root."""
from contextlib import ExitStack
from pathlib import Path
from tempfile import TemporaryDirectory
from time import sleep
from unittest.mock import patch

import check_a
import check_b
import check_media
import dev
import test_client
import test_support
from check_business import selected
from check_recovery import one,trigger
from check_restore import fresh_schema,private_api
from scenario import Scenario


def retry(c,f,other):
    rid=f.reviewed(f.new_asset(),languages=())
    draft=f.preview(selected(f,rid,f.by_no["E001"],f.by_no["E002"]))
    bid=draft["id"]
    pid=f.submit_batch(draft)
    with trigger(c,"inbox_item","INSERT",f"NEW.batch_id={bid} AND NEW.member_id={f.by_no['E001']}",
                 "SIGNAL SQLSTATE '40001' SET MYSQL_ERRNO=1213, MESSAGE_TEXT='Test deadlock victim'"):
        f.approve(pid,confirmGaps=True)
        row=check_b.until(lambda:one(c,"SELECT status,attempts FROM delivery WHERE batch_id=%s AND member_id=%s",
                          bid,f.by_no["E001"]),lambda x:x["attempts"]>0)
        assert row["status"]=="PENDING",row
        assert one(c,"SELECT COUNT(*) n FROM inbox_item WHERE batch_id=%s AND member_id=%s",bid,f.by_no["E001"])["n"]==0
    after=f.batch(bid)
    check_b.assert_stats(after,active=2,delivered=2,failed=0)
    assert one(c,"SELECT COUNT(*) n FROM inbox_item WHERE batch_id=%s",bid)["n"]==2
    assert one(c,"SELECT COUNT(*) n FROM delivery WHERE batch_id=%s AND attempts=2 AND retry_after IS NULL",bid)["n"]==1
    with patch.object(test_client,"BASE",other):
        assert f.owner.get(f"/batches/{bid}")["stats"]==after["stats"]
    print("Q02/Q05 transient 1213 rollback, deferred retry, two JVMs, two grants and inboxes")


def restart(c,f):
    rid=f.reviewed(f.new_asset(),languages=())
    b=f.preview(selected(f,rid,f.by_no["E003"]))
    bid=b["id"]
    pid=f.submit_batch(b)
    c.execute("""INSERT INTO work_lease(tenant_id,task_key,object_id,holder,expires_at)
                 SELECT tenant_id,'dispatch',id,'absent',UTC_TIMESTAMP(3)+INTERVAL 1 MINUTE
                 FROM distribution_batch WHERE id=%s""",(bid,))
    f.approve(pid,confirmGaps=True)
    sleep(1.7)
    assert one(c,"SELECT status FROM distribution_batch WHERE id=%s",bid)["status"]=="SCHEDULED"
    c.execute("UPDATE work_lease SET expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE holder='absent'")
    check_b.assert_stats(f.batch(bid),active=1,delivered=1)
    assert one(c,"SELECT COUNT(*) n FROM inbox_item WHERE batch_id=%s",bid)["n"]==1
    print("Q05 live lease excluded both processes, expiry recovered one item")


def starvation(c,f):
    with patch.object(check_media,"PEOPLE",251):
        people=check_media.employees(c,f)
    last=people[-1]["id"]
    rid=f.reviewed(f.new_asset(),languages=())
    assert len(people)==251
    batch=f.launch(selected(f,rid,*(p["id"] for p in people),hours=1))
    bid=batch["id"]
    check_b.assert_stats(batch,active=251,failed=0)
    assert one(c,"""SELECT COUNT(*) n FROM inbox_item i JOIN notice n ON n.tenant_id=i.tenant_id AND n.id=i.notice_id
                   WHERE i.batch_id=%s AND n.attempts=1 AND n.status='SENT'""",bid)["n"]==251
    c.execute("UPDATE dictionary SET leader_id=NULL WHERE tenant_id=@t AND id=@dept")
    c.execute("UPDATE member SET manager_id=%s WHERE id=%s",(f.lead.user["id"],last))
    c.execute("""UPDATE distribution_batch SET responsible_id=(SELECT id FROM member WHERE tenant_id=@t AND employed=0 LIMIT 1)
                 WHERE id=%s""",(bid,))
    key="overdue:"+str(one(c,"SELECT id FROM inbox_item WHERE batch_id=%s AND member_id=%s",bid,last)["id"])
    c.execute("""UPDATE inbox_item SET delivered_at=UTC_TIMESTAMP(3)-INTERVAL 62 MINUTE,
                 due_at=delivered_at+INTERVAL 1 HOUR WHERE batch_id=%s""",(bid,))
    check_b.until(lambda:one(c,"SELECT COUNT(*) n FROM notice WHERE tenant_id=@t AND unique_key=%s AND status='SENT'",key),
                  lambda r:r["n"]==1,seconds=8)
    sleep(1.1)
    assert one(c,"SELECT COUNT(*) n,MAX(attempts) attempts FROM notice WHERE tenant_id=@t AND unique_key=%s",key)==dict(n=1,attempts=1)
    print("BT-18 no starvation behind 250 unreachable escalations, one overdue notice")


def main():
    dev.need(__debug__ and dev.current_build() and dev.our_pid("redis"),"Build the server and start local infrastructure first.")
    with ExitStack() as stack:
        name,key,c=stack.enter_context(fresh_schema())
        root=Path(stack.enter_context(TemporaryDirectory(dir=dev.HOME,prefix="cluster-")))/"files"
        bases=[stack.enter_context(private_api(name,key,root,sample=True,instance="-"+label)) for label in ("one","two")]
        for mod in (test_client,test_support,check_a):stack.enter_context(patch.object(mod,"BASE",bases[0]))
        f=Scenario()
        retry(c,f,bases[1])
        restart(c,f)
        starvation(c,f)


if __name__=="__main__":main()
