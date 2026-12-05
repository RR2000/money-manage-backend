package com.rondinella.moneymanageapi.inboundmail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Import by e-mail from the environment (app.inbound-mail.*, see application.properties). */
@Configuration(proxyBeanMethods = false)
public class InboundMailConfig {

  private static final Logger log = LoggerFactory.getLogger(InboundMailConfig.class);

  @Bean
  InboundMailSettings inboundMailSettings(@Value("${app.inbound-mail.secret:}") String secret,
                                          @Value("${app.inbound-mail.user:}") String user,
                                          @Value("${app.inbound-mail.address:}") String address,
                                          @Value("${app.inbound-mail.senders:}") String senders) {
    Long userId = null;
    if (user != null && !user.isBlank()) {
      try {
        userId = Long.parseLong(user.strip());
      } catch (NumberFormatException e) {
        log.warn("Import by e-mail: app.inbound-mail.user is not a user id, feature off");
      }
    }
    List<String> list = senders == null ? List.of() : Arrays.stream(senders.split("[,;\\s]+"))
        .map(InboundMailSettings::lower).filter(s -> s.contains("@")).distinct().toList();
    InboundMailSettings settings = new InboundMailSettings(secret == null ? "" : secret.strip(), userId,
        address == null ? "" : InboundMailSettings.lower(address), list);
    if (secret != null && !secret.isBlank() && secret.strip().length() < InboundMailSettings.MIN_SECRET) {
      log.warn("Import by e-mail: the secret is shorter than {} characters, feature off", InboundMailSettings.MIN_SECRET);
    }
    log.info("Import by e-mail: {}", settings.enabled() ? "on" : "off");
    return settings;
  }

  /**
   * The check of a mail (detect and dry run of every file, then the reply) runs after the Worker has its answer: one
   * thread, at most 20 waiting; beyond that a mail is not checked, its files still on /import to look at by hand.
   */
  @Bean(destroyMethod = "shutdown")
  ExecutorService inboundMailExecutor() {
    return new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(20),
        r -> {
          Thread t = new Thread(r, "inbound-mail");
          t.setDaemon(true);
          return t;
        },
        // InboundMail catches it: the mail is marked checked, its files to look at by hand
        new ThreadPoolExecutor.AbortPolicy());
  }
}
