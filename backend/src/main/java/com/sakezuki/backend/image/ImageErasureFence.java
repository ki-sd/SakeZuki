package com.sakezuki.backend.image;

import com.sakezuki.imagecore.ImageFailure;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
@RequiredArgsConstructor
public class ImageErasureFence {
    private final DataSource source;

    @FunctionalInterface
    public interface Transfer<T> { T run() throws IOException, ImageFailure; }

    // 전송 동안 DB 트랜잭션 없이 자산 단위 세션 락만 유지한다.
    public <T> T transfer(UUID id, Transfer<T> operation) throws IOException, ImageFailure {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Object transfer requires no transaction");
        }
        String key = "withdrawal-image:" + id;
        try (var connection = source.getConnection()) {
            if (!lock(connection, "SELECT GET_LOCK(?, 0)", key)) throw new IOException("Image transfer busy");
            try {
                return operation.run();
            } finally {
                try {
                    if (!lock(connection, "SELECT RELEASE_LOCK(?)", key)) connection.abort(Runnable::run);
                } catch (SQLException release) {
                    connection.abort(Runnable::run);
                    throw release;
                }
            }
        } catch (SQLException failure) {
            throw new IOException("Image transfer coordination unavailable");
        }
    }

    private boolean lock(Connection connection, String statement, String key) throws SQLException {
        try (var query = connection.prepareStatement(statement)) {
            query.setString(1, key);
            try (var result = query.executeQuery()) { return result.next() && result.getInt(1) == 1; }
        }
    }
}
