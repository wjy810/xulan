package cn.xulan.org;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.xulan.core.Actions;
import cn.xulan.core.Actor;
import cn.xulan.core.Db;
import cn.xulan.core.Row;
import cn.xulan.delivery.Eligibility;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;

class MemberImportServiceTest {
    private Db db;
    private Actions actions;
    private Directory directory;
    private CatalogCache cache;
    private Eligibility eligibility;
    private MemberImportService service;

    private final Actor admin =
            new Actor(1L, 1L, "系统管理员", 10L, Set.of("ADMIN"), Map.of("admin", Set.of(0L), "org", Set.of(0L)), "req-imp-1", "csrf-1");

    @BeforeEach
    void setUp() {
        Clock fixed = Clock.fixed(Instant.parse("2026-12-26T10:00:00Z"), ZoneOffset.UTC);
        db = spy(new Db(mock(JdbcTemplate.class), new ObjectMapper(), fixed));
        actions = mock(Actions.class);
        directory = mock(Directory.class);
        cache = mock(CatalogCache.class);
        eligibility = mock(Eligibility.class);

        when(cache.catalogVersion(1L)).thenReturn(1L);
        when(cache.list(1L, "departments", 1L))
                .thenReturn(List.of(Row.of("id", 12L, "code", "SERVICE", "name", "售后技术部", "parentId", 10L, "active", true)));
        when(cache.list(1L, "jobs", 1L))
                .thenReturn(List.of(Row.of("id", 21L, "code", "ENGINEER", "name", "售后工程师", "parentId", null, "active", true)));
        when(cache.list(1L, "regions", 1L))
                .thenReturn(List.of(Row.of("id", 31L, "code", "CN", "name", "中国", "parentId", null, "active", true)));
        when(cache.list(1L, "languages", 1L))
                .thenReturn(List.of(Row.of("id", 41L, "code", "zh", "name", "简体中文", "parentId", null, "active", true)));
        when(cache.list(1L, "devices", 1L))
                .thenReturn(
                        List.of(
                                Row.of("id", 51L, "code", "C200-A", "name", "C200 A 型", "parentId", null, "active", true),
                                Row.of("id", 52L, "code", "C200-B", "name", "C200 B 型", "parentId", null, "active", true)));
        doReturn(100L)
                .when(db)
                .insert(contains("INSERT INTO import_job"), any(), any(), any(), any(), any(), any(), any(),any(),any(),any());

        service = new MemberImportService(db, actions, directory, cache, eligibility);
    }

    @Test
    void at05UntrustedColumnNamesAndUnknownAttributesDoNotChangeRolesOrStatus() {
        String text="客户职员,中文名,职位,组别,运行状态\n000711,陈佳,ENGINEER,SERVICE,ACTIVE\n";
        var file=new MockMultipartFile("file","columns.csv","text/csv",text.getBytes(StandardCharsets.UTF_8));
        String key=service.columns(admin,file).s("sourceHash");
        String mapping="{\"employeeNo\":0,\"name\":1,\"jobCode\":2,\"departmentCode\":3}";
        assertThat(service.preview(admin,file,"CREATE",mapping,null,key).yes("valid")).isTrue();
        assertThatThrownBy(()->service.preview(admin,file,"CREATE",mapping,null,key+"0")).hasMessageContaining("文件内容");
        assertThatThrownBy(()->service.preview(admin,file,"UPDATE",mapping,null,key)).hasMessageContaining("勾选");
        assertThatThrownBy(()->service.preview(admin,file,"UPDATE",mapping,"roles",key)).hasMessageContaining("不能");
        assertThatThrownBy(()->service.preview(admin,file,"CREATE",mapping.replace("\"name\":1","\"name\":0"),null,key))
            .hasMessageContaining("一个来源列");
        assertThatThrownBy(()->service.preview(admin,file,"CREATE",mapping.replace("\"name\":1","\"status\":1"),null,key))
            .hasMessageContaining("不支持");
        assertThatThrownBy(()->service.preview(admin,file,"CREATE",mapping.replace("\"name\":1","\"name\":90"),null,key))
            .hasMessageContaining("有效");
    }

