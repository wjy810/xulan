package cn.xulan.workspace;

import cn.xulan.core.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class Deadlines {
    private final Db db;
    private final Actions actions;
    private final TransactionTemplate tx;
    public Deadlines(Db db,Actions actions,TransactionTemplate tx){this.db=db;this.actions=actions;this.tx=tx;}
    private static final String CONTACTS="""
        FROM inbox_item i JOIN distribution_batch b ON b.tenant_id=i.tenant_id AND b.id=i.batch_id
        JOIN member m ON m.tenant_id=i.tenant_id AND m.id=i.member_id AND m.employed=1 AND m.status='ACTIVE'
        LEFT JOIN member manager ON manager.tenant_id=m.tenant_id AND manager.id=m.manager_id
          AND manager.status='ACTIVE' AND manager.employed=1 AND manager.id<>m.id
        LEFT JOIN dictionary dep ON dep.tenant_id=m.tenant_id AND dep.id=m.department_id
          AND dep.kind='departments' AND dep.active=1
        LEFT JOIN member leader ON leader.tenant_id=dep.tenant_id AND leader.id=dep.leader_id
          AND leader.status='ACTIVE' AND leader.employed=1 AND leader.id<>m.id
        LEFT JOIN member contact ON contact.tenant_id=b.tenant_id AND contact.id=b.responsible_id
          AND contact.status='ACTIVE' AND contact.employed=1
        """;
    public void check() {
        var now=db.now();
        db.update("""
            UPDATE access_grant SET status='EXPIRED',ended_at=ends_at,reason='授权已到期'
            WHERE status='ACTIVE' AND ends_at IS NOT NULL AND ends_at<=?
            """,now);
        var inboxes=db.all("SELECT i.tenant_id,i.id "+CONTACTS+"""
            WHERE i.required=1 AND i.due_at IS NOT NULL AND b.followup='OPEN'
             AND (i.due_at>? OR COALESCE(manager.id,leader.id,contact.id) IS NOT NULL)
             AND TIMESTAMPDIFF(MICROSECOND,i.delivered_at,?)*2 >= TIMESTAMPDIFF(MICROSECOND,i.delivered_at,i.due_at)
             AND NOT EXISTS (SELECT 1 FROM notice n WHERE n.tenant_id=i.tenant_id AND n.unique_key=CONCAT(IF(i.due_at<=?,'overdue:','half:'),i.id))
             AND EXISTS (SELECT 1 FROM inbox_detail di JOIN access_grant g ON g.tenant_id=di.tenant_id AND g.delivery_id=di.delivery_id
               WHERE di.tenant_id=i.tenant_id AND di.inbox_id=i.id AND g.status='ACTIVE' AND (g.ends_at IS NULL OR g.ends_at>?)
               AND NOT EXISTS (SELECT 1 FROM receipt rc WHERE rc.tenant_id=di.tenant_id AND rc.delivery_id=di.delivery_id))
            ORDER BY i.due_at,i.id LIMIT 250
            """,now,now,now,now);
        for(Row item:inboxes)tx.executeWithoutResult(s->notifyDue(item.n("tenantId"),item.id()));
        for(Row tr:db.all("""
            SELECT tr.id,tr.tenant_id,tr.translator_id,tr.proofreader_id,tr.status,tr.number,tr.language,x.title
            FROM translation tr JOIN revision r ON r.tenant_id=tr.tenant_id AND r.id=tr.revision_id
            JOIN asset x ON x.tenant_id=r.tenant_id AND x.id=r.asset_id
            WHERE tr.status IN ('OPEN','RETURNED','REVIEW') AND tr.due_at<=? AND r.status='APPROVED'
             AND NOT EXISTS (SELECT 1 FROM notice n WHERE n.tenant_id=tr.tenant_id
               AND n.unique_key=CONCAT('tr-due:',tr.id,':',tr.number,':',tr.status))
            LIMIT 200
            """,now)) {
            long t=tr.n("tenantId");
            String key="tr-due:"+tr.id()+":"+tr.n("number")+":"+tr.s("status");
            tx.executeWithoutResult(s->{
                var actors=new LinkedHashSet<Long>();
                actors.add(tr.n("translatorId"));actors.add(tr.n("proofreaderId"));
                var contacts=db.all("""
                    SELECT DISTINCT b.responsible_id FROM translation tr JOIN delivery d ON d.tenant_id=tr.tenant_id
                      AND d.revision_id=tr.revision_id AND d.language=tr.language
                    JOIN distribution_batch b ON b.tenant_id=d.tenant_id AND b.id=d.batch_id
                    WHERE tr.tenant_id=? AND tr.id=? AND d.status='HELD' AND b.followup='OPEN'
                    """,t,tr.id());
                contacts.forEach(r->actors.add(r.n("responsibleId")));
                for(long member:actors)actions.notify(t,member,"翻译或校对已逾期",tr.s("title")+" · "+tr.s("language"),
                    member==tr.n("translatorId")||member==tr.n("proofreaderId")?"/translations?task="+tr.id():"/distribution/batches",key);
            });
        }
    }
    private void notifyDue(long t,long id) {
        Row r=db.find("""
            SELECT i.id,i.member_id,i.delivered_at,i.due_at,b.id batch_id,
              COALESCE(manager.id,leader.id,contact.id) escalation_id
            """+CONTACTS+"""
            WHERE i.tenant_id=? AND i.id=? AND b.followup='OPEN' AND i.required=1 AND i.due_at IS NOT NULL
            FOR UPDATE OF i
            """,t,id);
        if(r==null)return;
        if(db.count("""
            SELECT COUNT(*) FROM inbox_detail di JOIN access_grant g ON g.tenant_id=di.tenant_id AND g.delivery_id=di.delivery_id
            LEFT JOIN receipt rc ON rc.tenant_id=di.tenant_id AND rc.delivery_id=di.delivery_id
            WHERE di.tenant_id=? AND di.inbox_id=? AND g.status='ACTIVE' AND rc.id IS NULL
             AND (g.ends_at IS NULL OR g.ends_at>?)
            """,t,id,db.now())==0)return;
        var now=db.now();
        if(!now.isBefore(r.instant("dueAt"))) {
            long manager=r.n("escalationId");
            if(manager==0)return;
            actions.notify(t,manager,"签收已逾期","有员工仍未签收，请按管理范围跟进","/distribution/batches/"+r.n("batchId"),"overdue:"+id);
        } else if(!now.isBefore(r.instant("deliveredAt").plus(Duration.between(r.instant("deliveredAt"),r.instant("dueAt")).dividedBy(2)))) {
            actions.notify(t,r.n("memberId"),"签收时间已过半","请在截止前查看并主动确认收件","/inbox/"+id+"/read","half:"+id);
        }
    }
}
