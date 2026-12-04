package com.rondinella.moneymanageapi.inboundmail;

import com.rondinella.moneymanageapi.tenant.TenantMigrations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * The tables of the import by e-mail in a user's schema (V35): plain SQL, so that the bytes of a file are read only
 * when asked for and removed with one statement. {@code schema} is always {@code u<id>}, made by TenantContext.
 */
@Repository
public class MailImportStore {

  public record Settings(List<String> senders, String language, boolean doneMail) {
  }

  public record Mail(long id, Instant receivedAt, Instant expiresAt, String sender, String subject, String state,
                     List<String> skipped, Instant doneMailAt) {
  }

  /** a file without its bytes; {@code pending}: its bytes are still there */
  public record FileRow(long id, long mailId, int position, String name, String contentType, long size, String sha256,
                        String status, String kind, Boolean sure, String account, Integer fresh, Integer there,
                        Integer look, String outcome, String note, Integer added, Instant resolvedAt) {
  }

  public record Check(String kind, Boolean sure, String account, Integer fresh, Integer there, Integer look,
                      String outcome, String note) {
  }

  private static final String NL = "\n";
  private static final String FILE_COLUMNS = "id, mail_id, position, name, content_type, size, sha256, status, kind, "
      + "sure, account, fresh, there, look, outcome, note, added, resolved_at";

  private final JdbcTemplate jdbc;
  private final TenantMigrations migrations;

  public MailImportStore(JdbcTemplate jdbc, TenantMigrations migrations) {
    this.jdbc = jdbc;
    this.migrations = migrations;
  }

  private String t(String schema, String table) {
    if (!schema.matches("u\\d+")) {
      throw new IllegalArgumentException("not a user schema");
    }
    migrations.ensure(schema);
    return schema + "." + table;
  }

  // settings

  public Optional<Settings> settings(String schema) {
    return jdbc.query("SELECT senders, language, done_mail FROM " + t(schema, "inbound_mail_settings") + " WHERE id = 1",
        (rs, i) -> new Settings(lines(rs.getString(1)), rs.getString(2), rs.getBoolean(3))).stream().findFirst();
  }

  public void saveSettings(String schema, Settings s) {
    jdbc.update("INSERT INTO " + t(schema, "inbound_mail_settings") + " (id, senders, language, done_mail) "
            + "VALUES (1, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET senders = EXCLUDED.senders, "
            + "language = EXCLUDED.language, done_mail = EXCLUDED.done_mail",
        String.join("\n", s.senders()), s.language(), s.doneMail());
  }

  // mails

  /** the new mail, or empty when the same request was already taken (no error: the transaction goes on) */
  public Optional<Long> insertMail(String schema, Instant at, Instant expires, String sender, String subject,
                                   String bodySha256, List<String> skipped) {
    return jdbc.query("INSERT INTO " + t(schema, "inbound_mail") + " (received_at, expires_at, sender, subject, "
            + "body_sha256, state, skipped) VALUES (?, ?, ?, ?, ?, 'RECEIVED', ?) ON CONFLICT (body_sha256) DO NOTHING "
            + "RETURNING id", (rs, i) -> rs.getLong(1), Timestamp.from(at), Timestamp.from(expires), sender,
        subject == null || subject.isEmpty() ? null : cut(subject, 200), bodySha256,
        skipped.isEmpty() ? null : cut(String.join(NL, skipped), 4000)).stream().findFirst();
  }

  public void insertFile(String schema, long mailId, int position, String name, String contentType, byte[] bytes,
                         String sha256) {
    jdbc.update(con -> {
      PreparedStatement ps = con.prepareStatement("INSERT INTO " + t(schema, "inbound_mail_file") + " (mail_id, "
          + "position, name, content_type, size, sha256, bytes, status) VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING')",
          Statement.NO_GENERATED_KEYS);
      ps.setLong(1, mailId);
      ps.setInt(2, position);
      ps.setString(3, cut(name, 255));
      ps.setString(4, contentType == null || contentType.isEmpty() ? null : cut(contentType, 100));
      ps.setLong(5, bytes.length);
      ps.setString(6, sha256);
      ps.setBytes(7, bytes);
      return ps;
    });
  }

  public Optional<Mail> mail(String schema, long id) {
    return jdbc.query("SELECT id, received_at, expires_at, sender, subject, state, skipped, done_mail_at FROM "
        + t(schema, "inbound_mail") + " WHERE id = ?", MAIL, id).stream().findFirst();
  }

  /** the mails with at least one file still waiting, newest first */
  public List<Mail> pendingMails(String schema, int limit) {
    return jdbc.query("SELECT m.id, m.received_at, m.expires_at, m.sender, m.subject, m.state, m.skipped, "
        + "m.done_mail_at FROM " + t(schema, "inbound_mail") + " m WHERE EXISTS (SELECT 1 FROM "
        + t(schema, "inbound_mail_file") + " f WHERE f.mail_id = m.id AND f.status = 'PENDING') "
        + "ORDER BY m.received_at DESC, m.id DESC LIMIT ?", MAIL, limit);
  }

  public void setState(String schema, long mailId, String state) {
    jdbc.update("UPDATE " + t(schema, "inbound_mail") + " SET state = ? WHERE id = ?", state, mailId);
  }

  /** true when this call is the one that marks it (the "done" mail goes once) */
  public boolean markDoneMail(String schema, long mailId, Instant at) {
    return jdbc.update("UPDATE " + t(schema, "inbound_mail") + " SET done_mail_at = ? WHERE id = ? "
        + "AND done_mail_at IS NULL", Timestamp.from(at), mailId) == 1;
  }

