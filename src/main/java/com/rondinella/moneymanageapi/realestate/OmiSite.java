package com.rondinella.moneymanageapi.realestate;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The Agenzia delle Entrate public consultation of the OMI quotes ("Banca dati delle quotazioni immobiliari"), read
 * with plain HTTP, no login, the same form a person fills in: the semesters of a province, the zones of a municipality
 * in a semester, the quotes of a zone. A few requests, one after the other with a pause, never in parallel. The data
 * are the Agenzia's (CC BY 4.0, "Agenzia delle Entrate - OMI").
 *
 * <p>The pages are HTML for people, not an API: when they change, the parsing fails with {@link SiteException} and a
 * code (BAD_PAGE), and nothing is saved.
 */
@Component
public class OmiSite {

  public static final String DEFAULT_URL = "https://www1.agenziaentrate.gov.it/servizi/Consultazione";
  static final String USER_AGENT = "money-manage (personal finance app; OMI quotes of its users' own homes)";
  /** what the quotes of homes are listed under */
  static final String USE = "Residenziale";

  /** a zone of a municipality in a semester: the site's id of it, its code (C2) and its band ("Semicentrale/...") */
  public record Zone(String id, String code, String band) {
  }

  /** a row of the quotes: type and condition, sale min and max (EUR/m2), rent min and max (EUR/m2 a month, or null) */
  public record Row(String type, String condition, BigDecimal saleMin, BigDecimal saleMax, BigDecimal rentMin,
                    BigDecimal rentMax) {
  }

  /** the site did not answer, or answered something that is not the page expected; {@code code} says which */
  public static class SiteException extends RuntimeException {
    private final String code;

    public SiteException(String code) {
      super(code);
      this.code = code;
    }

    public String code() {
      return code;
    }
  }

  private static final Pattern SEMESTER_SELECT = Pattern.compile(
      "<select[^>]*name=\"anno_semestre\"[^>]*>(.*?)</select>", Pattern.DOTALL);
  private static final Pattern ZONE_SELECT = Pattern.compile(
      "<select[^>]*name=\"linkzonastrada\"[^>]*>(.*?)</select>", Pattern.DOTALL);
  private static final Pattern OPTION = Pattern.compile("<option value=\"([^\"]*)\"[^>]*>([^<]*)</option>");
  private static final Pattern SEMESTER = Pattern.compile("\\d{4}[12]");
  private static final Pattern TABLE = Pattern.compile("<table[^>]*>(.*?)</table>", Pattern.DOTALL);
  private static final Pattern ROW = Pattern.compile("<tr>(.*?)</tr>", Pattern.DOTALL);
  private static final Pattern CELL = Pattern.compile("<td[^>]*>(.*?)</td>", Pattern.DOTALL);
  private static final Pattern ERROR = Pattern.compile("si sono verificati i seguenti errori", Pattern.CASE_INSENSITIVE);

  private final String url;
  private final long pauseMillis;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
      .followRedirects(HttpClient.Redirect.NORMAL).build();
  private long lastRequest;

  public OmiSite(@Value("${app.omi.url:" + DEFAULT_URL + "}") String url,
                 @Value("${app.omi.pause-ms:1000}") long pauseMillis) {
    this.url = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    this.pauseMillis = pauseMillis;
  }

  /** the semesters the site has for a province, newest first, as "20261" (year and half) */
  public List<String> semesters(String province) {
    return parseSemesters(post("/ricerca.htm", form("level", "1", "lingua", "IT", "pr", province)));
  }

  /** the zones of a municipality (its cadastral code, e.g. H501) in a semester */
  public List<Zone> zones(String province, String municipalityCode, String semester) {
    return parseZones(post("/ricerca.htm", form("level", "2", "lingua", "IT", "pr", province,
        "anno_semestre", semester, "co", municipalityCode)));
  }

  /** the quotes of homes in a zone in a semester */
  public List<Row> quotes(String province, String municipalityCode, String semester, Zone zone) {
    return parseQuotes(post("/risultato.php", form("pr", province, "co", municipalityCode, "anno_semestre", semester,
        "linkzona", zone.id(), "idstrada", "", "fasciazona", zone.band(), "codzona", zone.code(), "lingua", "IT",
        "level", "4", "utilizzo", USE, "bt1", "Mostra valori")));
  }

