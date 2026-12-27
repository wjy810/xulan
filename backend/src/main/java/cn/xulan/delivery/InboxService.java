package cn.xulan.delivery;

import cn.xulan.core.*;
import cn.xulan.storage.Vault;
import java.util.*;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import static cn.xulan.core.Failure.*;

@Service
public class InboxService {
    public record Issue(String type,String detail) {}
    private final Db db;
    private final Actions actions;
    private final InboxQuery inbox;
    private final Vault vault;
    private final TransactionTemplate tx;
    public InboxService(Db db,Actions actions,InboxQuery inbox,Vault vault,TransactionTemplate tx) {
        this.db=db;this.actions=actions;this.inbox=inbox;this.vault=vault;this.tx=tx;
    }

    public ResponseEntity<Resource> stream(Actor a,long id,boolean download) {
        return stream(a,id,download,false,null);
    }
    public ResponseEntity<Resource> stream(Actor a,long id,boolean download,boolean head,String range) {
        // Do the potentially expensive checksum without holding any transaction or row lock.
        var request=inbox.entry(a,id,false);
        if(request.lines().isEmpty())throw conflict("GRANT_EXPIRED","该版本已失效，请返回我的资料查看当前版本");
        if(download)allow(request.info().yes("allowDownload"));
        var prepared=vault.prepare(a.tenant(),request.info().n("fileId"),download);
        boolean accepted=prepared.accepts(range);
        tx.executeWithoutResult(status->{
            var entry=inbox.entry(a,id,true,prepared);
            Row info=entry.info();
            if(!entry.scope().equals(request.scope())||info.n("fileId")!=request.info().n("fileId"))throw stale();
            if(download)allow(info.yes("allowDownload"));
            if(head||!accepted)return;
            if(download) {
                db.update("UPDATE inbox_item SET downloaded_at=COALESCE(downloaded_at,?) WHERE tenant_id=? AND id=?",db.now(),a.tenant(),id);
                actions.log(a,"BATCH",info.n("batchId"),"下载阅读件","收件 "+id+" · "+info.s("device"),null);
            } else if(!info.is("servedScope",entry.scope())) {
                db.update("UPDATE inbox_item SET served_scope=? WHERE tenant_id=? AND id=?",entry.scope(),a.tenant(),id);
            }
        });
        if(!accepted)return ResponseEntity.status(416).header("Content-Range","bytes */"+prepared.size()).build();
        return prepared.response();
    }
    public Row open(Actor a,long id) {
        return actions.run(a,"inbox.open."+id,id,()->{
            var entry=inbox.entry(a,id,true);
            Row info=entry.info();
            if(!info.is("servedScope",entry.scope())) throw conflict("STALE_SNAPSHOT","请重新载入有效的设备范围并成功展示阅读件");
            var opened=info.get("openedAt")==null?db.now():info.instant("openedAt");
            db.update("UPDATE inbox_item SET opened_at=?,opened_scope=? WHERE tenant_id=? AND id=?",opened,entry.scope(),a.tenant(),id);
            if(info.get("openedAt")==null||info.yes("scopeChanged"))
                actions.log(a,"BATCH",info.n("batchId"),"打开阅读件","收件 "+id+" · "+info.s("device"),null);
            return Row.id(id).with("openedAt",opened,"scope",entry.scope());
        });
    }
    public Row sign(Actor a,long id,String expectedScope) {
        return actions.run(a,"inbox.sign."+id,expectedScope==null?id:List.of(id,expectedScope),()->{
            var entry=inbox.entry(a,id,true);
            Row item=entry.info();
            check(item.yes("required"),"普通通知无需签收");
            if(item.get("signedAt")!=null) return Row.id(item.n("receiptId")).with("signedAt",item.get("signedAt"));
            check(item.get("openedAt")!=null,"请先打开并查看资料");
            if(!item.is("openedScope",entry.scope()) || expectedScope!=null&&!entry.scope().equals(expectedScope))throw conflict("STALE_SNAPSHOT","适用设备已变化，请刷新并核对后再确认");
            long receipt=0;
            var signed=db.now();
            for(Row line:entry.lines()) {
                if(line.get("signedAt")!=null)continue;
                if(line.get("endsAt")!=null&&!signed.isBefore(line.instant("endsAt")))throw conflict("GRANT_EXPIRED","该版本已到期");
                Row snapshot=line.only("batchId","batchCode","assetId","code","title","revisionId","revisionNo",
                    "deviceId","device","language","translationNo","deliveryId","fileId","fileHash","dueAt","deliveredAt","openedAt")
                    .with("memberId",a.id(),"memberName",a.name(),"signedAt",signed,"inboxId",id);
                long current=db.insert("""
                    INSERT INTO receipt(tenant_id,delivery_id,member_id,file_id,signed_at,snapshot) VALUES(?,?,?,?,?,?)
                    """,a.tenant(),line.n("deliveryId"),a.id(),line.n("fileId"),signed,db.json(snapshot));
                if(receipt==0)receipt=current;
            }
            actions.log(a,"BATCH",item.n("batchId"),"本人签收","收件 "+id+" · "+item.s("device")+" · 回执 "+receipt,null);
            return Row.id(receipt).with("signedAt",signed);
        });
    }
    public Row issue(Actor a,long id,Issue in) {
        return actions.run(a,"inbox.issue."+id,in,()->{
            long t=a.tenant();
            check(in.type!=null&&Set.of("DEVICE","LANGUAGE","ERROR","UNREADABLE","OTHER").contains(in.type),"请选择异议类型");
            String detail=required(in.detail,1500,"问题说明");
            db.one("SELECT id FROM inbox_item WHERE tenant_id=? AND member_id=? AND id=? FOR UPDATE",t,a.id(),id);
            Row item=inbox.entry(a,id,false).info();
            Row prior=db.find("""
                SELECT id,detail,status,assignee_id FROM issue WHERE tenant_id=? AND member_id=? AND inbox_id=?
                 AND type=? AND status IN ('OPEN','PROCESSING') FOR UPDATE
                """,t,a.id(),id,in.type);
            long ticket;
            if(prior==null) ticket=db.insert("""
                INSERT INTO issue(tenant_id,batch_id,member_id,inbox_id,type,title,detail,created_at)
                 VALUES(?,?,?,?,?,?,?,?)
                """,t,item.n("batchId"),a.id(),id,in.type,item.s("title")+" · V"+item.n("revisionNo")+" · "+item.s("language"),
                item.s("device")+" · "+detail,db.now());
            else {
                ticket=prior.id();
                check(prior.s("detail").length()+detail.length()<16000,"累计说明过长，请联系负责人");
                changed(db.update("UPDATE issue SET detail=CONCAT(detail,?),version=version+1 WHERE tenant_id=? AND id=?","\n补充 · "+detail,t,ticket));
            }
            long owner=db.count("SELECT owner_id FROM asset WHERE tenant_id=? AND id=?",t,item.n("assetId"));
            String taskPath="/distribution/issues?issue="+ticket;
            actions.notify(t,owner,"收到资料异议","请核查资料与设备、语言是否相符",taskPath,"issue:"+ticket+":"+a.request());
            if(prior!=null&&prior.get("assigneeId")!=null&&prior.n("assigneeId")!=owner)
                actions.notify(t,prior.n("assigneeId"),"工单有新补充","请复核最新反馈后再处理",taskPath,"update:"+ticket+":"+a.request());
            actions.log(a,"ISSUE",ticket,prior==null?"提交异议":"补充异议","收件 "+id+" · "+in.type,null);
            actions.log(a,"BATCH",item.n("batchId"),"提交异议","收件 "+id+" · 工单 "+ticket,null);
            return Row.id(ticket).with("status",prior==null?"OPEN":prior.s("status"));
        });
    }
}
