package com.sakezuki.backend.config;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

public final class MysqlNamedLock implements AutoCloseable {
    private final Connection connection;
    private final String name;
    private final boolean acquired;

    public MysqlNamedLock(DataSource dataSource, String name, int waitSeconds) throws SQLException {
        this.name = name;
        connection = dataSource.getConnection();
        try {
            acquired = query("SELECT GET_LOCK(?, ?)", waitSeconds);
        } catch (SQLException failure) {
            abort(failure);
            throw failure;
        }
    }

    public boolean acquired() {
        return acquired;
    }

    public Connection connection() {
        return connection;
    }

    private boolean query(String sql, Integer waitSeconds) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            statement.setQueryTimeout(10);
            statement.setString(1, name);
            if (waitSeconds != null) statement.setInt(2, waitSeconds);
            try (var result = statement.executeQuery()) {
                if (!result.next()) throw new SQLException("No result for MySQL named lock");
                int value = result.getInt(1);
                if (result.wasNull()) throw new SQLException("MySQL named lock returned NULL");
                return value == 1;
            }
        }
    }

    @Override
    public void close() throws SQLException {
        try {
            if (acquired && !query("SELECT RELEASE_LOCK(?)", null)) {
                throw new SQLException("MySQL named lock was not released");
            }
        } catch (SQLException failure) {
            abort(failure);
            throw failure;
        }
        connection.close();
    }

    private void abort(SQLException failure) {
        try {
            connection.abort(Runnable::run);
        } catch (SQLException suppressed) {
            failure.addSuppressed(suppressed);
        } finally {
            try {
                connection.close();
            } catch (SQLException suppressed) {
                failure.addSuppressed(suppressed);
            }
        }
    }
}
