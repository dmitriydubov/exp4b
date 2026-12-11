package com.example.billing.application;

import com.example.billing.domain.PlanChangeRecord;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * In-memory plan-change history port with optional concurrent-insert race simulation.
 */
public final class InMemoryPlanChangeRepository implements PlanChangeRepository {

    private final List<PlanChangeRecord> records = new ArrayList<>();
    private boolean forceRaceOnInsert;
    private PlanChangeRecord racedWinner;

    @Override
    public Optional<PlanChangeRecord> findByIdempotencyKey(String subscriptionId, String idempotencyKey) {
        return records.stream()
                .filter(r -> r.quote().subscriptionId().equals(subscriptionId)
                        && r.idempotencyKey().equals(idempotencyKey))
                .findFirst();
    }

    @Override
    public List<PlanChangeRecord> findBySubscription(String subscriptionId) {
        return records.stream()
                .filter(r -> r.quote().subscriptionId().equals(subscriptionId))
                .toList();
    }

    @Override
    public boolean insertIfAbsent(PlanChangeRecord record) {
        if (forceRaceOnInsert) {
            forceRaceOnInsert = false;
            if (racedWinner != null) {
                records.add(racedWinner);
            }
            return false;
        }
        if (findByIdempotencyKey(record.quote().subscriptionId(), record.idempotencyKey()).isPresent()) {
            return false;
        }
        records.add(record);
        return true;
    }

    public void simulateInsertRace(PlanChangeRecord winner) {
        this.forceRaceOnInsert = true;
        this.racedWinner = winner;
    }
}
