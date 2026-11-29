package com.rondinella.moneymanageapi.common;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/**
 * An error the web app turns into words of its own language: a stable {@code code} (UPPER_SNAKE_CASE), the values
 * its text needs ({@code params}, e.g. the line of a file) and an English {@code message}, shown only by a client
 * that does not know the code. The body is {@code status}, {@code error}, {@code message}, {@code code} and the params
 * (see {@link ApiExceptionHandler}).
 */
public class ApiError extends ResponseStatusException {

  private final String code;
  private final Map<String, Object> params;

  public ApiError(HttpStatus status, String code, String message) {
    this(status, code, message, Map.of());
  }

  public ApiError(HttpStatus status, String code, String message, Map<String, Object> params) {
    this(status, code, message, params, null);
  }

  public ApiError(HttpStatus status, String code, String message, Throwable cause) {
    this(status, code, message, Map.of(), cause);
  }

  public ApiError(HttpStatus status, String code, String message, Map<String, Object> params, Throwable cause) {
    super(status, message, cause);
    this.code = code;
    this.params = Map.copyOf(params);
  }

  public String getCode() {
    return code;
  }

  public Map<String, Object> getParams() {
    return params;
  }
}
