package cn.xulan.identity;

import cn.xulan.core.*;
import java.time.Instant;
import java.util.Locale;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Reserve before checking credentials. Only failures and checks in progress consume the window. */
@Component
public class AttemptLimits {
    private final Db db;
    private final TransactionTemplate tx;
    public AttemptLimits(Db db,TransactionTemplate tx){this.db=db;this.tx=tx;}

    record Bucket(String key,Instant until) {}
    record Reservation(Bucket source,Bucket account) {}

    Reservation reserve(String action,String address,String tenant,String number,Row identity) {
        String who=identity==null?"unknown/"+tenant.toLowerCase(Locale.ROOT)+"/"+number.toLowerCase(Locale.ROOT):
            "member/"+identity.n("tenantId")+"/"+identity.id();
        String ip=Db.digest(action+"/source/"+address);
        String user=Db.digest(action+"/"+who);
        // A short transaction also makes the limit apply across application instances.
        return tx.execute(state->new Reservation(claim(ip,60),claim(user,5)));
    }

    private Bucket claim(String key,int maximum) {
        var now=db.now();
        var next=now.plusSeconds(60);
        db.update("""
            INSERT INTO auth_attempt(bucket,attempts,resets_at) VALUES(?,1,?)
            ON DUPLICATE KEY UPDATE attempts=IF(resets_at<=?,1,attempts+1),
                resets_at=IF(resets_at<=?,?,resets_at)
            """,key,next,now,now,next);
        Row state=db.one("SELECT attempts,resets_at FROM auth_attempt WHERE bucket=?",key);
        if(state.n("attempts")>maximum)
            throw new Failure(429,"TOO_MANY_ATTEMPTS","尝试过于频繁，请稍后再试");
        return new Bucket(key,state.instant("resetsAt"));
    }

    void success(Reservation entry) {
        for(var bucket:new Bucket[]{entry.source(),entry.account()}) {
            db.update("UPDATE auth_attempt SET attempts=GREATEST(attempts-1,0) WHERE bucket=? AND resets_at=?",
                bucket.key(),bucket.until());
        }
    }
}