    @Test
    void detectsDuplicateEmployeeNoUnknownJobAndManagerCycleAt05() {
        doReturn(List.of()).when(db).all(contains("FROM member WHERE tenant_id=?"), eq(1L));
        doReturn(List.of()).when(db).all(contains("FROM service_device WHERE tenant_id=?"), eq(1L));

        String csv =
                """
                employeeNo,name,departmentCode,jobCode,regionCode,language,managerNo,deviceCodes
                E020,张三,SERVICE,ENGINEER,CN,zh,E021,C200-A
                E021,李四,SERVICE,ENGINEER,CN,zh,E020,C200-B
                E022,王五,SERVICE,UNKNOWN_JOB,CN,zh,,C200-A
                E023,重复A,SERVICE,ENGINEER,CN,zh,,C200-A
                E023,重复B,SERVICE,ENGINEER,CN,zh,,C200-A
                """;
        var file = new MockMultipartFile("file", "members.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));

        Row preview = service.preview(admin, file, "CREATE",null,null,null);
        assertThat(preview.yes("valid")).isFalse();

        @SuppressWarnings("unchecked")
        List<Row> rows = (List<Row>) preview.get("rows");
        assertThat(rows).hasSize(5);
        assertThat(rows.get(0).s("result")).isEqualTo("ERROR");
        assertThat(rows.get(0).s("message")).contains("循环");
        assertThat(rows.get(1).s("result")).isEqualTo("ERROR");
        assertThat(rows.get(1).s("message")).contains("循环");
        assertThat(rows.get(2).s("result")).isEqualTo("ERROR");
        assertThat(rows.get(2).s("message")).contains("岗位");
        assertThat(rows.get(3).s("result")).isEqualTo("ERROR");
        assertThat(rows.get(3).s("message")).contains("重复工号");
        assertThat(rows.get(4).s("result")).isEqualTo("ERROR");
        assertThat(rows.get(4).s("message")).contains("重复工号");
    }

    @Test
    void preservesLeadingZerosInXlsxAndReportsSameOnIdempotentUpdateAt06() throws Exception {
        doReturn(
                        List.of(
                                Row.of(
                                        "id", 77L,
                                        "employeeNo", "0007",
                                        "name", "前导零工程师",
                                        "departmentId", 12L,
                                        "jobId", 21L,
                                        "regionId", 31L,
                                        "language", "zh",
                                        "managerId", null,
                                        "status", "ACTIVE",
                                        "employed", true)))
                .when(db)
                .all(contains("FROM member WHERE tenant_id=?"), eq(1L));
        doReturn(List.of(Row.of("memberId", 77L, "deviceId", 51L), Row.of("memberId", 77L, "deviceId", 52L)))
                .when(db)
                .all(contains("FROM service_device WHERE tenant_id=?"), eq(1L));

        byte[] xlsxBytes;
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("members");
            var header = sheet.createRow(0);
            String[] cols = {"employeeNo", "name", "departmentCode", "jobCode", "regionCode", "language", "managerNo", "deviceCodes"};
            for (int i = 0; i < cols.length; i++) header.createCell(i).setCellValue(cols[i]);

            var data = sheet.createRow(1);
            data.createCell(0).setCellValue("0007");
            data.createCell(1).setCellValue("前导零工程师");
            data.createCell(2).setCellValue("SERVICE");
            data.createCell(3).setCellValue("ENGINEER");
            data.createCell(4).setCellValue("CN");
            data.createCell(5).setCellValue("zh");
            data.createCell(6).setCellValue("");
            data.createCell(7).setCellValue("C200-A,C200-B");
            wb.write(out);
            xlsxBytes = out.toByteArray();
        }

        var file = new MockMultipartFile(
                "file",
                "members.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                xlsxBytes);

        Row preview = service.preview(admin, file, "UPDATE",null,"name,deviceCodes",null);
        assertThat(preview.yes("valid")).isTrue();

        @SuppressWarnings("unchecked")
        List<Row> rows = (List<Row>) preview.get("rows");
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst().s("employeeNo")).isEqualTo("0007");
        assertThat(rows.getFirst().s("result")).isEqualTo("SAME");
    }
}
