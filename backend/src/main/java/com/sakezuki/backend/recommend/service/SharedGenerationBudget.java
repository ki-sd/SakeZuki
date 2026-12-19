package com.sakezuki.backend.recommend.service;

import com.sakezuki.backend.config.MysqlNamedLock;
import com.sakezuki.backend.credit.CreditProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.function.Supplier;

@Component
@ConditionalOnProperty(name = "sakezuki.blue-green.enabled", havingValue = "true")
class SharedGenerationBudget {
    private final DataSource source;
    private final CreditProperties properties;

    SharedGenerationBudget(DataSource source, CreditProperties properties) {
        this.source = source;
        this.properties = properties;
    }

    void editCatalog(Runnable edit) {
        try (var lock = new MysqlNamedLock(source, "sakezuki-generation", 0)) {
            if (!lock.acquired()) throw GenerationGuard.catalogBusy();
            edit.run();
        } catch (SQLException failure) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "추천 생성 잠금을 확인할 수 없습니다.", failure);
        }
    }

    <T> T generate(Supplier<T> cached, Supplier<T> generate) {
        try (var lock = new MysqlNamedLock(source, "sakezuki-generation", 0)) {
            if (!lock.acquired()) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "추천 생성이 혼잡합니다. 잠시 후 다시 시도해 주세요.");
            }
            T existing = cached.get();
            if (existing != null) return existing;
            var connection = lock.connection();
            if (!connection.getAutoCommit()) throw new SQLException("Generation budget requires autocommit");
            var today = LocalDate.now(ZoneOffset.UTC);
            try (var insert = connection.prepareStatement(
                    "INSERT INTO SAKEZUKI_GENERATION_BUDGET VALUES (?, 0) ON DUPLICATE KEY UPDATE attempts=attempts")) {
                insert.setObject(1, today);
                insert.executeUpdate();
            }
            try (var reserve = connection.prepareStatement(
                    "UPDATE SAKEZUKI_GENERATION_BUDGET SET attempts=attempts+1 WHERE utc_day=? AND attempts<?")) {
                reserve.setObject(1, today);
                reserve.setInt(2, properties.getDailyGenerationLimit());
                if (reserve.executeUpdate() != 1) {
                    throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "오늘의 추천 생성 한도에 도달했습니다.");
                }
            }
            return generate.get();
        } catch (SQLException failure) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "추천 생성 한도를 확인할 수 없습니다.", failure);
        }
    }
}
