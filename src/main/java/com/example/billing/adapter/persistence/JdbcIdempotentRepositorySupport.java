package com.example.billing.adapter.persistence;

import com.example.billing.adapter.persistence.JdbcRepositorySupport.RowReader;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Shared idempotent lookup and seq-ordered history query helper for JDBC repositories.
 */
final class JdbcIdempotentRepositorySupport<T> {

    private final JdbcClient jdbc;
    private final String byKeySql;
    private final String byOwnerSql;
    private final RowReader<T> reader;

    JdbcIdempotentRepositorySupport(JdbcClient jdbc, String byKeySql, String byOwnerSql, RowReader<T> reader) {
        this.jdbc = jdbc;
        this.byKeySql = byKeySql;
        this.byOwnerSql = byOwnerSql;
        this.reader = reader;
    }

    Optional<T> findByKey(String ownerId, String idempotencyKey) {
        Map<String, Object> params = JdbcRepositorySupport.params("ownerId", ownerId, "key", idempotencyKey);
        return JdbcRepositorySupport.queryOptional(jdbc, byKeySql, params, reader);
    }

    List<T> findByOwner(String ownerId) {
        return JdbcRepositorySupport.queryList(jdbc, byOwnerSql, Map.of("ownerId", ownerId), reader);
    }
}
