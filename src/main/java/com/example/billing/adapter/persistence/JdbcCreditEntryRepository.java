package com.example.billing.adapter.persistence;

import com.example.billing.application.CreditEntryRepository;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.CreditEntryType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for the organization credit ledger.
 */
public class JdbcCreditEntryRepository implements CreditEntryRepository {

    private static final String COLUMNS =
            "id, account_id, type, amount, balance_after, reference_id, reason, idempotency_key, created_at";

    private static final String BY_KEY_SQL =
            "SELECT " + COLUMNS + " FROM credit_entries WHERE account_id = :ownerId AND idempotency_key = :key";

    private static final String BY_OWNER_SQL =
            "SELECT " + COLUMNS + " FROM credit_entries WHERE account_id = :ownerId ORDER BY seq ASC";

    private static final String INSERT_SQL =
            "INSERT INTO credit_entries (" + COLUMNS + ") VALUES "
            + "(:id, :accountId, :type, :amount, :balanceAfter, :referenceId, :reason, :key, :createdAt)";

    private final JdbcClient jdbc;
    private final JdbcIdempotentRepositorySupport<CreditEntry> history;

    public JdbcCreditEntryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
        this.history = new JdbcIdempotentRepositorySupport<>(
                jdbc, BY_KEY_SQL, BY_OWNER_SQL, JdbcCreditEntryRepository::mapEntry);
    }

    @Override
    public void insert(CreditEntry entry) {
        JdbcRepositorySupport.execute(jdbc, INSERT_SQL, entryParams(entry));
    }

    @Override
    public boolean insertIfAbsent(CreditEntry entry) {
        return JdbcRepositorySupport.tryExecute(jdbc, INSERT_SQL, entryParams(entry));
    }

    @Override
    public Optional<CreditEntry> findByIdempotencyKey(String accountId, String idempotencyKey) {
        return history.findByKey(accountId, idempotencyKey);
    }

    @Override
    public List<CreditEntry> findByAccount(String accountId) {
        return history.findByOwner(accountId);
    }

    private static Map<String, Object> entryParams(CreditEntry entry) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("id", entry.id());
        values.put("accountId", entry.accountId());
        values.put("type", entry.type().name());
        values.put("amount", entry.amount().asBigDecimal());
        values.put("balanceAfter", entry.balanceAfter().asBigDecimal());
        values.put("referenceId", entry.referenceId());
        values.put("reason", entry.reason());
        values.put("key", entry.idempotencyKey());
        values.put("createdAt", JdbcRepositorySupport.toUtc(entry.createdAt()));
        return values;
    }

    private static CreditEntry mapEntry(ResultSet rs) throws SQLException {
        return new CreditEntry(
                rs.getString("id"),
                rs.getString("account_id"),
                CreditEntryType.valueOf(rs.getString("type")),
                JdbcRepositorySupport.readMoney(rs, "amount"),
                JdbcRepositorySupport.readMoney(rs, "balance_after"),
                rs.getString("reference_id"),
                rs.getString("reason"),
                rs.getString("idempotency_key"),
                JdbcRepositorySupport.readInstant(rs, "created_at")
        );
    }
}
