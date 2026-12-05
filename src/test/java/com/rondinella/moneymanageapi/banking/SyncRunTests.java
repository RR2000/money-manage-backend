package com.rondinella.moneymanageapi.banking;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The one line of a sync run: a fixed text, the trigger, then only key=number pairs that add up. */
public class SyncRunTests {

  /** What a sync run line may look like: nothing but counts after the trigger. */
  public static final Pattern COUNTS_ONLY =
      Pattern.compile("Open banking sync run: trigger=(scheduled|manual|consent|account)( [a-zA-Z]+=\\d+)+");

  static Map<String, Integer> counts(String line) {
    Map<String, Integer> result = new LinkedHashMap<>();
    Matcher m = Pattern.compile(" ([a-zA-Z]+)=(\\d+)").matcher(line);
    while (m.find()) {
      result.put(m.group(1), Integer.parseInt(m.group(2)));
    }
    return result;
  }

  @Test
  void theLineHasCountsOnlyAndTheAccountsAddUp() {
    SyncRun run = new SyncRun(SyncRun.Trigger.SCHEDULED);
    run.user();
    run.link();
    run.link();
    run.withoutUid(1);
    run.imported(3, 2, 1);
    run.imported(0, 0, 0);
    run.skipped();
    run.failed();
    String line = run.line(Duration.ofMillis(1234));

    assertTrue(COUNTS_ONLY.matcher(line).matches(), line);
    assertEquals("Open banking sync run: trigger=scheduled users=1 links=2 accounts=5 imported=2 withoutUid=1"
        + " skipped=1 failed=1 newMovements=3 matched=2 ambiguous=1 durationMs=1234", line);
    Map<String, Integer> c = counts(line);
    assertEquals(c.get("accounts"), c.get("imported") + c.get("withoutUid") + c.get("skipped") + c.get("failed"));
  }

  @Test
  void otherTriggersHaveNoUsersAndAnEmptyRunIsAllZeros() {
    String line = new SyncRun(SyncRun.Trigger.MANUAL).line(Duration.ZERO);
    assertTrue(COUNTS_ONLY.matcher(line).matches(), line);
    assertEquals("Open banking sync run: trigger=manual links=0 accounts=0 imported=0 withoutUid=0 skipped=0"
        + " failed=0 newMovements=0 matched=0 ambiguous=0 durationMs=0", line);
    assertTrue(COUNTS_ONLY.matcher(new SyncRun(SyncRun.Trigger.CONSENT).line(Duration.ofSeconds(2))).matches());
    assertTrue(COUNTS_ONLY.matcher(new SyncRun(SyncRun.Trigger.ACCOUNT).line(Duration.ofSeconds(-1))).matches(),
        "a clock going back never gives a negative duration");
  }
}