  static List<String> parseSemesters(String page) {
    Matcher select = SEMESTER_SELECT.matcher(page);
    if (!select.find()) {
      throw new SiteException("BAD_PAGE");
    }
    List<String> out = new ArrayList<>();
    Matcher o = OPTION.matcher(select.group(1));
    while (o.find()) {
      if (SEMESTER.matcher(o.group(1)).matches()) {
        out.add(o.group(1));
      }
    }
    if (out.isEmpty()) {
      throw new SiteException("BAD_PAGE");
    }
    return out;
  }

  static List<Zone> parseZones(String page) {
    Matcher select = ZONE_SELECT.matcher(page);
    if (!select.find()) {
      throw new SiteException(ERROR.matcher(page).find() ? "NO_DATA" : "BAD_PAGE");
    }
    List<Zone> out = new ArrayList<>();
    Matcher o = OPTION.matcher(select.group(1));
    while (o.find()) {
      String label = text(o.group(2));
      int slash = label.indexOf('/');
      if (slash > 0) {
        out.add(new Zone(o.group(1), label.substring(0, slash).strip(), label.substring(slash + 1).strip()));
      }
    }
    return out;
  }

  static List<Row> parseQuotes(String page) {
    Matcher table = TABLE.matcher(page);
    if (!table.find()) {
      throw new SiteException(ERROR.matcher(page).find() ? "NO_DATA" : "BAD_PAGE");
    }
    List<Row> out = new ArrayList<>();
    Matcher row = ROW.matcher(table.group(1));
    while (row.find()) {
      List<String> cells = new ArrayList<>();
      Matcher cell = CELL.matcher(row.group(1));
      while (cell.find()) {
        cells.add(text(cell.group(1)));
      }
      if (cells.size() < 4 || cells.get(0).isEmpty()) {
        continue; // the header rows have th, not td
      }
      BigDecimal saleMin = number(cells.get(2));
      BigDecimal saleMax = number(cells.get(3));
      if (saleMin == null || saleMax == null) {
        continue;
      }
      out.add(new Row(cells.get(0), cells.get(1).toUpperCase(Locale.ROOT), saleMin, saleMax,
          cells.size() > 5 ? number(cells.get(5)) : null, cells.size() > 6 ? number(cells.get(6)) : null));
    }
    if (out.isEmpty()) {
      throw new SiteException("BAD_PAGE");
    }
    return out;
  }

  /** "1.100" or "1100" or "4,9": Italian numbers */
  static BigDecimal number(String text) {
    String t = text.strip().replace(".", "").replace(',', '.');
    if (t.isEmpty()) {
      return null;
    }
    try {
      return new BigDecimal(t);
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private static String text(String html) {
    return html.replaceAll("<[^>]+>", " ").replace("&nbsp;", " ").replace("&amp;", "&").replace("&#39;", "'")
        .replace("&quot;", "\"").replaceAll("\\s+", " ").strip();
  }

  private static Map<String, String> form(String... pairs) {
    Map<String, String> m = new LinkedHashMap<>();
    for (int i = 0; i + 1 < pairs.length; i += 2) {
      m.put(pairs[i], pairs[i + 1]);
    }
    return m;
  }

  private synchronized String post(String path, Map<String, String> fields) {
    long wait = lastRequest + pauseMillis - System.currentTimeMillis();
    try {
      if (wait > 0) {
        Thread.sleep(wait);
      }
      StringBuilder body = new StringBuilder();
      fields.forEach((k, v) -> body.append(body.isEmpty() ? "" : "&").append(URLEncoder.encode(k, StandardCharsets.UTF_8))
          .append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8)));
      HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(url + path))
              .timeout(Duration.ofSeconds(30))
              .header("User-Agent", USER_AGENT)
              .header("Content-Type", "application/x-www-form-urlencoded")
              .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
          HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
      if (response.statusCode() != 200) {
        throw new SiteException("HTTP_" + response.statusCode());
      }
      return response.body();
    } catch (IOException e) {
      throw new SiteException("UNREACHABLE");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new SiteException("UNREACHABLE");
    } finally {
      lastRequest = System.currentTimeMillis();
    }
  }
}
