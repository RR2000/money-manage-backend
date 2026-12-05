package com.rondinella.moneymanageapi.auth.api;

import com.rondinella.moneymanageapi.auth.AppUserDetails;
import com.rondinella.moneymanageapi.auth.User;
import com.rondinella.moneymanageapi.auth.UserRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * API access with a token of the site's identity provider (docs/api-access.md in the ferraglia repository): a bearer
 * token that is not one of this app's own login tokens (they are JWTs, JwtAuthenticationFilter runs first) is checked
 * with {@link TokenIntrospection}. Accepted: active, for this app's project, with the role {@value #READ} or
 * {@value #WRITE}, standing for an account linked to the provider (idp_subject, "Link to raoulrondinella.dev"); the
 * request then runs as that account, exactly like after a login. Otherwise:
 * <ul>
 *   <li>a token that is not active (expired, revoked, user deactivated), unknown, for another project or issuer, or the
 *   provider not answering: the request stays without a login, so the usual 401;</li>
 *   <li>API_NO_ROLE (403): no role of the project;</li>
 *   <li>API_NO_ACCOUNT (403): no account here is linked to that person;</li>
 *   <li>API_SESSION_ONLY (403): what only a logged-in person may do ({@link #SESSION_ONLY}), whatever the role;</li>
 *   <li>API_READ_ONLY (403): anything but GET and HEAD with only {@value #READ}, except the searches that take their
 *   query in a POST body and change nothing ({@link #READ_ONLY_POSTS}).</li>
 * </ul>
 * Never logs a token or its hash.
 */
public class ApiTokenFilter extends OncePerRequestFilter {

  public static final String READ = "api.read";
  public static final String WRITE = "api.write";
  public static final String NO_ROLE = "API_NO_ROLE";
  public static final String NO_ACCOUNT = "API_NO_ACCOUNT";
  public static final String SESSION_ONLY = "API_SESSION_ONLY";
  public static final String READ_ONLY = "API_READ_ONLY";

  private record Rule(HttpMethod method, String pattern) {
  }

  /**
   * Session only (method null: any method): the account's email and settings, linking the single sign-on, starting
   * or removing a bank connection (consent), the import by e-mail (who may send files in, and the files themselves).
   * GET /api/account (what the account is) stays readable. There is no password change or account deletion endpoint;
   * when one comes, it goes in here. The Worker's POST /api/inbound-mail carries no token: its HMAC is checked instead.
   */
  private static final List<Rule> SESSION_ONLY_RULES = List.of(
      new Rule(null, "/api/account/**"),
      new Rule(HttpMethod.POST, "/api/banking/links"),
      new Rule(HttpMethod.DELETE, "/api/banking/links/**"),
      new Rule(null, "/api/inbound-mail/**"));

  /**
   * POSTs that only read: searches with their query in the body (the movements' text, filters and paging), allowed with
   * {@value #READ}. Only endpoints that change nothing go here.
   */
  private static final List<String> READ_ONLY_POSTS = List.of(
      "/api/money-accounts/movements",
      "/api/money-accounts/*/movements",
      // an estimate of what is in the body, nothing saved
      "/api/realestate/estimate",
      // what the files sent are, nothing saved
      "/api/imports/detect");

  private static final AntPathMatcher PATHS = new AntPathMatcher();
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final ApiAccessSettings settings;
  private final TokenIntrospection introspection;
  private final UserRepository users;

  public ApiTokenFilter(ApiAccessSettings settings, TokenIntrospection introspection, UserRepository users) {
    this.settings = settings;
    this.introspection = introspection;
    this.users = users;
  }

  /** The code that refuses this request to an API token, or empty if the token may do it. */
  static Optional<String> refusal(String method, String path, boolean write) {
    boolean sessionOnly = SESSION_ONLY_RULES.stream().anyMatch(rule ->
        (rule.method() == null || rule.method().matches(method)) && PATHS.match(rule.pattern(), path))
        && !(path.equals("/api/account") && isRead(method));
    if (sessionOnly) {
      return Optional.of(SESSION_ONLY);
    }
    boolean readOnlyPost = HttpMethod.POST.matches(method)
        && READ_ONLY_POSTS.stream().anyMatch(p -> PATHS.match(p, path));
    if (!write && !isRead(method) && !readOnlyPost) {
      return Optional.of(READ_ONLY);
    }
    return Optional.empty();
  }

  private static boolean isRead(String method) {
    return HttpMethod.GET.matches(method) || HttpMethod.HEAD.matches(method);
  }

  /** this app's own login tokens are JWTs (three parts); the provider's tokens here are opaque */
  private static boolean isJwt(String token) {
    return token.chars().filter(c -> c == '.').count() == 2;
  }

  @Override
  protected void doFilterInternal(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
                                  @NonNull FilterChain chain) throws ServletException, IOException {
    String header = request.getHeader("Authorization");
    if (!settings.enabled() || SecurityContextHolder.getContext().getAuthentication() != null
        || header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
      chain.doFilter(request, response);
      return;
    }
    String token = header.substring(7).trim();
    if (token.isEmpty() || isJwt(token)) {
      chain.doFilter(request, response);
      return;
    }
    Optional<TokenIntrospection.Identity> identity;
    try {
      identity = introspection.identify(token);
    } catch (TokenIntrospection.Unavailable e) {
      identity = Optional.empty();
    }
    if (identity.isEmpty()) {
      chain.doFilter(request, response); // no login: 401 from the entry point, as for any bad token
      return;
    }
    boolean write = identity.get().roles().contains(WRITE);
    if (!write && !identity.get().roles().contains(READ)) {
      refuse(response, NO_ROLE, "The token has no API role");
      return;
    }
    Optional<User> user = users.findByIdpSubject(identity.get().subject()).filter(u -> !u.isDemo());
    if (user.isEmpty()) {
      refuse(response, NO_ACCOUNT, "No account is linked to the token's user");
      return;
    }
    String path = request.getRequestURI().substring(request.getContextPath().length());
    Optional<String> refused = refusal(request.getMethod(), path, write);
    if (refused.isPresent()) {
      refuse(response, refused.get(), refused.get().equals(SESSION_ONLY)
          ? "Only with a login, not with an API token" : "The token can only read (GET, HEAD)");
      return;
    }
    AppUserDetails principal = new AppUserDetails(user.get());
    UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
        principal, null, principal.getAuthorities());
    authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
    SecurityContextHolder.getContext().setAuthentication(authentication);
    chain.doFilter(request, response);
  }

  /** Same body as the other errors of the API: status, error, message (English) and code. */
  private static void refuse(HttpServletResponse response, String code, String message) throws IOException {
    HttpStatus status = HttpStatus.FORBIDDEN;
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("status", status.value());
    body.put("error", status.getReasonPhrase());
    body.put("message", message);
    body.put("code", code);
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.setCharacterEncoding("UTF-8");
    JSON.writeValue(response.getOutputStream(), body);
  }
}
