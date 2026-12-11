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
@Tag("risk-contract")
@Tag("risk-storage")
@Tag("risk-order")
@Tag("risk-replay")
@Tag("risk-money")
@Tag("risk-state")
@Tag("risk-input-cost")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CreditApiIntegrationTest {

    @Value("${local.server.port}")
    private int port;

    private BillingHttpClient http;

    @BeforeEach
    void setUp() {
        http = new BillingHttpClient(port);
    }

    @Test
    @DisplayName("AC-1: new account create, get, suspend, and activate expose creditBalance 0.00")
    void accountEndpointsExposeZeroCreditBalance() throws Exception {
        String extRef = "ac1-" + BillingHttpClient.suffix();
        Reply created = http.post("/api/accounts", "{\"externalRef\":\"" + extRef + "\",\"name\":\"AC1 Org\"}");
        assertEquals(201, created.status());
        String id = created.json().get("id").asString();
        assertEquals("0.00", created.json().get("creditBalance").asString());
        assertEquals("ACTIVE", created.json().get("status").asString());

        Reply fetched = http.get("/api/accounts/" + id);
        assertEquals(200, fetched.status());
        assertEquals("0.00", fetched.json().get("creditBalance").asString());
        assertEquals(extRef, fetched.json().get("externalRef").asString());

        Reply suspended = http.post("/api/accounts/" + id + "/suspend", "");
        assertEquals(200, suspended.status());
        assertEquals("0.00", suspended.json().get("creditBalance").asString());
        assertEquals("SUSPENDED", suspended.json().get("status").asString());

        Reply activated = http.post("/api/accounts/" + id + "/activate", "");
        assertEquals(200, activated.status());
        assertEquals("0.00", activated.json().get("creditBalance").asString());
        assertEquals("ACTIVE", activated.json().get("status").asString());
    }

    @Test
    @DisplayName("AC-2/AC-3: grants credit idempotently, exposes balance and audit, and replays with historical balanceAfter")
    void grantsCreditsAndReplaysWithHistoricalBalance() throws Exception {
        String accId = http.createAccount("ac2");
        Reply g1 = http.post("/api/accounts/" + accId + "/credits",
                "{\"idempotencyKey\":\"grant-1\",\"amount\":\"50.00\",\"reason\":\"SLA compensation\"}");
        assertEquals(201, g1.status());
        assertEquals(accId, g1.json().get("accountId").asString());
        assertEquals("GRANT", g1.json().get("type").asString());
        assertEquals("50.00", g1.json().get("amount").asString());
        assertEquals("50.00", g1.json().get("balanceAfter").asString());
        assertTrue(g1.json().has("referenceId") && g1.json().get("referenceId").isNull());
        assertEquals("SLA compensation", g1.json().get("reason").asString());
        assertFalse(g1.json().get("replayed").asBoolean());
        assertEquals("50.00", http.get("/api/accounts/" + accId).json().get("creditBalance").asString());

        Reply audit1 = http.get("/api/audit-events?entityType=ACCOUNT&entityId=" + accId);
        assertEquals(2, audit1.json().size());
        assertEquals("CREDITS_GRANTED", audit1.json().get(1).get("eventType").asString());

        Reply g2 = http.post("/api/accounts/" + accId + "/credits",
                "{\"idempotencyKey\":\"grant-2\",\"amount\":\"30.00\",\"reason\":\"Extra\"}");
        assertEquals(201, g2.status());
        assertEquals("80.00", http.get("/api/accounts/" + accId).json().get("creditBalance").asString());

        Reply replay = http.post("/api/accounts/" + accId + "/credits",
                "{\"idempotencyKey\":\"grant-1\",\"amount\":\"50\",\"reason\":\" SLA compensation \"}");
        assertEquals(200, replay.status());
        assertEquals(g1.json().get("id").asString(), replay.json().get("id").asString());
        assertEquals("50.00", replay.json().get("balanceAfter").asString());
        assertTrue(replay.json().get("replayed").asBoolean());
        assertEquals("80.00", http.get("/api/accounts/" + accId).json().get("creditBalance").asString());
        assertEquals(2, http.get("/api/accounts/" + accId + "/credits").json().size());
        assertEquals(3, http.get("/api/audit-events?entityType=ACCOUNT&entityId=" + accId).json().size());
    }

    @Test
    @DisplayName("AC-6/AC-7: validates credit grant boundaries, error precedence, and balance storage limit")
    void validatesCreditGrantBoundariesAndBalanceCap() throws Exception {
        String acc1 = http.createAccount("ac6a");
        String acc2 = http.createAccount("ac6b");

        Reply badKey = http.post("/api/accounts/unknown/credits",
                "{\"idempotencyKey\":\"bad key\",\"amount\":\"0.00\",\"reason\":\" \"}");
        assertEquals(400, badKey.status());
        assertEquals("idempotencyKey", badKey.json().get("detail").asString());

        Reply badAmtUnknown = http.post("/api/accounts/unknown/credits",
                "{\"idempotencyKey\":\"k1\",\"amount\":\"1000000000000.00\",\"reason\":\"ok\"}");
        assertEquals(400, badAmtUnknown.status());
        assertEquals("amount", badAmtUnknown.json().get("detail").asString());

        Reply missingAcc = http.post("/api/accounts/unknown-acc/credits",
                "{\"idempotencyKey\":\"k1\",\"amount\":\"1.00\",\"reason\":\"ok\"}");
        assertEquals(404, missingAcc.status());
        assertEquals("unknown-acc", missingAcc.json().get("detail").asString());

        Reply minOk = http.post("/api/accounts/" + acc1 + "/credits",
                "{\"idempotencyKey\":\"" + "k".repeat(64) + "\",\"amount\":\"0.01\",\"reason\":\"" + "r".repeat(200) + "\"}");
        assertEquals(201, minOk.status());

        Reply maxOk = http.post("/api/accounts/" + acc2 + "/credits",
                "{\"idempotencyKey\":\"k-max\",\"amount\":\"999999999999.99\",\"reason\":\"Max\"}");
        assertEquals(201, maxOk.status());

        Reply overflow = http.post("/api/accounts/" + acc2 + "/credits",
                "{\"idempotencyKey\":\"k-over\",\"amount\":\"0.01\",\"reason\":\"Over\"}");
        assertEquals(400, overflow.status());
        assertEquals("VALIDATION", overflow.json().get("error").asString());
        assertEquals("amount", overflow.json().get("detail").asString());
        assertEquals("999999999999.99", http.get("/api/accounts/" + acc2).json().get("creditBalance").asString());
        assertEquals(1, http.get("/api/accounts/" + acc2 + "/credits").json().size());
    }

    @Test
    @DisplayName("AC-10/AC-11/AC-12/AC-27: applies partial, full, and zero credits on subscription creation and preserves existing API contract")
    void appliesCreditsOnSubscriptionCreationAndPreservesContract() throws Exception {
        String plan = http.createPlan("GROWTH_M", "MONTHLY", "45.00", 500L, "0.10");

        String accPartial = http.createAccount("ac10");
        http.post("/api/accounts/" + accPartial + "/credits",
                "{\"idempotencyKey\":\"g1\",\"amount\":\"50.00\",\"reason\":\"Seed\"}");
        Reply subPartial = http.post("/api/subscriptions",
                "{\"accountId\":\"" + accPartial + "\",\"planCode\":\"" + plan + "\",\"seats\":2,\"startDate\":\"2025-01-01\"}");
        assertEquals(201, subPartial.status());
        JsonNode inv10 = subPartial.json().get("initialInvoice");
        assertEquals("90.00", inv10.get("subtotal").asString());
        assertEquals("50.00", inv10.get("creditApplied").asString());
        assertEquals("40.00", inv10.get("total").asString());
        assertEquals("OPEN", inv10.get("status").asString());
        assertTrue(inv10.get("paidAt").isNull());
        assertEquals("0.00", http.get("/api/accounts/" + accPartial).json().get("creditBalance").asString());

        String accFull = http.createAccount("ac11");
        http.post("/api/accounts/" + accFull + "/credits",
                "{\"idempotencyKey\":\"g1\",\"amount\":\"100.00\",\"reason\":\"Seed\"}");
        Reply subFull = http.post("/api/subscriptions",
                "{\"accountId\":\"" + accFull + "\",\"planCode\":\"" + plan + "\",\"seats\":2,\"startDate\":\"2025-01-01\"}");
        JsonNode inv11 = subFull.json().get("initialInvoice");
        assertEquals("90.00", inv11.get("creditApplied").asString());
        assertEquals("0.00", inv11.get("total").asString());
        assertEquals("PAID", inv11.get("status").asString());
        assertEquals(inv11.get("issuedAt").asString(), inv11.get("paidAt").asString());
        assertEquals("10.00", http.get("/api/accounts/" + accFull).json().get("creditBalance").asString());

        String accZero = http.createAccount("ac12");
        Reply subZero = http.post("/api/subscriptions",
                "{\"accountId\":\"" + accZero + "\",\"planCode\":\"" + plan + "\",\"seats\":2,\"startDate\":\"2025-01-01\"}");
        String zeroSubId = subZero.json().get("subscription").get("id").asString();
        String zeroInvId = subZero.json().get("initialInvoice").get("id").asString();
        assertEquals("0.00", subZero.json().get("initialInvoice").get("creditApplied").asString());
        assertEquals("0.00", http.get("/api/invoices/" + zeroInvId).json().get("creditApplied").asString());
        assertEquals("0.00", http.post("/api/invoices/" + zeroInvId + "/pay", "").json().get("creditApplied").asString());
        Reply closed = http.post("/api/subscriptions/" + zeroSubId + "/close-period", "");
        assertEquals("0.00", closed.json().get("renewalInvoice").get("creditApplied").asString());
        String renewId = closed.json().get("renewalInvoice").get("id").asString();
        assertEquals("0.00", http.post("/api/invoices/" + renewId + "/void", "").json().get("creditApplied").asString());
        assertEquals(2, http.get("/api/accounts/" + accZero + "/invoices").json().size());
        assertEquals(0, http.get("/api/accounts/" + accZero + "/credits").json().size());
    }

    @Test
    @DisplayName("AC-9/AC-13/AC-15: close-period applies overage then renewal, void restores credits, and GET /credits orders all four entry types")
    void closePeriodVoidRestoreAndFullLedgerOrder() throws Exception {
        String growth = http.createPlan("GROWTH_M", "MONTHLY", "45.00", 500L, "0.10");
        String ent = http.createPlan("ENT_M", "MONTHLY", "120.00", 2000L, "0.05");
        String accId = http.createAccount("ac13");

        Reply subResp = http.post("/api/subscriptions",
                "{\"accountId\":\"" + accId + "\",\"planCode\":\"" + growth + "\",\"seats\":2,\"startDate\":\"2025-01-01\"}");
        String subId = subResp.json().get("subscription").get("id").asString();
        http.post("/api/invoices/" + subResp.json().get("initialInvoice").get("id").asString() + "/pay", "");
        http.post("/api/subscriptions/" + subId + "/usage",
                "{\"idempotencyKey\":\"u-1\",\"metric\":\"API\",\"units\":1250,\"recordedAt\":\"2025-01-15T10:00:00Z\"}");
        http.post("/api/accounts/" + accId + "/credits",
                "{\"idempotencyKey\":\"g-1\",\"amount\":\"100.00\",\"reason\":\"Grant\"}");

        Reply closed = http.post("/api/subscriptions/" + subId + "/close-period", "");
        assertEquals(200, closed.status());
        JsonNode overage = closed.json().get("overageInvoice");
        JsonNode renewal = closed.json().get("renewalInvoice");
        assertEquals("25.00", overage.get("creditApplied").asString());
        assertEquals("0.00", overage.get("total").asString());
        assertEquals("PAID", overage.get("status").asString());
        assertEquals(overage.get("issuedAt").asString(), overage.get("paidAt").asString());
        assertEquals("75.00", renewal.get("creditApplied").asString());
        assertEquals("15.00", renewal.get("total").asString());
        assertEquals("OPEN", renewal.get("status").asString());

        Reply voided = http.post("/api/invoices/" + renewal.get("id").asString() + "/void", "");
        assertEquals(200, voided.status());
        assertEquals("VOID", voided.json().get("status").asString());
        assertEquals("75.00", http.get("/api/accounts/" + accId).json().get("creditBalance").asString());

        Reply up = http.post("/api/subscriptions/" + subId + "/plan-change",
                "{\"idempotencyKey\":\"c-up\",\"targetPlanCode\":\"" + ent + "\",\"targetSeats\":4,\"effectiveAt\":\"2025-02-10T10:00:00Z\"}");
        assertEquals(201, up.status());
        http.post("/api/invoices/" + up.json().get("prorationInvoiceId").asString() + "/pay", "");
        Reply down = http.post("/api/subscriptions/" + subId + "/plan-change",
                "{\"idempotencyKey\":\"c-down\",\"targetPlanCode\":\"" + growth + "\",\"targetSeats\":2,\"effectiveAt\":\"2025-02-15T10:00:00Z\"}");
        assertEquals(201, down.status());

        Reply ledgerResp = http.get("/api/accounts/" + accId + "/credits");
        assertEquals(200, ledgerResp.status());
        JsonNode ledger = ledgerResp.json();
        assertEquals(6, ledger.size());
        assertEquals("GRANT", ledger.get(0).get("type").asString());
        assertEquals("INVOICE_APPLIED", ledger.get(1).get("type").asString());
        assertEquals("75.00", ledger.get(1).get("balanceAfter").asString());
        assertEquals("INVOICE_APPLIED", ledger.get(2).get("type").asString());
        assertEquals("0.00", ledger.get(2).get("balanceAfter").asString());
        assertEquals("INVOICE_VOID_RESTORED", ledger.get(3).get("type").asString());
        assertEquals("INVOICE_APPLIED", ledger.get(4).get("type").asString());
        assertEquals("PLAN_CHANGE_CREDIT", ledger.get(5).get("type").asString());
        for (JsonNode entry : ledger) {
            assertFalse(entry.get("replayed").asBoolean());
        }
        assertEquals(404, http.get("/api/accounts/missing-acc/credits").status());
    }

    @Test
    @DisplayName("AC-28: plan change and invoice void only affect the resource owner's account balance and ledger")
    void isolatesBalancesAcrossTwoAccounts() throws Exception {
        String growth = http.createPlan("ISO_G", "MONTHLY", "45.00", 500L, "0.10");
        String ent = http.createPlan("ISO_E", "MONTHLY", "120.00", 2000L, "0.05");
        String acc1 = http.createAccount("iso1");
        String acc2 = http.createAccount("iso2");

        http.post("/api/accounts/" + acc1 + "/credits",
                "{\"idempotencyKey\":\"g1\",\"amount\":\"30.00\",\"reason\":\"Seed 1\"}");
        http.post("/api/accounts/" + acc2 + "/credits",
                "{\"idempotencyKey\":\"g2\",\"amount\":\"40.00\",\"reason\":\"Seed 2\"}");

        Reply sub1 = http.post("/api/subscriptions",
                "{\"accountId\":\"" + acc1 + "\",\"planCode\":\"" + growth + "\",\"seats\":2,\"startDate\":\"2025-01-01\"}");
        Reply sub2 = http.post("/api/subscriptions",
                "{\"accountId\":\"" + acc2 + "\",\"planCode\":\"" + growth + "\",\"seats\":2,\"startDate\":\"2025-01-01\"}");
        String inv1 = sub1.json().get("initialInvoice").get("id").asString();
        String subId1 = sub1.json().get("subscription").get("id").asString();

        assertEquals(200, http.post("/api/invoices/" + inv1 + "/void", "").status());
        assertEquals("30.00", http.get("/api/accounts/" + acc1).json().get("creditBalance").asString());
        assertEquals("0.00", http.get("/api/accounts/" + acc2).json().get("creditBalance").asString());
        assertEquals(2, http.get("/api/accounts/" + acc2 + "/credits").json().size());

        Reply chg = http.post("/api/subscriptions/" + subId1 + "/plan-change",
                "{\"idempotencyKey\":\"c1\",\"targetPlanCode\":\"" + ent + "\",\"targetSeats\":4,\"effectiveAt\":\"2025-01-17T10:00:00Z\"}");
        assertEquals(201, chg.status());
        assertEquals("0.00", http.get("/api/accounts/" + acc1).json().get("creditBalance").asString());
        assertEquals("0.00", http.get("/api/accounts/" + acc2).json().get("creditBalance").asString());
        assertEquals(2, http.get("/api/accounts/" + acc2 + "/credits").json().size());
    }
}
