package com.rondinella.moneymanageapi;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Planned expenses through the API: saved per user, checked, indexed, and counted in FIRE. Made-up data only. */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
class PlannedExpensesTests {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired
  MockMvc mvc;

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> EmbeddedDb.jdbcUrl(0));
    registry.add("spring.datasource.username", () -> "postgres");
    registry.add("spring.datasource.password", () -> "postgres");
  }

  private String register() throws Exception {
    String body = "{\"username\":\"pe" + UUID.randomUUID().toString().substring(0, 8)
        + "\",\"password\":\"password123\",\"sampleData\":false}";
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    return "Bearer " + JSON.readTree(json).get("token").asString();
  }

  private JsonNode read(String auth, String path) throws Exception {
    return JSON.readTree(mvc.perform(get(path).header("Authorization", auth)).andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString());
  }

  private JsonNode send(MockHttpServletRequestBuilder request, String auth, String body, int status) throws Exception {
    String json = mvc.perform(request.header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().is(status)).andReturn().getResponse().getContentAsString();
    return json.isEmpty() ? null : JSON.readTree(json);
  }

  private void refused(MockHttpServletRequestBuilder request, String auth, String body, String code) throws Exception {
    mvc.perform(request.header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isBadRequest()).andExpect(status().reason(code));
  }

  private static BigDecimal money(JsonNode n) {
    return new BigDecimal(n.asString());
  }

  private static void near(BigDecimal expected, BigDecimal actual) {
    assertTrue(expected.subtract(actual).abs().compareTo(new BigDecimal("0.01")) <= 0, expected + " != " + actual);
  }

  @Test
  void savedCheckedIndexedAndInFire() throws Exception {
    String auth = register();
    YearMonth now = YearMonth.now(ZoneId.of("Europe/Rome"));
    assertEquals(0, read(auth, "/api/planned-expenses").get("items").size());

    JsonNode boiler = send(post("/api/planned-expenses"), auth, "{\"name\":\" Boiler \",\"amount\":2400,"
        + "\"referenceMonth\":\"2019-03\",\"everyYears\":15,\"nextDue\":\"" + now.plusYears(7) + "\"}", 201);
    long id = boiler.get("id").asLong();
    assertEquals("Boiler", boiler.get("name").asString());
    assertEquals("2019-03", boiler.get("referenceMonth").asString());
    assertEquals(15, boiler.get("everyYears").asInt());
    assertEquals(now.plusYears(7).toString(), boiler.get("dueMonth").asString());
    BigDecimal today = money(boiler.get("amountToday"));
    BigDecimal atDue = money(boiler.get("amountAtDue"));
    assertTrue(today.compareTo(new BigDecimal("2400")) >= 0 && atDue.compareTo(today) >= 0, boiler.toString());
    near(atDue.divide(BigDecimal.valueOf(15 * 12), 2, RoundingMode.HALF_UP), money(boiler.get("monthlySetAside")));
    near(today.divide(BigDecimal.valueOf(15), 2, RoundingMode.HALF_UP), money(boiler.get("yearly")));

    // a due month already passed moves on by whole cycles
    JsonNode bike = send(post("/api/planned-expenses"), auth, "{\"name\":\"Bike\",\"amount\":600,"
        + "\"referenceMonth\":\"" + now.minusYears(3) + "\",\"everyYears\":2,\"nextDue\":\"" + now.minusYears(3) + "\"}", 201);
    assertEquals(now.plusYears(1).toString(), bike.get("dueMonth").asString());
    assertEquals(now.minusYears(3).toString(), bike.get("nextDue").asString());

    JsonNode list = read(auth, "/api/planned-expenses");
    assertEquals(2, list.get("items").size());
    assertEquals("Bike", list.get("items").get(0).get("name").asString(), "sooner due first");
    assertEquals(now.toString(), list.get("month").asString());
    assertEquals(0, money(bike.get("monthlySetAside")).add(money(boiler.get("monthlySetAside")))
        .compareTo(money(list.get("monthlySetAside"))));
    BigDecimal yearly = money(list.get("yearly"));
    assertEquals(0, money(bike.get("yearly")).add(money(boiler.get("yearly"))).compareTo(yearly));

    // FIRE: a separate part of the expenses, nothing else changes
    JsonNode facts = read(auth, "/api/fire").get("facts");
    assertEquals(0, yearly.compareTo(money(facts.get("plannedYearly"))), facts.toString());
    assertEquals(0, money(facts.get("fixedYearly")).add(money(facts.get("variableYearly"))).add(yearly)
        .compareTo(money(facts.get("computedExpenses"))), facts.toString());

    // the checks
    refused(post("/api/planned-expenses"), auth, "{\"amount\":1,\"referenceMonth\":\"2020-01\",\"everyYears\":1,"
        + "\"nextDue\":\"2030-01\"}", "NAME_REQUIRED");
    refused(post("/api/planned-expenses"), auth, "{\"name\":\"x\",\"amount\":1.234,\"referenceMonth\":\"2020-01\","
        + "\"everyYears\":1,\"nextDue\":\"2030-01\"}", "AMOUNT_RANGE");
    refused(post("/api/planned-expenses"), auth, "{\"name\":\"x\",\"amount\":1,\"referenceMonth\":\"" + now.plusMonths(2)
        + "\",\"everyYears\":1,\"nextDue\":\"2030-01\"}", "DATE_IN_FUTURE");
    refused(post("/api/planned-expenses"), auth, "{\"name\":\"x\",\"amount\":1,\"referenceMonth\":\"2020-01\","
        + "\"everyYears\":0,\"nextDue\":\"2030-01\"}", "PLANNED_EVERY_YEARS");
    refused(post("/api/planned-expenses"), auth, "{\"name\":\"x\",\"amount\":1,\"referenceMonth\":\"2020-01\","
        + "\"everyYears\":3}", "PLANNED_NEXT_DUE");
    send(post("/api/planned-expenses"), auth, "{\"name\":\"x\",\"amount\":1,\"referenceMonth\":\"March\","
        + "\"everyYears\":3,\"nextDue\":\"2030-01\"}", 400);

    // edited, then deleted; another user sees none of it
    JsonNode edited = send(put("/api/planned-expenses/" + id), auth, "{\"name\":\"Boiler\",\"amount\":3000,"
        + "\"referenceMonth\":\"2019-03\",\"everyYears\":12,\"nextDue\":\"" + now.plusYears(7) + "\"}", 200);
    assertEquals(12, edited.get("everyYears").asInt());
    assertEquals(0, new BigDecimal("3000").compareTo(money(edited.get("amount"))));
    String other = register();
    assertEquals(0, read(other, "/api/planned-expenses").get("items").size());
    send(delete("/api/planned-expenses/" + id), other, "", 404);
    send(delete("/api/planned-expenses/" + id), auth, "", 204);
    assertEquals(1, read(auth, "/api/planned-expenses").get("items").size());
    send(put("/api/planned-expenses/" + id), auth, "{\"name\":\"x\",\"amount\":1,\"referenceMonth\":\"2020-01\","
        + "\"everyYears\":1,\"nextDue\":\"2030-01\"}", 404);
  }
}
