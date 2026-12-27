package cn.xulan.org;

import cn.xulan.core.Actor;
import cn.xulan.core.Row;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api")
public class OrgController {
    private final Directory directory;
    private final MemberImportService imports;
    private final RoleDefinitions definitions;
    private final MemberEvidence evidence;

    public OrgController(Directory directory, MemberImportService imports, RoleDefinitions definitions,
                         MemberEvidence evidence) {
        this.directory = directory;
        this.imports = imports;
        this.definitions = definitions;
        this.evidence = evidence;
    }

    @GetMapping("/profile")
    public Row profile(Actor a) {
        return directory.profile(a);
    }

    @GetMapping("/settings")
    public Row settings(Actor a) {
        return directory.settings(a);
    }

    @PostMapping("/settings")
    public Row saveSettings(Actor a, @RequestBody Directory.SettingsInput body) {
        return directory.saveSettings(a, body);
    }

    @GetMapping("/options")
    public Row options(Actor a) {
        return directory.options(a);
    }

    @GetMapping("/audit")
    public Row audit(
            Actor a,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String objectType,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return directory.auditLogs(a, q, action, objectType, from, to, page, size);
    }

    @GetMapping("/members")
    public Row members(
            Actor a,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Long departmentId,
            @RequestParam(required = false) Long jobId,
            @RequestParam(required = false) Long deviceId,
            @RequestParam(required = false) Long regionId,
            @RequestParam(required = false) String language,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "true") boolean includeChildren,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return directory.listMembers(
                a, q, departmentId, jobId, deviceId, regionId, language, status, includeChildren, page, size);
    }

    @GetMapping("/members/{id}")
    public Row member(Actor a, @PathVariable long id) {
        return directory.getMember(a, id);
    }

    @GetMapping("/members/{id}/impact")
    public Row impact(Actor a, @PathVariable long id) {
        return directory.memberImpact(a, id);
    }

    @GetMapping("/members/{id}/history")
    public Row history(Actor a, @PathVariable long id,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return evidence.history(a,id,page,size);
    }

    @GetMapping("/members/{id}/access/revisions")
    public Row accessRevisions(Actor a, @PathVariable long id, @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return evidence.revisions(a,id,q,page,size);
    }

    @GetMapping("/members/{id}/access")
    public Row accessExplanation(Actor a, @PathVariable long id,
            @RequestParam long revisionId, @RequestParam MemberEvidence.Action action) {
        return evidence.explain(a,id,revisionId,action);
    }

    @PostMapping("/members/{id}/impact")
    public Row reviewMemberChange(Actor a,@PathVariable long id,@RequestBody Directory.MemberInput input) {
        return directory.reviewMemberChange(a,id,input);
    }

    @PostMapping("/members")
    public Row createMember(Actor a, @RequestBody Directory.MemberInput body) {
        return directory.saveMember(a, null, body);
    }

    @PostMapping("/members/{id}")
    public Row updateMember(Actor a, @PathVariable long id, @RequestBody Directory.MemberInput body) {
        return directory.saveMember(a, id, body);
    }

    @PostMapping("/members/{id}/status")
    public Row memberStatus(Actor a, @PathVariable long id, @RequestBody Directory.StatusInput body) {
        return directory.changeMemberStatus(a, id, body);
    }

    @PostMapping("/members/{id}/handover")
    public Row memberHandover(Actor a, @PathVariable long id, @RequestBody Directory.HandoverInput body) {
        return directory.handoverMemberAssets(a, id, body);
    }

    @GetMapping("/members/{id}/roles")
    public Row memberRoles(Actor a, @PathVariable long id) {
        return directory.memberRoles(a, id);
    }

    @PostMapping("/members/{id}/roles/preview")
    public Row previewRoles(Actor a, @PathVariable long id, @RequestBody Directory.RoleAssignInput body) {
        return directory.previewRoles(a, id, body);
    }

    @PostMapping("/members/{id}/roles")
    public Row memberRoles(Actor a, @PathVariable long id, @RequestBody Directory.RoleAssignInput body) {
        return directory.assignRoles(a, id, body);
    }

    @GetMapping("/imports/template")
    public ResponseEntity<ClassPathResource> importTemplate(Actor a, @RequestParam(defaultValue = "csv") String format) {
        a.require("org");
        if (!format.equals("csv") && !format.equals("xlsx")) {
            throw cn.xulan.core.Failure.bad("模板仅支持 CSV 或 XLSX");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(format.equals("xlsx")
                ? MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                : new MediaType("text", "csv", StandardCharsets.UTF_8));
        headers.setContentDisposition(
                ContentDisposition.attachment().filename("members-import-template." + format).build());
        return ResponseEntity.ok().headers(headers).body(new ClassPathResource("templates/members." + format));
    }

    @PostMapping(value = "/imports/columns", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Row importColumns(Actor a,@RequestParam("file") MultipartFile file) {
        return imports.columns(a,file);
    }

    @PostMapping(value = "/imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Row previewImport(
            Actor a,
            @RequestParam("file") MultipartFile file,
            @RequestParam(defaultValue = "CREATE") String mode,
            @RequestParam(required = false) String mapping,
            @RequestParam(required = false) String updateFields,
            @RequestParam(required = false) String sourceHash) {
        return imports.preview(a, file, mode, mapping, updateFields, sourceHash);
    }

    @GetMapping("/imports/{id}/errors")
    public ResponseEntity<byte[]> importErrors(Actor a,@PathVariable long id) {
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .contentType(new MediaType("text","csv",StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename("import-"+id+"-errors.csv").build().toString())
                .body(imports.errors(a,id));
    }

    @PostMapping("/imports/{id}/commit")
    public Row commitImport(Actor a, @PathVariable long id) {
        return imports.commit(a, id);
    }

    @GetMapping("/dict/{kind}")
    public List<Row> dict(Actor a, @PathVariable String kind) {
        return directory.listDict(a, kind);
    }

    @GetMapping("/dict/{kind}/overview")
    public Row overview(Actor a, @PathVariable String kind) {
        return directory.overview(a, kind);
    }

    @PostMapping("/dict/{kind}/{id}/impact")
    public Row impact(Actor a, @PathVariable String kind, @PathVariable long id, @RequestBody Directory.DictInput body) {
        return directory.impact(a, kind, id, body);
    }

    @PostMapping("/dict/{kind}")
    public Row createDict(Actor a, @PathVariable String kind, @RequestBody Directory.DictInput body) {
        return directory.saveDict(a, kind, null, body);
    }

    @PostMapping("/dict/{kind}/{id}")
    public Row updateDict(
            Actor a,
            @PathVariable String kind,
            @PathVariable long id,
            @RequestBody Directory.DictInput body) {
        return directory.saveDict(a, kind, id, body);
    }

    @GetMapping("/roles")
    public List<Row> roles(Actor a) {
        return directory.listRoles(a);
    }

    @PostMapping("/roles")
    public Row createRole(Actor a, @RequestBody Directory.RoleCreateInput body) {
        return directory.createRole(a, body);
    }

    @GetMapping("/roles/{id}/members")
    public Row roleMembers(
            Actor a, @PathVariable long id,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return definitions.members(a, id, page, size);
    }

    @PostMapping("/roles/{id}/impact")
    public Row roleImpact(Actor a, @PathVariable long id, @RequestBody RoleDefinitions.Input input) {
        return definitions.preview(a, id, input);
    }

    @PostMapping("/roles/{id}")
    public Row updateRole(Actor a, @PathVariable long id, @RequestBody RoleDefinitions.Input input) {
        return definitions.save(a, id, input);
    }
}
