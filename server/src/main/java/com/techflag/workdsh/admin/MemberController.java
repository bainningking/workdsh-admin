package com.techflag.workdsh.admin;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
public class MemberController {
    private final JdbcTemplate db;
    private final AuthService auth;
    private final AuditService auditLog;

    public MemberController(JdbcTemplate db, AuthService auth, AuditService auditLog) {
        this.db = db; this.auth = auth; this.auditLog = auditLog;
    }

    public record Member(String id, String email, String displayName, String role, boolean active,
                         boolean mustChangePassword, int revision) {}
    public record NewMember(@Email @NotBlank String email, @NotBlank @Size(max=120) String displayName,
                            @NotBlank String role) {}
    public record CreatedMember(Member member, String temporaryPassword) {}
    public record UpdateMember(String role, Boolean active, int expectedRevision) {}
    public record Audit(String id, String actorId, String action, String targetId, long seq, String hash, Instant occurredAt) {}

    @GetMapping("/members")
    public List<Member> directory(@RequestHeader(value="Authorization", required=false) String bearer) {
        var actor = auth.actor(bearer);
        auth.requireReady(actor);
        return db.query("select id,email,display_name,role,active,must_change_password,revision from members where organization_id=? and active=true and (not exists(select 1 from organization_policies where organization_id=members.organization_id and directory_scope='DEPARTMENT') or coalesce((select department_id from member_profiles where member_id=members.id),'')=coalesce((select department_id from member_profiles where member_id=?),'')) order by display_name",
                (rs,n)->new Member(rs.getString("id"),rs.getString("email"),rs.getString("display_name"),rs.getString("role"),rs.getBoolean("active"),rs.getBoolean("must_change_password"),rs.getInt("revision")),actor.organizationId(),actor.id());
    }

    @GetMapping("/admin/members")
    public List<Member> all(@RequestHeader(value="Authorization", required=false) String bearer) {
        var actor = auth.actor(bearer);
        auth.requireReady(actor);
        auth.requirePermission(actor, PermissionService.MEMBER_MANAGE);
        return members(actor.organizationId(), false);
    }

    @PostMapping("/admin/members")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public CreatedMember create(@RequestHeader(value="Authorization", required=false) String bearer,
                                @Valid @RequestBody NewMember request) {
        var actor = auth.actor(bearer);
        auth.requireReady(actor);
        auth.requirePermission(actor, PermissionService.MEMBER_MANAGE);
        if (!List.of("ADMIN", "MEMBER").contains(request.role())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid role");
        }
        if (request.role().equals("ADMIN") && !actor.role().equals("OWNER")) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only owner may appoint admins");
        String id = UUID.randomUUID().toString();
        String temporaryPassword = auth.newTemporaryPassword();
        try {
            db.update("insert into members(id,organization_id,email,display_name,role,password_hash,must_change_password,active,revision) values (?,?,?,?,?,?,true,true,1)",
                    id, actor.organizationId(), request.email().trim().toLowerCase(Locale.ROOT),
                    request.displayName().trim(), request.role(), auth.encode(temporaryPassword));
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Member email already exists");
        }
        audit(actor, "member.created", id);
        return new CreatedMember(new Member(id, request.email().trim().toLowerCase(Locale.ROOT),
                request.displayName().trim(), request.role(), true, true, 1), temporaryPassword);
    }

