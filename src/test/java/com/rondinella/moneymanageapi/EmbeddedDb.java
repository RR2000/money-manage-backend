package com.rondinella.moneymanageapi;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

import java.io.IOException;
import java.io.UncheckedIOException;

/** One real PostgreSQL per JVM (binaries from Maven, no Docker), for the tests and for local runs. */
final class EmbeddedDb {

  private static EmbeddedPostgres postgres;

  private EmbeddedDb() {
  }

  static synchronized String jdbcUrl(int port) {
    if (postgres == null) {
      try {
        EmbeddedPostgres.Builder builder = EmbeddedPostgres.builder();
        // every Spring test context kept in the cache holds its own connection pool (10): with many test classes the
        // default 100 connections run out ("too many clients already") and a context fails to start
        builder.setServerConfig("max_connections", "400");
        if (port > 0) builder.setPort(port);
        postgres = builder.start();
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
    return postgres.getJdbcUrl("postgres", "postgres");
  }
}
