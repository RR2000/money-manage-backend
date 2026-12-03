package com.rondinella.moneymanageapi.banktransactions.hype;

import com.rondinella.moneymanageapi.banktransactions.RevolutMerge;
import com.rondinella.moneymanageapi.banktransactions.RevolutMergeImport;
import com.rondinella.moneymanageapi.common.ApiError;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Hype yearly statements (PDF) merged into an account ({@link RevolutMergeImport}): each file is read and checked (the
 * opening plus its movements make the closing); the movements of the files that add up are merged, only the missing
 * ones added, nothing there changed. A dry run says what would happen.
 */
@Service
public class HypeImport {

  public static final int MAX_FILES = 20;
  /** the rows of a Hype statement go in as the current account of a Revolut file */
  static final String PRODUCT = "Current";

  /** one file: its period, balances, movements and whether they add up; {@code error}: why it could not be read */
  public record FileView(String file, LocalDate from, LocalDate to, BigDecimal opening, BigDecimal closing,
                         int movements, BigDecimal sum, boolean ok, String error) {
  }

  public record Result(boolean dryRun, List<FileView> files, int filesOk, RevolutMergeImport.Result account) {
  }

  private final RevolutMergeImport merge;

  public HypeImport(RevolutMergeImport merge) {
    this.merge = merge;
  }

  @Transactional
  public Result importStatements(List<MultipartFile> files, String accountId, String newAccount, boolean dryRun) {
    if (files == null || files.isEmpty() || files.size() > MAX_FILES) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "FILES", "FILES");
    }
    RevolutMergeImport.Target target = merge.target(accountId, newAccount);
    List<FileView> views = new ArrayList<>();
    List<HypeStatement.Statement> good = new ArrayList<>();
    for (MultipartFile f : files) {
      String name = f.getOriginalFilename() == null ? "" : f.getOriginalFilename();
      HypeStatement.Statement s;
      try {
        s = HypeStatement.read(f.getBytes());
      } catch (Exception e) {
        views.add(new FileView(name, null, null, null, null, 0, null, false, "UNREADABLE"));
        continue;
      }
      boolean ok = !s.movements().isEmpty() && s.adds();
      views.add(new FileView(name, s.from(), s.to(), s.opening(), s.closing(), s.movements().size(), s.sum(), ok,
          s.movements().isEmpty() ? "NO_MOVEMENTS" : ok ? null : "DOES_NOT_ADD_UP"));
      if (ok) {
        good.add(s);
      }
    }
    List<RevolutMerge.Row> rows = rows(good);
    RevolutMergeImport.Result result = rows.isEmpty() ? null : merge.merge(target, rows, PRODUCT, dryRun);
    return new Result(dryRun, views, good.size(), result);
  }

  /** the movements of the statements, oldest statement first, as rows of a Revolut file with their running balance */
  static List<RevolutMerge.Row> rows(List<HypeStatement.Statement> statements) {
    List<RevolutMerge.Row> rows = new ArrayList<>();
    int line = 0;
    for (HypeStatement.Statement s : statements.stream().sorted(Comparator.comparing(HypeStatement.Statement::from))
        .toList()) {
      BigDecimal balance = s.opening();
      for (HypeStatement.Movement m : s.movements()) {
        balance = balance.add(m.amount());
        var at = m.day().atTime(12, 0);
        rows.add(new RevolutMerge.Row(++line, m.amount().signum() < 0 ? "CARD_PAYMENT" : "TOPUP", PRODUCT, at, at,
            m.description(), m.amount(), BigDecimal.ZERO, "EUR", "COMPLETED", balance));
      }
    }
    return rows;
  }
}
