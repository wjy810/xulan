package cn.xulan.identity;

import cn.xulan.core.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import static cn.xulan.core.Failure.*;

@Service
public class Sessions {
    public static final String COOKIE="xulan-session";
    private static final Duration TTL=Duration.ofHours(10);
    private static final SecureRandom RANDOM=new SecureRandom();
    private final Db db;
    private final Access access;
    private final Actions actions;
    private final PasswordEncoder passwords;
    private final boolean secure;
    private final String fallback;
    private final AttemptLimits limits;
    private final TransactionTemplate tx;
    public Sessions(Db db,Access access,Actions actions,PasswordEncoder passwords,@Value("${app.secure-cookie}") boolean secure,
                    AttemptLimits limits,TransactionTemplate tx) {
        this.db=db;this.access=access;this.actions=actions;this.passwords=passwords;this.secure=secure;
        this.limits=limits;this.tx=tx;
        this.fallback=passwords.encode(token());
    }

    public static String token() {
        byte[] bytes=new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
    private static String csrf(String token) { return Db.digest("xulan-csrf:"+token); }
    private static boolean same(String a,String b) {
        return b!=null && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8),b.getBytes(StandardCharsets.UTF_8));
    }
    public String cookie(String token) {
        return ResponseCookie.from(COOKIE,token).path("/api").httpOnly(true).secure(secure)
            .sameSite("Strict").maxAge(token.isBlank()?Duration.ZERO:TTL).build().toString();
    }
    public Actor authenticate(String token,String request,String proof,boolean write) {
        if(token==null || token.isEmpty()) throw login();
        Row row=db.find("SELECT tenant_id,member_id,csrf_hash FROM session_token WHERE token_hash=? AND expires_at>?",
            Db.digest(token),db.now());
        if(row==null) throw login();
        if(write && !same(row.s("csrfHash"),Db.digest(Objects.toString(proof,"")))) throw forbidden();
        return access.actor(row.n("tenantId"),row.n("memberId"),request,csrf(token));
    }

    public record Result(String token,Row user) {}
    public record Login(String tenantCode,String employeeNo,String password) {}
    public record Activate(String tenantCode,String employeeNo,String token,String password) {}
    public record Profile(String timezone,String oldPassword,String password) {}

    private static void validatePassword(String s) {
        check(s!=null && s.length()>=10 && s.getBytes(StandardCharsets.UTF_8).length<=72
                && s.chars().anyMatch(Character::isDigit) && s.chars().anyMatch(Character::isLetter),
            "新密码至少 10 位，包含数字与字母，最长 72 字节");
    }
    private static Failure credentials() {
        return new Failure(401,"BAD_CREDENTIALS","请核对企业、工号和密码或联系管理员");
    }
    public Result signIn(Login input,String request,String oldToken,String address) {
        String tenant=required(input.tenantCode,40,"企业代码"),no=required(input.employeeNo,50,"工号");
        Row row=db.find("""
            SELECT m.id,m.tenant_id,m.password_hash,m.status,m.employed,m.version FROM member m
            JOIN tenant t ON t.id=m.tenant_id WHERE t.code=? AND m.employee_no=?
            """,tenant,no);
        var attempt=limits.reserve("login",address,tenant,no,row);
        String hash=row==null || row.get("passwordHash")==null ? fallback : row.s("passwordHash");
        if(input.password==null || input.password.getBytes(StandardCharsets.UTF_8).length>72 ||
            !passwords.matches(input.password,hash) || row==null || !row.yes("employed") || !row.is("status","ACTIVE"))
            throw credentials();
        return tx.execute(status->{
            Row current=db.find("""
                SELECT status,employed,password_hash,version FROM member WHERE tenant_id=? AND id=? FOR UPDATE
                """,row.n("tenantId"),row.id());
            if(current==null || !current.yes("employed") || !current.is("status","ACTIVE") ||
                !same(hash,current.s("passwordHash")) || current.n("version")!=row.n("version"))throw credentials();
            if(oldToken!=null)logout(oldToken);
            String token=token();
            Actor a=access.actor(row.n("tenantId"),row.id(),request,csrf(token));
            db.update("INSERT INTO session_token(token_hash,tenant_id,member_id,csrf_hash,expires_at) VALUES(?,?,?,?,?)",
                Db.digest(token),a.tenant(),a.id(),Db.digest(a.csrf()),db.now().plus(TTL));
            actions.log(a,"MEMBER",a.id(),"登录","登录工作区",null);
            limits.success(attempt);
            return new Result(token,access.me(a));
        });
    }
    public void logout(String token) {
        db.update("DELETE FROM session_token WHERE token_hash=?",Db.digest(token));
    }
    public Row activate(Activate input,String request,String address) {
        String tenant=required(input.tenantCode,40,"企业代码"),no=required(input.employeeNo,50,"工号");
        validatePassword(input.password);
        Row row=db.find("""
            SELECT m.id,m.tenant_id,m.activation_hash,m.activation_expiry,m.status,m.employed FROM member m
            JOIN tenant t ON t.id=m.tenant_id WHERE t.code=? AND m.employee_no=?
            """,tenant,no);
        var attempt=limits.reserve("activate",address,tenant,no,row);
        String credential=Db.digest(required(input.token,100,"激活凭据"));
        String invalid="凭据无效或已到期，请联系管理员重新申请";
        check(row!=null&&row.is("status","PENDING")&&row.yes("employed")&&same(credential,row.s("activationHash"))
            &&row.instant("activationExpiry")!=null &&row.instant("activationExpiry").isAfter(db.now()),invalid);
        String encoded=passwords.encode(input.password);
        return tx.execute(state->{
            long t=row.n("tenantId");
            int updated=db.update("""
                UPDATE member SET password_hash=?,status='ACTIVE',activation_hash=NULL,activation_expiry=NULL,version=version+1
                WHERE tenant_id=? AND id=? AND employed=1 AND status='PENDING' AND activation_hash=? AND activation_expiry>?
                """,encoded,t,row.id(),credential,db.now());
            check(updated==1,invalid);
            clearSessions(t,row.id());
            Actor a=access.actor(t,row.id(),request,"");
            limits.success(attempt);
            return actions.record(a,"MEMBER",row.id(),"激活账号","一次性凭据已使用");
        });
    }

    public Row profile(Actor a,Profile p) {
        validateZone(p.timezone);
        boolean change=p.password!=null&&!p.password.isBlank();
        if(change)validatePassword(p.password);
        Row before=db.one("SELECT password_hash FROM member WHERE tenant_id=? AND id=?",a.tenant(),a.id());
        if(change)check(p.oldPassword!=null&&p.oldPassword.getBytes(StandardCharsets.UTF_8).length<=72&&
            passwords.matches(p.oldPassword,before.s("passwordHash")),"当前密码不正确");
        String encoded=change?passwords.encode(p.password):before.s("passwordHash");
        return actions.run(a,"profile",p,()->{
            changed(db.update("""
                UPDATE member SET timezone=?,password_hash=? WHERE tenant_id=? AND id=?
                 AND status='ACTIVE' AND employed=1 AND BINARY password_hash=BINARY ?
                """,p.timezone,encoded,a.tenant(),a.id(),before.s("passwordHash")));
            if(change)clearSessions(a.tenant(),a.id());
            return actions.record(a,"MEMBER",a.id(),"更新账户",change?"已更新密码并注销全部会话":"账户设置已更新");
        });
    }
    public static void validateZone(String zone) {
        check(zone!=null && ZoneId.getAvailableZoneIds().contains(zone),"请选择有效时区");
    }
    private void clearSessions(long tenant,long member) {
        db.update("DELETE FROM session_token WHERE tenant_id=? AND member_id=?",tenant,member);
    }
}
