package cn.xulan.org;

import static cn.xulan.core.Failure.*;

import cn.xulan.core.Actions;
import cn.xulan.core.Actor;
import cn.xulan.core.Db;
import cn.xulan.core.Failure;
import cn.xulan.core.Row;
import cn.xulan.delivery.Eligibility;
import cn.xulan.identity.Access;
import cn.xulan.identity.Sessions;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class Directory {
    private static final Duration ACTIVATION_TTL = Duration.ofDays(7);
    private static final Set<String> VALID_PERMISSIONS =
            Set.of(
                    "admin",
                    "org",
                    "assets",
                    "author",
                    "review",
                    "translate",
                    "proofread",
                    "distribute",
                    "approve",
                    "track",
                    "audit");
    private static final Set<String> PRIVILEGED_OPTIONS_ACTIONS =
            Set.of(
                    "admin",
                    "org",
                    "assets",
                    "author",
                    "review",
                    "translate",
                    "proofread",
                    "distribute",
                    "approve",
                    "track");
    private static final Set<String> BUSINESS_HANDLER_ROLES =
            Set.of(
                    "OWNER",
                    "REVIEWER",
                    "TRANSLATOR",
                    "PROOFREADER",
                    "DISTRIBUTOR",
                    "APPROVER",
                    "SUPERVISOR");

    private final Db db;
    private final Access access;
    private final Actions actions;
    private final CatalogCache cache;
    private final Eligibility eligibility;
    private final CatalogImpact catalog;
    private final RoleAssignments assignments;
    private final MemberChanges memberChanges;

    public Directory(
            Db db,
            Access access,
            Actions actions,
            CatalogCache cache,
            Eligibility eligibility) {
        this.db = db;
        this.access = access;
        this.actions = actions;
        this.cache = cache;
        this.eligibility = eligibility;
        this.catalog = new CatalogImpact(db);
        this.assignments = new RoleAssignments(db, actions, access);
        this.memberChanges = new MemberChanges(db, assignments, eligibility);
    }

    public record SettingsInput(String name, String timezone, List<String> languages, String contact) {}

    public record DictInput(String code, String name, Long parentId, Boolean active, String reason,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Long leaderId,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Long version,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String impactHash) {
        public DictInput(String code, String name, Long parentId, Boolean active, String reason) {
            this(code, name, parentId, active, reason, null, null, null);
        }
    }

    public record MemberInput(
            String employeeNo,
            String name,
            Long departmentId,
            Long jobId,
            Long regionId,
            Long managerId,
            String language,
            List<Long> deviceIds,
            Long version,
            @JsonInclude(JsonInclude.Include.NON_NULL) String reason,
            @JsonInclude(JsonInclude.Include.NON_NULL) String impactHash) {}

    public record StatusInput(String action, String reason, Long successorId) {}

    public record HandoverInput(Long successorId, String reason) {}

    public record Grant(String code, Long scopeId, Instant expiresAt) {}
    public record RoleAssignInput(List<String> roles, Long scopeId, Instant expiresAt, String reason,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<Grant> grants,
            @JsonInclude(JsonInclude.Include.NON_NULL) String baseline,
            @JsonInclude(JsonInclude.Include.NON_NULL) String impactHash) {
        public RoleAssignInput(List<String> roles, Long scopeId, Instant expiresAt, String reason) {
            this(roles, scopeId, expiresAt, reason, null, null, null);
        }
    }

    public record RoleCreateInput(String name, String code, List<String> permissions) {}

    // ---- 个人档案与企业设置 ----

    public Row profile(Actor a) {
        return memberDetailInternal(a.tenant(), a.id());
    }

    public Row settings(Actor a) {
        a.require("admin");
        Row t = db.one("SELECT name,timezone,languages,contact FROM tenant WHERE id=?", a.tenant());
        return Row.of(
                "name", t.s("name"),
                "timezone", t.s("timezone"),
                "languages", db.strings(t.s("languages")),
                "contact", t.s("contact"));
    }

    public Row saveSettings(Actor a, SettingsInput input) {
        a.require("admin");
        check(input != null, "请提交有效的企业设置");
        String name = required(input.name(), 100, "企业名称");
        Sessions.validateZone(input.timezone());
        String contact = limited(input.contact(), 120, "主管联系人");
        check(input.languages() != null && !input.languages().isEmpty(), "请至少启用一种工作语言");

        List<String> targetLangs = new ArrayList<>();
        for (String lang : input.languages()) {
            String code = required(lang, 16, "语种编码").toLowerCase(Locale.ROOT);
            if (!targetLangs.contains(code)) {
                targetLangs.add(code);
            }
        }

        return actions.run(
                a,
                "settings",
                input,
                () -> {
                    Row current = db.one("SELECT name,timezone,languages,contact FROM tenant WHERE id=? FOR UPDATE", a.tenant());
                    List<String> oldLangs = db.strings(current.s("languages"));

                    // 验证所有目标语种在企业字典中存在
                    List<Row> langDicts =
                            db.all(
                                    "SELECT id,code,active FROM dictionary WHERE tenant_id=? AND kind='languages'",
                                    a.tenant());
                    Map<String, Row> byCode = new LinkedHashMap<>();
                    for (Row row : langDicts) {
                        byCode.put(row.s("code").toLowerCase(Locale.ROOT), row);
                    }
                    for (String code : targetLangs) {
                        check(byCode.containsKey(code), "不支持的工作语言：" + code);
                    }

                    // 禁用正在使用的语种前核查在岗员工和未结任务
                    for (String oldCode : oldLangs) {
                        if (!targetLangs.contains(oldCode)) {
                            ensureLanguageNotInUse(a.tenant(), oldCode);
                        }
                    }

                    db.update(
                            "UPDATE tenant SET name=?,timezone=?,languages=?,contact=? WHERE id=?",
                            name,
                            input.timezone(),
                            db.json(targetLangs),
                            contact,
                            a.tenant());
                    for (Map.Entry<String, Row> entry : byCode.entrySet()) {
                        boolean enabled = targetLangs.contains(entry.getKey());
                        if (entry.getValue().yes("active") != enabled) {
                            db.update(
                                    "UPDATE dictionary SET active=? WHERE tenant_id=? AND id=?",
                                    enabled,
                                    a.tenant(),
                                    entry.getValue().id());
                        }
                    }
                    cache.bumpAndEvictAfterCommit(a.tenant(), "languages");
                    return actions.record(
                            a,
                            "TENANT",
                            a.tenant(),
                            "更新企业设置",
                            "企业 " + name + " · 时区 " + input.timezone() + " · 语种 " + String.join(",", targetLangs));
                });
    }

    // ---- 全局选项（权限裁剪 + Redis 字典缓存） ----

    public Row options(Actor a) {
        long t = a.tenant();
        long version = cache.catalogVersion(t);
        boolean canSeeAllDicts = hasAnyAction(a, PRIVILEGED_OPTIONS_ACTIONS);

        List<Row> departments = filterDictVisibility(cache.list(t, "departments", version), canSeeAllDicts);
        List<Row> jobs = filterDictVisibility(cache.list(t, "jobs", version), canSeeAllDicts);
        List<Row> regions = filterDictVisibility(cache.list(t, "regions", version), canSeeAllDicts);
        List<Row> languages = filterDictVisibility(cache.list(t, "languages", version), canSeeAllDicts);
        List<Row> devices = filterDictVisibility(cache.list(t, "devices", version), canSeeAllDicts);
        List<Row> categories = filterDictVisibility(cache.list(t, "categories", version), canSeeAllDicts);

        List<Row> roles =
                db.all("SELECT id,code,name FROM app_role WHERE tenant_id=? ORDER BY id ASC", t).stream()
                        .map(
                                r ->
                                        Row.of(
                                                "id", r.id(),
                                                "code", r.s("code"),
                                                "name", r.s("name"),
                                                "active", true))
                        .toList();

        List<Row> people = visiblePeopleForOptions(a);

        return Row.of(
                "departments", departments,
                "jobs", jobs,
                "regions", regions,
                "languages", languages,
                "devices", devices,
                "categories", categories,
                "roles", roles,
                "people", people);
    }

    private List<Row> visiblePeopleForOptions(Actor a) {
        long t = a.tenant();
        Set<String> businessPermissions = Set.of("author", "distribute");
        boolean hasAdmin = a.has("admin");
        boolean hasOrg = a.has("org");
        boolean hasBusiness = hasAnyAction(a, businessPermissions);

        // 仅具备 translate（没有 admin/org/author/distribute）时，仅返回具备校对资格（proofread）的人选
        if (!hasAdmin && !hasOrg && !hasBusiness) {
            if (!a.has("translate")) {
                return List.of();
            }
            return loadEligibleProofreadersForOptions(a);
        }

        boolean globalAccess = hasAdmin || a.scope("org").contains(0L);
        if (!globalAccess) {
            for (String action : businessPermissions) {
                if (a.scope(action).contains(0L)) {
                    globalAccess = true;
                    break;
                }
            }
        }

        List<Row> rawPeople;
        if (globalAccess) {
            rawPeople =
                    db.all(
                            """
                            SELECT m.id,m.employee_no,m.name,m.department_id,d.name department
                            FROM member m
                            JOIN dictionary d ON d.tenant_id=m.tenant_id AND d.id=m.department_id
                            WHERE m.tenant_id=? AND m.employed=1 AND m.status='ACTIVE'
                            ORDER BY m.id ASC
                            """,
                            t);
        } else if (!hasBusiness) {
            // 仅具备局部区域 org 权限：严格只返回所辖部门内成员，不混入全局主管或管理员
            Set<Long> orgDepts = a.scope("org");
            if (orgDepts.isEmpty()) {
                return List.of();
            }
            List<Object> args = new ArrayList<>();
            args.add(t);
            args.addAll(orgDepts);
            rawPeople =
                    db.all(
                            """
                            SELECT m.id,m.employee_no,m.name,m.department_id,d.name department
                            FROM member m
                            JOIN dictionary d ON d.tenant_id=m.tenant_id AND d.id=m.department_id
                            WHERE m.tenant_id=? AND m.employed=1 AND m.status='ACTIVE'
                              AND m.department_id IN """
                                    + Db.marks(orgDepts)
                                    + " ORDER BY m.id ASC",
                            args.toArray());
        } else {
            // 局部 author / distribute：本区人员 + 全局业务处理人（不含全局纯管理员）
            Set<Long> allowedDepartments = new LinkedHashSet<>();
            allowedDepartments.addAll(a.scope("org"));
            allowedDepartments.addAll(a.scope("author"));
            allowedDepartments.addAll(a.scope("distribute"));

            List<Object> args = new ArrayList<>();
            args.add(db.now());
            args.add(t);
            StringBuilder sql =
                    new StringBuilder(
                            """
                            SELECT DISTINCT m.id,m.employee_no,m.name,m.department_id,d.name department
                            FROM member m
                            JOIN dictionary d ON d.tenant_id=m.tenant_id AND d.id=m.department_id
                            LEFT JOIN role_grant g ON g.tenant_id=m.tenant_id AND g.member_id=m.id
                                AND (g.expires_at IS NULL OR g.expires_at>?)
                            LEFT JOIN app_role r ON r.tenant_id=g.tenant_id AND r.id=g.role_id
                            WHERE m.tenant_id=? AND m.employed=1 AND m.status='ACTIVE'
                              AND (
                            """);
            if (!allowedDepartments.isEmpty()) {
                sql.append(" m.department_id IN ").append(Db.marks(allowedDepartments)).append(" OR ");
                args.addAll(allowedDepartments);
            }
            sql.append(" (g.scope_id=0 AND r.code IN ")
                    .append(Db.marks(BUSINESS_HANDLER_ROLES))
                    .append(") ) ORDER BY m.id ASC");
            args.addAll(BUSINESS_HANDLER_ROLES);
            rawPeople = db.all(sql.toString(), args.toArray());
        }

        return formatPeopleOptions(a, rawPeople);
    }

    private List<Row> loadEligibleProofreadersForOptions(Actor a) {
        long t = a.tenant();
        Set<Long> translateScope = a.scope("translate");
        List<Object> args = new ArrayList<>();
        args.add(db.now());
        args.add(t);
        StringBuilder sql =
                new StringBuilder(
                        """
                        SELECT DISTINCT m.id,m.employee_no,m.name,m.department_id,d.name department
                        FROM member m
                        JOIN dictionary d ON d.tenant_id=m.tenant_id AND d.id=m.department_id
                        JOIN role_grant g ON g.tenant_id=m.tenant_id AND g.member_id=m.id
                            AND (g.expires_at IS NULL OR g.expires_at>?)
                        JOIN app_role r ON r.tenant_id=g.tenant_id AND r.id=g.role_id
                        WHERE m.tenant_id=? AND m.employed=1 AND m.status='ACTIVE'
                          AND JSON_CONTAINS(r.permissions, JSON_QUOTE('proofread'))
                        """);
        if (!translateScope.contains(0L) && !translateScope.isEmpty()) {
            sql.append(" AND (g.scope_id=0 OR g.scope_id IN ")
                    .append(Db.marks(translateScope))
                    .append(")");
            args.addAll(translateScope);
        }
        sql.append(" ORDER BY m.id ASC");
        List<Row> rawPeople = db.all(sql.toString(), args.toArray());
        return formatPeopleOptions(a, rawPeople);
    }

    private List<Row> formatPeopleOptions(Actor actor, List<Row> rawPeople) {
        long tenantId = actor.tenant();
        if (rawPeople.isEmpty()) {
            return List.of();
        }
        Map<Long, List<String>> roleMap = loadRoleCodesByMembers(tenantId, extractIds(rawPeople));
        List<Row> result = new ArrayList<>(rawPeople.size());
        for (Row row : rawPeople) {
            result.add(
                    Row.of(
                            "id", row.id(),
                            "employeeNo", row.s("employeeNo"),
                            "name", row.s("name"),
                            "department", row.s("department"),
                            "departmentId",row.n("departmentId"),
                            "canDistributeTo", actor.can("distribute",row.n("departmentId")),
                            "canShareWith", actor.id()!=row.id() && actor.can("author",row.n("departmentId")),
                            "roles", roleMap.getOrDefault(row.id(), List.of())));
        }
        return result;
    }

    // ---- 审计日志查询（A09-02） ----

    public Row auditLogs(
            Actor a,
            String q,
            String action,
            String objectType,
            Instant from,
            Instant to,
            int page,
            int size) {
        // An event can concern several departments. The actor's current department
        // does not establish authority over the event's subjects or free text.
        a.require("audit",0);
        long t = a.tenant();
        List<Object> args = new ArrayList<>();
        StringBuilder fromClause = new StringBuilder("FROM audit_event e WHERE e.tenant_id=?");
        args.add(t);

        if (q != null && !q.isBlank()) {
            String like = Db.like(q);
            fromClause.append(" AND (e.actor LIKE ? OR e.detail LIKE ? OR e.reason LIKE ? OR e.request_id LIKE ?)");
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (action != null && !action.isBlank()) {
            fromClause.append(" AND e.action LIKE ?");
            args.add(Db.like(action));
        }
        if (objectType != null && !objectType.isBlank()) {
            fromClause.append(" AND e.object_type=?");
            args.add(objectType.strip().toUpperCase(Locale.ROOT));
        }
        if (from != null) {
            fromClause.append(" AND e.created_at>=?");
            args.add(from);
        }
        if (to != null) {
            fromClause.append(" AND e.created_at<?");
            args.add(to);
        }

        return db.page(
                "e.id,e.actor,e.action,e.object_type,e.object_id,e.detail,e.reason,e.request_id,e.created_at",
                fromClause.toString(),
                "e.created_at DESC, e.id DESC",
                args,
                page,
                size);
    }

    // ---- 字典维护（A02） ----

    public List<Row> listDict(Actor a, String kind) {
        String normalized = normalizeKind(kind);
        List<Row> items = cache.list(a.tenant(), normalized);
        boolean canManage = a.has("org") || a.has("admin") || ("categories".equals(normalized) && a.has("author"));
        return filterDictVisibility(items, canManage);
    }

    public Row overview(Actor a, String kind) {
        return catalog.overview(a, normalizeKind(kind), cache.catalogVersion(a.tenant()));
    }

    public Row impact(Actor a, String kind, long id, DictInput input) {
        String normalized = normalizeKind(kind);
        CatalogImpact.requireEditor(a, normalized);
        long version = cache.catalogVersion(a.tenant());
        return evaluate(a, normalized, id, input, version, false).view();
    }

    private void checkParent(Actor a, String kind, long parentId, boolean compare) {
        if (parentId == 0L) return;
        check(Set.of("departments", "categories", "devices").contains(kind), "该字典不支持上下级层级");
        if ("departments".equals(kind) && compare) a.require("org", parentId);
        String parentKind = "devices".equals(kind) ? "products" : kind;
        Row parent = db.find("SELECT id,active FROM dictionary WHERE tenant_id=? AND kind=? AND id=?",
                a.tenant(), parentKind, parentId);
        check(parent != null && parent.yes("active"), "上级节点不存在或已停用");
    }

    private CatalogImpact.Review evaluate(Actor a, String kind, long id, DictInput input, long version, boolean write) {
        check(input != null, "请提交字典内容");
        boolean department = "departments".equals(kind);
        if (department) a.require("org", id);
        if (input.version() != null && input.version() != version) throw stale();
        Row existing = db.one("SELECT id,code,name,parent_id,active,leader_id FROM dictionary WHERE tenant_id=? AND kind=? AND id=?"
                + (write ? " FOR UPDATE" : ""), a.tenant(), kind, id);
        check(existing.is("code", required(input.code(), 60, "编码")), "稳定编码不能更改，请只调整名称或另建新条目");
        long parentId = input.parentId() == null ? 0L : input.parentId();
        boolean moving = existing.n("parentId") != parentId;
        boolean active = input.active() == null || input.active();
        if (department && moving) {
            check(existing.n("parentId") != 0L, "不能移动企业根部门");
            check(parentId != 0L, "请选择有效的上级部门");
        }
        if (moving || active) checkParent(a, kind, parentId, moving);
        if (moving && (department || "categories".equals(kind))) {
            checkNoHierarchyCycle(a.tenant(), kind, id, parentId);
        }
        if (moving || existing.yes("active") != active) required(input.reason(), 500, "变更说明");
        var blockers = new ArrayList<String>();
        if (existing.yes("active") && !active) {
            try {
                ensureDictCanDisable(a.tenant(), kind, existing);
            } catch (Failure failure) {
                if (write || failure.status == 403 || failure.status == 404) throw failure;
                blockers.add(failure.getMessage());
            }
        }
        var review = catalog.calculate(a, kind, existing, input, version, blockers, write);
        if (write && !review.view().is("impactHash", input.impactHash())) throw stale();
        return review;
    }

    public Row saveDict(Actor a, String kind, Long id, DictInput input) {
        String normalized = normalizeKind(kind);
        CatalogImpact.requireEditor(a, normalized);
        if (id != null && "departments".equals(normalized)) a.require("org", id);
        check(input != null, "请提交字典内容");
        String code = required(input.code(), "languages".equals(normalized) ? 16 : 60, "编码");
        String finalCode = "languages".equals(normalized) ? code.toLowerCase(Locale.ROOT) : code;
        String name = required(input.name(), 100, "名称");
        long parentId = input.parentId() == null ? 0L : input.parentId();
        boolean active = input.active() == null || input.active();
        String reason = limited(input.reason(), 500, "变更说明");

        return actions.run(a, "dict:" + normalized + ":" + (id == null ? "new" : id), input, () -> {
            long t = a.tenant();
            // Serialize the tree check with moves of other nodes and with role changes.
            long version = db.count("SELECT catalog_version FROM tenant WHERE id=? FOR UPDATE", t);
            if (input.version() != null && input.version() != version) throw stale();
            long savedId;
            if (id == null) {
                if (normalized.equals("departments")) {
                    check(parentId > 0, "请在企业根部门下新增部门");
                }
                checkParent(a, normalized, parentId, true);
                Long lead = catalog.leader(a, normalized, input.leaderId());
                if (db.count("SELECT count(*) FROM dictionary WHERE tenant_id=? AND kind=? AND LOWER(code)=LOWER(?)",
                        t, normalized, finalCode) > 0) {
                    throw conflict("DUPLICATE", "同企业内编码已存在：" + finalCode);
                }
                savedId = db.insert("INSERT INTO dictionary(tenant_id,kind,code,name,parent_id,active,leader_id) VALUES(?,?,?,?,?,?,?)",
                        t, normalized, finalCode, name, parentId, active, lead);
                actions.log(a, "DICT", savedId, "新建字典", normalized + " · " + finalCode + " " + name, reason);
            } else {
                var review = evaluate(a, normalized, id, input, version, true);
                db.update("""
                    UPDATE dictionary SET name=?,parent_id=?,active=?,
                       leader_id=CASE WHEN ? IS NULL THEN leader_id ELSE NULLIF(?,0) END
                    WHERE tenant_id=? AND kind=? AND id=?
                    """, name, parentId, active, input.leaderId(), input.leaderId(), t, normalized, id);
                savedId = id;
                Row state = review.view();
                String detail = normalized + " · " + finalCode + " · " + state.s("fromPath") + " → " + state.s("toPath")
                        + " · 在岗 " + state.n("members") + " · 新增范围 " + state.n("grantsGained")
                        + " · 移出范围 " + state.n("grantsLost") + " · 复核批次 " + state.n("affectedBatches");
                if (input.leaderId() != null) detail += " · 负责人 " + (input.leaderId()==0 ? "未指定" : state.s("leader"));
                actions.log(a, "DICT", savedId, active ? "更新字典" : "停用字典",
                        detail.length() > 1500 ? detail.substring(0, 1500) : detail, reason);
                for (long member : review.recheck()) eligibility.recheck(a, member, "组织移动，按新范围复核");
            }
            if ("languages".equals(normalized)) syncTenantLanguages(t, finalCode, active);
            cache.bumpAndEvictAfterCommit(t, normalized);
            return Row.id(savedId);
        });
    }

    // ---- 成员查询、新建、更新、状态、角色与影响 ----

    public Row listMembers(
            Actor a,
            String q,
            Long departmentId,
            Long jobId,
            Long deviceId,
            Long regionId,
            String language,
            String status,
            boolean includeChildren,
            int page,
            int size) {
        a.require("org");
        long t = a.tenant();
        Set<Long> allowedDepts = a.scope("org");
        boolean globalOrg = allowedDepts.contains(0L);

        Set<Long> targetDepts = null;
        if (departmentId != null) {
            Set<Long> requested = new LinkedHashSet<>(access.departments(t, departmentId, includeChildren));
            if (!globalOrg) {
                requested.retainAll(allowedDepts);
            }
            if (requested.isEmpty()) {
                return Row.page(List.of(), page, size);
            }
            targetDepts = requested;
        } else if (!globalOrg) {
            if (allowedDepts.isEmpty()) {
                return Row.page(List.of(), page, size);
            }
            targetDepts = allowedDepts;
        }

        List<Object> args = new ArrayList<>();
        StringBuilder from =
                new StringBuilder(
                        """
                        FROM member m
                        JOIN dictionary d ON d.tenant_id=m.tenant_id AND d.id=m.department_id
                        JOIN dictionary j ON j.tenant_id=m.tenant_id AND j.id=m.job_id
                        LEFT JOIN dictionary r ON r.tenant_id=m.tenant_id AND r.id=m.region_id
                        LEFT JOIN member mgr ON mgr.tenant_id=m.tenant_id AND mgr.id=m.manager_id
                        WHERE m.tenant_id=?
                        """);
        args.add(t);

        if (targetDepts != null) {
            from.append(" AND m.department_id IN ").append(Db.marks(targetDepts));
            args.addAll(targetDepts);
        }
        if (q != null && !q.isBlank()) {
            String like = Db.like(q);
            from.append(" AND (m.employee_no LIKE ? OR m.name LIKE ?)");
            args.add(like);
            args.add(like);
        }
        if (jobId != null) {
            from.append(" AND m.job_id=?");
            args.add(jobId);
        }
        if (regionId != null) {
            from.append(" AND m.region_id=?");
            args.add(regionId);
        }
        if (language != null && !language.isBlank()) {
            from.append(" AND m.language=?");
            args.add(language.strip().toLowerCase(Locale.ROOT));
        }
        if (status != null && !status.isBlank()) {
            from.append(" AND m.status=?");
            args.add(status.strip().toUpperCase(Locale.ROOT));
        }
        if (deviceId != null) {
            from.append(
                    " AND EXISTS (SELECT 1 FROM service_device sd WHERE sd.tenant_id=m.tenant_id AND sd.member_id=m.id AND sd.device_id=?)");
            args.add(deviceId);
        }

        Row paged =
                db.page(
                        """
                        m.id,m.employee_no,m.name,m.department_id,d.name department,
                        m.job_id,j.name job,m.region_id,r.name region,m.language,
                        m.manager_id,mgr.name manager,m.status,m.employed,m.version
                        """,
                        from.toString(),
                        "m.updated_at DESC, m.id ASC",
                        args,
                        page,
                        size);

        @SuppressWarnings("unchecked")
        List<Row> items = (List<Row>) paged.get("items");
        enrichMembers(t, items);
        return paged;
    }

    public Row getMember(Actor a, long id) {
        a.require("org");
        Row member = memberDetailInternal(a.tenant(), id);
        a.require("org", member.n("departmentId"));
        return member;
    }

    public Row memberImpact(Actor a, long id) {
        a.require("org");
        long t = a.tenant();
        Row m = db.one("SELECT id,department_id FROM member WHERE tenant_id=? AND id=?", t, id);
        a.require("org", m.n("departmentId"));

        long assets =
                db.count("SELECT count(*) FROM asset WHERE tenant_id=? AND owner_id=? AND status='ACTIVE'", t, id);
        long approvals =
                db.count(
                        "SELECT count(*) FROM approval WHERE tenant_id=? AND reviewer_id=? AND status='PENDING'",
                        t,
                        id);
        long translations =
                db.count(
                        """
                        SELECT count(*) FROM translation
                        WHERE tenant_id=? AND (translator_id=? OR proofreader_id=?) AND status IN ('OPEN','REVIEW','RETURNED')
                        """,
                        t,
                        id,
                        id);
        long batches =
                db.count(
                        "SELECT count(*) FROM distribution_batch WHERE tenant_id=? AND responsible_id=? AND followup='OPEN'",
                        t,
                        id);
        long grants =
                db.count(
                        """
                        SELECT count(*) FROM access_grant g
                        JOIN delivery d ON d.tenant_id=g.tenant_id AND d.id=g.delivery_id
                        WHERE g.tenant_id=? AND d.member_id=? AND g.status='ACTIVE'
                        """,
                        t,
                        id);
        long shares =
                db.count(
                        """
                        SELECT count(*) FROM collaboration
                        WHERE tenant_id=? AND member_id=? AND revoked_at IS NULL AND (expires_at IS NULL OR expires_at>?)
                        """,
                        t,
                        id,
                        db.now());

        // 仅返回资产元数据清单（绝不返回正文内容），供移交影响预览使用
        var filter = new ArrayList<Object>(List.of(t, id));
        String scope = "";
        if (!a.scope("org").contains(0L)) {
            scope = " AND x.department_id IN " + Db.marks(a.scope("org"));
            filter.addAll(a.scope("org"));
        }
        List<Row> assetList =
                assets > 0
                        ? db.all(
                                """
                                SELECT x.id,x.code,x.title,x.department_id,d.name department
                                FROM asset x
                                JOIN dictionary d ON d.tenant_id=x.tenant_id AND d.id=x.department_id
                                WHERE x.tenant_id=? AND x.owner_id=? AND x.status='ACTIVE'
                                """ + scope + " ORDER BY x.id ASC", filter.toArray())
                        : List.of();

        return Row.of(
                "assets", assets,
                "tasks", approvals + translations + batches,
                "approvals", approvals,
                "translations", translations,
                "batches", batches,
                "grants", grants,
                "shares", shares,
                "assetList", assetList,
                "restrictedAssets", assets - assetList.size());
    }

    public Row handoverMemberAssets(Actor a, long id, HandoverInput input) {
        a.require("org");
        check(input != null, "请提交移交参数");
        check(input.successorId() != null && input.successorId() > 0, "请选择接替责任人");
        String reason = required(input.reason(), 500, "移交原因");

        return actions.run(
                a,
                "member_handover:" + id,
                input,
                () -> {
                    long t = a.tenant();
                    Row member =
                            db.one(
                                    "SELECT id,employee_no,name,department_id,status,employed FROM member WHERE tenant_id=? AND id=? FOR UPDATE",
                                    t,
                                    id);
                    a.require("org", member.n("departmentId"));
                    check(!member.yes("employed"), "仅已离职人员可办理后续资产移交，在岗人员请在资产详情移交");
                    long transferred = transferOwnedAssetsToSuccessor(a, member, input.successorId(), reason, true);
                    actions.log(
                            a,
                            "MEMBER",
                            id,
                            "后续移交离职资产",
                            member.s("employeeNo")
                                    + " "
                                    + member.s("name")
                                    + " · 共移交 "
                                    + transferred
                                    + " 项资产 -> 成员 #"
                                    + input.successorId(),
                            reason);
                    return Row.id(id).with("count", transferred, "successorId", input.successorId());
                });
    }

    public Row reviewMemberChange(Actor a, long id, MemberInput input) {
        a.require("org");
        check(input!=null && input.departmentId()!=null && input.jobId()!=null, "请填写部门和岗位");
        a.require("org",input.departmentId());
        Row before = getMember(a,id);
        check(before.yes("employed"), "已离职人员的档案只读");
        check(before.is("employeeNo",input.employeeNo()), "工号创建后不可修改");
        if (input.version()==null || before.n("version")!=input.version()) throw stale();
        if(input.managerId()!=null)requireValidManager(a.tenant(),id,input.managerId());
        String lang = input.language()==null ? "" : input.language().strip().toLowerCase(Locale.ROOT);
        Row next = Row.id(id).with("name",required(input.name(),80,"姓名"),
                "departmentId",input.departmentId(),"jobId",input.jobId(),"regionId",input.regionId(),
                "managerId",input.managerId(),"language",lang,"status",before.s("status"),
                "employed",true,"version",input.version(),"deviceIds",dedupIds(input.deviceIds()).stream().sorted().toList());
        return memberChanges.review(a,before,next);
    }

    Map<Long,Row> reviewImports(Actor a,Map<Long,Row> people) {
        return memberChanges.consequences(a,people);
    }

    public Row saveMember(Actor a, Long id, MemberInput input) {
        a.require("org");
        check(input != null, "请提交成员信息");
        String employeeNo = required(input.employeeNo(), 50, "工号");
        String name = required(input.name(), 80, "姓名");
        check(input.departmentId() != null && input.departmentId() > 0, "请选择所属部门");
        check(input.jobId() != null && input.jobId() > 0, "请选择岗位");
        a.require("org", input.departmentId());

        String language =
                input.language() == null || input.language().isBlank()
                        ? null
                        : limited(input.language().strip().toLowerCase(Locale.ROOT), 16, "工作语言");
        List<Long> deviceIds = dedupIds(input.deviceIds());

        return actions.run(
                a,
                "member:" + (id == null ? "new" : id),
                input,
                () -> {
                    long t = a.tenant();
                    // Serialize hierarchy edits with import confirmation before checking the manager chain.
                    db.one("SELECT id FROM tenant WHERE id=? FOR UPDATE",t);
                    requireActiveDict(t, "departments", input.departmentId(), "部门");
                    requireActiveDict(t, "jobs", input.jobId(), "岗位");
                    if (input.regionId() != null) {
                        requireActiveDict(t, "regions", input.regionId(), "地区");
                    }
                    if (language != null) {
                        requireActiveLanguageCode(t, language);
                    }
                    for (Long deviceId : deviceIds) {
                        requireActiveDict(t, "devices", deviceId, "服务设备");
                    }

                    if (id == null) {
                        if (input.managerId() != null) {
                            requireValidManager(t, null, input.managerId());
                        }
                        if (db.count("SELECT count(*) FROM member WHERE tenant_id=? AND employee_no=?", t, employeeNo)
                                > 0) {
                            throw conflict("DUPLICATE", "工号已存在，离职工号不可复用：" + employeeNo);
                        }
                        String token = Sessions.token();
                        String tz = db.one("SELECT timezone FROM tenant WHERE id=?", t).s("timezone");
                        long newId =
                                db.insert(
                                        """
                                        INSERT INTO member(tenant_id,employee_no,name,department_id,job_id,region_id,language,manager_id,
                                            status,employed,timezone,activation_hash,activation_expiry,version)
                                        VALUES(?,?,?,?,?,?,?,?,'PENDING',1,?,?,?,1)
                                        """,
                                        t,
                                        employeeNo,
                                        name,
                                        input.departmentId(),
                                        input.jobId(),
                                        input.regionId(),
                                        language,
                                        input.managerId(),
                                        tz,
                                        Db.digest(token),
                                        db.now().plus(ACTIVATION_TTL));
                        replaceMemberDevices(t, newId, deviceIds);
                        // 新建成员仅赋予普通员工角色，不默认提权
                        db.update(
                                """
                                INSERT INTO role_grant(tenant_id,member_id,role_id,scope_id)
                                SELECT tenant_id,?,id,0 FROM app_role WHERE tenant_id=? AND code='EMPLOYEE'
                                ON DUPLICATE KEY UPDATE scope_id=scope_id
                                """,
                                newId,
                                t);
                        recordMemberChange(t, newId, "新员工入职：" + name + "（" + employeeNo + "），请复核适用资料并按需补发");
                        actions.log(a, "MEMBER", newId, "新增成员", employeeNo + " " + name, null);
                        return Row.id(newId).with("token", token);
                    } else {
                        Row existing =
                                db.one(
                                        """
                                        SELECT id,employee_no,name,department_id,job_id,region_id,language,manager_id,status,employed,version
                                        FROM member WHERE tenant_id=? AND id=? FOR UPDATE
                                        """,
                                        t,
                                        id);
                        a.require("org", existing.n("departmentId"));
                        check(existing.yes("employed"), "已离职人员的档案只读");
                        check(input.version() != null, "请先加载最新的成员资料");
                        check(existing.s("employeeNo").equals(employeeNo), "工号创建后不可修改");
                        Row impact=reviewMemberChange(a,id,input);
                        if (!impact.is("impactHash",input.impactHash())) throw stale();
                        String reason=impact.yes("transfer") ? required(input.reason(),450,"变更原因") :
                                limited(input.reason(),450,"变更原因");

                        List<Long> oldDevices =
                                db.all(
                                                "SELECT device_id FROM service_device WHERE tenant_id=? AND member_id=? ORDER BY device_id",
                                                t,
                                                id)
                                        .stream()
                                        .map(r -> r.n("deviceId"))
                                        .toList();

                        changed(db.update("""
                            UPDATE member SET name=?,department_id=?,job_id=?,region_id=?,language=?,manager_id=?,version=version+1
                            WHERE tenant_id=? AND id=? AND version=? AND employed=1
                            """, name, input.departmentId(), input.jobId(), input.regionId(), language,
                            input.managerId(), t, id, input.version()));

                        replaceMemberDevices(t, id, deviceIds);

                        List<String> diffs = new ArrayList<>();
                        if (existing.n("departmentId") != input.departmentId()) diffs.add("部门调动");
                        if (existing.n("jobId") != input.jobId()) diffs.add("岗位变更");
                        if (!Objects.equals(existing.nullable("regionId"), input.regionId())) diffs.add("地区变更");
                        if (!Objects.equals(blankToNull(existing.s("language")), language)) diffs.add("工作语言变更");
                        if (!new LinkedHashSet<>(oldDevices).equals(new LinkedHashSet<>(deviceIds))) diffs.add("服务设备变更");

                        if (!diffs.isEmpty()) {
                            String changeReason = String.join("、", diffs) + " · " + reason;
                            recordMemberChange(t, id, changeReason);
                            eligibility.recheck(a, id, changeReason);
                        }
                        actions.log(
                                a,
                                "MEMBER",
                                id,
                                diffs.isEmpty() ? "更新成员资料" : "人员变动与调岗",
                                employeeNo + " · " + impact.s("changes"), reason);
                        return Row.id(id);
                    }
                });
    }

    public Row changeMemberStatus(Actor a, long id, StatusInput input) {
        a.require("org");
        check(input != null, "请提交状态操作参数");
        String action = required(input.action(), 20, "操作类型").toUpperCase(Locale.ROOT);
        check(Set.of("DISABLE", "ENABLE", "LEAVE", "REISSUE").contains(action), "不支持的状态操作：" + action);
        String reason = required(input.reason(), 500, "操作原因");

        return actions.run(
                a,
                "member_status:" + id + ":" + action,
                input,
                () -> {
                    long t = a.tenant();
                    // 序列化影响可用管理员数量的并发状态变更，防止同时移除/停用最后两位管理员
                    db.one("SELECT id FROM tenant WHERE id=? FOR UPDATE", t);
                    Row existing =
                            db.one(
                                    "SELECT id,employee_no,name,department_id,status,employed,password_hash FROM member WHERE tenant_id=? AND id=? FOR UPDATE",
                                    t,
                                    id);
                    a.require("org", existing.n("departmentId"));

                    if ("DISABLE".equals(action) || "LEAVE".equals(action)) {
                        ensureCanManagePrivilegedAccount(a, t, id);
                        ensureNotLastActiveAdmin(t, id);
                        boolean leave = "LEAVE".equals(action);
                        if (leave && input.successorId() != null) {
                            // 离职指定接替人时先校验接替人资格与全部资产部门权限，不合规整事务回滚
                            transferOwnedAssetsToSuccessor(a, existing, input.successorId(), reason, false);
                        }
                        db.update(
                                """
                                UPDATE member SET status='DISABLED',employed=?,activation_hash=NULL,activation_expiry=NULL,version=version+1
                                WHERE tenant_id=? AND id=?
                                """,
                                leave ? 0 : (existing.yes("employed") ? 1 : 0),
                                t,
                                id);
                        // 立即注销全部活跃会话与工作区协作权限
                        db.update("DELETE FROM session_token WHERE tenant_id=? AND member_id=?", t, id);
                        db.update(
                                "UPDATE collaboration SET revoked_at=? WHERE tenant_id=? AND member_id=? AND revoked_at IS NULL",
                                db.now(),
                                t,
                                id);

                        if (leave) {
                            db.update("DELETE FROM role_grant WHERE tenant_id=? AND member_id=?", t, id);
                            if (input.successorId() == null) {
                                notifyPendingAssetHandover(a, existing);
                            }
                        }
                        String changeNote = (leave ? "员工离职：" : "账号停用：") + reason;
                        recordMemberChange(t, id, changeNote);
                        eligibility.recheck(a, id, changeNote);
                        actions.log(
                                a,
                                "MEMBER",
                                id,
                                leave ? "办理离职" : "停用账号",
                                existing.s("employeeNo") + " " + existing.s("name"),
                                reason);
                        return Row.id(id);
                    }

                    if ("ENABLE".equals(action)) {
                        ensureCanManagePrivilegedAccount(a, t, id);
                        check(existing.yes("employed"), "已离职人员不能直接恢复账号");
                        String nextStatus =
                                existing.get("passwordHash") != null && !existing.s("passwordHash").isBlank()
                                        ? "ACTIVE"
                                        : "PENDING";
                        db.update(
                                "UPDATE member SET status=?,version=version+1 WHERE tenant_id=? AND id=?",
                                nextStatus,
                                t,
                                id);
                        recordMemberChange(t, id, "恢复账号（不自动恢复历史分发授权）：" + reason);
                        actions.log(
                                a,
                                "MEMBER",
                                id,
                                "恢复账号",
                                existing.s("employeeNo") + " " + existing.s("name") + " -> " + nextStatus,
                                reason);
                        return Row.id(id);
                    }

                    // REISSUE：重发一次性激活凭据，旧凭据与旧会话立即作废
                    check(existing.yes("employed"), "已离职人员不能重发激活凭据");
                    ensureCanManagePrivilegedAccount(a, t, id);
                    ensureNotLastActiveAdmin(t, id);
                    String token = Sessions.token();
                    db.update(
                            """
                            UPDATE member SET status='PENDING',password_hash=NULL,activation_hash=?,activation_expiry=?,version=version+1
                            WHERE tenant_id=? AND id=?
                            """,
                            Db.digest(token),
                            db.now().plus(ACTIVATION_TTL),
                            t,
                            id);
                    db.update("DELETE FROM session_token WHERE tenant_id=? AND member_id=?", t, id);
                    actions.log(
                            a,
                            "MEMBER",
                            id,
                            "重发激活凭据",
                            existing.s("employeeNo") + " " + existing.s("name") + "（旧凭据与历史会话已作废）",
                            reason);
                    return Row.id(id).with("token", token);
                });
    }

    public Row memberRoles(Actor a, long id) {
        return assignments.read(a, id);
    }

    public Row previewRoles(Actor a, long id, RoleAssignInput input) {
        return assignments.preview(a, id, input);
    }

    public Row assignRoles(Actor a, long id, RoleAssignInput input) {
        return assignments.save(a, id, input);
    }

    // ---- 角色清单与自定义角色（A04） ----

    public List<Row> listRoles(Actor a) {
        allow(a.has("admin") || a.has("org"));
        boolean global = a.can("admin", 0);
        String extra = global ? """
                ,(SELECT COUNT(DISTINCT m.id) FROM role_grant g
                    JOIN member m ON m.tenant_id=g.tenant_id AND m.id=g.member_id
                    WHERE m.tenant_id=r.tenant_id AND g.role_id=r.id AND m.employed=1
                      AND (g.expires_at IS NULL OR g.expires_at>?)) member_count
                """ : "";
        String sql = "SELECT r.id,r.code,r.name,r.permissions,r.builtin,r.version" + extra
                + " FROM app_role r WHERE r.tenant_id=? ORDER BY r.builtin DESC, r.id ASC";
        List<Row> rows = global ? db.all(sql,db.now(),a.tenant()) : db.all(sql,a.tenant());
        List<Row> result = new ArrayList<>(rows.size());
        for (Row r : rows) {
            result.add(
                    Row.of(
                            "id", r.id(),
                            "code", r.s("code"),
                            "name", r.s("name"),
                            "permissions", db.strings(r.s("permissions")),
                            "version", r.n("version"),
                            "memberCount", r.get("memberCount"),
                            "builtin", r.yes("builtin")));
        }
        return result;
    }

    static List<String> permissions(List<String> proposed) {
        List<String> perms = new ArrayList<>();
        if (proposed != null) {
            for (String p : proposed) {
                String clean = required(p, 32, "权限码").toLowerCase(Locale.ROOT);
                check(!"admin".equals(clean), "自定义角色不允许包含企业管理员（admin）权限");
                check(VALID_PERMISSIONS.contains(clean), "不支持的权限码：" + clean);
                if (!perms.contains(clean)) perms.add(clean);
            }
        }
        return perms;
    }

    public Row createRole(Actor a, RoleCreateInput input) {
        a.require("admin",0);
        check(input != null, "请提交角色定义");
        String code = required(input.code(), 40, "角色编码").toUpperCase(Locale.ROOT);
        check(code.matches("[A-Z][A-Z0-9_]{1,39}"), "角色编码需为 2-40 位大写字母、数字或下划线");
        String name = required(input.name(), 80, "角色名称");
        List<String> perms = permissions(input.permissions());

        return actions.run(
                a,
                "role:create:" + code,
                input,
                () -> {
                    long t = a.tenant();
                    if (db.count("SELECT count(*) FROM app_role WHERE tenant_id=? AND code=?", t, code) > 0) {
                        throw conflict("DUPLICATE", "角色编码已存在：" + code);
                    }
                    long id =
                            db.insert(
                                    "INSERT INTO app_role(tenant_id,code,name,permissions,builtin) VALUES(?,?,?,?,0)",
                                    t,
                                    code,
                                    name,
                                    db.json(perms));
                    actions.log(
                            a,
                            "ROLE",
                            id,
                            "新建角色",
                            code + " " + name + " [" + String.join(",", perms) + "]",
                            null);
                    return Row.id(id);
                });
    }

    // ---- 内部通用辅助方法 ----

    public Row memberDetailInternal(long tenantId, long memberId) {
        Row row =
                db.one(
                        """
                        SELECT m.id,m.employee_no,m.name,m.department_id,d.name department,
                               m.job_id,j.name job,m.region_id,r.name region,m.language,
                               m.manager_id,mgr.name manager,m.status,m.employed,m.version
                        FROM member m
                        JOIN dictionary d ON d.tenant_id=m.tenant_id AND d.id=m.department_id
                        JOIN dictionary j ON j.tenant_id=m.tenant_id AND j.id=m.job_id
                        LEFT JOIN dictionary r ON r.tenant_id=m.tenant_id AND r.id=m.region_id
                        LEFT JOIN member mgr ON mgr.tenant_id=m.tenant_id AND mgr.id=m.manager_id
                        WHERE m.tenant_id=? AND m.id=?
                        """,
                        tenantId,
                        memberId);
        enrichMembers(tenantId, List.of(row));
        return row;
    }

    private void enrichMembers(long tenantId, List<Row> members) {
        if (members.isEmpty()) return;
        List<Long> ids = extractIds(members);
        Map<Long, List<Long>> devIds = new LinkedHashMap<>();
        Map<Long, List<String>> devNames = new LinkedHashMap<>();
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.addAll(ids);
        for (Row sd :
                db.all(
                        """
                        SELECT sd.member_id,sd.device_id,d.name
                        FROM service_device sd
                        JOIN dictionary d ON d.tenant_id=sd.tenant_id AND d.id=sd.device_id
                        WHERE sd.tenant_id=? AND sd.member_id IN """
                                + Db.marks(ids)
                                + " ORDER BY sd.device_id ASC",
                        args.toArray())) {
            long mid = sd.n("memberId");
            devIds.computeIfAbsent(mid, k -> new ArrayList<>()).add(sd.n("deviceId"));
            devNames.computeIfAbsent(mid, k -> new ArrayList<>()).add(sd.s("name"));
        }

        Map<Long, List<String>> roleMap = loadRoleCodesByMembers(tenantId, ids);
        Map<Long, Long> ownedAssetCounts = loadOwnedAssetCounts(tenantId, ids);
        for (Row m : members) {
            long mid = m.id();
            m.put("deviceIds", devIds.getOrDefault(mid, List.of()));
            m.put("devices", devNames.getOrDefault(mid, List.of()));
            m.put("roles", roleMap.getOrDefault(mid, List.of()));
            m.put("ownedAssets", ownedAssetCounts.getOrDefault(mid, 0L));
            m.put("employed", m.yes("employed"));
            if (m.get("language") != null && m.s("language").isBlank()) {
                m.put("language", null);
            }
        }
    }

    private Map<Long, Long> loadOwnedAssetCounts(long tenantId, List<Long> memberIds) {
        Map<Long, Long> map = new LinkedHashMap<>();
        if (memberIds.isEmpty()) return map;
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.addAll(memberIds);
        for (Row row :
                db.all(
                        "SELECT owner_id,count(*) cnt FROM asset WHERE tenant_id=? AND status='ACTIVE' AND owner_id IN "
                                + Db.marks(memberIds)
                                + " GROUP BY owner_id",
                        args.toArray())) {
            map.put(row.n("ownerId"), row.n("cnt"));
        }
        return map;
    }

    private Map<Long, List<String>> loadRoleCodesByMembers(long tenantId, List<Long> memberIds) {
        Map<Long, List<String>> map = new LinkedHashMap<>();
        if (memberIds.isEmpty()) return map;
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(db.now());
        args.addAll(memberIds);
        for (Row row :
                db.all(
                        """
                        SELECT DISTINCT g.member_id,r.code
                        FROM role_grant g
                        JOIN app_role r ON r.tenant_id=g.tenant_id AND r.id=g.role_id
                        WHERE g.tenant_id=? AND (g.expires_at IS NULL OR g.expires_at>?)
                          AND g.member_id IN """
                                + Db.marks(memberIds)
                                + " ORDER BY r.code ASC",
                        args.toArray())) {
            map.computeIfAbsent(row.n("memberId"), k -> new ArrayList<>()).add(row.s("code"));
        }
        return map;
    }

    public void replaceMemberDevices(long tenantId, long memberId, Collection<Long> deviceIds) {
        db.update("DELETE FROM service_device WHERE tenant_id=? AND member_id=?", tenantId, memberId);
        for (Long deviceId : deviceIds) {
            db.update(
                    "INSERT INTO service_device(tenant_id,member_id,device_id) VALUES(?,?,?)",
                    tenantId,
                    memberId,
                    deviceId);
        }
    }

    public void recordMemberChange(long tenantId, long memberId, String reason) {
        db.update(
                "INSERT INTO member_change(tenant_id,member_id,reason,status,created_at) VALUES(?,?,?,'OPEN',?)",
                tenantId,
                memberId,
                limited(reason, 500, "变动原因"),
                db.now());
    }

    private long transferOwnedAssetsToSuccessor(
            Actor a, Row leavingMember, long successorId, String reason, boolean requireNonEmpty) {
        long t = a.tenant();
        long leavingId = leavingMember.id();
        check(successorId != leavingId, "接替人不能为离职人员本人");

        List<Row> ownedAssets =
                db.all(
                        """
                        SELECT id,code,title,department_id
                        FROM asset
                        WHERE tenant_id=? AND owner_id=? AND status='ACTIVE'
                        ORDER BY id ASC FOR UPDATE
                        """,
                        t,
                        leavingId);
        if (ownedAssets.isEmpty()) {
            check(!requireNonEmpty, "该离职成员名下已无待移交的活跃资产");
            // 即便名下无活跃资产，也校验所选接替人确为本企业在岗激活成员
            access.assignee(a, successorId, "author", leavingMember.n("departmentId"));
            return 0L;
        }

        // 逐项校验操作人 org 范围与接替人 author 权限及资产部门范围（管理员不读正文）
        Actor successor = null;
        for (Row asset : ownedAssets) {
            long deptId = asset.n("departmentId");
            a.require("org", deptId);
            successor = access.assignee(a, successorId, "author", deptId);
        }

        String fromLabel = leavingMember.s("name") + "（" + leavingMember.s("employeeNo") + "）";
        String toLabel = successor != null ? successor.name() : ("成员 #" + successorId);
        for (Row asset : ownedAssets) {
            long assetId = asset.id();
            changed(
                    db.update(
                            "UPDATE asset SET owner_id=?,version=version+1,updated_at=? WHERE tenant_id=? AND id=? AND owner_id=? AND status='ACTIVE'",
                            successorId,
                            db.now(),
                            t,
                            assetId,
                            leavingId));
            // 仅更新资产当前责任人，保留历史作者/提交人/审批署名，并逐资产写审计事件
            actions.log(
                    a,
                    "ASSET",
                    assetId,
                    "离职资产移交",
                    asset.s("code") + " " + asset.s("title") + " · " + fromLabel + " -> " + toLabel,
                    reason);
        }

        actions.notify(
                t,
                successorId,
                "离职资产责任移交",
                "已接收 " + ownedAssets.size() + " 项活跃资产的责任人权限（原因：" + reason + "）。",
                "/assets?mine=true",
                "handover:" + leavingId + ":" + successorId + ":" + a.request());
        return ownedAssets.size();
    }

    private void notifyPendingAssetHandover(Actor a, Row leavingMember) {
        long t = a.tenant();
        long leavingId = leavingMember.id();
        long ownedAssets =
                db.count(
                        "SELECT count(*) FROM asset WHERE tenant_id=? AND owner_id=? AND status='ACTIVE'",
                        t,
                        leavingId);
        if (ownedAssets > 0) {
            actions.notify(
                    t,
                    a.id(),
                    "离职成员资产待移交",
                    leavingMember.s("name")
                            + "（"
                            + leavingMember.s("employeeNo")
                            + "）离职后仍有 "
                            + ownedAssets
                            + " 项活跃资产待后续移交，请在成员页办理移交。",
                    "/org/members",
                    "pending-handover:" + leavingId);
        }
    }

    /**
     * 防止局部组织管理员对企业管理员或拥有超出自身 org 范围的高权限账号执行重发激活码/停用/离职操作。
     */
    private void ensureCanManagePrivilegedAccount(Actor a, long tenantId, long targetMemberId) {
        if (a.has("admin")) return;
        Set<Long> orgScope = a.scope("org");
        boolean globalOrg = orgScope.contains(0L);
        List<Row> grants =
                db.all(
                        """
                        SELECT r.code,g.scope_id FROM role_grant g
                        JOIN app_role r ON r.tenant_id=g.tenant_id AND r.id=g.role_id
                        WHERE g.tenant_id=? AND g.member_id=?
                          AND (g.expires_at IS NULL OR g.expires_at>?)
                          AND r.code<>'EMPLOYEE'
                        """,
                        tenantId,
                        targetMemberId,
                        db.now());
        for (Row g : grants) {
            String code = g.s("code");
            long scopeId = g.n("scopeId");
            if ("ADMIN".equals(code)) {
                throw forbidden();
            }
            if (!globalOrg && (scopeId == 0L || !orgScope.contains(scopeId))) {
                throw forbidden();
            }
        }
    }

    private void ensureNotLastActiveAdmin(long tenantId, long targetMemberId) {
        long isAdmin =
                db.count(
                        """
                        SELECT count(*) FROM role_grant g
                        JOIN app_role r ON r.tenant_id=g.tenant_id AND r.id=g.role_id
                        WHERE g.tenant_id=? AND g.member_id=? AND r.code='ADMIN'
                          AND (g.expires_at IS NULL OR g.expires_at>?)
                        """,
                        tenantId,
                        targetMemberId,
                        db.now());
        if (isAdmin == 0) return;

        RoleAssignments.requireAnotherAdmin(db, tenantId, targetMemberId);
    }

    private void requireValidManager(long tenantId, Long memberId, long managerId) {
        check(memberId == null || memberId != managerId, "直属主管不能指向本人");
        Row mgr =
                db.find(
                        "SELECT id,employed FROM member WHERE tenant_id=? AND id=? AND employed=1",
                        tenantId,
                        managerId);
        check(mgr != null, "直属主管不存在或已离职");
        if (memberId == null) return;

        // 向上追溯主管链检测环路
        Set<Long> visited = new LinkedHashSet<>();
        visited.add(memberId);
        Long cursor = managerId;
        while (cursor != null) {
            check(visited.add(cursor), "主管关系不能形成管理环");
            Row next = db.find("SELECT manager_id FROM member WHERE tenant_id=? AND id=?", tenantId, cursor);
            cursor = next == null ? null : next.nullable("managerId");
        }
    }

    private void checkNoHierarchyCycle(long tenantId, String kind, long nodeId, long newParentId) {
        check(nodeId != newParentId, "节点不能移动到自身下级");
        Set<Long> visited = new LinkedHashSet<>();
        visited.add(nodeId);
        long cursor = newParentId;
        while (cursor != 0L) {
            check(visited.add(cursor), "不能将节点移动到自身或其后代节点下");
            Row row =
                    db.find(
                            "SELECT parent_id FROM dictionary WHERE tenant_id=? AND kind=? AND id=?",
                            tenantId,
                            kind,
                            cursor);
            cursor = row == null ? 0L : row.n("parentId");
        }
    }

    private void ensureDictCanDisable(long tenantId, String kind, Row existing) {
        long id = existing.id();
        String path = switch (kind) {
            case "departments" -> "$.departmentIds";
            case "regions" -> "$.regionIds";
            case "jobs" -> "$.jobIds";
            case "devices" -> "$.deviceIds";
            default -> null;
        };
        if (path != null) {
            long audienceRefs = db.count("""
                    SELECT COUNT(*) FROM policy p WHERE p.tenant_id=? AND (p.active=1 OR p.draft=1)
                      AND JSON_CONTAINS(p.audience,CAST(? AS JSON),?)
                    """, tenantId, Long.toString(id), path);
            check(audienceRefs == 0, "仍有 " + audienceRefs + " 个策略版本引用该条目，请先调整策略");
            long batches = db.count("""
                    SELECT COUNT(*) FROM distribution_batch b
                    JOIN policy p ON p.tenant_id=b.tenant_id AND p.id=b.policy_id
                    WHERE b.tenant_id=? AND b.followup='OPEN' AND
                    (JSON_CONTAINS(b.rules,CAST(? AS JSON),?) OR JSON_CONTAINS(p.audience,CAST(? AS JSON),?) OR
                     (?='departments' AND p.department_id=?) OR (?='jobs' AND p.job_id=?))
                    """, tenantId, Long.toString(id), path, Long.toString(id), path, kind, id, kind, id);
            check(batches == 0, "仍有 " + batches + " 个未结批次引用该条目，请先调整草稿或处理批次");
        }
        switch (kind) {
            case "departments" -> {
                check(existing.n("parentId") != 0L, "企业根部门不可停用");
                check(db.count("""
                        SELECT COUNT(*) FROM role_grant WHERE tenant_id=? AND scope_id=?
                          AND (expires_at IS NULL OR expires_at>?)
                        """, tenantId, id, db.now()) == 0, "该部门仍用于角色授权，请先调整角色范围");
                check(db.count("SELECT COUNT(*) FROM policy WHERE tenant_id=? AND department_id=? AND active=1",
                        tenantId, id) == 0, "该部门仍被启用中的分发策略引用，请先调整策略");
                check(
                        db.count(
                                        "SELECT count(*) FROM dictionary WHERE tenant_id=? AND kind='departments' AND parent_id=? AND active=1",
                                        tenantId,
                                        id)
                                == 0,
                        "存在启用中的下级部门，请先迁移或停用下级部门");
                check(
                        db.count("SELECT count(*) FROM member WHERE tenant_id=? AND department_id=? AND employed=1", tenantId, id)
                                == 0,
                        "该部门下仍有在岗成员，不能直接停用");
                check(
                        db.count("SELECT count(*) FROM asset WHERE tenant_id=? AND department_id=? AND status='ACTIVE'", tenantId, id)
                                == 0,
                        "该部门下仍有未归档资产，不能直接停用");
            }
            case "jobs" -> {
                check(
                        db.count("SELECT count(*) FROM member WHERE tenant_id=? AND job_id=? AND employed=1", tenantId, id)
                                == 0,
                        "该岗位仍关联在岗成员，不能直接停用");
                check(
                        db.count("SELECT count(*) FROM policy WHERE tenant_id=? AND job_id=? AND active=1", tenantId, id)
                                == 0,
                        "该岗位仍被启用中的分发策略引用，不能直接停用");
            }
            case "regions" -> check(
                    db.count("SELECT count(*) FROM member WHERE tenant_id=? AND region_id=? AND employed=1", tenantId, id)
                            == 0,
                    "该地区仍关联在岗成员，不能直接停用");
            case "products" -> check(
                    db.count("SELECT count(*) FROM dictionary WHERE tenant_id=? AND kind='devices' AND parent_id=? AND active=1",
                            tenantId, id) == 0, "仍有关联的启用机型，请先移动或停用机型");
            case "devices" -> {
                long memberRefs =
                        db.count(
                                """
                                SELECT count(*) FROM service_device sd
                                JOIN member m ON m.tenant_id=sd.tenant_id AND m.id=sd.member_id
                                WHERE sd.tenant_id=? AND sd.device_id=? AND m.employed=1
                                """,
                                tenantId,
                                id);
                check(memberRefs == 0, "仍有 " + memberRefs + " 名在岗人员服务该设备，不能直接停用");
                long revRefs =
                        db.count(
                                """
                                SELECT count(*) FROM revision_device rd
                                JOIN revision r ON r.tenant_id=rd.tenant_id AND r.id=rd.revision_id
                                WHERE rd.tenant_id=? AND rd.device_id=? AND r.status<>'ARCHIVED'
                                """,
                                tenantId,
                                id);
                check(revRefs == 0, "仍有 " + revRefs + " 个生效或未归档修订版关联该设备，不能直接停用");
            }
            case "languages" -> ensureLanguageNotInUse(tenantId, existing.s("code"));
            case "categories" -> {
                check(
                        db.count(
                                        "SELECT count(*) FROM dictionary WHERE tenant_id=? AND kind='categories' AND parent_id=? AND active=1",
                                        tenantId,
                                        id)
                                == 0,
                        "存在启用中的子分类，请先迁移");
                check(
                        db.count("SELECT count(*) FROM asset WHERE tenant_id=? AND category_id=? AND status='ACTIVE'", tenantId, id)
                                == 0,
                        "该分类下仍有未归档资产，请先迁移资产分类");
            }
            default -> throw bad("不支持的字典类型");
        }
    }

    private void ensureLanguageNotInUse(long tenantId, String langCode) {
        long memberRefs =
                db.count(
                        "SELECT count(*) FROM member WHERE tenant_id=? AND employed=1 AND language=?",
                        tenantId,
                        langCode);
        if (memberRefs > 0) {
            throw conflict("LANGUAGE_IN_USE", "语种 " + langCode + " 仍被 " + memberRefs + " 名在岗成员使用，无法停用");
        }
        long transRefs =
                db.count(
                        "SELECT count(*) FROM translation WHERE tenant_id=? AND language=? AND status IN ('OPEN','REVIEW','RETURNED')",
                        tenantId,
                        langCode);
        if (transRefs > 0) {
            throw conflict("LANGUAGE_IN_USE", "语种 " + langCode + " 仍有 " + transRefs + " 项未结翻译任务，无法停用");
        }
    }

    private void syncTenantLanguages(long tenantId, String langCode, boolean active) {
        Row tenant = db.one("SELECT languages FROM tenant WHERE id=?", tenantId);
        List<String> langs = new ArrayList<>(db.strings(tenant.s("languages")));
        if (active && !langs.contains(langCode)) {
            langs.add(langCode);
            db.update("UPDATE tenant SET languages=? WHERE id=?", db.json(langs), tenantId);
        } else if (!active && langs.remove(langCode)) {
            check(!langs.isEmpty(), "企业至少需保留一种启用工作语言");
            db.update("UPDATE tenant SET languages=? WHERE id=?", db.json(langs), tenantId);
        }
    }

    private void requireActiveDict(long tenantId, String kind, long id, String label) {
        Row row =
                db.find(
                        "SELECT id FROM dictionary WHERE tenant_id=? AND kind=? AND id=? AND active=1",
                        tenantId,
                        kind,
                        id);
        check(row != null, label + "不存在或已停用");
    }

    private void requireActiveLanguageCode(long tenantId, String code) {
        Row row =
                db.find(
                        "SELECT id FROM dictionary WHERE tenant_id=? AND kind='languages' AND LOWER(code)=LOWER(?) AND active=1",
                        tenantId,
                        code);
        check(row != null, "工作语言不存在或未启用：" + code);
    }

    private static String normalizeKind(String kind) {
        String k = required(kind, 20, "字典类型").toLowerCase(Locale.ROOT);
        check(CatalogCache.KINDS.contains(k), "不支持的字典类型：" + kind);
        return k;
    }

    private static boolean hasAnyAction(Actor a, Set<String> actionsSet) {
        for (String act : actionsSet) {
            if (a.has(act)) return true;
        }
        return false;
    }

    private static List<Row> filterDictVisibility(List<Row> items, boolean includeInactive) {
        if (includeInactive) return items;
        return items.stream().filter(r -> r.yes("active")).toList();
    }

    private static List<Long> dedupIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        Set<Long> set = new LinkedHashSet<>();
        for (Long id : ids) {
            if (id != null && id > 0) set.add(id);
        }
        return new ArrayList<>(set);
    }

    private static List<Long> extractIds(List<Row> rows) {
        List<Long> ids = new ArrayList<>(rows.size());
        for (Row row : rows) ids.add(row.id());
        return ids;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
