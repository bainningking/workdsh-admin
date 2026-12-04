package com.techflag.workdsh.admin;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import jakarta.annotation.PostConstruct;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Append-only, tamper-evident organization audit log.
 *
 * <p>Each event stores its position and a SHA-256 over the previous hash and the
 * event's own fields, so deleting, reordering or editing a row breaks the chain
 * from that point on. This is single-writer per organization: the method is
 * synchronized inside one server instance. A multi-instance deployment would
 * need a database advisory lock before it can claim the same guarantee.
 */
@Service
public class AuditService {
    private static final String GENESIS = "0".repeat(64);

    private final JdbcTemplate db;

    public AuditService(JdbcTemplate db) { this.db = db; }

    public record Event(String id, String actorId, String action, String targetId, long seq,
                        String hash, Instant occurredAt) {}

    public record Verification(boolean ok, long checked, Long brokenAt) {}

    /** Assign a position and hash to rows written before the chain existed. */
    @PostConstruct
    public synchronized void backfill() {
        var legacy = db.query("select id,organization_id,actor_id,action,target_id,occurred_at from audit_events where seq is null order by occurred_at asc, id asc",
                (rs, n) -> new Object[]{rs.getString("id"), rs.getString("organization_id"), rs.getString("actor_id"),
                        rs.getString("action"), rs.getString("target_id"), rs.getTimestamp("occurred_at")});
        for (var row : legacy) {
            String org = (String) row[1];
            long seq = nextSeq(org);
            String prev = lastHash(org);
            long millis = ((Timestamp) row[5]).toInstant().toEpochMilli();
            db.update("update audit_events set seq=?,prev_hash=?,hash=?,occurred_ms=? where id=?",
                    seq, prev, hash(prev, org, (String) row[2], (String) row[3], (String) row[4], millis, seq),
                    millis, row[0]);
        }
    }

    public synchronized void record(AuthService.Actor actor, String action, String targetId) {
        record(actor.organizationId(), actor.id(), action, targetId);
    }

    public synchronized void record(String organizationId, String actorId, String action, String targetId) {
        long seq = nextSeq(organizationId);
        String prev = lastHash(organizationId);
        long millis = Instant.now().toEpochMilli();
        db.update("insert into audit_events(id,organization_id,actor_id,action,target_id,occurred_at,occurred_ms,seq,prev_hash,hash) values (?,?,?,?,?,?,?,?,?,?)",
                UUID.randomUUID().toString(), organizationId, actorId, action, targetId,
                Timestamp.from(Instant.ofEpochMilli(millis)), millis, seq, prev,
                hash(prev, organizationId, actorId, action, targetId, millis, seq));
    }

    public List<Event> list(String organizationId, String action, String actorId, Long from, Long to, int limit) {
        StringBuilder sql = new StringBuilder("select id,actor_id,action,target_id,seq,hash,occurred_at from audit_events where organization_id=?");
        var args = new java.util.ArrayList<Object>();
        args.add(organizationId);
        if (action != null && !action.isBlank()) { sql.append(" and action=?"); args.add(action.trim()); }
        if (actorId != null && !actorId.isBlank()) { sql.append(" and actor_id=?"); args.add(actorId.trim()); }
        if (from != null) { sql.append(" and occurred_ms>=?"); args.add(from); }
        if (to != null) { sql.append(" and occurred_ms<=?"); args.add(to); }
        sql.append(" order by seq desc limit ?");
        args.add(Math.max(1, Math.min(limit, 500)));
        return db.query(sql.toString(), (rs, n) -> new Event(rs.getString("id"), rs.getString("actor_id"),
                rs.getString("action"), rs.getString("target_id"), rs.getLong("seq"), rs.getString("hash"),
                rs.getTimestamp("occurred_at").toInstant()), args.toArray());
    }

    /** Recompute the whole chain; reports the first sequence whose stored hash does not match. */
    public Verification verify(String organizationId) {
        var rows = db.query("select seq,actor_id,action,target_id,occurred_ms,prev_hash,hash from audit_events where organization_id=? order by seq asc",
                (rs, n) -> new Object[]{rs.getLong("seq"), rs.getString("actor_id"), rs.getString("action"),
                        rs.getString("target_id"), rs.getLong("occurred_ms"), rs.getString("prev_hash"), rs.getString("hash")},
                organizationId);
        String prev = GENESIS;
        long expected = 1;
        long checked = 0;
        for (var row : rows) {
            long seq = (Long) row[0];
            String storedPrev = (String) row[5];
            String expectedHash = hash(prev, organizationId, (String) row[1], (String) row[2], (String) row[3], (Long) row[4], seq);
            if (seq != expected || !storedPrev.equals(prev) || !expectedHash.equals(row[6])) {
                return new Verification(false, checked, seq);
            }
            prev = expectedHash;
            expected++;
            checked++;
        }
        return new Verification(true, checked, null);
    }

    private long nextSeq(String organizationId) {
        Long max = db.queryForObject("select coalesce(max(seq),0) from audit_events where organization_id=? and seq is not null",
                Long.class, organizationId);
        return (max == null ? 0 : max) + 1;
    }

    private String lastHash(String organizationId) {
        return db.query("select hash from audit_events where organization_id=? and hash is not null order by seq desc limit 1",
                        (rs, n) -> rs.getString("hash"), organizationId)
                .stream().findFirst().orElse(GENESIS);
    }

    static String hash(String prev, String organizationId, String actorId, String action, String targetId,
                       long millis, long seq) {
        String canonical = String.join("\n", prev, organizationId, actorId, action,
                targetId == null ? "" : targetId, Long.toString(millis), Long.toString(seq));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
