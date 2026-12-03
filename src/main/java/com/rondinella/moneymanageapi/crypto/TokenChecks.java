package com.rondinella.moneymanageapi.crypto;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.function.Function;

/**
 * What public sources say of a BSC token, read by the server with plain GETs (never a transaction, never a link from
 * the token's metadata), a few seconds apart:
 * <ul>
 *   <li>GoPlus token security: the honeypot and airdrop-scam flags.</li>
 *   <li>GeckoTerminal: the DEX price, liquidity and volume of the last day, and the CoinGecko id of the token.</li>
 * </ul>
 * A source that does not answer leaves its part unknown (null / false).
 */
@Slf4j
@Component
public class TokenChecks {

  public static final String GOPLUS_URL = "https://api.gopluslabs.io/api/v1/token_security/56?contract_addresses=";
  public static final String GECKOTERMINAL_URL = "https://api.geckoterminal.com/api/v2/networks/bsc/tokens/";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  record Reply(int status, String body) {
  }

  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
  private final String goplus;
  private final String geckoTerminal;
  /** a GET (tests give their recorded answers) */
  Function<String, Reply> get = this::fetch;
  long pauseMs = 3000;

  public TokenChecks(@Value("${app.crypto.wallets.tokens.goplus-url:" + GOPLUS_URL + "}") String goplus,
                     @Value("${app.crypto.wallets.tokens.geckoterminal-url:" + GECKOTERMINAL_URL + "}") String geckoTerminal) {
    this.goplus = goplus;
    this.geckoTerminal = geckoTerminal;
  }

  /** the checks of one token contract (lowercase 0x + 40 hex) */
  public TokenRules.Checks check(String contract) {
    if (!BscBalances.ADDRESS.matcher(contract).matches()) {
      throw new IllegalArgumentException("contract");
    }
    boolean honeypot = false;
    boolean scam = false;
    Reply g = get.apply(goplus + contract);
    if (g.status() == 200) {
      JsonNode r = node(g.body()).path("result").path(contract);
      honeypot = "1".equals(r.path("is_honeypot").asString(""));
      scam = "1".equals(r.path("is_airdrop_scam").asString(""));
    } else {
      log.info("Token checks: GoPlus HTTP {} for {}", g.status(), contract);
    }
    pause();
    String priceId = null;
    BigDecimal liquidity = null;
    BigDecimal volume = null;
    BigDecimal price = null;
    Reply t = get.apply(geckoTerminal + contract);
    if (t.status() == 200) {
      JsonNode a = node(t.body()).path("data").path("attributes");
      String id = a.path("coingecko_coin_id").asString("");
      priceId = id.matches("^[a-z0-9-]{1,80}$") ? id : null;
      liquidity = decimal(a.path("total_reserve_in_usd"));
      volume = decimal(a.path("volume_usd").path("h24"));
      price = decimal(a.path("price_usd"));
    } else if (t.status() != 404) {
      log.info("Token checks: GeckoTerminal HTTP {} for {}", t.status(), contract);
    }
    pause();
    return new TokenRules.Checks(honeypot, scam, priceId, liquidity, volume, price);
  }

  private static JsonNode node(String body) {
    try {
      JsonNode n = JSON.readTree(body);
      return n == null ? JSON.createObjectNode() : n;
    } catch (RuntimeException e) {
      return JSON.createObjectNode();
    }
  }

  private static BigDecimal decimal(JsonNode n) {
    if (n == null || n.isMissingNode() || n.isNull()) {
      return null;
    }
    try {
      BigDecimal d = new BigDecimal(n.isString() ? n.asString() : n.toString());
      // what NUMERIC(24, 2) and (38, 18) hold
      return d.abs().compareTo(new BigDecimal("1e20")) >= 0 ? null : d;
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private Reply fetch(String url) {
    try {
      HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
          .header("Accept", "application/json").header("User-Agent", "money-manage").GET().build(),
          HttpResponse.BodyHandlers.ofString());
      return new Reply(r.statusCode(), r.body());
    } catch (IOException e) {
      return new Reply(-1, null);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new Reply(-1, null);
    }
  }

  private void pause() {
    if (pauseMs <= 0) {
      return;
    }
    try {
      Thread.sleep(pauseMs);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
