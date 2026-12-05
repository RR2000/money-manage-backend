package com.rondinella.moneymanageapi.inboundmail;

import com.rondinella.moneymanageapi.imports.ImportKind;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The words of the replies, in Italian or English (the language of the settings): plain text, the same labels of the
 * kinds as the import page. Only names of files, kinds, accounts and counts: never what is inside a file.
 */
final class MailTexts {

  /** one line of the reply: the files of one check (a group of statements is one line) */
  record Line(List<String> files, ImportKind kind, String account, boolean newAccount, Integer fresh, Integer there,
              Integer look, String outcome, String note) {
  }

  /** one line of the "done" mail */
  record DoneLine(String file, String status, Integer added) {
  }

  record Text(String subject, String body) {
  }

  private static final ZoneId ZONE = ZoneId.of("Europe/Rome");
  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

  private static final Map<ImportKind, String> EN = new EnumMap<>(ImportKind.class);
  private static final Map<ImportKind, String> IT = new EnumMap<>(ImportKind.class);

  static {
    en(ImportKind.REVOLUT, "Revolut: account statement (CSV)", "Revolut: estratto conto (CSV)");
    en(ImportKind.REVOLUT_SAVINGS, "Revolut: savings statement (CSV)", "Revolut: estratto del risparmio (CSV)");
    en(ImportKind.REVOLUT_CRYPTO, "Crypto: Revolut statement (CSV)", "Crypto: estratto di Revolut (CSV)");
    en(ImportKind.BINANCE, "Crypto: Binance statement (CSV)", "Crypto: estratto di Binance (CSV)");
    en(ImportKind.DEGIRO_TRANSACTIONS, "Degiro: transactions (CSV)", "Degiro: transazioni (CSV)");
    en(ImportKind.DEGIRO_PORTFOLIO, "Degiro: portfolio (check only)", "Degiro: portafoglio (solo controllo)");
    en(ImportKind.DEGIRO_CASH, "Degiro: cash account (CSV)", "Degiro: conto liquidita' (CSV)");
    en(ImportKind.UNICREDIT, "Unicredit: movements (CSV)", "Unicredit: movimenti (CSV)");
    en(ImportKind.INTESA_XLSX, "Intesa: list of movements (Excel)", "Intesa: lista movimenti (Excel)");
    en(ImportKind.INTESA_PDF, "Intesa: statements (PDF)", "Intesa: estratti conto (PDF)");
    en(ImportKind.HYPE_YEARLY, "Hype: yearly statement (PDF)", "Hype: estratto conto annuale (PDF)");
    en(ImportKind.HYPE_LIST, "Hype: list of movements (PDF)", "Hype: lista movimenti (PDF)");
    en(ImportKind.PAYSLIP, "Payslip (PDF)", "Busta paga (PDF)");
    en(ImportKind.TAX_CERTIFICATE, "CU, yearly certificate (PDF)", "CU (PDF)");
    en(ImportKind.PENSION_FUND_STATEMENT, "Pension fund: yearly statement (PDF)",
        "Fondo pensione: estratto conto annuale (PDF)");
    en(ImportKind.PRICES, "Prices of a security (CSV)", "Prezzi di un titolo (CSV)");
  }

  private static void en(ImportKind kind, String en, String it) {
    EN.put(kind, en);
    IT.put(kind, it);
  }

  private MailTexts() {
  }

  private static boolean it(String language) {
    return !"en".equals(language);
  }

  /** the reply to a mail whose files wait on /import */
  static Text received(String language, String subject, Instant expires, List<Line> lines, List<String> skipped,
                       String web) {
    boolean it = it(language);
    int files = lines.stream().mapToInt(l -> l.files().size()).sum();
    List<String> out = new ArrayList<>();
    out.add(it ? "Ciao," : "Hi,");
    out.add("");
    out.add(it
        ? "money ha ricevuto " + (files == 1 ? "1 file" : files + " file") + about(subject, true)
        + ". Non e' stato scritto ancora niente: controlla e conferma su " + web + "/import (sezione \"Arrivati per "
        + "e-mail\") entro il " + DAY.format(expires.atZone(ZONE)) + ", poi i file vengono cancellati."
        : "money received " + (files == 1 ? "1 file" : files + " files") + about(subject, false)
        + ". Nothing is written yet: check and confirm on " + web + "/import (section \"Arrived by e-mail\") by "
        + DAY.format(expires.atZone(ZONE)) + ", then the files are deleted.");
    out.add("");
    for (Line l : lines) {
      out.add("- " + String.join(", ", l.files()) + ": " + line(l, it));
    }
    skippedLines(out, skipped, it);
    footer(out, web, it);
    return new Text(it ? "Money Manage - file ricevuti (" + files + ")" : "Money Manage - files received (" + files + ")",
        String.join("\n", out));
  }

  /** the reply to a mail with no file money can import: nothing is kept */
  static Text nothing(String language, String subject, List<String> unknown, List<String> skipped, String web) {
    boolean it = it(language);
    List<String> out = new ArrayList<>();
    out.add(it ? "Ciao," : "Hi,");
    out.add("");
    out.add(it
        ? "money ha ricevuto la tua mail" + about(subject, true) + ", ma nessun allegato e' un file che sa importare "
        + "(estratti e liste movimenti delle banche, transazioni del broker, buste paga e CU: PDF, CSV o XLSX). "
        + "Non e' stato salvato niente."
        : "money received your mail" + about(subject, false) + ", but no attachment is a file it can import "
        + "(statements and lists of movements of the banks, broker transactions, payslips and CU: PDF, CSV or XLSX). "
        + "Nothing was kept.");
    if (!unknown.isEmpty()) {
      out.add("");
      out.add((it ? "Non riconosciuti: " : "Not recognised: ") + String.join(", ", unknown));
    }
    skippedLines(out, skipped, it);
    footer(out, web, it);
    return new Text(it ? "Money Manage - nessun file da importare" : "Money Manage - no file to import",
        String.join("\n", out));
  }

