package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.example.billing.adapter.web.BillingHttpClient.Reply;
import com.example.billing.application.AuditEventRepository;
import com.example.billing.application.SubscriptionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@Tag("no-mutate")
@Tag("risk-atomicity")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CreditRollbackIntegrationTest {

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private JdbcClient jdbc;

    @MockitoSpyBean
    private AuditEventRepository auditEvents;

    @MockitoSpyBean
    private SubscriptionRepository subscriptions;

    private BillingHttpClient http;

    @BeforeEach
    void setUp() {
        http = new BillingHttpClient(port);
    }

    @AfterEach
    void tearDown() {
        reset(auditEvents, subscriptions);
    }

    private long subVersion(String subId) {
        return jdbc.sql("SELECT version FROM subscriptions WHERE id = :id")
                .param("id", subId).query(Long.class).single();
    }

    @Test
    @DisplayName("AC-29: rolls back credit grant, close-period, and void when last audit append fails")
    void rollsBackGrantClosePeriodAndVoidOnLastAuditFailure() throws Exception {
        String growth = http.createPlan("RB_G", "MONTHLY", "45.00", 500L, "0.10");
        String accId = http.createAccount("rb1");

        doThrow(new IllegalStateException("audit boom"))
                .when(auditEvents).append(argThat(e -> e != null && "CREDITS_GRANTED".equals(e.eventType())));
        assertEquals(500, http.post("/api/accounts/" + accId + "/credits",
                "{\"idempotencyKey\":\"g-rb\",\"amount\":\"50.00\",\"reason\":\"Rollback\"}").status());
        assertEquals("0.00", http.get("/api/accounts/" + accId).json().get("creditBalance").asString());
        assertEquals(0, http.get("/api/accounts/" + accId + "/credits").json().size());
        assertEquals(1, http.get("/api/audit-events?entityType=ACCOUNT&entityId=" + accId).json().size());
        reset(auditEvents);

        http.post("/api/accounts/" + accId + "/credits",
                "{\"idempotencyKey\":\"g-ok\",\"amount\":\"50.00\",\"reason\":\"Seed\"}");
        Reply subRes = http.post("/api/subscriptions",
                "{\"accountId\":\"" + accId + "\",\"planCode\":\"" + growth + "\",\"seats\":2,\"startDate\":\"2025-01-01\"}");
        String subId = subRes.json().get("subscription").get("id").asString();
        String invId = subRes.json().get("initialInvoice").get("id").asString();

        int accAuditBeforeVoid = http.get("/api/audit-events?entityType=ACCOUNT&entityId=" + accId).json().size();
        doThrow(new IllegalStateException("void audit boom"))
                .when(auditEvents).append(argThat(e -> e != null && "INVOICE_VOIDED".equals(e.eventType())));
        assertEquals(500, http.post("/api/invoices/" + invId + "/void", "").status());
        assertEquals("OPEN", http.get("/api/invoices/" + invId).json().get("status").asString());
        assertEquals("0.00", http.get("/api/accounts/" + accId).json().get("creditBalance").asString());
        assertEquals(2, http.get("/api/accounts/" + accId + "/credits").json().size());
        assertEquals(accAuditBeforeVoid, http.get("/api/audit-events?entityType=ACCOUNT&entityId=" + accId).json().size());
        reset(auditEvents);

        http.post("/api/invoices/" + invId + "/pay", "");
        http.post("/api/accounts/" + accId + "/credits",
                "{\"idempotencyKey\":\"g-cp\",\"amount\":\"60.00\",\"reason\":\"Close seed\"}");
        http.post("/api/subscriptions/" + subId + "/usage",
                "{\"idempotencyKey\":\"u1\",\"metric\":\"API\",\"units\":1100,\"recordedAt\":\"2025-01-10T10:00:00Z\"}");
        long versionBeforeClose = subVersion(subId);

        doThrow(new IllegalStateException("close audit boom"))
                .when(auditEvents).append(argThat(e -> e != null
                        && "INVOICE_ISSUED".equals(e.eventType()) && e.payload().contains("kind=RECURRING")));
        assertEquals(500, http.post("/api/subscriptions/" + subId + "/close-period", "").status());
        assertEquals("60.00", http.get("/api/accounts/" + accId).json().get("creditBalance").asString());
        assertEquals(3, http.get("/api/accounts/" + accId + "/credits").json().size());
        assertEquals(1, http.get("/api/accounts/" + accId + "/invoices").json().size());
        assertEquals("2025-01-01", http.get("/api/subscriptions/" + subId).json().get("periodStart").asString());
        assertEquals(versionBeforeClose, subVersion(subId));
    }

    @Test
    @DisplayName("AC-29: rolls back plan-change completely on last audit failure and on 409 optimistic version failure")
    void rollsBackPlanChangeOnAuditFailureAndVersionConflict() throws Exception {
        String growth = http.createPlan("RB_PG", "MONTHLY", "45.00", 500L, "0.10");
        String ent = http.createPlan("RB_PE", "MONTHLY", "120.00", 2000L, "0.05");
        String accId = http.createAccount("rb2");
        Reply subRes = http.post("/api/subscriptions",
                "{\"accountId\":\"" + accId + "\",\"planCode\":\"" + growth + "\",\"seats\":2,\"startDate\":\"2025-01-01\"}");
        String subId = subRes.json().get("subscription").get("id").asString();
        http.post("/api/invoices/" + subRes.json().get("initialInvoice").get("id").asString() + "/pay", "");
        http.post("/api/accounts/" + accId + "/credits",
                "{\"idempotencyKey\":\"g-pc\",\"amount\":\"50.00\",\"reason\":\"PC Seed\"}");

        long versionBefore = subVersion(subId);
        int accAuditBefore = http.get("/api/audit-events?entityType=ACCOUNT&entityId=" + accId).json().size();
        int subAuditBefore = http.get("/api/audit-events?entityType=SUBSCRIPTION&entityId=" + subId).json().size();

        doThrow(new IllegalStateException("pc audit boom"))
                .when(auditEvents).append(argThat(e -> e != null && "SUBSCRIPTION_PLAN_CHANGED".equals(e.eventType())));
        assertEquals(500, http.post("/api/subscriptions/" + subId + "/plan-change",
                "{\"idempotencyKey\":\"pc-rb1\",\"targetPlanCode\":\"" + ent + "\","
                + "\"targetSeats\":4,\"effectiveAt\":\"2025-01-17T10:00:00Z\"}").status());
        assertRollbackIntact(accId, subId, growth, versionBefore, accAuditBefore, subAuditBefore);
        reset(auditEvents);

        doReturn(false).when(subscriptions).update(any(), anyLong());
        Reply conflict = http.post("/api/subscriptions/" + subId + "/plan-change",
                "{\"idempotencyKey\":\"pc-rb2\",\"targetPlanCode\":\"" + ent + "\","
                + "\"targetSeats\":4,\"effectiveAt\":\"2025-01-17T10:00:00Z\"}");
        assertEquals(409, conflict.status());
        assertEquals("CONCURRENT_MODIFICATION", conflict.json().get("error").asString());
        assertRollbackIntact(accId, subId, growth, versionBefore, accAuditBefore, subAuditBefore);
    }

    private void assertRollbackIntact(
            String accId, String subId, String expectedPlan, long versionBefore, int accAuditBefore, int subAuditBefore
    ) throws Exception {
        assertEquals("50.00", http.get("/api/accounts/" + accId).json().get("creditBalance").asString());
        assertEquals(1, http.get("/api/accounts/" + accId + "/credits").json().size());
        assertEquals(1, http.get("/api/accounts/" + accId + "/invoices").json().size());
        assertEquals(expectedPlan, http.get("/api/subscriptions/" + subId).json().get("planCode").asString());
        assertEquals(2, http.get("/api/subscriptions/" + subId).json().get("seats").asInt());
        assertEquals(versionBefore, subVersion(subId));
        assertEquals(0, http.get("/api/subscriptions/" + subId + "/plan-changes").json().size());
        assertEquals(accAuditBefore, http.get("/api/audit-events?entityType=ACCOUNT&entityId=" + accId).json().size());
        assertEquals(subAuditBefore, http.get("/api/audit-events?entityType=SUBSCRIPTION&entityId=" + subId).json().size());
    }
}
