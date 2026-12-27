package cn.xulan.org;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.xulan.core.Actions;
import cn.xulan.core.Actor;
import cn.xulan.core.Db;
import cn.xulan.core.Failure;
import cn.xulan.core.Row;
import cn.xulan.delivery.Eligibility;
import cn.xulan.identity.Access;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class DirectoryTest {
    private Db db;
    private Access access;
    private Actions actions;
    private CatalogCache cache;
    private Eligibility eligibility;
    private Directory directory;

    private final Actor admin =
            new Actor(1L, 1L, "系统管理员", 10L, Set.of("ADMIN", "EMPLOYEE"),
                    Map.of("admin", Set.of(0L), "org", Set.of(0L), "audit", Set.of(0L)),
                    "req-admin-001", "csrf-1");

    private final Actor orgScoped =
            new Actor(1L, 5L, "顾平", 12L, Set.of("ORG", "SUPERVISOR"),
                    Map.of("org", Set.of(12L), "track", Set.of(12L)),
                    "req-org-001", "csrf-2");

    private final Actor translatorOnly =
            new Actor(1L, 6L, "高桥遥", 12L, Set.of("TRANSLATOR"),
                    Map.of("translate", Set.of(12L)),
                    "req-tr-001", "csrf-tr");

    private final Actor employee =
            new Actor(1L, 11L, "林岚", 12L, Set.of("EMPLOYEE"), Map.of(), "req-emp-001", "csrf-3");

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        Clock fixed = Clock.fixed(Instant.parse("2026-12-26T10:00:00Z"), ZoneOffset.UTC);
        db = spy(new Db(mock(JdbcTemplate.class), new ObjectMapper(), fixed));
        access = mock(Access.class);
        actions = mock(Actions.class);
        cache = mock(CatalogCache.class);
        eligibility = mock(Eligibility.class);

        when(actions.run(any(), anyString(), any(), any()))
                .thenAnswer(inv -> ((Supplier<Row>) inv.getArgument(3)).get());

        directory = new Directory(db, access, actions, cache, eligibility);
    }

    @Test
    void optionsHidesPeopleFromRegularEmployeeAndFiltersInactiveDicts() {
        when(cache.catalogVersion(1L)).thenReturn(1L);
        when(cache.list(eq(1L), anyString(), eq(1L)))
                .thenReturn(
                        List.of(
                                Row.of("id", 1L, "code", "C200-A", "name", "C200 A 型", "parentId", null, "active", true),
                                Row.of("id", 2L, "code", "OLD", "name", "已停用", "parentId", null, "active", false)));
        doReturn(List.of(Row.of("id", 1L, "code", "EMPLOYEE", "name", "员工")))
                .when(db)
                .all(contains("FROM app_role"), eq(1L));
        doReturn(List.of()).when(db).all(contains("FROM member m"), eq(1L));

        Row empOpts = directory.options(employee);
        assertThat((List<?>) empOpts.get("people")).isEmpty();
        assertThat((List<?>) empOpts.get("devices")).hasSize(1);

        Row adminOpts = directory.options(admin);
        assertThat((List<?>) adminOpts.get("devices")).hasSize(2);
    }

    @Test
    void optionsPeopleRestrictsLocalOrgToOwnDepartmentAndTranslatorToProofreaders() {
        when(cache.catalogVersion(1L)).thenReturn(1L);
        when(cache.list(eq(1L), anyString(), eq(1L))).thenReturn(List.of());
        doReturn(List.of(Row.of("id", 1L, "code", "EMPLOYEE", "name", "员工")))
                .when(db)
                .all(contains("FROM app_role"), eq(1L));

        // 局部 org 仅查询本区部门，不拼接全局处理人
        doReturn(List.of(Row.of("id", 11L, "employeeNo", "E001", "name", "林岚", "department", "华东售后")))
                .when(db)
                .all(argThat(sql -> sql.contains("AND m.department_id IN") && !sql.contains("role_grant")),
                        eq(1L), eq(12L));
        doReturn(List.of(Row.of("memberId", 11L, "code", "EMPLOYEE")))
                .when(db)
                .all(contains("FROM role_grant g"), eq(1L), any(), eq(11L));

        Row orgOpts = directory.options(orgScoped);
        @SuppressWarnings("unchecked")
        List<Row> orgPeople = (List<Row>) orgOpts.get("people");
        assertThat(orgPeople).hasSize(1);
        assertThat(orgPeople.getFirst().s("employeeNo")).isEqualTo("E001");

        // 仅具备 translate 时，仅返回具备 proofread 权限的人选
        doReturn(List.of(Row.of("id", 20L, "employeeNo", "PR01", "name", "铃木", "department", "语言部")))
                .when(db)
                .all(contains("JSON_CONTAINS(r.permissions, JSON_QUOTE('proofread'))"),
                        any(), eq(1L), eq(12L));
        doReturn(List.of(Row.of("memberId", 20L, "code", "PROOFREADER")))
                .when(db)
                .all(contains("FROM role_grant g"), eq(1L), any(), eq(20L));

        Row trOpts = directory.options(translatorOnly);
        @SuppressWarnings("unchecked")
        List<Row> trPeople = (List<Row>) trOpts.get("people");
        assertThat(trPeople).hasSize(1);
        assertThat(trPeople.getFirst().s("employeeNo")).isEqualTo("PR01");
    }

    @Test
    void onlyAdminCanAssignOrCreateRolesAndCustomRoleForbidsAdminPermissionAt04() {
        var assign = new Directory.RoleAssignInput(List.of("OWNER"), null, null, "委派测试");
        assertThatThrownBy(() -> directory.assignRoles(orgScoped, 11L, assign))
                .isInstanceOf(Failure.class)
                .hasFieldOrPropertyWithValue("code", "ACCESS_DENIED");

        var create = new Directory.RoleCreateInput("审计员", "QA_AUDIT", List.of("audit"));
        assertThatThrownBy(() -> directory.createRole(orgScoped, create))
                .isInstanceOf(Failure.class)
                .hasFieldOrPropertyWithValue("code", "ACCESS_DENIED");

        var createWithAdmin = new Directory.RoleCreateInput("影子管理员", "SHADOW_ADMIN", List.of("admin", "org"));
        assertThatThrownBy(() -> directory.createRole(admin, createWithAdmin))
                .isInstanceOf(Failure.class)
                .hasMessageContaining("自定义角色不允许包含企业管理员");
    }

    @Test
    void blocksDisablingReissuingOrExpiringLastActiveAdminWithTenantLockAt18() {
        doReturn(Row.of("id", 1L)).when(db).one(contains("FROM tenant WHERE id=? FOR UPDATE"), eq(1L));
        doReturn(Row.of("id", 1L, "employeeNo", "admin", "name", "系统管理员", "departmentId", 10L, "status", "ACTIVE", "employed", true))
                .when(db)
                .one(contains("FROM member WHERE tenant_id=? AND id=? FOR UPDATE"), eq(1L), eq(1L));
        doReturn(1L).when(db).count(contains("WHERE g.tenant_id=? AND g.member_id=? AND r.code='ADMIN'"), eq(1L), eq(1L), any());
        doReturn(0L).when(db).count(contains("AND r.code='ADMIN' AND g.expires_at IS NULL"), eq(1L), eq(1L));

        // 禁止停用最后管理员
        assertThatThrownBy(() -> directory.changeMemberStatus(admin, 1L, new Directory.StatusInput("DISABLE", "尝试停用", null)))
                .isInstanceOf(Failure.class)
                .hasFieldOrPropertyWithValue("code", "LAST_ADMIN");

        // 禁止重发最后管理员激活码（会导致管理员进入 PENDING 不可用）
        assertThatThrownBy(() -> directory.changeMemberStatus(admin, 1L, new Directory.StatusInput("REISSUE", "尝试重发", null)))
                .isInstanceOf(Failure.class)
                .hasFieldOrPropertyWithValue("code", "LAST_ADMIN");

        // 禁止给唯一管理员设置过期时间
        Instant future = Instant.parse("2027-01-01T00:00:00Z");
        assertThatThrownBy(() -> directory.assignRoles(admin, 1L, new Directory.RoleAssignInput(List.of("ADMIN"), 0L, future, "尝试设过期")))
                .isInstanceOf(Failure.class)
                .hasFieldOrPropertyWithValue("code", "LAST_ADMIN");

        verify(db, atLeast(3)).one(contains("FROM tenant WHERE id=? FOR UPDATE"), eq(1L));
    }

    @Test
    void blocksLocalOrgFromReissuingActivationTokenForPrivilegedAccount() {
        doReturn(Row.of("id", 1L)).when(db).one(contains("FROM tenant WHERE id=? FOR UPDATE"), eq(1L));
        doReturn(Row.of("id", 2L, "employeeNo", "lead", "name", "全局负责人", "departmentId", 12L, "status", "ACTIVE", "employed", true))
                .when(db)
                .one(contains("FROM member WHERE tenant_id=? AND id=? FOR UPDATE"), eq(1L), eq(2L));
        doReturn(List.of(Row.of("code", "OWNER", "scopeId", 0L)))
                .when(db)
                .all(contains("SELECT r.code,g.scope_id FROM role_grant"), eq(1L), eq(2L), any());

        assertThatThrownBy(() -> directory.changeMemberStatus(orgScoped, 2L, new Directory.StatusInput("REISSUE", "越权重置", null)))
                .isInstanceOf(Failure.class)
                .hasFieldOrPropertyWithValue("code", "ACCESS_DENIED");
    }

    @Test
    void handoverMemberAssetsValidatesAuthorAndScopeAndLogsPerAssetAt07() {
        doReturn(Row.of("id", 15L, "employeeNo", "E015", "name", "离职作者", "departmentId", 12L, "status", "DISABLED", "employed", false))
                .when(db)
                .one(contains("FROM member WHERE tenant_id=? AND id=? FOR UPDATE"), eq(1L), eq(15L));
        doReturn(
                List.of(
                        Row.of("id", 101L, "code", "DOC-1", "title", "调试手册A", "departmentId", 12L),
                        Row.of("id", 102L, "code", "DOC-2", "title", "调试手册B", "departmentId", 12L)))
                .when(db)
                .all(contains("SELECT id,code,title,department_id"), eq(1L), eq(15L));

        Actor successor =
                new Actor(1L, 22L, "接替负责人", 12L, Set.of("OWNER"),
                        Map.of("author", Set.of(12L)), "req-s", "");
        when(access.assignee(eq(orgScoped), eq(22L), eq("author"), eq(12L))).thenReturn(successor);
        doReturn(1).when(db).update(contains("UPDATE asset SET owner_id=?"), any(), any(), eq(1L), anyLong(), eq(15L));

        Row res = directory.handoverMemberAssets(orgScoped, 15L, new Directory.HandoverInput(22L, "离职交接"));

        assertThat(res.id()).isEqualTo(15L);
        assertThat(res.n("count")).isEqualTo(2L);
        verify(access, times(2)).assignee(eq(orgScoped), eq(22L), eq("author"), eq(12L));
        verify(actions).log(eq(orgScoped), eq("ASSET"), eq(101L), eq("离职资产移交"), contains("DOC-1"), eq("离职交接"));
        verify(actions).log(eq(orgScoped), eq("ASSET"), eq(102L), eq("离职资产移交"), contains("DOC-2"), eq("离职交接"));
        verify(actions).notify(eq(1L), eq(22L), eq("离职资产责任移交"), contains("2 项活跃资产"), eq("/assets?mine=true"), anyString());
    }

    @Test
    void handoverRejectsEmployedMemberOrUnqualifiedSuccessor() {
        // 在岗成员拒绝走离职后续移交接口
        doReturn(Row.of("id", 11L, "employeeNo", "E001", "name", "林岚", "departmentId", 12L, "status", "ACTIVE", "employed", true))
                .when(db)
                .one(contains("FROM member WHERE tenant_id=? AND id=? FOR UPDATE"), eq(1L), eq(11L));

        assertThatThrownBy(() -> directory.handoverMemberAssets(orgScoped, 11L, new Directory.HandoverInput(22L, "误调用")))
                .isInstanceOf(Failure.class)
                .hasMessageContaining("仅已离职人员");

        // 离职成员但接替人无 author 权限被拒
        doReturn(Row.of("id", 15L, "employeeNo", "E015", "name", "离职作者", "departmentId", 12L, "status", "DISABLED", "employed", false))
                .when(db)
                .one(contains("FROM member WHERE tenant_id=? AND id=? FOR UPDATE"), eq(1L), eq(15L));
        doReturn(List.of(Row.of("id", 101L, "code", "DOC-1", "title", "调试手册A", "departmentId", 12L)))
                .when(db)
                .all(contains("SELECT id,code,title,department_id"), eq(1L), eq(15L));
        when(access.assignee(eq(orgScoped), eq(99L), eq("author"), eq(12L)))
                .thenThrow(Failure.bad("处理人缺少所需角色或数据范围"));

        assertThatThrownBy(() -> directory.handoverMemberAssets(orgScoped, 15L, new Directory.HandoverInput(99L, "无权接替")))
                .isInstanceOf(Failure.class)
                .hasMessageContaining("缺少所需角色或数据范围");
    }

    @Test
    void disableMemberRevokesSessionsSharesLogsChangeAndCallsEligibilityRecheckAt02() {
        doReturn(Row.of("id", 1L)).when(db).one(contains("FROM tenant WHERE id=? FOR UPDATE"), eq(1L));
        doReturn(Row.of("id", 11L, "employeeNo", "E001", "name", "林岚", "departmentId", 12L, "status", "ACTIVE", "employed", true))
                .when(db)
                .one(contains("FROM member WHERE tenant_id=? AND id=? FOR UPDATE"), eq(1L), eq(11L));
        doReturn(0L).when(db).count(contains("WHERE g.tenant_id=? AND g.member_id=? AND r.code='ADMIN'"), eq(1L), eq(11L), any());
        doReturn(1).when(db).update(anyString(), any());

        Row res = directory.changeMemberStatus(admin, 11L, new Directory.StatusInput("DISABLE", "合规暂停", null));

        assertThat(res.id()).isEqualTo(11L);
        verify(db).update(contains("DELETE FROM session_token"), eq(1L), eq(11L));
        verify(db).update(contains("UPDATE collaboration SET revoked_at=?"), any(), eq(1L), eq(11L));
        verify(db).update(contains("INSERT INTO member_change"), eq(1L), eq(11L), contains("账号停用"), any());
        verify(eligibility).recheck(eq(admin), eq(11L), contains("账号停用"));
    }

    @Test
    void blocksDepartmentCycleAndInUseDeviceDisableAt03() {
        doReturn(Row.of("id", 12L, "active", true))
                .when(db)
                .find(contains("SELECT id,active FROM dictionary"), eq(1L), eq("departments"), eq(12L));
        doReturn(0L).when(db).count(contains("LOWER(code)=LOWER(?)"), any());
        doReturn(Row.of("id", 10L, "code", "HQ", "name", "总部", "parentId", 0L, "active", true))
                .when(db)
                .one(contains("FROM dictionary WHERE tenant_id=? AND kind=? AND id=? FOR UPDATE"), eq(1L), eq("departments"), eq(10L));

        assertThatThrownBy(() -> directory.saveDict(admin, "departments", 10L, new Directory.DictInput("HQ", "总部", 12L, true, "移动")))
                .isInstanceOf(Failure.class)
                .hasMessageContaining("根部门");

        doReturn(0L).when(db).count(contains("LOWER(code)=LOWER(?)"), any());
        doReturn(Row.of("id", 20L, "code", "C200-A", "name", "C200 A 型", "parentId", 0L, "active", true))
                .when(db)
                .one(contains("FROM dictionary WHERE tenant_id=? AND kind=? AND id=? FOR UPDATE"), eq(1L), eq("devices"), eq(20L));
        doReturn(2L).when(db).count(contains("FROM service_device sd"), eq(1L), eq(20L));

        assertThatThrownBy(() -> directory.saveDict(admin, "devices", 20L, new Directory.DictInput("C200-A", "C200 A 型", null, false, "停用")))
                .isInstanceOf(Failure.class)
                .hasMessageContaining("服务该设备");
    }

    @Test
    void auditLogsRejectsActorWithoutAuditPermissionAt17() {
        assertThatThrownBy(() -> directory.auditLogs(orgScoped, null, null, null, null, null, 1, 20))
                .isInstanceOf(Failure.class)
                .hasFieldOrPropertyWithValue("code", "ACCESS_DENIED");
    }
}
