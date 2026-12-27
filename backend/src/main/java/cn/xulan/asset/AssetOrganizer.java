package cn.xulan.asset;

import cn.xulan.core.*;
import java.util.*;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

/** Only mutable catalogue fields are in this command. No revision or grant edits. */
@Service
public class AssetOrganizer {
    public record Selection(long id,long version) {}
    public record Command(List<Selection> items,Long categoryId,List<String> addTags,List<String> mergeTags,String mergeInto) {}
    private final Db db;
    private final Actions actions;

    public AssetOrganizer(Db db,Actions actions) {
        this.db=db;
        this.actions=actions;
    }

    static List<String> tags(List<String> values) {
        if(values==null)return List.of();
        var tags=values.stream().map(s->required(s,50,"标签")).distinct().toList();
        check(tags.size()<=40,"标签最多 40 个");
        return tags;
    }

    // Only replace labels actually present on this asset, preserving the order of the rest.
    static List<String> combine(List<String> original,List<String> additions,Set<String> aliases,String target) {
        var output=new LinkedHashSet<String>();
        for(String tag:original)output.add(aliases.contains(tag)?target:tag);
        output.addAll(additions);
        return List.copyOf(output);
    }

    public Row organize(Actor a,Command c,boolean apply) {
        a.require("author");
        check(c.items()!=null && !c.items().isEmpty() && c.items().size()<=100,"请选择 1 至 100 项资产");
        var picks=new LinkedHashMap<Long,Long>();
        for(Selection s:c.items()) {
            check(s!=null && s.id()>0 && s.version()>0,"缺少资产或编辑基准");
            check(picks.put(s.id(),s.version())==null,"请勿重复选择同一资产");
        }
        var add=tags(c.addTags());
        var merge=new LinkedHashSet<>(tags(c.mergeTags()));
        String target=merge.isEmpty()?"":required(c.mergeInto(),50,"合并后的标签");
        check(Collections.disjoint(add,merge),"新增标签不能同时作为被合并的标签");
        check(c.categoryId()!=null || !add.isEmpty() || !merge.isEmpty(),"请指定要整理的分类或标签");
        String category=null;
        if(c.categoryId()!=null) {
            var dictionary=db.find("SELECT name FROM dictionary WHERE tenant_id=? AND kind='categories' AND id=? AND active=1"+
                (apply?" FOR SHARE":""),a.tenant(),c.categoryId());
            check(dictionary!=null,"请选择有效的目标分类");
            category=dictionary.s("name");
        }
        var args=new ArrayList<Object>(List.of(a.tenant(),a.id()));
        args.addAll(picks.keySet());
        var sql=new StringBuilder("SELECT x.id,x.code,x.title,x.version,x.category_id,x.tags FROM asset x "+
            "WHERE x.tenant_id=? AND x.owner_id=? AND x.status='ACTIVE' AND x.id IN "+Db.marks(picks.keySet()));
        AssetAccess.scope(a,"author",sql,args);
        // One ordered lock request also prevents opposite selection orders from deadlocking.
        sql.append(" ORDER BY x.id");
        if(apply)sql.append(" FOR UPDATE");
        var byId=new HashMap<Long,Row>();
        for(Row asset:db.all(sql.toString(),args.toArray()))byId.put(asset.id(),asset);
        var results=new ArrayList<Row>();
        int changes=0;
        for(Selection item:c.items()) {
            long id=item.id();
            Row asset=byId.get(id);
            Row result=Row.id(id);
            results.add(result);
            if(asset==null) {
                result.with("result","SKIP","message","资料不可见、已归档或无权整理");
                continue;
            }
            if(item.version()!=asset.n("version")) {
                result.with("result","SKIP","message","资料已变更，请刷新列表后重新选择");
                continue;
            }
            List<String> previous=db.strings(asset.s("tags"));
            List<String> next=combine(previous,add,merge,target);
            Long original=asset.nullable("categoryId");
            Long destination=c.categoryId()==null?original:c.categoryId();
            if(!apply)result.with("code",asset.s("code"),"title",asset.s("title"),"version",item.version(),
                "oldCategoryId",original,"categoryId",destination,"oldTags",previous,"tags",next);
            if(next.size()>40) {
                result.with("result","SKIP","message","整理后标签超过 40 个");
                continue;
            }
            if(previous.equals(next) && Objects.equals(original,destination)) {
                result.with("result","SAME","message","分类与标签无变化");
                continue;
            }
            changes++;
            result.with("result","UPDATE","message",apply?"已更新":"可更新");
            if(!apply)continue;
            changed(db.update("""
                UPDATE asset SET category_id=?,tags=?,version=version+1,updated_at=?
                WHERE tenant_id=? AND id=? AND owner_id=? AND version=? AND status='ACTIVE'
                """,destination,db.json(next),db.now(),a.tenant(),id,a.id(),item.version()));
            var removed=new ArrayList<>(previous);
            removed.removeAll(next);
            var added=new ArrayList<>(next);
            added.removeAll(previous);
            String detail="版本 "+item.version()+" → "+(item.version()+1);
            if(!Objects.equals(original,destination))detail+=" · 分类 "+Objects.toString(original,"未分类")+" → "+destination+" "+category;
            if(!removed.isEmpty())detail+=" · 移除 "+String.join("、",removed);
            if(!added.isEmpty())detail+=" · 新增 "+String.join("、",added);
            // Long changes are split into linked audit entries rather than truncated.
            for(int pos=0;pos<detail.length();) {
                int end=Math.min(detail.length(),pos+1400);
                if(Character.isHighSurrogate(detail.charAt(end-1)))end--;
                actions.log(a,"ASSET",id,pos==0?"批量整理资产":"批量整理资产（续）",detail.substring(pos,end),null);
                pos=end;
            }
        }
        return Row.of("items",results,"changed",changes,"skipped",picks.size()-changes);
    }
}
