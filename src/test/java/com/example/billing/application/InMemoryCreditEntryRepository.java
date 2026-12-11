package com.example.billing.application;

import com.example.billing.domain.CreditEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * In-memory credit ledger port with optional concurrent-insert race simulation.
 */
public final class InMemoryCreditEntryRepository implements CreditEntryRepository {

    private final List<CreditEntry> entries = new ArrayList<>();
    private boolean forceRaceOnInsert;
    private CreditEntry racedWinner;

    @Override
    public Optional<CreditEntry> findByIdempotencyKey(String accountId, String idempotencyKey) {
        return entries.stream()
                .filter(e -> e.accountId().equals(accountId) && idempotencyKey.equals(e.idempotencyKey()))
                .findFirst();
    }

    @Override
    public List<CreditEntry> findByAccount(String accountId) {
        return entries.stream()
                .filter(e -> e.accountId().equals(accountId))
                .toList();
    }

    @Override
    public boolean insertIfAbsent(CreditEntry entry) {
        if (forceRaceOnInsert) {
            forceRaceOnInsert = false;
            if (racedWinner != null) {
                entries.add(racedWinner);
            }
            return false;
        }
        if (entry.idempotencyKey() != null
                && findByIdempotencyKey(entry.accountId(), entry.idempotencyKey()).isPresent()) {
            return false;
        }
        entries.add(entry);
        return true;
    }

    @Override
    public void insert(CreditEntry entry) {
        entries.add(entry);
    }

    public void simulateInsertRace(CreditEntry winner) {
        this.forceRaceOnInsert = true;
        this.racedWinner = winner;
    }
}
