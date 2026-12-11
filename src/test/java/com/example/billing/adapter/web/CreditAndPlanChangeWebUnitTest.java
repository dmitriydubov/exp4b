package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.adapter.web.ApiViews.AccountRequest;
import com.example.billing.adapter.web.ApiViews.AccountView;
import com.example.billing.adapter.web.ApiViews.ErrorView;
import com.example.billing.adapter.web.ApiViews.SubscriptionCreatedView;
import com.example.billing.adapter.web.ApiViews.SubscriptionRequest;
import com.example.billing.application.BillingTestFixture;
import com.example.billing.application.CreatePlanCommand;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@Tag("risk-infra-errors")
@Tag("risk-replay")
@Tag("risk-contract")
class CreditAndPlanChangeWebUnitTest {

    @Test
    @DisplayName("AC-32: maps transient database concurrency and lock timeout errors to 409 CONCURRENT_MODIFICATION")
    void mapsTransientDataAccessExceptionsToConflict() {
        ApiExceptionHandler handler = new ApiExceptionHandler();

        ResponseEntity<ErrorView> lockErr = handler.handleTransientDataAccess(
                new CannotAcquireLockException("deadlock"));
        assertEquals(HttpStatus.CONFLICT, lockErr.getStatusCode());
        assertEquals("CONCURRENT_MODIFICATION", lockErr.getBody().error());
        assertEquals("transaction", lockErr.getBody().detail());

        ResponseEntity<ErrorView> timeoutErr = handler.handleTransientDataAccess(
                new QueryTimeoutException("lock timeout"));
        assertEquals(HttpStatus.CONFLICT, timeoutErr.getStatusCode());
        assertEquals("CONCURRENT_MODIFICATION", timeoutErr.getBody().error());
        assertEquals("transaction", timeoutErr.getBody().detail());
    }

    @Test
    @DisplayName("AC-1/AC-2/AC-17/AC-19/AC-25: exercises credit and plan-change controllers and view mappers")
    void exercisesCreditAndPlanChangeControllersAndMappers() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("GROWTH_M", "Growth", "GROWTH", "MONTHLY", "45.00", 500L, "0.10"));
        fx.planService.create(new CreatePlanCommand("ENTERPRISE_M", "Ent", "ENTERPRISE", "MONTHLY", "120.00", 2000L, "0.05"));

        AccountController accountCtrl = new AccountController(fx.accountService, fx.invoiceService);
        SubscriptionController subCtrl = new SubscriptionController(fx.subscriptionService, fx.invoiceService);
        InvoiceController invCtrl = new InvoiceController(fx.invoiceService);
        CreditController creditCtrl = new CreditController(fx.creditService);
        PlanChangeController changeCtrl = new PlanChangeController(fx.planChangeService);

        AccountView createdAcc = accountCtrl.create(new AccountRequest("ext-w", "Web Org")).getBody();
        assertEquals("0.00", createdAcc.creditBalance());
        String accId = createdAcc.id();

        ResponseEntity<CreditEntryView> grantResp = creditCtrl.grant(
                accId, new GrantCreditRequest("g-1", "50.00", "SLA"));
        assertEquals(HttpStatus.CREATED, grantResp.getStatusCode());
        assertFalse(grantResp.getBody().replayed());
        assertEquals("50.00", grantResp.getBody().balanceAfter());
        assertNull(grantResp.getBody().referenceId());

        ResponseEntity<CreditEntryView> replayResp = creditCtrl.grant(
                accId, new GrantCreditRequest("g-1", "50", "SLA"));
        assertEquals(HttpStatus.OK, replayResp.getStatusCode());
        assertTrue(replayResp.getBody().replayed());
        List<CreditEntryView> ledger = creditCtrl.list(accId);
        assertEquals(1, ledger.size());
        assertFalse(ledger.get(0).replayed());

        SubscriptionCreatedView subView = subCtrl.create(
                new SubscriptionRequest(accId, "GROWTH_M", 2, "2027-03-01")).getBody();
        assertEquals("50.00", subView.initialInvoice().creditApplied());
        assertEquals("40.00", subView.initialInvoice().total());
        invCtrl.pay(subView.initialInvoice().id());
        String subId = subView.subscription().id();

        PlanChangeQuoteView quote = changeCtrl.quote(
                subId, new PlanChangeRequest("ignored", "enterprise_m", 4, "2027-03-17T10:00:00Z"));
        assertEquals("188.71", quote.netAmount());
        assertEquals("188.71", quote.amountDue());

        ResponseEntity<PlanChangeView> applied = changeCtrl.apply(
                subId, new PlanChangeRequest("chg-1", "enterprise_m", 4, "2027-03-17T10:00:00Z"));
        assertEquals(HttpStatus.CREATED, applied.getStatusCode());
        assertFalse(applied.getBody().replayed());
        assertNotNull(applied.getBody().prorationInvoiceId());
        assertEquals("chg-1", applied.getBody().idempotencyKey());
        assertEquals("2027-03-10T12:00:00Z", applied.getBody().appliedAt());

        ResponseEntity<PlanChangeView> appliedReplay = changeCtrl.apply(
                subId, new PlanChangeRequest("chg-1", "ENTERPRISE_M", 4, null));
        assertEquals(HttpStatus.OK, appliedReplay.getStatusCode());
        assertTrue(appliedReplay.getBody().replayed());

        List<PlanChangeView> history = changeCtrl.list(subId);
        assertEquals(1, history.size());
        assertFalse(history.get(0).replayed());
        assertEquals(applied.getBody().id(), history.get(0).id());
    }
}
