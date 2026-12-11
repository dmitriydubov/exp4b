package com.example.billing.adapter.web;

import com.example.billing.application.CreditService;
import com.example.billing.application.CreditWriteResult;
import com.example.billing.application.GrantCreditCommand;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoints for manual organization credit grants and credit ledger queries.
 */
@RestController
@RequestMapping("/api/accounts/{accountId}/credits")
public class CreditController {

    private final CreditService credits;

    public CreditController(CreditService credits) {
        this.credits = credits;
    }

    @PostMapping
    public ResponseEntity<CreditEntryView> grant(
            @PathVariable("accountId") String accountId,
            @RequestBody GrantCreditRequest req
    ) {
        CreditWriteResult result = credits.grant(
                new GrantCreditCommand(accountId, req.idempotencyKey(), req.amount(), req.reason()));
        return IdempotentResponses.writeResult(
                CreditPlanViewMapper.toCreditEntryView(result.entry(), result.replayed()), result.replayed());
    }

    @GetMapping
    public List<CreditEntryView> list(@PathVariable("accountId") String accountId) {
        return CreditPlanViewMapper.toCreditEntryList(credits.listByAccount(accountId));
    }
}
