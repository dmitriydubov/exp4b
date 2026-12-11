package com.example.billing.application;

import com.example.billing.domain.PlanChangeRecord;
import java.util.List;
import java.util.Optional;

public interface PlanChangeRepository {

    Optional<PlanChangeRecord> findByIdempotencyKey(String subscriptionId, String idempotencyKey);

    List<PlanChangeRecord> findBySubscription(String subscriptionId);

    boolean insertIfAbsent(PlanChangeRecord record);
}