  /** after the files of a mail are all confirmed or discarded */
  static Text done(String language, Instant received, List<DoneLine> lines, String web) {
    boolean it = it(language);
    List<String> out = new ArrayList<>();
    out.add(it ? "Ciao," : "Hi,");
    out.add("");
    out.add(it ? "fatto: i file della mail del " + DAY.format(received.atZone(ZONE)) + " sono a posto."
        : "done: the files of the mail of " + DAY.format(received.atZone(ZONE)) + " are taken care of.");
    out.add("");
    for (DoneLine l : lines) {
      String what = switch (l.status()) {
        case "IMPORTED" -> l.added() == null ? (it ? "importato" : "imported")
            : (it ? "importato, " + l.added() + (l.added() == 1 ? " aggiunto" : " aggiunti")
            : "imported, " + l.added() + " added");
        case "DISCARDED" -> it ? "scartato" : "discarded";
        default -> it ? "scaduto" : "expired";
      };
      out.add("- " + l.file() + ": " + what);
    }
    out.add("");
    out.add(it ? "I file sono stati cancellati da money; restano nome, dimensione e impronta (SHA-256)."
        : "The files were deleted from money; their name, size and fingerprint (SHA-256) stay.");
    out.add(it ? "Questa mail si spegne nelle impostazioni: " + web + "/settings"
        : "This mail can be switched off in the settings: " + web + "/settings");
    footer(out, web, it);
    return new Text(it ? "Money Manage - importazione fatta" : "Money Manage - import done", String.join("\n", out));
  }

  private static String line(Line l, boolean it) {
    if (l.kind() == null) {
      return it ? "non riconosciuto, da guardare" : "not recognised, to look at";
    }
    StringBuilder s = new StringBuilder((it ? IT : EN).get(l.kind()));
    if (l.account() != null) {
      s.append(" -> ").append(l.newAccount() ? (it ? "conto nuovo \"" : "new account \"") : (it ? "conto \"" : "account \""))
          .append(l.account()).append('"');
    }
    List<String> counts = new ArrayList<>();
    if (l.fresh() != null && l.fresh() > 0) {
      counts.add(it ? l.fresh() + (l.fresh() == 1 ? " nuovo" : " nuovi") : l.fresh() + " new");
    }
    if (l.there() != null && l.there() > 0) {
      counts.add(it ? l.there() + " gia' presenti" : l.there() + " already there");
    }
    // a count of rows to look at; a file to look at as a whole says why below instead
    if (l.look() != null && l.look() > 0 && (l.note() == null || "NOT_RECONCILED".equals(l.note()))) {
      counts.add(it ? l.look() + " da guardare" : l.look() + " to look at");
    }
    if (counts.isEmpty() && "THERE".equals(l.outcome())) {
      counts.add(it ? "niente di nuovo" : "nothing new");
    }
    if (!counts.isEmpty()) {
      s.append(": ").append(String.join(", ", counts));
    }
    if ("LOOK".equals(l.outcome())) {
      s.append(" - ").append(it ? "da guardare" : "to look at").append(reason(l.note(), it));
    }
    return s.toString();
  }

  private static String reason(String note, boolean it) {
    if (note == null) {
      return "";
    }
    String why = switch (note) {
      case "NOT_SURE" -> it ? "tipo o conto da confermare" : "kind or account to confirm";
      case "SEVERAL_KINDS" -> it ? "potrebbe essere di piu' tipi" : "it could be more than one kind";
      case "SEVERAL_ACCOUNTS" -> it ? "piu' conti possibili" : "more than one account could take it";
      case "NOT_RECONCILED" -> it ? "qualcosa non torna con i totali" : "something does not add up";
      case "CHOOSE_SECURITY" -> it ? "scegli il titolo" : "choose the security";
      case "CHECK_ONLY" -> it ? "solo un controllo, sulla pagina" : "only a check, on the page";
      default -> it ? "il controllo non e' riuscito" : "the check did not work";
    };
    return " (" + why + ")";
  }

  private static void skippedLines(List<String> out, List<String> skipped, boolean it) {
    if (skipped.isEmpty()) {
      return;
    }
    out.add("");
    out.add(it ? "Non presi (solo PDF, CSV e XLSX, al massimo 10 file, 10 MB l'uno e 20 MB in tutto):"
        : "Not taken (only PDF, CSV and XLSX, at most 10 files, 10 MB each and 20 MB in all):");
    for (String s : skipped) {
      out.add("- " + s);
    }
  }

  private static String about(String subject, boolean it) {
    if (subject == null || subject.isBlank()) {
      return "";
    }
    return (it ? " (oggetto \"" : " (subject \"") + subject + "\")";
  }

  private static void footer(List<String> out, String web, boolean it) {
    out.add("");
    out.add("--");
    out.add("Money Manage, " + web);
    out.add(it ? "Messaggio automatico, le risposte non vengono lette." : "Automatic message, replies are not read.");
  }
}
