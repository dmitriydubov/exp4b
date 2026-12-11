package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.adapter.web.BillingHttpClient.Reply;
import com.example.billing.domain.Money;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

@Tag("no-mutate")
@Tag("risk-race")
@Tag("risk-replay")
@Tag("risk-infra-errors")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CreditConcurrencyIntegrationTest {

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private PlatformTransactionManager txManager;

    private BillingHttpClient http;

    @BeforeEach
    void setUp() {
        http = new BillingHttpClient(port);
    }

    private static List<Reply> runConcurrently(int threads, List<Callable<Reply>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(Math.min(threads, tasks.size()));
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Reply>> futures = new ArrayList<>();
        for (Callable<Reply> task : tasks) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await(10, TimeUnit.SECONDS);
                return task.call();
            }));
        }
        assertTrue(ready.await(10, TimeUnit.SECONDS));
        go.countDown();
        List<Reply> replies = new ArrayList<>();
        for (Future<Reply> f : futures) {
            replies.add(f.get(30, TimeUnit.SECONDS));
        }
        pool.shutdownNow();
        return replies;
    }

    private void assertLedgerInvariants(String accId) throws Exception {
        Money balance = Money.parse(http.get("/api/accounts/" + accId).json().get("creditBalance").asString());
        assertTrue(!balance.isNegative(), "balance must not be negative: " + balance);
        JsonNode ledger = http.get("/api/accounts/" + accId + "/credits").json();
        Money sum = Money.ZERO;
        Map<String, Money> appliedByInvoice = new HashMap<>();
        for (JsonNode entry : ledger) {
            String type = entry.get("type").asString();
            Money amt = Money.parse(entry.get("amount").asString());
            if ("INVOICE_APPLIED".equals(type)) {
                sum = sum.subtract(amt);
                String invId = entry.get("referenceId").asString();
                appliedByInvoice.merge(invId, amt, Money::add);
            } else {
                sum = sum.add(amt);
            }
        }
        assertEquals(sum, balance);
        if (!ledger.isEmpty()) {
            assertEquals(balance, Money.parse(ledger.get(ledger.size() - 1).get("balanceAfter").asString()));
        }
        for (JsonNode inv : http.get("/api/accounts/" + accId + "/invoices").json()) {
            Money invApplied = Money.parse(inv.get("creditApplied").asString());
            Money ledgerApplied = appliedByInvoice.getOrDefault(inv.get("id").asString(), Money.ZERO);
            assertEquals(invApplied, ledgerApplied);
        }
    }

    @Test
    @DisplayName("AC-30: concurrent distinct and identical credit grants preserve balance and ledger invariants")
    void concurrentDistinctAndIdenticalCreditGrants() throws Exception {
        String acc1 = http.createAccount("cc-g1");
        List<Callable<Reply>> distinctTasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            int idx = i;
            distinctTasks.add(() -> http.post("/api/accounts/" + acc1 + "/credits",
                    "{\"idempotencyKey\":\"k-" + idx + "\",\"amount\":\"5.00\",\"reason\":\"Parallel\"}"));
        }
        List<Reply> distinctReplies = runConcurrently(10, distinctTasks);
        int createdCount = 0;
        Set<String> balancesAfter = new HashSet<>();
        for (Reply r : distinctReplies) {
            assertTrue(r.status() < 500, "unexpected 5xx: " + r);
            if (r.status() == 201) {
                createdCount++;
                assertTrue(balancesAfter.add(r.json().get("balanceAfter").asString()));
            } else {
                assertEquals(409, r.status());
                assertEquals("CONCURRENT_MODIFICATION", r.json().get("error").asString());
            }
        }
        assertTrue(createdCount > 0);
        assertEquals(Money.parse("5.00").multiply(createdCount),
                Money.parse(http.get("/api/accounts/" + acc1).json().get("creditBalance").asString()));
        assertLedgerInvariants(acc1);

        String acc2 = http.createAccount("cc-g2");
        List<Callable<Reply>> sameTasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            sameTasks.add(() -> http.post("/api/accounts/" + acc2 + "/credits",
                    "{\"idempotencyKey\":\"same-key\",\"amount\":\"5.00\",\"reason\":\"Parallel same\"}"));
        }
        List<Reply> sameReplies = runConcurrently(10, sameTasks);
        int ones = 0;
        for (Reply r : sameReplies) {
            assertTrue(r.status() < 500, "unexpected 5xx: " + r);
            if (r.status() == 201) {
                ones++;
            } else if (r.status() == 200) {
                assertTrue(r.json().get("replayed").asBoolean());
            } else {
                assertEquals(409, r.status());
                assertEquals("CONCURRENT_MODIFICATION", r.json().get("error").asString());
            }
        }
        assertEquals(1, ones);
        assertEquals(1, http.get("/api/accounts/" + acc2 + "/credits").json().size());
        assertLedgerInvariants(acc2);
    }

    @Test
    @DisplayName("AC-30: concurrent distinct and identical plan changes keep subscription, proration, and ledger consistent")
    void concurrentDistinctAndIdenticalPlanChanges() throws Exception {
        String growth = http.createPlan("CCG", "MONTHLY", "45.00", 500L, "0.10");
        String acc1 = http.createAccount("cc-pc1");
        Reply subRes1 = http.post("/api/subscriptions",
                "{\"accountId\":\"" + acc1 + "\",\"planCode\":\"" + growth + "\",\"seats\":2,\"startDate\":\"2025-01-01\"}");
        String subId1 = subRes1.json().get("subscription").get("id").asString();
        http.post("/api/invoices/" + subRes1.json().get("initialInvoice").get("id").asString() + "/pay", "");
        http.post("/api/accounts/" + acc1 + "/credits",
                "{\"idempotencyKey\":\"seed\",\"amount\":\"1000.00\",\"reason\":\"Seed\"}");

        List<Callable<Reply>> changeTasks = new ArrayList<>();
        for (int seats = 3; seats <= 7; seats++) {
            int targetSeats = seats;
            changeTasks.add(() -> http.post("/api/subscriptions/" + subId1 + "/plan-change",
                    "{\"idempotencyKey\":\"chg-" + targetSeats + "\",\"targetPlanCode\":\"" + growth + "\","
                    + "\"targetSeats\":" + targetSeats + ",\"effectiveAt\":\"2025-01-17T10:00:00Z\"}"));
        }
        List<Reply> changeReplies = runConcurrently(10, changeTasks);
        int appliedCount = 0;
        for (Reply r : changeReplies) {
            assertTrue(r.status() < 500, "unexpected 5xx: " + r);
            if (r.status() == 201) {
                appliedCount++;
            } else {
                assertEquals(409, r.status());
                assertEquals("CONCURRENT_MODIFICATION", r.json().get("error").asString());
            }
        }
        JsonNode history1 = http.get("/api/subscriptions/" + subId1 + "/plan-changes").json();
        assertEquals(appliedCount, history1.size());
        assertEquals(history1.get(history1.size() - 1).get("toSeats").asInt(),
                http.get("/api/subscriptions/" + subId1).json().get("seats").asInt());
        assertLedgerInvariants(acc1);

        String acc2 = http.createAccount("cc-pc2");
        Reply subRes2 = http.post("/api/subscriptions",
                "{\"accountId\":\"" + acc2 + "\",\"planCode\":\"" + growth + "\",\"seats\":2,\"startDate\":\"2025-01-01\"}");
        String subId2 = subRes2.json().get("subscription").get("id").asString();
        http.post("/api/invoices/" + subRes2.json().get("initialInvoice").get("id").asString() + "/pay", "");
        http.post("/api/accounts/" + acc2 + "/credits",
                "{\"idempotencyKey\":\"seed\",\"amount\":\"1000.00\",\"reason\":\"Seed\"}");

        List<Callable<Reply>> sameChangeTasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            sameChangeTasks.add(() -> http.post("/api/subscriptions/" + subId2 + "/plan-change",
                    "{\"idempotencyKey\":\"chg-same\",\"targetPlanCode\":\"" + growth + "\","
                    + "\"targetSeats\":4,\"effectiveAt\":\"2025-01-17T10:00:00Z\"}"));
        }
        List<Reply> sameChangeReplies = runConcurrently(10, sameChangeTasks);
        int createdChanges = 0;
        for (Reply r : sameChangeReplies) {
            assertTrue(r.status() < 500, "unexpected 5xx: " + r);
            if (r.status() == 201) {
                createdChanges++;
            } else if (r.status() == 200) {
                assertTrue(r.json().get("replayed").asBoolean());
            } else {
                assertEquals(409, r.status());
                assertEquals("CONCURRENT_MODIFICATION", r.json().get("error").asString());
            }
        }
        assertEquals(1, createdChanges);
        long prorationCount = 0;
        for (JsonNode inv : http.get("/api/accounts/" + acc2 + "/invoices").json()) {
            if ("PRORATION".equals(inv.get("kind").asString())) {
                prorationCount++;
            }
        }
        assertEquals(1, prorationCount);
        assertLedgerInvariants(acc2);
    }

    @Test
    @DisplayName("AC-31: concurrent void and pay on OPEN invoice with credits yields one 200 and one 422 across 20 runs")
    void concurrentVoidAndPayNeverBothSucceed() throws Exception {
        String growth = http.createPlan("VP", "MONTHLY", "45.00", 500L, "0.10");
        for (int i = 0; i < 20; i++) {
            String accId = http.createAccount("vp-" + i);
            http.post("/api/accounts/" + accId + "/credits",
                    "{\"idempotencyKey\":\"g1\",\"amount\":\"30.00\",\"reason\":\"Seed\"}");
            Reply subRes = http.post("/api/subscriptions",
                    "{\"accountId\":\"" + accId + "\",\"planCode\":\"" + growth + "\",\"seats\":2,\"startDate\":\"2025-01-01\"}");
            String invId = subRes.json().get("initialInvoice").get("id").asString();

            List<Reply> replies = runConcurrently(2, List.of(
                    () -> http.post("/api/invoices/" + invId + "/void", ""),
                    () -> http.post("/api/invoices/" + invId + "/pay", "")));
            Reply voidReply = replies.get(0);
            Reply payReply = replies.get(1);

            boolean voidWon = voidReply.status() == 200 && payReply.status() == 422;
            boolean payWon = payReply.status() == 200 && voidReply.status() == 422;
            assertTrue(voidWon || payWon, "void=" + voidReply + ", pay=" + payReply);
            if (voidWon) {
                assertEquals("INVOICE_NOT_OPEN", payReply.json().get("error").asString());
                assertEquals("30.00", http.get("/api/accounts/" + accId).json().get("creditBalance").asString());
            } else {
                assertEquals("INVOICE_NOT_OPEN", voidReply.json().get("error").asString());
                assertEquals("0.00", http.get("/api/accounts/" + accId).json().get("creditBalance").asString());
            }
            assertLedgerInvariants(accId);
        }
    }

    @Test
    @DisplayName("AC-32: lock timeout on FOR UPDATE returns 409 CONCURRENT_MODIFICATION without mutating balance")
    void returnsConflictOnAccountRowLockTimeout() throws Exception {
        String accId = http.createAccount("lock-t");
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService locker = Executors.newSingleThreadExecutor();
        Future<?> held = locker.submit(() -> new TransactionTemplate(txManager).executeWithoutResult(status -> {
            jdbc.sql("SELECT id FROM accounts WHERE id = :id FOR UPDATE")
                    .param("id", accId).query(String.class).single();
            locked.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }));
        try {
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            Reply timedOut = http.post("/api/accounts/" + accId + "/credits",
                    "{\"idempotencyKey\":\"k-lock\",\"amount\":\"10.00\",\"reason\":\"Blocked\"}");
            assertEquals(409, timedOut.status());
            assertEquals("CONCURRENT_MODIFICATION", timedOut.json().get("error").asString());
            assertEquals("transaction", timedOut.json().get("detail").asString());
        } finally {
            release.countDown();
            held.get(10, TimeUnit.SECONDS);
            locker.shutdownNow();
        }
        assertEquals("0.00", http.get("/api/accounts/" + accId).json().get("creditBalance").asString());
        assertEquals(0, http.get("/api/accounts/" + accId + "/credits").json().size());
    }
}
