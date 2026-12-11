package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.adapter.web.BillingHttpClient.Reply;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.JsonNode;

@Tag("no-mutate")
@Tag("risk-order")
@Tag("risk-replay")
@Tag("risk-storage")
@Tag("risk-time")
@Tag("risk-money")
@Tag("risk-state")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PlanChangeApiIntegrationTest {

    @Value("${local.server.port}")
    private int port;

    private BillingHttpClient http;

    @BeforeEach
    void setUp() {
        http = new BillingHttpClient(port);
    }

    @Test
    @DisplayName("AC-17/AC-19/AC-23/AC-26: quote does not mutate, upgrade applies credits, replays idempotently, and close-period bills new plan")
    void quoteUpgradeReplayAndClosePeriodLifecycle() throws Exception {
        String growth = http.createPlan("GM", "MONTHLY", "45.00", 500L, "0.10");
        String ent = http.createPlan("EM", "MONTHLY", "120.00", 2000L, "0.05");
        String accId = http.createAccount("ac19");
        Reply subRes = http.post("/api/subscriptions",
                "{\"accountId\":\"" + accId + "\",\"planCode\":\"" + growth + "\",\"seats\":2,\"startDate\":\"2025-01-01\"}");
        String subId = subRes.json().get("subscription").get("id").asString();
        http.post("/api/invoices/" + subRes.json().get("initialInvoice").get("id").asString() + "/pay", "");
        http.post("/api/accounts/" + accId + "/credits",
                "{\"idempotencyKey\":\"g1\",\"amount\":\"50.00\",\"reason\":\"Seed\"}");

        Reply quote = http.post("/api/subscriptions/" + subId + "/plan-change/quote",
                "{\"targetPlanCode\":\"" + ent.toLowerCase() + "\",\"targetSeats\":4,\"effectiveAt\":\"2025-01-17T10:00:00Z\"}");
        assertEquals(200, quote.status());
        assertEquals("43.55", quote.json().get("unusedCredit").asString());
        assertEquals("232.26", quote.json().get("proratedCharge").asString());
        assertEquals("188.71", quote.json().get("netAmount").asString());
        assertEquals("50.00", quote.json().get("creditApplied").asString());
        assertEquals("0.00", quote.json().get("creditAdded").asString());
        assertEquals("138.71", quote.json().get("amountDue").asString());
        assertEquals(growth, http.get("/api/subscriptions/" + subId).json().get("planCode").asString());
        assertEquals("50.00", http.get("/api/accounts/" + accId).json().get("creditBalance").asString());
        assertEquals(0, http.get("/api/subscriptions/" + subId + "/plan-changes").json().size());

        Reply apply = http.post("/api/subscriptions/" + subId + "/plan-change",
                "{\"idempotencyKey\":\"chg-1\",\"targetPlanCode\":\"" + ent.toLowerCase() + "\","
                + "\"targetSeats\":4,\"effectiveAt\":\"2025-01-17T10:00:00Z\"}");
        assertEquals(201, apply.status());
        assertFalse(apply.json().get("replayed").asBoolean());
        String prorationInvId = apply.json().get("prorationInvoiceId").asString();
        JsonNode proration = http.get("/api/invoices/" + prorationInvId).json();
        assertEquals("PRORATION", proration.get("kind").asString());
        assertEquals("2025-01-17", proration.get("periodStart").asString());
        assertEquals("2025-02-01", proration.get("periodEnd").asString());
        assertEquals("188.71", proration.get("subtotal").asString());
        assertEquals("50.00", proration.get("creditApplied").asString());
        assertEquals("138.71", proration.get("total").asString());
        assertEquals("OPEN", proration.get("status").asString());
        assertEquals("2025-01-17T10:00:00Z", proration.get("issuedAt").asString());
        assertEquals("PRORATION_CREDIT", proration.get("lines").get(0).get("type").asString());
        assertEquals("-43.55", proration.get("lines").get(0).get("amount").asString());
        assertEquals("PRORATION_CHARGE", proration.get("lines").get(1).get("type").asString());
        assertEquals("232.26", proration.get("lines").get(1).get("amount").asString());
        assertEquals(8000L, http.get("/api/subscriptions/" + subId + "/quota").json().get("includedUnits").asLong());

        Reply replay = http.post("/api/subscriptions/" + subId + "/plan-change",
                "{\"idempotencyKey\":\"chg-1\",\"targetPlanCode\":\"" + ent + "\",\"targetSeats\":4}");
        assertEquals(200, replay.status());
        assertTrue(replay.json().get("replayed").asBoolean());
        assertEquals(apply.json().get("id").asString(), replay.json().get("id").asString());

        Reply conflict = http.post("/api/subscriptions/" + subId + "/plan-change",
                "{\"idempotencyKey\":\"chg-1\",\"targetPlanCode\":\"" + ent + "\","
                + "\"targetSeats\":4,\"effectiveAt\":\"2025-01-18T00:00:00Z\"}");
        assertEquals(409, conflict.status());
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.json().get("error").asString());
        assertEquals("chg-1", conflict.json().get("detail").asString());

        http.post("/api/invoices/" + prorationInvId + "/pay", "");
        http.post("/api/subscriptions/" + subId + "/usage",
                "{\"idempotencyKey\":\"u8100\",\"metric\":\"API\",\"units\":8100,\"recordedAt\":\"2025-01-20T10:00:00Z\"}");
        Reply closed = http.post("/api/subscriptions/" + subId + "/close-period", "");
        assertEquals(200, closed.status());
        assertEquals("480.00", closed.json().get("renewalInvoice").get("total").asString());
        assertEquals("5.00", closed.json().get("overageInvoice").get("total").asString());
    }

    @Test
    @DisplayName("AC-20/AC-21/AC-25: full-credit upgrade is immediately PAID, downgrade earns credit, and GET /plan-changes orders history")
    void fullCreditUpgradeDowngradeAndHistory() throws Exception {
        String growth = http.createPlan("G20", "MONTHLY", "45.00", 500L, "0.10");
        String ent = http.createPlan("E20", "MONTHLY", "120.00", 2000L, "0.05");
        String accId = http.createAccount("ac20");
        Reply subRes = http.post("/api/subscriptions",
                "{\"accountId\":\"" + accId + "\",\"planCode\":\"" + growth + "\",\"seats\":2,\"startDate\":\"2025-01-01\"}");
        String subId = subRes.json().get("subscription").get("id").asString();
        http.post("/api/invoices/" + subRes.json().get("initialInvoice").get("id").asString() + "/pay", "");
        http.post("/api/accounts/" + accId + "/credits",
                "{\"idempotencyKey\":\"g200\",\"amount\":\"200.00\",\"reason\":\"Prepaid\"}");

        Reply up = http.post("/api/subscriptions/" + subId + "/plan-change",
                "{\"idempotencyKey\":\"c1\",\"targetPlanCode\":\"" + ent + "\",\"targetSeats\":4,\"effectiveAt\":\"2025-01-17T10:00:00Z\"}");
        assertEquals(201, up.status());
        assertEquals("188.71", up.json().get("creditApplied").asString());
        assertEquals("0.00", up.json().get("amountDue").asString());
        JsonNode paidProration = http.get("/api/invoices/" + up.json().get("prorationInvoiceId").asString()).json();
        assertEquals("PAID", paidProration.get("status").asString());
        assertEquals("2025-01-17T10:00:00Z", paidProration.get("paidAt").asString());
        assertEquals("11.29", http.get("/api/accounts/" + accId).json().get("creditBalance").asString());

        Reply down = http.post("/api/subscriptions/" + subId + "/plan-change",
                "{\"idempotencyKey\":\"c2\",\"targetPlanCode\":\"" + growth + "\",\"targetSeats\":2,\"effectiveAt\":\"2025-01-17T10:00:00Z\"}");
        assertEquals(201, down.status());
        assertEquals("-188.71", down.json().get("netAmount").asString());
        assertEquals("188.71", down.json().get("creditAdded").asString());
        assertEquals("0.00", down.json().get("creditApplied").asString());
        assertEquals("0.00", down.json().get("amountDue").asString());
        assertTrue(down.json().has("prorationInvoiceId") && down.json().get("prorationInvoiceId").isNull());
        assertEquals("200.00", http.get("/api/accounts/" + accId).json().get("creditBalance").asString());

        Reply history = http.get("/api/subscriptions/" + subId + "/plan-changes");
        assertEquals(200, history.status());
        assertEquals(2, history.json().size());
        assertEquals("c1", history.json().get(0).get("idempotencyKey").asString());
        assertEquals("c2", history.json().get(1).get("idempotencyKey").asString());
        assertFalse(history.json().get(0).get("replayed").asBoolean());
        assertFalse(history.json().get(1).get("replayed").asBoolean());
        assertEquals(404, http.get("/api/subscriptions/unknown-sub/plan-changes").status());
    }

    @Test
    @DisplayName("AC-24: returns every HTTP validation and business refusal code including first open invoice by seq")
    void returnsAllPlanChangeRefusalCodesOverHttp() throws Exception {
        String growth = http.createPlan("G24", "MONTHLY", "45.00", 500L, "0.10");
        String annual = http.createPlan("Y24", "ANNUAL", "450.00", 500L, "0.10");
        String inactive = http.createPlan("I24", "MONTHLY", "30.00", 500L, "0.10");
        http.post("/api/plans/" + inactive + "/deactivate", "");
        String huge = http.createPlan("H24", "MONTHLY", "999999999999.99", 5000L, "0.01");

        String accId = http.createAccount("ac24");
        Reply subRes = http.post("/api/subscriptions",
                "{\"accountId\":\"" + accId + "\",\"planCode\":\"" + growth + "\",\"seats\":2,\"startDate\":\"2025-01-01\"}");
        String subId = subRes.json().get("subscription").get("id").asString();
        http.post("/api/invoices/" + subRes.json().get("initialInvoice").get("id").asString() + "/pay", "");

        assertEquals(400, http.post("/api/subscriptions/" + subId + "/plan-change",
                "{\"idempotencyKey\":\"bad key\",\"targetPlanCode\":\"" + growth + "\",\"targetSeats\":3}").status());
        assertEquals(404, http.post("/api/subscriptions/missing-sub/plan-change",
                "{\"idempotencyKey\":\"k1\",\"targetPlanCode\":\"" + growth + "\",\"targetSeats\":3}").status());
        assertEquals(404, http.post("/api/subscriptions/" + subId + "/plan-change/quote",
                "{\"targetPlanCode\":\"missing_plan\",\"targetSeats\":3}").status());

        http.post("/api/subscriptions/" + subId + "/pause", "");
        assertEquals("SUBSCRIPTION_NOT_ACTIVE", http.post("/api/subscriptions/" + subId + "/plan-change/quote",
                "{\"targetPlanCode\":\"" + growth + "\",\"targetSeats\":3}").json().get("error").asString());
        http.post("/api/subscriptions/" + subId + "/resume", "");

        http.post("/api/accounts/" + accId + "/suspend", "");
        assertEquals("ACCOUNT_SUSPENDED", http.post("/api/subscriptions/" + subId + "/plan-change/quote",
                "{\"targetPlanCode\":\"" + growth + "\",\"targetSeats\":3}").json().get("error").asString());
        http.post("/api/accounts/" + accId + "/activate", "");

        assertEquals("PLAN_INACTIVE", http.post("/api/subscriptions/" + subId + "/plan-change/quote",
                "{\"targetPlanCode\":\"" + inactive + "\",\"targetSeats\":3}").json().get("error").asString());
        assertEquals("CYCLE_CHANGE_NOT_SUPPORTED", http.post("/api/subscriptions/" + subId + "/plan-change/quote",
                "{\"targetPlanCode\":\"" + annual + "\",\"targetSeats\":3}").json().get("error").asString());
        assertEquals("NO_EFFECTIVE_CHANGE", http.post("/api/subscriptions/" + subId + "/plan-change/quote",
                "{\"targetPlanCode\":\"" + growth + "\",\"targetSeats\":2}").json().get("error").asString());
        assertEquals("CHANGE_OUTSIDE_PERIOD", http.post("/api/subscriptions/" + subId + "/plan-change/quote",
                "{\"targetPlanCode\":\"" + growth + "\",\"targetSeats\":3,\"effectiveAt\":\"2025-02-01T00:00:00Z\"}").json().get("error").asString());

        http.post("/api/subscriptions/" + subId + "/usage",
                "{\"idempotencyKey\":\"u1\",\"metric\":\"API\",\"units\":1200,\"recordedAt\":\"2025-01-10T10:00:00Z\"}");
        Reply closed = http.post("/api/subscriptions/" + subId + "/close-period", "");
        String overageId = closed.json().get("overageInvoice").get("id").asString();
        Reply unpaid = http.post("/api/subscriptions/" + subId + "/plan-change/quote",
                "{\"targetPlanCode\":\"" + growth + "\",\"targetSeats\":3,\"effectiveAt\":\"2025-02-10T00:00:00Z\"}");
        assertEquals(422, unpaid.status());
        assertEquals("UNPAID_INVOICE_EXISTS", unpaid.json().get("error").asString());
        assertEquals(overageId, unpaid.json().get("detail").asString());

        http.post("/api/invoices/" + overageId + "/pay", "");
        http.post("/api/invoices/" + closed.json().get("renewalInvoice").get("id").asString() + "/pay", "");
        http.post("/api/subscriptions/" + subId + "/usage",
                "{\"idempotencyKey\":\"u2\",\"metric\":\"API\",\"units\":501,\"recordedAt\":\"2025-02-05T10:00:00Z\"}");
        assertEquals("QUOTA_ALREADY_EXCEEDED", http.post("/api/subscriptions/" + subId + "/plan-change/quote",
                "{\"targetPlanCode\":\"" + growth + "\",\"targetSeats\":1,\"effectiveAt\":\"2025-02-10T00:00:00Z\"}").json().get("error").asString());
        Reply hugeErr = http.post("/api/subscriptions/" + subId + "/plan-change/quote",
                "{\"targetPlanCode\":\"" + huge + "\",\"targetSeats\":2,\"effectiveAt\":\"2025-02-10T00:00:00Z\"}");
        assertEquals(400, hugeErr.status());
        assertEquals("targetSeats", hugeErr.json().get("detail").asString());
    }
}
