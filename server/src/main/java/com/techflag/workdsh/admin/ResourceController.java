package com.techflag.workdsh.admin;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/**
 * Organization-owned skills, experts and connectors, assigned by scope, plus the
 * device and installation reporting that makes "assigned" different from "offered".
 *
 * <p>Precedence is MEMBER > nearest DEPARTMENT > ORGANIZATION. Within one scope
 * BLOCKED beats REQUIRED, and REQUIRED beats OPTIONAL. A member bundle therefore
 * always has exactly one effective policy per asset.
 */
@RestController
@RequestMapping("/api")
public class ResourceController {
    private static final Set<String> KINDS = Set.of("SKILL", "EXPERT", "CONNECTOR");
    private static final Set<String> POLICIES = Set.of("REQUIRED", "OPTIONAL", "BLOCKED");
    private static final Set<String> SUBJECTS = Set.of("ORGANIZATION", "DEPARTMENT", "MEMBER");
    private static final Set<String> STATES = Set.of("INSTALLED", "FAILED", "REMOVED");
    private static final int MANIFEST_LIMIT = 64 * 1024;
    private static final int PAYLOAD_LIMIT = 512 * 1024;

    private final JdbcTemplate db;
    private final AuthService auth;
    private final MemberController members;
    private final ObjectMapper json;

    public ResourceController(JdbcTemplate db, AuthService auth, MemberController members, ObjectMapper json) {
        this.db = db;
        this.auth = auth;
        this.members = members;
        this.json = json;
    }

    public record AssetView(String id, String kind, String name, String description, String version,
                            String manifest, String checksum, String status, int revision,
                            String submittedBy, String changelog, String reviewNote, String reviewedBy,
                            Long reviewedAt, String supersedes, long createdAt, long updatedAt) {}
    public record AssetDetail(AssetView asset, String payload) {}
    public record AssetInput(@NotBlank String kind, @NotBlank @Size(max = 128) String name,
                             @Size(max = 512) String description, @NotBlank @Size(max = 64) String version,
                             @NotBlank String manifest, @NotBlank String payload, int expectedRevision) {}
    public record SubmissionInput(@NotBlank String kind, @NotBlank @Size(max = 128) String name,
                                  @Size(max = 512) String description, @NotBlank @Size(max = 64) String version,
                                  @Size(max = 1024) String changelog, @NotBlank String manifest,
                                  @NotBlank String payload, int expectedRevision) {}
    public record ReviewInput(@Size(max = 512) String note) {}
    public record AssignmentView(String id, String assetId, String assetName, String kind,
                                 String subjectType, String subjectId, String policy, long createdAt) {}
    public record AssignmentInput(@NotBlank String assetId, @NotBlank String subjectType,
                                  String subjectId, @NotBlank String policy) {}
    public record DeviceView(String id, String memberId, String memberName, String deviceId, String platform,
                             String clientVersion, String status, long lastSeenAt) {}
    public record InstallationView(String memberId, String memberName, String deviceId, String assetId,
                                   String assetName, String version, String state, long reportedAt) {}
    public record Heartbeat(@NotBlank @Size(max = 128) String deviceId, @Size(max = 32) String platform,
                            @Size(max = 64) String clientVersion) {}
    public record InstallationInput(@NotBlank String assetId, @NotBlank @Size(max = 64) String version,
                                    @NotBlank String state) {}
    public record InstallationReport(@NotBlank @Size(max = 128) String deviceId,
                                     List<InstallationInput> installations) {}
    public record Effective(String assetId, String kind, String name, String version, String policy,
                            String scope, String checksum, String manifest, String payload) {}
    public record Bundle(long revision, List<Effective> assets) {}

    // ---------------------------------------------------------------- admin