  public void deleteMail(String schema, long mailId) {
    jdbc.update("DELETE FROM " + t(schema, "inbound_mail") + " WHERE id = ?", mailId);
  }

  // files

  public List<FileRow> files(String schema, long mailId) {
    return jdbc.query("SELECT " + FILE_COLUMNS + " FROM " + t(schema, "inbound_mail_file")
        + " WHERE mail_id = ? ORDER BY position, id", FILE, mailId);
  }

  /** the bytes of a file still waiting; empty once confirmed, discarded or expired */
  public Optional<byte[]> bytes(String schema, long mailId, long fileId) {
    return jdbc.query("SELECT bytes FROM " + t(schema, "inbound_mail_file") + " WHERE id = ? AND mail_id = ? "
            + "AND status = 'PENDING' AND bytes IS NOT NULL", (rs, i) -> rs.getBytes(1), fileId, mailId)
        .stream().findFirst();
  }

  public void check(String schema, long fileId, Check c) {
    jdbc.update(con -> {
      PreparedStatement ps = con.prepareStatement("UPDATE " + t(schema, "inbound_mail_file") + " SET kind = ?, sure = ?, "
          + "account = ?, fresh = ?, there = ?, look = ?, outcome = ?, note = ? WHERE id = ?");
      ps.setString(1, c.kind());
      setBoolean(ps, 2, c.sure());
      ps.setString(3, c.account() == null ? null : cut(c.account(), 200));
      setInt(ps, 4, c.fresh());
      setInt(ps, 5, c.there());
      setInt(ps, 6, c.look());
      ps.setString(7, c.outcome());
      ps.setString(8, c.note() == null ? null : cut(c.note(), 100));
      ps.setLong(9, fileId);
      return ps;
    });
  }

  /**
   * A file waiting is IMPORTED or DISCARDED: its bytes are removed in the same statement. False when it was not
   * waiting (already resolved, expired, or not there).
   */
  public boolean resolve(String schema, long mailId, long fileId, String status, Integer added, Instant at) {
    return jdbc.update(con -> {
      PreparedStatement ps = con.prepareStatement("UPDATE " + t(schema, "inbound_mail_file") + " SET status = ?, "
          + "bytes = NULL, added = ?, resolved_at = ? WHERE id = ? AND mail_id = ? AND status = 'PENDING'");
      ps.setString(1, status);
      setInt(ps, 2, added);
      ps.setTimestamp(3, Timestamp.from(at));
      ps.setLong(4, fileId);
      ps.setLong(5, mailId);
      return ps;
    }) == 1;
  }

  /** every file still waiting of a mail discarded; how many */
  public int discardAll(String schema, long mailId, Instant at) {
    return jdbc.update("UPDATE " + t(schema, "inbound_mail_file") + " SET status = 'DISCARDED', bytes = NULL, "
        + "resolved_at = ? WHERE mail_id = ? AND status = 'PENDING'", Timestamp.from(at), mailId);
  }

  /** the files of the mails past their expiry: bytes removed, EXPIRED; how many */
  public int expire(String schema, Instant now) {
    return jdbc.update("UPDATE " + t(schema, "inbound_mail_file") + " SET status = 'EXPIRED', bytes = NULL, "
        + "resolved_at = ? WHERE status = 'PENDING' AND mail_id IN (SELECT id FROM " + t(schema, "inbound_mail")
        + " WHERE expires_at <= ?)", Timestamp.from(now), Timestamp.from(now));
  }

  // helpers

  private static final RowMapper<Mail> MAIL = (rs, i) -> new Mail(rs.getLong(1), instant(rs.getTimestamp(2)),
      instant(rs.getTimestamp(3)), rs.getString(4), rs.getString(5), rs.getString(6), lines(rs.getString(7)),
      instant(rs.getTimestamp(8)));

  private static final RowMapper<FileRow> FILE = (rs, i) -> new FileRow(rs.getLong(1), rs.getLong(2), rs.getInt(3),
      rs.getString(4), rs.getString(5), rs.getLong(6), rs.getString(7), rs.getString(8), rs.getString(9),
      (Boolean) rs.getObject(10), rs.getString(11), (Integer) rs.getObject(12), (Integer) rs.getObject(13),
      (Integer) rs.getObject(14), rs.getString(15), rs.getString(16), (Integer) rs.getObject(17),
      instant(rs.getTimestamp(18)));

  private static Instant instant(Timestamp t) {
    return t == null ? null : t.toInstant();
  }

  private static List<String> lines(String s) {
    return s == null || s.isEmpty() ? List.of() : Arrays.stream(s.split("\n")).filter(l -> !l.isBlank()).toList();
  }

  private static void setInt(PreparedStatement ps, int i, Integer v) throws java.sql.SQLException {
    if (v == null) {
      ps.setNull(i, Types.INTEGER);
    } else {
      ps.setInt(i, v);
    }
  }

  private static void setBoolean(PreparedStatement ps, int i, Boolean v) throws java.sql.SQLException {
    if (v == null) {
      ps.setNull(i, Types.BOOLEAN);
    } else {
      ps.setBoolean(i, v);
    }
  }

  static String cut(String s, int max) {
    if (s == null || s.length() <= max) {
      return s;
    }
    return s.substring(0, Character.isHighSurrogate(s.charAt(max - 1)) ? max - 1 : max);
  }
}