    @PatchMapping("/admin/members/{id}")
    @Transactional
    public Member update(@RequestHeader(value="Authorization", required=false) String bearer,
                         @PathVariable String id, @RequestBody UpdateMember change) {
        var actor = auth.actor(bearer);
        auth.requireReady(actor);
        auth.requirePermission(actor, PermissionService.MEMBER_MANAGE);
        Member before = member(actor.organizationId(), id);
        if (before.role().equals("OWNER")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Owner cannot be changed here");
        }
        if (!actor.role().equals("OWNER") && (before.role().equals("ADMIN") || "ADMIN".equals(change.role()))) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only owner may manage admins");
        String role = change.role() == null ? before.role() : change.role();
        if (!List.of("ADMIN", "MEMBER").contains(role)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid role");
        }
        boolean active = change.active() == null ? before.active() : change.active();
        if (id.equals(actor.id()) && !active) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot disable yourself");
        }
        int changed = db.update("update members set role=?,active=?,revision=revision+1 where id=? and organization_id=? and revision=?",
                role, active, id, actor.organizationId(), change.expectedRevision());
        if (changed != 1) throw new ResponseStatusException(HttpStatus.CONFLICT, "Member changed; refresh first");
        if (!active) {
            db.update("delete from auth_sessions where member_id=?", id);
        }
        audit(actor, active ? "member.updated" : "member.disabled", id);
        return member(actor.organizationId(), id);
    }

    @GetMapping("/admin/audit")
    public List<Audit> auditList(@RequestHeader(value="Authorization", required=false) String bearer,
                                 @RequestParam(required=false) String action,
                                 @RequestParam(required=false) String actorId,
                                 @RequestParam(required=false) Long from,
                                 @RequestParam(required=false) Long to,
                                 @RequestParam(defaultValue="100") int limit) {
        var actor = auth.actor(bearer);
        auth.requireReady(actor);
        auth.requirePermission(actor, PermissionService.AUDIT_VIEW);
        return auditLog.list(actor.organizationId(), action, actorId, from, to, limit).stream()
                .map(event -> new Audit(event.id(), event.actorId(), event.action(), event.targetId(),
                        event.seq(), event.hash(), event.occurredAt())).toList();
    }

    /** Recompute the hash chain so a deleted, reordered or edited event is detectable. */
    @GetMapping("/admin/audit/verify")
    public AuditService.Verification verifyAudit(@RequestHeader(value="Authorization", required=false) String bearer) {
        var actor = auth.actor(bearer);
        auth.requireReady(actor);
        auth.requirePermission(actor, PermissionService.AUDIT_VIEW);
        return auditLog.verify(actor.organizationId());
    }

    @GetMapping(value="/admin/audit/export", produces="text/csv;charset=UTF-8")
    public ResponseEntity<String> exportAudit(@RequestHeader(value="Authorization", required=false) String bearer) {
        var actor = auth.actor(bearer);
        auth.requireReady(actor);
        auth.requirePermission(actor, PermissionService.AUDIT_VIEW);
        var names = new java.util.HashMap<String, String>();
        db.query("select id,display_name from members where organization_id=?",
                rs -> { names.put(rs.getString("id"), rs.getString("display_name")); }, actor.organizationId());
        var csv = new StringBuilder("seq,occurredAt,actor,actorName,action,targetId,hash\n");
        for (var event : auditLog.list(actor.organizationId(), null, null, null, null, 500)) {
            csv.append(event.seq()).append(',')
                    .append(event.occurredAt()).append(',')
                    .append(csvCell(event.actorId())).append(',')
                    .append(csvCell(names.getOrDefault(event.actorId(), ""))).append(',')
                    .append(csvCell(event.action())).append(',')
                    .append(csvCell(event.targetId())).append(',')
                    .append(event.hash()).append('\n');
        }
        return ResponseEntity.ok().header("Content-Disposition", "attachment; filename=\"workdsh-audit.csv\"")
                .header("Cache-Control", "no-store").body(csv.toString());
    }

    private static String csvCell(String value) {
        if (value == null) return "";
        return value.contains(",") || value.contains("\"") || value.contains("\n")
                ? "\"" + value.replace("\"", "\"\"") + "\"" : value;
    }

    private List<Member> members(String org, boolean activeOnly) {
        return db.query("select id,email,display_name,role,active,must_change_password,revision from members where organization_id=?"
                        + (activeOnly ? " and active=true" : "") + " order by display_name",
                (rs, n) -> new Member(rs.getString("id"), rs.getString("email"), rs.getString("display_name"),
                        rs.getString("role"), rs.getBoolean("active"), rs.getBoolean("must_change_password"),
                        rs.getInt("revision")), org);
    }

    private Member member(String org, String id) {
        return db.query("select id,email,display_name,role,active,must_change_password,revision from members where organization_id=? and id=?",
                (rs, n) -> new Member(rs.getString("id"), rs.getString("email"), rs.getString("display_name"),
                        rs.getString("role"), rs.getBoolean("active"), rs.getBoolean("must_change_password"),
                        rs.getInt("revision")), org, id).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Member not found"));
    }

    void audit(AuthService.Actor actor, String action, String targetId) {
        auditLog.record(actor, action, targetId);
    }
}
