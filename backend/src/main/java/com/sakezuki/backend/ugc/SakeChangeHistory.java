package com.sakezuki.backend.ugc;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Repository
@RequiredArgsConstructor
class SakeChangeHistory {
    enum Origin { ADMIN_CREATE, ADMIN_EDIT, ADMIN_IMAGE, SUBMISSION_APPROVAL }

    record Change(Object before, Object after) {}
    record Entry(long id, Long actorNo, Origin origin, String submissionId, LocalDateTime occurredAt, JsonNode changes) {}
    record Page(List<Entry> entries, Long next) {}

    private final JdbcClient sql;
    private final ObjectMapper json;
    private final AdminSakeMapper mapper;

    void recordCreation(long sake, long actor, Origin origin, String submission, String sourceUrl) {
        var detail = mapper.detail(sake);
        Map<String, Change> changes = new LinkedHashMap<>();
        for (var field : AdminSakeService.Field.values()) {
            Object value = field.read.apply(detail);
            if (value != null) changes.put(field.name(), new Change(null, value));
        }
        if (sourceUrl != null) changes.put("sourceUrl", new Change(null, sourceUrl));
        append(sake, actor, origin, submission, changes);
    }

    // 상품을 저장하는 트랜잭션에 이력도 포함한다. 회원 물리 삭제 시 작성자 번호만 비워진다.
    void append(long sake, long actor, Origin origin, String submission, Map<String, Change> changes) {
        sql.sql("""
                INSERT INTO SAKE_CHANGE_HISTORY(sake_no,actor_no,origin,submission_id,changes)
                VALUES (:sake,:actor,:origin,:submission,:changes)
                """).param("sake", sake).param("actor", actor).param("origin", origin.name())
                .param("submission", submission).param("changes", json.writeValueAsString(changes)).update();
    }

    Page page(long sake, Long before) {
        var entries = sql.sql("""
                SELECT id,actor_no,origin,submission_id,occurred_at,changes
                FROM SAKE_CHANGE_HISTORY WHERE sake_no=:sake
                """ + (before == null ? "" : " AND id < :before") + " ORDER BY id DESC LIMIT 21")
                .param("sake", sake);
        if (before != null) entries.param("before", before);
        var rows = entries.query((rs, n) -> new Entry(rs.getLong("id"), rs.getObject("actor_no", Long.class),
                Origin.valueOf(rs.getString("origin")), rs.getString("submission_id"),
                rs.getObject("occurred_at", LocalDateTime.class), json.readTree(rs.getString("changes")))).list();
        return new Page(rows.stream().limit(20).toList(), rows.size() > 20 ? rows.get(19).id() : null);
    }
}
