package cn.xulan.workspace;

import cn.xulan.asset.*;
import cn.xulan.core.*;
import cn.xulan.delivery.*;
import cn.xulan.review.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

@Service
public class Workspace {
    private final Db db;
    private final Actions actions;
    private final TaskQueue tasks;
    private final AssetQuery assets;
    private final AssetAccess visibility;
    private final BatchQuery batches;
    private final InboxQuery inbox;
    private final Manuscripts manuscripts;
    public Workspace(Db db,Actions actions,TaskQueue tasks,AssetQuery assets,AssetAccess visibility,BatchQuery batches,
                     InboxQuery inbox,Manuscripts manuscripts) {
        this.db=db;this.actions=actions;this.tasks=tasks;this.assets=assets;this.visibility=visibility;
        this.batches=batches;this.inbox=inbox;this.manuscripts=manuscripts;
    }
    public Row messages(Actor a,String q,int page,int size) {
        return db.page("id,title,body,path,read_at,created_at,sent_at",
            "FROM notice WHERE tenant_id=? AND member_id=? AND status='SENT' AND (title LIKE ? OR body LIKE ?)","id DESC",
            List.of(a.tenant(),a.id(),Db.like(q),Db.like(q)),page,size);
    }
    public Row read(Actor a,long id) {
        return actions.run(a,"message.read."+id,id,()->{
            changed(db.update("UPDATE notice SET read_at=COALESCE(read_at,?) WHERE tenant_id=? AND member_id=? AND id=? AND status='SENT'",
                db.now(),a.tenant(),a.id(),id));
            return Row.id(id);
        });
    }
    @SuppressWarnings("unchecked")
    private static List<Row> items(Row page){return (List<Row>)page.get("items");}
    public Row tasks(Actor a,Integer page,int size) {
        return tasks.read(a,page==null?1:page,size,page!=null);
    }
    public Row home(Actor a) {
        long t=a.tenant();
        Row queue=tasks.read(a,1,8,true);
        Row counts=(Row)queue.get("counts");
        var args=new ArrayList<Object>(List.of(t));
        String where=" FROM asset x WHERE x.tenant_id=? AND x.status='ACTIVE' AND "+visibility.visibleSql(a,args);
        long assetCount=db.count("SELECT COUNT(*)"+where,args.toArray());
        long drafts=0,frozen=0;
        if(a.has("author")||a.has("assets")){
            var args2=new ArrayList<Object>(List.of(t,a.id(),a.id(),db.now()));
            String sql="""
                SELECT COUNT(DISTINCT IF(r.status='DRAFT',r.id,NULL)) drafts,COUNT(DISTINCT IF(r.status='FROZEN',r.id,NULL)) frozen
                FROM asset x JOIN revision r ON r.tenant_id=x.tenant_id AND r.asset_id=x.id
                WHERE x.tenant_id=? AND x.status='ACTIVE' AND (x.owner_id=? OR EXISTS(SELECT 1 FROM collaboration c
                  WHERE c.tenant_id=x.tenant_id AND c.asset_id=x.id AND c.member_id=? AND c.revoked_at IS NULL AND (c.expires_at IS NULL OR c.expires_at>?)))
                AND
                """+visibility.visibleSql(a,args2);
            Row work=db.one(sql,args2.toArray());drafts=work.n("drafts");frozen=work.n("frozen");
        }
        long translationCount=0;
        if(a.has("translate")||a.has("author")||a.has("proofread")) {
            for(String status:List.of("OPEN","RETURNED","REVIEW"))
                translationCount+=manuscripts.translations(a,"",status,null,1,1).n("total");
        }
        Row stats=Row.of("assetCount",assetCount,"draftCount",drafts,"frozenCount",frozen,"translationCount",translationCount,
            "signCount",counts.n("SIGN"),"approvalCount",counts.n("APPROVAL"),"issueCount",counts.n("ISSUE"),
            "unreadCount",db.count("SELECT COUNT(*) FROM notice WHERE tenant_id=? AND member_id=? AND status='SENT' AND read_at IS NULL",t,a.id()));
        var f=new AssetQuery.Filters("","",null,null,"","",null,"",false,null,null,"",null,null,false);
        List<Row> recent=assetCount>0?items(assets.list(a,f,1,6,true)):List.of();
        if(recent.size()<4&&assetCount>recent.size()) {
            var combine=new LinkedHashMap<Long,Row>();
            recent.forEach(row->combine.put(row.id(),row));
            items(assets.list(a,f,1,6,false)).forEach(row->combine.putIfAbsent(row.id(),row));
            recent=combine.values().stream().limit(6).toList();
        }
        Row personal=inbox.list(a,new InboxQuery.Filters("","active",null,"",null),1,4);
        stats.with("materialCount",personal.n("total"),"changeCount",counts.n("CHANGE"));
        if(a.has("org")){
            var scope=a.scope("org");
            var selected=new ArrayList<Object>(List.of(t));
            String condition="";
            if(!scope.contains(0L)) {condition=" AND department_id IN "+Db.marks(scope);selected.addAll(scope);}
            var count=db.one("SELECT COUNT(*) members,COUNT(IF(status='PENDING',1,NULL)) pending,COUNT(IF(status='ACTIVE',1,NULL)) active FROM member WHERE tenant_id=? AND employed=1"+condition,selected.toArray());
            stats.with("memberCount",count.n("members"),"pendingCount",count.n("pending"),"activeCount",count.n("active"));
        }
        List<Row> latest=a.has("track")||a.has("distribute")?items(batches.list(a,"","",1,5)):List.of();
        var activity=db.all("SELECT "+Actions.EVENT_COLUMNS+" FROM audit_event WHERE tenant_id=? AND actor_id=? AND action NOT IN ('登录','绑定文件','上传文件') AND actor<>'分发任务' ORDER BY id DESC LIMIT 8",t,a.id());
        return Row.of("stats",stats,"tasks",items(queue),"taskCount",queue.n("total"),"recent",recent,
            "batches",latest,"activity",activity,"materials",personal.get("items"),"gaps",personal.get("gaps"),"asOf",db.now());
    }
}