    @GetMapping("/admin/resources/assets")
    public List<AssetView> assets(@RequestHeader(value = "Authorization", required = false) String bearer,
                                  @RequestParam(required = false) String kind) {
        var actor = admin(bearer);
        String sql = "select * from resource_assets where organization_id=?"
                + (kind == null || kind.isBlank() ? "" : " and kind=?")
                + " order by kind, name, version desc";
        return kind == null || kind.isBlank()
                ? db.query(sql, (rs, n) -> asset(rs), actor.organizationId())
                : db.query(sql, (rs, n) -> asset(rs), actor.organizationId(), kind);
    }

    @GetMapping("/admin/resources/assets/{id}")
    public AssetDetail asset(@RequestHeader(value = "Authorization", required = false) String bearer,
                             @PathVariable String id) {
        var actor = admin(bearer);
        return db.query("select * from resource_assets where organization_id=? and id=?",
                        (rs, n) -> new AssetDetail(asset(rs), rs.getString("payload_json")),
                        actor.organizationId(), id)
                .stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在"));
    }

    @PostMapping("/admin/resources/assets")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public AssetView createAsset(@RequestHeader(value = "Authorization", required = false) String bearer,
                                 @Valid @RequestBody AssetInput input) {
        var actor = admin(bearer);
        validate(input);
        long now = System.currentTimeMillis();
        String id = UUID.randomUUID().toString();
        try {
            db.update("insert into resource_assets(id,organization_id,kind,name,description,version,manifest_json,payload_json,checksum,status,revision,created_by,created_at,updated_at) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    id, actor.organizationId(), input.kind(), input.name().trim(), blank(input.description()),
                    input.version().trim(), input.manifest(), input.payload(), checksum(input.payload()),
                    "DRAFT", 1, actor.id(), now, now);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "同名同版本的资产已存在");
        }
        members.audit(actor, "resource.asset.created", id);
        return assetView(actor.organizationId(), id);
    }

    @PutMapping("/admin/resources/assets/{id}")
    @Transactional
    public AssetView updateAsset(@RequestHeader(value = "Authorization", required = false) String bearer,
                                 @PathVariable String id, @Valid @RequestBody AssetInput input) {
        var actor = admin(bearer);
        validate(input);
        var current = assetView(actor.organizationId(), id);
        if ("PUBLISHED".equals(current.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已发布的版本不可修改，请创建新版本");
        }
        if (db.update("update resource_assets set kind=?,name=?,description=?,version=?,manifest_json=?,payload_json=?,checksum=?,revision=revision+1,updated_at=? where organization_id=? and id=? and revision=?",
                input.kind(), input.name().trim(), blank(input.description()), input.version().trim(),
                input.manifest(), input.payload(), checksum(input.payload()), System.currentTimeMillis(),
                actor.organizationId(), id, input.expectedRevision()) != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "数据已变化，请刷新后重试");
        }
        members.audit(actor, "resource.asset.updated", id);
        return assetView(actor.organizationId(), id);
    }

    @PostMapping("/admin/resources/assets/{id}/publish")
    @Transactional
    public AssetView publish(@RequestHeader(value = "Authorization", required = false) String bearer,
                             @PathVariable String id) {
        var actor = admin(bearer);
        var current = assetView(actor.organizationId(), id);
        if ("PUBLISHED".equals(current.status())) return current;
        long now = System.currentTimeMillis();
        // Direct publication follows the same versioning rule as an approved submission.
        var previous = db.query("select id from resource_assets where organization_id=? and kind=? and name=? and status='PUBLISHED' and id<>? order by updated_at desc limit 1",
                (rs, n) -> rs.getString("id"), actor.organizationId(), current.kind(), current.name(), id)
                .stream().findFirst().orElse(null);
        db.update("update resource_assets set status='RETIRED',revision=revision+1,updated_at=? where organization_id=? and kind=? and name=? and status='PUBLISHED' and id<>?",
                now, actor.organizationId(), current.kind(), current.name(), id);
        db.update("update resource_assets set status='PUBLISHED',supersedes=coalesce(supersedes,?),revision=revision+1,updated_at=? where organization_id=? and id=? and revision=?",
                previous, now, actor.organizationId(), id, current.revision());
        members.audit(actor, "resource.asset.published", id);
        return assetView(actor.organizationId(), id);
    }

    @PostMapping("/admin/resources/assets/{id}/retire")
    @Transactional
    public AssetView retire(@RequestHeader(value = "Authorization", required = false) String bearer,
                            @PathVariable String id) {
        var actor = admin(bearer);
        var current = assetView(actor.organizationId(), id);
        if ("RETIRED".equals(current.status())) return current;
        db.update("update resource_assets set status='RETIRED',revision=revision+1,updated_at=? where organization_id=? and id=? and revision=?",
                System.currentTimeMillis(), actor.organizationId(), id, current.revision());
        members.audit(actor, "resource.asset.retired", id);
        return assetView(actor.organizationId(), id);
    }

    @GetMapping("/admin/resources/assignments")
    public List<AssignmentView> assignments(@RequestHeader(value = "Authorization", required = false) String bearer) {
        var actor = admin(bearer);
        return db.query("""
                select a.*, s.name as asset_name, s.kind as asset_kind
                from resource_assignments a join resource_assets s on s.id=a.asset_id
                where a.organization_id=? order by s.kind, s.name, a.subject_type, a.subject_id
                """, (rs, n) -> new AssignmentView(rs.getString("id"), rs.getString("asset_id"),
                rs.getString("asset_name"), rs.getString("asset_kind"), rs.getString("subject_type"),
                rs.getString("subject_id"), rs.getString("policy"), rs.getLong("created_at")),
                actor.organizationId());
    }

    @PutMapping("/admin/resources/assignments")
    @Transactional
    public AssignmentView assign(@RequestHeader(value = "Authorization", required = false) String bearer,
                                 @Valid @RequestBody AssignmentInput input) {
        var actor = admin(bearer);
        if (!POLICIES.contains(input.policy())) throw bad("policy 必须是 REQUIRED、OPTIONAL 或 BLOCKED");
        if (!SUBJECTS.contains(input.subjectType())) throw bad("subjectType 必须是 ORGANIZATION、DEPARTMENT 或 MEMBER");
        var asset = assetView(actor.organizationId(), input.assetId());
        if (!"PUBLISHED".equals(asset.status())) throw bad("只能分配已发布的资产");
        String subjectId = resolveSubject(actor.organizationId(), input.subjectType(), input.subjectId());
        long now = System.currentTimeMillis();
        var existing = db.query("select id from resource_assignments where organization_id=? and asset_id=? and subject_type=? and subject_id=?",
                        (rs, n) -> rs.getString("id"), actor.organizationId(), asset.id(), input.subjectType(), subjectId)
                .stream().findFirst();
        String id;
        if (existing.isPresent()) {
            id = existing.get();
            db.update("update resource_assignments set policy=?,created_at=?,created_by=? where organization_id=? and id=?",
                    input.policy(), now, actor.id(), actor.organizationId(), id);
        } else {
            id = UUID.randomUUID().toString();
            db.update("insert into resource_assignments(id,organization_id,asset_id,subject_type,subject_id,policy,created_by,created_at) values(?,?,?,?,?,?,?,?)",
                    id, actor.organizationId(), asset.id(), input.subjectType(), subjectId, input.policy(), actor.id(), now);
        }
        members.audit(actor, "resource.assignment.updated", id);
        return assignments(actor, id);
    }

    @DeleteMapping("/admin/resources/assignments/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void unassign(@RequestHeader(value = "Authorization", required = false) String bearer,
                         @PathVariable String id) {
        var actor = admin(bearer);
        if (db.update("delete from resource_assignments where organization_id=? and id=?", actor.organizationId(), id) != 1) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "分配不存在");
        }
        members.audit(actor, "resource.assignment.deleted", id);
    }

    @GetMapping("/admin/resources/devices")
    public List<DeviceView> devices(@RequestHeader(value = "Authorization", required = false) String bearer) {
        var actor = admin(bearer);
        return db.query("""
                select d.*, m.display_name as member_name from member_devices d
                join members m on m.id=d.member_id
                where d.organization_id=? order by d.last_seen_at desc
                """, (rs, n) -> new DeviceView(rs.getString("id"), rs.getString("member_id"),
                rs.getString("member_name"), rs.getString("device_id"), rs.getString("platform"),
                rs.getString("client_version"), rs.getString("status"), rs.getLong("last_seen_at")),
                actor.organizationId());
    }

    @GetMapping("/admin/resources/installations")
    public List<InstallationView> installations(@RequestHeader(value = "Authorization", required = false) String bearer) {
        var actor = admin(bearer);
        return db.query("""
                select i.*, s.name as asset_name, m.display_name as member_name
                from resource_installations i
                join resource_assets s on s.id=i.asset_id
                join members m on m.id=i.member_id
                where i.organization_id=? order by i.reported_at desc
                """, (rs, n) -> new InstallationView(rs.getString("member_id"), rs.getString("member_name"),
                rs.getString("device_id"), rs.getString("asset_id"), rs.getString("asset_name"),
                rs.getString("version"), rs.getString("state"), rs.getLong("reported_at")),
                actor.organizationId());
    }

    // --------------------------------------------------------------- member

    // ------------------------------------------------------- marketplace

    @PostMapping("/member/resources/submissions")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public AssetView submitNew(@RequestHeader(value = "Authorization", required = false) String bearer,
                               @Valid @RequestBody SubmissionInput input) {
        var actor = member(bearer);
        validate(new AssetInput(input.kind(), input.name(), input.description(), input.version(),
                input.manifest(), input.payload(), 0));
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        try {
            db.update("insert into resource_assets(id,organization_id,kind,name,description,version,manifest_json,payload_json,checksum,status,revision,created_by,submitted_by,changelog,created_at,updated_at) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    id, actor.organizationId(), input.kind(), input.name().trim(), blank(input.description()),
                    input.version().trim(), input.manifest(), input.payload(), checksum(input.payload()),
                    "DRAFT", 1, actor.id(), actor.id(), blank(input.changelog()), now, now);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "同名同版本的资产已存在");
        }
        members.audit(actor, "resource.submission.created", id);
        return assetView(actor.organizationId(), id);
    }

    @GetMapping("/member/resources/submissions")
    public List<AssetView> mySubmissions(@RequestHeader(value = "Authorization", required = false) String bearer) {
        var actor = member(bearer);
        return db.query("select * from resource_assets where organization_id=? and submitted_by=? order by updated_at desc",
                (rs, n) -> asset(rs), actor.organizationId(), actor.id());
    }

    @PutMapping("/member/resources/submissions/{id}")
    @Transactional
    public AssetView editSubmission(@RequestHeader(value = "Authorization", required = false) String bearer,
                                    @PathVariable String id, @Valid @RequestBody SubmissionInput input) {
        var actor = member(bearer);
        var current = ownedSubmission(actor, id);
        if (!List.of("DRAFT", "REJECTED").contains(current.status())) {
            throw bad("已提交或已发布的版本不可编辑，请新建版本");
        }
        validate(new AssetInput(input.kind(), input.name(), input.description(), input.version(),
                input.manifest(), input.payload(), input.expectedRevision()));
        if (db.update("update resource_assets set kind=?,name=?,description=?,version=?,manifest_json=?,payload_json=?,checksum=?,changelog=?,revision=revision+1,updated_at=? where organization_id=? and id=? and revision=?",
                input.kind(), input.name().trim(), blank(input.description()), input.version().trim(),
                input.manifest(), input.payload(), checksum(input.payload()), blank(input.changelog()),
                System.currentTimeMillis(), actor.organizationId(), id, input.expectedRevision()) != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "数据已变化，请刷新后重试");
        }
        members.audit(actor, "resource.submission.updated", id);
        return assetView(actor.organizationId(), id);
    }

    @PostMapping("/member/resources/submissions/{id}/submit")
    @Transactional
    public AssetView submitForReview(@RequestHeader(value = "Authorization", required = false) String bearer,
                                     @PathVariable String id) {
        var actor = member(bearer);
        var current = ownedSubmission(actor, id);
        if (!List.of("DRAFT", "REJECTED").contains(current.status())) throw bad("当前状态不能提交审核");
        db.update("update resource_assets set status='SUBMITTED',review_note=null,revision=revision+1,updated_at=? where organization_id=? and id=? and revision=?",
                System.currentTimeMillis(), actor.organizationId(), id, current.revision());
        members.audit(actor, "resource.submission.submitted", id);
        return assetView(actor.organizationId(), id);
    }

    @PostMapping("/member/resources/submissions/{id}/withdraw")
    @Transactional
    public AssetView withdrawSubmission(@RequestHeader(value = "Authorization", required = false) String bearer,
                                        @PathVariable String id) {
        var actor = member(bearer);
        var current = ownedSubmission(actor, id);
        if (!"SUBMITTED".equals(current.status())) throw bad("只有待审核的提交可以撤回");
        db.update("update resource_assets set status='DRAFT',revision=revision+1,updated_at=? where organization_id=? and id=? and revision=?",
                System.currentTimeMillis(), actor.organizationId(), id, current.revision());
        members.audit(actor, "resource.submission.withdrawn", id);
        return assetView(actor.organizationId(), id);
    }

    /** Review queue: every submitted version, newest first. */
    @GetMapping("/admin/resources/reviews")
    public List<AssetView> reviews(@RequestHeader(value = "Authorization", required = false) String bearer,
                                   @RequestParam(defaultValue = "SUBMITTED") String state) {
        var actor = admin(bearer);
        if ("ALL".equals(state)) {
            return db.query("select * from resource_assets where organization_id=? and submitted_by is not null order by updated_at desc",
                    (rs, n) -> asset(rs), actor.organizationId());
        }
        if (!"SUBMITTED".equals(state)) throw bad("state 必须是 SUBMITTED 或 ALL");
        return db.query("select * from resource_assets where organization_id=? and status='SUBMITTED' order by updated_at asc",
                (rs, n) -> asset(rs), actor.organizationId());
    }

    @PostMapping("/admin/resources/reviews/{id}/approve")
    @Transactional
    public AssetView approve(@RequestHeader(value = "Authorization", required = false) String bearer,
                             @PathVariable String id, @RequestBody(required = false) ReviewInput input) {
        var actor = admin(bearer);
        var current = assetView(actor.organizationId(), id);
        if (!"SUBMITTED".equals(current.status())) throw bad("只有待审核的提交可以批准");
        long now = System.currentTimeMillis();
        // A new approved version supersedes every currently published version of the same asset.
        var previous = db.query("select id from resource_assets where organization_id=? and kind=? and name=? and status='PUBLISHED' and id<>? order by updated_at desc limit 1",
                (rs, n) -> rs.getString("id"), actor.organizationId(), current.kind(), current.name(), id)
                .stream().findFirst().orElse(null);
        db.update("update resource_assets set status='RETIRED',revision=revision+1,updated_at=? where organization_id=? and kind=? and name=? and status='PUBLISHED' and id<>?",
                now, actor.organizationId(), current.kind(), current.name(), id);
        db.update("update resource_assets set status='PUBLISHED',review_note=?,reviewed_by=?,reviewed_at=?,supersedes=coalesce(supersedes,?),revision=revision+1,updated_at=? where organization_id=? and id=?",
                input == null ? null : blank(input.note()), actor.id(), now, previous, now, actor.organizationId(), id);
        members.audit(actor, "resource.submission.approved", id);
        return assetView(actor.organizationId(), id);
    }

    @PostMapping("/admin/resources/reviews/{id}/reject")
    @Transactional
    public AssetView reject(@RequestHeader(value = "Authorization", required = false) String bearer,
                            @PathVariable String id, @RequestBody(required = false) ReviewInput input) {
        var actor = admin(bearer);
        var current = assetView(actor.organizationId(), id);
        if (!"SUBMITTED".equals(current.status())) throw bad("只有待审核的提交可以驳回");
        db.update("update resource_assets set status='REJECTED',review_note=?,reviewed_by=?,reviewed_at=?,revision=revision+1,updated_at=? where organization_id=? and id=?",
                input == null ? null : blank(input.note()), actor.id(), System.currentTimeMillis(),
                System.currentTimeMillis(), actor.organizationId(), id);
        members.audit(actor, "resource.submission.rejected", id);
        return assetView(actor.organizationId(), id);
    }

    /** Version history of one logical asset (same kind and name). */
    @GetMapping("/admin/resources/assets/{id}/versions")
    public List<AssetView> versions(@RequestHeader(value = "Authorization", required = false) String bearer,
                                    @PathVariable String id) {
        var actor = admin(bearer);
        var asset = assetView(actor.organizationId(), id);
        return db.query("select * from resource_assets where organization_id=? and kind=? and name=? order by created_at desc",
                (rs, n) -> asset(rs), actor.organizationId(), asset.kind(), asset.name());
    }

    private AssetView ownedSubmission(AuthService.Actor actor, String id) {
        var current = assetView(actor.organizationId(), id);
        if (current.submittedBy() == null || !current.submittedBy().equals(actor.id())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "只能修改自己提交的资产");
        }
        return current;
    }

    @GetMapping("/member/resources")
    public Bundle bundle(@RequestHeader(value = "Authorization", required = false) String bearer) {
        var actor = member(bearer);
        String org = actor.organizationId();
        var published = db.query("select * from resource_assets where organization_id=? and status='PUBLISHED' order by kind,name",
                (rs, n) -> asset(rs), org);
        var rows = db.query("select * from resource_assignments where organization_id=?",
                (rs, n) -> new AssignmentView(rs.getString("id"), rs.getString("asset_id"), null, null,
                        rs.getString("subject_type"), rs.getString("subject_id"), rs.getString("policy"),
                        rs.getLong("created_at")), org);
        List<String> chain = departmentChain(org, actor.id());
        long revision = 0;
        for (var asset : published) revision = Math.max(revision, asset.updatedAt());
        for (var row : rows) revision = Math.max(revision, row.createdAt());

        List<Effective> effective = new ArrayList<>();
        for (var asset : published) {
            List<AssignmentView> applicable = new ArrayList<>();
            for (var row : rows) {
                if (!row.assetId().equals(asset.id())) continue;
                if (!appliesTo(row, actor.id(), org, chain)) continue;
                applicable.add(row);
            }
            if (applicable.isEmpty()) continue;
            var chosen = applicable.stream()
                    .max(Comparator.comparingInt((AssignmentView r) -> specificity(r, actor.id(), chain))
                            .thenComparingInt(r -> policyRank(r.policy())))
                    .orElseThrow();
            var detail = db.query("select payload_json from resource_assets where organization_id=? and id=?",
                            (rs, n) -> rs.getString("payload_json"), org, asset.id())
                    .stream().findFirst().orElse("");
            effective.add(new Effective(asset.id(), asset.kind(), asset.name(), asset.version(),
                    chosen.policy(), chosen.subjectType(), asset.checksum(), asset.manifest(), detail));
        }
        effective.sort(Comparator.comparing(Effective::kind).thenComparing(Effective::name));
        return new Bundle(revision, effective);
    }

    @PostMapping("/member/devices/heartbeat")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void heartbeat(@RequestHeader(value = "Authorization", required = false) String bearer,
                          @Valid @RequestBody Heartbeat input) {
        var actor = member(bearer);
        long now = System.currentTimeMillis();
        var existing = db.query("select id from member_devices where organization_id=? and member_id=? and device_id=?",
                (rs, n) -> rs.getString("id"), actor.organizationId(), actor.id(), input.deviceId()).stream().findFirst();
        if (existing.isPresent()) {
            db.update("update member_devices set platform=?,client_version=?,status='ACTIVE',last_seen_at=? where organization_id=? and id=?",
                    blank(input.platform()), blank(input.clientVersion()), now, actor.organizationId(), existing.get());
        } else {
            db.update("insert into member_devices(id,organization_id,member_id,device_id,platform,client_version,status,last_seen_at,created_at) values(?,?,?,?,?,?,?,?,?)",
                    UUID.randomUUID().toString(), actor.organizationId(), actor.id(), input.deviceId(),
                    blank(input.platform()), blank(input.clientVersion()), "ACTIVE", now, now);
            members.audit(actor, "resource.device.registered", input.deviceId());
        }
    }

    @PostMapping("/member/installations")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void reportInstallations(@RequestHeader(value = "Authorization", required = false) String bearer,
                                    @Valid @RequestBody InstallationReport report) {
        var actor = member(bearer);
        long now = System.currentTimeMillis();
        for (var item : report.installations() == null ? List.<InstallationInput>of() : report.installations()) {
            if (!STATES.contains(item.state())) throw bad("state 必须是 INSTALLED、FAILED 或 REMOVED");
            boolean owns = db.queryForObject("select count(*) from resource_assets where organization_id=? and id=?",
                    Integer.class, actor.organizationId(), item.assetId()) > 0;
            if (!owns) throw bad("资产不存在");
            int updated = db.update("update resource_installations set member_id=?,version=?,state=?,reported_at=? where organization_id=? and device_id=? and asset_id=?",
                    actor.id(), item.version(), item.state(), now, actor.organizationId(), report.deviceId(), item.assetId());
            if (updated == 0) {
                db.update("insert into resource_installations(id,organization_id,member_id,device_id,asset_id,version,state,reported_at) values(?,?,?,?,?,?,?,?)",
                        UUID.randomUUID().toString(), actor.organizationId(), actor.id(), report.deviceId(),
                        item.assetId(), item.version(), item.state(), now);
            }
        }
    }

    // -------------------------------------------------------------- helpers

    private AuthService.Actor admin(String token) {
        var actor = auth.actor(token);
        auth.requireReady(actor);
        auth.requirePermission(actor, PermissionService.RESOURCE_MANAGE);
        return actor;
    }

    private AuthService.Actor member(String token) {
        var actor = auth.actor(token);
        auth.requireReady(actor);
        return actor;
    }

    private void validate(AssetInput input) {
        if (!KINDS.contains(input.kind())) throw bad("kind 必须是 SKILL、EXPERT 或 CONNECTOR");
        if (input.manifest().length() > MANIFEST_LIMIT) throw bad("manifest 超过 64 KiB");
        if (input.payload().length() > PAYLOAD_LIMIT) throw bad("payload 超过 512 KiB");
        requireJson(input.manifest(), "manifest");
        requireJson(input.payload(), "payload");
    }

    private void requireJson(String value, String field) {
        try {
            json.readTree(value);
        } catch (Exception e) {
            throw bad(field + " 不是合法 JSON");
        }
    }

    private static int specificity(AssignmentView row, String memberId, List<String> chain) {
        if ("MEMBER".equals(row.subjectType()) && row.subjectId().equals(memberId)) return 1000;
        if ("DEPARTMENT".equals(row.subjectType())) {
            int index = chain.indexOf(row.subjectId());
            if (index >= 0) return 500 - index;
        }
        if ("ORGANIZATION".equals(row.subjectType())) return 100;
        return -1;
    }

    private static boolean appliesTo(AssignmentView row, String memberId, String org, List<String> chain) {
        return switch (row.subjectType()) {
            case "MEMBER" -> row.subjectId().equals(memberId);
            case "DEPARTMENT" -> chain.contains(row.subjectId());
            case "ORGANIZATION" -> row.subjectId().equals(org);
            default -> false;
        };
    }

    private static int policyRank(String policy) {
        return switch (policy) {
            case "BLOCKED" -> 3;
            case "REQUIRED" -> 2;
            case "OPTIONAL" -> 1;
            default -> 0;
        };
    }

    /** Department ids from the member's own department up to the root. */
    private List<String> departmentChain(String org, String memberId) {
        var parentOf = new LinkedHashMap<String, String>();
        db.query("select id,parent_id from departments where organization_id=?",
                rs -> { parentOf.put(rs.getString("id"), rs.getString("parent_id")); }, org);
        String current = db.query("select department_id from member_profiles where organization_id=? and member_id=?",
                        (rs, n) -> rs.getString("department_id"), org, memberId)
                .stream().findFirst().orElse(null);
        List<String> chain = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        while (current != null && !current.isBlank() && seen.add(current) && chain.size() < 10) {
            chain.add(current);
            current = parentOf.get(current);
        }
        return chain;
    }

    private String resolveSubject(String org, String type, String subjectId) {
        if ("ORGANIZATION".equals(type)) {
            if (subjectId != null && !subjectId.isBlank() && !subjectId.equals(org)) {
                throw bad("组织级分配的组织 ID 不匹配");
            }
            return org;
        }
        if (subjectId == null || subjectId.isBlank()) throw bad("请选择分配对象");
        String table = "DEPARTMENT".equals(type) ? "departments" : "members";
        boolean exists = db.queryForObject("select count(*) from " + table + " where organization_id=? and id=?",
                Integer.class, org, subjectId) > 0;
        if (!exists) throw bad("分配对象不存在");
        return subjectId;
    }

    private AssetView assetView(String org, String id) {
        return db.query("select * from resource_assets where organization_id=? and id=?", (rs, n) -> asset(rs), org, id)
                .stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在"));
    }

    private static AssetView asset(java.sql.ResultSet rs) throws java.sql.SQLException {
        Object reviewedRaw = rs.getObject("reviewed_at");
        Long reviewed = reviewedRaw == null ? null : ((Number) reviewedRaw).longValue();
        return new AssetView(rs.getString("id"), rs.getString("kind"), rs.getString("name"),
                rs.getString("description"), rs.getString("version"), rs.getString("manifest_json"),
                rs.getString("checksum"), rs.getString("status"), rs.getInt("revision"),
                rs.getString("submitted_by"), rs.getString("changelog"), rs.getString("review_note"),
                rs.getString("reviewed_by"), reviewed,
                rs.getString("supersedes"), rs.getLong("created_at"), rs.getLong("updated_at"));
    }

    private AssignmentView assignments(AuthService.Actor actor, String id) {
        return db.query("""
                select a.*, s.name as asset_name, s.kind as asset_kind
                from resource_assignments a join resource_assets s on s.id=a.asset_id
                where a.organization_id=? and a.id=?
                """, (rs, n) -> new AssignmentView(rs.getString("id"), rs.getString("asset_id"),
                rs.getString("asset_name"), rs.getString("asset_kind"), rs.getString("subject_type"),
                rs.getString("subject_id"), rs.getString("policy"), rs.getLong("created_at")),
                actor.organizationId(), id).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "分配不存在"));
    }

    static String checksum(String payload) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static String blank(String value) { return value == null ? "" : value.trim(); }

    static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
