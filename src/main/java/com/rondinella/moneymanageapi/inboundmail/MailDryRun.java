package com.rondinella.moneymanageapi.inboundmail;

import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import com.rondinella.moneymanageapi.banktransactions.BankTransactionService;
import com.rondinella.moneymanageapi.banktransactions.RevolutMergeImport;
import com.rondinella.moneymanageapi.banktransactions.hype.HypeImport;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaImport;
import com.rondinella.moneymanageapi.brokertransactions.BrokerTransactionService;
import com.rondinella.moneymanageapi.common.ApiError;
import com.rondinella.moneymanageapi.crypto.Crypto;
import com.rondinella.moneymanageapi.imports.ImportKind;
import com.rondinella.moneymanageapi.pension.PensionStatements;
import com.rondinella.moneymanageapi.salary.Salary;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * The dry run of the files of a mail, with the code of each kind's own dry run ({@code dryRun=true} of its endpoint):
 * nothing is written. The account is the one {@code /detect} proposed (or the new name it proposed), as the page
 * preselects it; the user can still change it on /import before the write.
 */
@Service
public class MailDryRun {

  /** new rows, rows already there, rows (or files) to look at by hand; {@code note} says why when it is not clear */
  public record Outlook(int fresh, int there, int look, String note) {

    static Outlook look(String note) {
      return new Outlook(0, 0, 1, note);
    }
  }

  private final RevolutMergeImport revolut;
  private final IntesaImport intesa;
  private final HypeImport hype;
  private final Crypto crypto;
  private final BrokerTransactionService broker;
  private final BankTransactionService banks;
  private final Salary salary;
  private final PensionStatements pension;

  public MailDryRun(RevolutMergeImport revolut, IntesaImport intesa, HypeImport hype, Crypto crypto,
                    BrokerTransactionService broker, BankTransactionService banks, Salary salary,
                    PensionStatements pension) {
    this.revolut = revolut;
    this.intesa = intesa;
    this.hype = hype;
    this.crypto = crypto;
    this.broker = broker;
    this.banks = banks;
    this.salary = salary;
    this.pension = pension;
  }

  /**
   * The files of one request (the same family and account, as the page groups them): {@code account} the account
   * there, else {@code newAccount}. Never throws: a dry run that fails is a file to look at.
   */
  public Outlook run(ImportKind kind, List<MultipartFile> files, String account, String newAccount) {
    try {
      return outlook(kind, files, account, newAccount);
    } catch (ApiError e) {
      return Outlook.look("CHECK_" + e.getCode());
    } catch (RuntimeException | StackOverflowError e) {
      return Outlook.look("CHECK_FAILED");
    }
  }

  private Outlook outlook(ImportKind kind, List<MultipartFile> files, String account, String newAccount) {
    String id = account == null ? null : AccountPages.idOf(account);
    String fresh = account == null ? newAccount : null;
    MultipartFile first = files.getFirst();
    return switch (kind) {
      case REVOLUT, REVOLUT_SAVINGS -> merges(revolut.merge(first, id, fresh, null, true));
      case INTESA_PDF -> {
        IntesaImport.Result r = intesa.importStatements(files, id, fresh, null, true);
        Outlook o = merges(r.account(), r.salvadanaio());
        int bad = r.quarters().size() - r.quartersOk();
        yield bad > 0 ? new Outlook(o.fresh(), o.there(), o.look() + bad, "NOT_RECONCILED") : o;
      }
      case HYPE_YEARLY, HYPE_LIST -> {
        HypeImport.Result r = hype.importStatements(files, id, fresh, true);
        Outlook o = merges(r.account());
        int bad = r.files().size() - r.filesOk();
        yield bad > 0 ? new Outlook(o.fresh(), o.there(), o.look() + bad, "NOT_RECONCILED") : o;
      }
      case REVOLUT_CRYPTO, BINANCE -> {
        Crypto.ImportResult r = crypto.importFile(kind == ImportKind.BINANCE ? "BINANCE" : "REVOLUT", first, true);
        yield new Outlook(r.fresh(), r.existing(), 0, null);
      }
      case DEGIRO_TRANSACTIONS -> {
        BrokerTransactionService.Check r = broker.check(text(first));
        yield new Outlook(r.fresh(), r.matched(), 0, null);
      }
      case DEGIRO_CASH, UNICREDIT, INTESA_XLSX -> {
        BankTransactionService.UploadPreview r = banks.previewFromMultipartFile(first, switch (kind) {
          case DEGIRO_CASH -> BankTransactionService.BankName.Degiro;
          case UNICREDIT -> BankTransactionService.BankName.Unicredit;
          default -> BankTransactionService.BankName.Sanpaolo;
        });
        yield new Outlook(r.fresh(), r.existing(), 0, null);
      }
      case PAYSLIP, TAX_CERTIFICATE -> {
        Salary.ImportResult r = salary.importFiles(files, true);
        int there = (int) r.files().stream().filter(f -> f.status() == Salary.Status.THERE).count();
        int look = (int) r.files().stream()
            .filter(f -> f.status() != Salary.Status.THERE && f.status() != Salary.Status.NEW).count();
        yield new Outlook(r.payslipsAdded() + r.certificatesAdded(), there, look, look > 0 ? "NOT_RECONCILED" : null);
      }
      // the fund is the one named like the statement, or the only one, as on /import without fundId; the counts are
      // those the import log keeps: operations added and already there
      case PENSION_FUND_STATEMENT -> {
        PensionStatements.ImportResult r = pension.importFiles(files, null, true);
        int look = (int) r.files().stream().filter(f -> f.status() != PensionStatements.Status.THERE
            && f.status() != PensionStatements.Status.NEW).count();
        yield new Outlook(r.movementsAdded(), r.movementsThere(), look, look > 0 ? "NOT_RECONCILED" : null);
      }
      // the security of a prices CSV is always chosen by the user; a portfolio is only a check against money
      case PRICES -> Outlook.look("CHOOSE_SECURITY");
      case DEGIRO_PORTFOLIO -> Outlook.look("CHECK_ONLY");
    };
  }

  private static Outlook merges(RevolutMergeImport.Result... results) {
    List<RevolutMergeImport.Result> list = Stream.of(results).filter(Objects::nonNull).toList();
    return new Outlook(list.stream().mapToInt(RevolutMergeImport.Result::fresh).sum(), list.stream().mapToInt(RevolutMergeImport.Result::matched).sum(),
        list.stream().mapToInt(RevolutMergeImport.Result::ambiguous).sum(), null);
  }

  private static String text(MultipartFile file) {
    try {
      return new String(file.getBytes(), StandardCharsets.UTF_8);
    } catch (java.io.IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
