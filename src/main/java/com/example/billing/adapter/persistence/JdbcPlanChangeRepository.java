package com.example.billing.adapter.persistence;

import com.example.billing.application.PlanChangeRepository;
import com.example.billing.domain.Money;
import com.example.billing.domain.PlanChangeRecord;
import com.example.billing.domain.ProrationQuote;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for applied mid-period plan changes.
 */
public class JdbcPlanChangeRepository implements PlanChangeRepository {

    private static final String COLUMNS =
            "id, subscription_id, idempotency_key, from_plan_code, to_plan_code, from_seats, to_seats, "
            + "effective_date, period_end, total_days, remaining_days, unused_credit, prorated_charge, "
            + "net_amount, credit_applied, credit_added, amount_due, proration_invoice_id, applied_at";

    private static final String INSERT_SQL =
            "INSERT INTO plan_changes (" + COLUMNS + ") VALUES "
            + "(:id, :subId, :key, :fromPlan, :toPlan, :fromSeats, :toSeats, :effectiveDate, :periodEnd, "
            + ":totalDays, :remainingDays, :unusedCredit, :proratedCharge, :netAmount, :creditApplied, "
            + ":creditAdded, :amountDue, :prorationInvoiceId, :appliedAt)";

    private static final String BY_KEY_SQL =
            "SELECT " + COLUMNS + " FROM plan_changes WHERE subscription_id = :ownerId AND idempotency_key = :key";

    private static final String BY_OWNER_SQL =
            "SELECT " + COLUMNS + " FROM plan_changes WHERE subscription_id = :ownerId ORDER BY seq ASC";

    private final JdbcClient jdbc;
    private final JdbcIdempotentRepositorySupport<PlanChangeRecord> history;

    public JdbcPlanChangeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
        this.history = new JdbcIdempotentRepositorySupport<>(
                jdbc, BY_KEY_SQL, BY_OWNER_SQL, JdbcPlanChangeRepository::mapRecord);
    }

    @Override
    public Optional<PlanChangeRecord> findByIdempotencyKey(String subscriptionId, String idempotencyKey) {
        return history.findByKey(subscriptionId, idempotencyKey);
    }

    @Override
    public List<PlanChangeRecord> findBySubscription(String subscriptionId) {
        return history.findByOwner(subscriptionId);
    }

    @Override
    public boolean insertIfAbsent(PlanChangeRecord record) {
        ProrationQuote q = record.quote();
        Map<String, Object> values = JdbcRepositorySupport.params(
                "id", record.id(), "subId", q.subscriptionId(), "key", record.idempotencyKey(),
                "fromPlan", q.fromPlanCode(), "toPlan", q.toPlanCode(),
                "fromSeats", q.fromSeats(), "toSeats", q.toSeats(),
                "effectiveDate", q.effectiveDate(), "periodEnd", q.periodEnd(),
                "totalDays", q.totalDays(), "remainingDays", q.remainingDays(),
                "prorationInvoiceId", record.prorationInvoiceId(),
                "appliedAt", JdbcRepositorySupport.toUtc(record.appliedAt()));
        putAmounts(values, q);
        return JdbcRepositorySupport.tryExecute(jdbc, INSERT_SQL, values);
    }

    private static void putAmounts(Map<String, Object> values, ProrationQuote q) {
        values.putAll(Map.of(
                "unusedCredit", q.unusedCredit().asBigDecimal(),
                "proratedCharge", q.proratedCharge().asBigDecimal(),
                "netAmount", q.netAmount().asBigDecimal(),
                "creditApplied", q.creditApplied().asBigDecimal(),
                "creditAdded", q.creditAdded().asBigDecimal(),
                "amountDue", q.amountDue().asBigDecimal()));
    }

    private static PlanChangeRecord mapRecord(ResultSet rs) throws SQLException {
        return new PlanChangeRecord(
                rs.getString("id"),
                rs.getString("idempotency_key"),
                mapQuote(rs),
                rs.getString("proration_invoice_id"),
                JdbcRepositorySupport.readInstant(rs, "applied_at")
        );
    }

    private static ProrationQuote mapQuote(ResultSet rs) throws SQLException {
        Money unused = JdbcRepositorySupport.readMoney(rs, "unused_credit");
        Money charge = JdbcRepositorySupport.readMoney(rs, "prorated_charge");
        Money net = JdbcRepositorySupport.readMoney(rs, "net_amount");
        Money applied = JdbcRepositorySupport.readMoney(rs, "credit_applied");
        Money added = JdbcRepositorySupport.readMoney(rs, "credit_added");
        Money due = JdbcRepositorySupport.readMoney(rs, "amount_due");
        return new ProrationQuote(
                rs.getString("subscription_id"), rs.getString("from_plan_code"), rs.getString("to_plan_code"),
                rs.getInt("from_seats"), rs.getInt("to_seats"),
                JdbcRepositorySupport.readDate(rs, "effective_date"), JdbcRepositorySupport.readDate(rs, "period_end"),
                rs.getInt("total_days"), rs.getInt("remaining_days"),
                unused, charge, net, applied, added, due
        );
    }
}
