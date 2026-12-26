package com.sakezuki.backend.ugc;

import com.sakezuki.backend.ugc.AdminSakeMapper.Detail;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;

import static com.sakezuki.backend.ugc.SubmissionInput.invalid;

@Service
@RequiredArgsConstructor
class AdminSakeService {
    private final AdminReviewAccess access;
    private final CatalogRegistration catalog;
    private final SubmissionRepository references;
    private final AdminSakeMapper mapper;
    private final JdbcClient sql;
    private final SakeChangeHistory history;

    record Page(List<AdminSakeMapper.Item> items, Long next, List<String> regions, List<String> types) {}
    record Product(Detail sake, List<AdminSakeMapper.Source> sources, List<String> types) {}
    record Create(Map<String, JsonNode> fields) {}
    record Patch(String version, Map<String, JsonNode> changes) {}

    static Long searchNumber(String input) {
        String query = input.strip();
        if (query.matches("#?[1-9][0-9]{0,18}")) {
            try { return Long.valueOf(query.startsWith("#") ? query.substring(1) : query); }
            catch (NumberFormatException invalid) { throw SubmissionInput.invalid("q"); }
        }
        return null;
    }

    @Transactional(readOnly = true)
    public Page list(long actor, String q, String region, String type, Boolean image, long after) {
        access.requireCurrent(actor);
        if (after < 0 || q.length() > 100 || region.length() > 100 || type.length() > 100) throw invalid("filter");
        var rows = mapper.list(q.strip(), searchNumber(q), region, type, image, after);
        return new Page(rows.stream().limit(20).toList(), rows.size() > 20 ? rows.get(19).no() : null,
                mapper.regions(), mapper.types());
    }

    @Transactional(readOnly = true)
    public Product detail(long actor, long id) {
        access.requireCurrent(actor);
        var sake = mapper.detail(id);
        if (sake == null) throw missing();
        return new Product(sake, mapper.sources(id), mapper.types());
    }

    // 수정 가능한 열과 원래 값을 함께 정의한다. 요청 키를 SQL 식별자로 사용하지 않는다.
    enum Field {
        nameJa("name_ja", Detail::nameJa), nameKo("name_ko", Detail::nameKo), nameKana("name_kana", Detail::nameKana),
        breweryNo("brewery_no", Detail::breweryNo), brandNo("brand_no", Detail::brandNo),
        sakeType("sake_type", Detail::sakeType), rice("rice", Detail::rice), riceKo("rice_ko", Detail::riceKo),
        yeast("yeast", Detail::yeast), yeastKo("yeast_ko", Detail::yeastKo), variant("variant", Detail::variant),
        capacityMl("capacity_ml", Detail::capacityMl), sakeMeterValue("sake_meter_value", Detail::sakeMeterValue),
        acidity("acidity", Detail::acidity), polishingRatio("polishing_ratio", Detail::polishingRatio),
        alcoholPercentage("alcohol_percentage", Detail::alcoholPercentage);

        final String column;
        final Function<Detail, Object> read;
        Field(String column, Function<Detail, Object> read) {
            this.column = column;
            this.read = read;
        }
    }

    @Transactional(readOnly = true)
    public SakeChangeHistory.Page history(long actor, long id, Long before) {
        access.requireCurrent(actor);
        if (before != null && before <= 0) throw invalid("before");
        if (sql.sql("SELECT no FROM SAKE WHERE no=?").param(id).query(Long.class).optional().isEmpty()) throw missing();
        return history.page(id, before);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public long create(long actor, Create request) {
        access.lockCurrent(actor);
        if (request.fields() == null) throw invalid("fields");
        for (var key : request.fields().keySet()) {
            if (!key.equals("sourceUrl")) field(key);
        }
        var values = request.fields();
        var data = new SubmissionInput(
                new SubmissionInput.Names(raw(values.get("nameJa"), "nameJa"),
                        raw(values.get("nameKo"), "nameKo"), raw(values.get("nameKana"), "nameKana")),
                new SubmissionInput.Choice((Long) input(values, Field.breweryNo), null),
                values.get("brandNo") == null || values.get("brandNo").isNull() ? null :
                        new SubmissionInput.Choice((Long) input(values, Field.brandNo), null),
                (String) input(values, Field.sakeType),
                parse(raw(values.get("sakeMeterValue"), "sakeMeterValue"), Field.sakeMeterValue),
                parse(raw(values.get("acidity"), "acidity"), Field.acidity),
                parse(raw(values.get("polishingRatio"), "polishingRatio"), Field.polishingRatio),
                parse(raw(values.get("alcoholPercentage"), "alcoholPercentage"), Field.alcoholPercentage),
                raw(values.get("rice"), "rice"), raw(values.get("riceKo"), "riceKo"),
                raw(values.get("yeast"), "yeast"), raw(values.get("yeastKo"), "yeastKo"),
                (Integer) input(values, Field.capacityMl), raw(values.get("variant"), "variant"),
                raw(values.get("sourceUrl"), "sourceUrl"), null, null, null, null);
        data.validate();
        long id = catalog.register(data);
        history.recordCreation(id, actor, SakeChangeHistory.Origin.ADMIN_CREATE, null, data.sourceUrl());
        return id;
    }

    private Object input(Map<String, JsonNode> values, Field field) {
        return validate(field, raw(values.get(field.name()), field.name()), new LinkedHashMap<>());
    }

    private static Field field(String key) {
        try { return Field.valueOf(key); }
        catch (IllegalArgumentException unknown) { throw invalid("field"); }
    }

    private static String raw(JsonNode input, String key) {
        if (input == null || input.isNull()) return null;
        if (!input.isString()) throw invalid(key);
        return input.asString();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void edit(long actor, long id, Patch patch) {
        // 제보 승인과 같은 순서로 관리자와 카탈로그를 잠근 뒤 최신 값을 비교한다.
        access.lockCurrent(actor);
        if (patch.changes() == null || patch.version() == null) throw invalid("body");
        catalog.lockWrites();
        if (sql.sql("SELECT no FROM SAKE WHERE no=? FOR UPDATE").param(id).query(Long.class).optional().isEmpty())
            throw missing();
        sql.sql("SELECT sake_no FROM SAKE_RECOMMEND_PROFILE WHERE sake_no=? FOR UPDATE").param(id).query(Long.class).optional();
        var old = mapper.detail(id);
        if (!old.version().equals(patch.version())) throw SubmissionErrors.error(409, "상품이 변경되었습니다. 다시 조회해 주세요.");

        Map<String,Object> values = new LinkedHashMap<>();
        Map<String,Object> profile = new LinkedHashMap<>();
        Map<String,SakeChangeHistory.Change> changes = new LinkedHashMap<>();
        for (var change : patch.changes().entrySet()) {
            Field field = field(change.getKey());
            String raw = raw(change.getValue(), field.name());
            Object prior = field.read.apply(old);
            if (Objects.equals(raw, Objects.toString(prior, null))) continue;
            Map<String,Object> range = new LinkedHashMap<>();
            Object value = validate(field, raw, range);
            if (!Objects.equals(value, prior)) {
                values.put(field.column, value);
                changes.put(field.name(), new SakeChangeHistory.Change(prior, value));
                profile.putAll(range);
            }
        }
        if (values.isEmpty()) return;
        if (values.containsKey("brewery_no") || values.containsKey("brand_no")) {
            long brewery = (Long) values.getOrDefault("brewery_no", old.breweryNo());
            Long brand = (Long) values.getOrDefault("brand_no", old.brandNo());
            if (!references.breweryExists(brewery)) throw invalid("breweryNo");
            if (brand != null && !references.brandBelongs(brewery, brand)) throw invalid("brandNo");
        }
        if (values.containsKey("name_ja") || values.containsKey("brewery_no")) {
            values.put("approval_name_key", catalog.editedName(id, (Long) values.getOrDefault("brewery_no", old.breweryNo()),
                    (String) values.getOrDefault("name_ja", old.nameJa())));
        }
        if (!profile.isEmpty() && !old.hasProfile()) throw SubmissionErrors.error(409, "추천 프로필이 없습니다.");
        update("SAKE", "no", id, values);
        if (!profile.isEmpty()) update("SAKE_RECOMMEND_PROFILE", "sake_no", id, profile);

        history.append(id, actor, SakeChangeHistory.Origin.ADMIN_EDIT, null, changes);

        // V29는 자체 지문 검증을 사용한다. 지문이 없는 이전 캐시만 상품 또는 음식 묶음 단위로 제거한다.
        if (!Collections.disjoint(values.keySet(), Set.of("name_ja","name_ko","sake_type","rice","rice_ko",
                "brewery_no","polishing_ratio","sake_meter_value","acidity","alcohol_percentage"))) {
            sql.sql("""
                    DELETE cached FROM RECOMMEND_SAKE cached
                    JOIN RECOMMEND_SAKE hit ON hit.food=cached.food WHERE hit.sake_no=?
                    """).param(id).update();
            sql.sql("DELETE FROM RECOMMEND_FOOD WHERE sake_no=?").param(id).update();
        } else if (values.containsKey("yeast") || values.containsKey("yeast_ko")) {
            sql.sql("DELETE FROM RECOMMEND_FOOD WHERE sake_no=?").param(id).update();
        }
    }

    private void update(String table, String key, long id, Map<String,Object> values) {
        StringJoiner assignments = new StringJoiner(",");
        values.keySet().forEach(column -> assignments.add(column + "=:" + column));
        sql.sql("UPDATE " + table + " SET " + assignments + " WHERE " + key + "=:id").params(values).param("id", id).update();
    }

    private Object validate(Field field, String raw, Map<String,Object> profile) {
        String key = field.name();
        switch (field) {
            case breweryNo, brandNo, capacityMl -> {
                if (raw == null && field != Field.breweryNo) return null;
                if (raw == null || !raw.matches("[1-9][0-9]{0,17}")) throw invalid(key);
                long number = Long.parseLong(raw);
                if (field != Field.capacityMl) return number;
                if (number > 100000) throw invalid(key);
                return (int) number;
            }
            case sakeMeterValue, acidity, polishingRatio, alcoholPercentage -> {
                var range = parse(raw, field);
                if (field != Field.alcoholPercentage) {
                    String prefix = field == Field.sakeMeterValue ? "sake_meter" : field.column;
                    profile.put(prefix + "_min", range == null ? null : range.min());
                    profile.put(prefix + "_max", range == null ? null : range.max() == null ? range.min() : range.max());
                }
                return CatalogRegistration.display(range);
            }
            case sakeType -> {
                if (raw != null && !mapper.types().contains(raw)) throw invalid(key);
            }
            default -> SubmissionInput.text(raw, field == Field.nameKo ? 1000 : 500,
                    field == Field.nameJa || field == Field.nameKo, key);
        }
        return raw;
    }

    private static final String DECIMAL = "([+-]?[0-9]{1,4}(?:[.][0-9]{1,3})?)";
    private static final Pattern RANGE = Pattern.compile(DECIMAL + "(?: *~ *" + DECIMAL + ")?");

    private static SubmissionInput.Measurement parse(String raw, Field field) {
        if (raw == null) return null;
        var match = RANGE.matcher(raw);
        if (!match.matches()) throw invalid(field.name());
        var result = new SubmissionInput.Measurement(new BigDecimal(match.group(1)),
                match.group(2) == null ? null : new BigDecimal(match.group(2)));
        boolean meter = field == Field.sakeMeterValue;
        SubmissionInput.measurement(result, meter ? -1000 : 0, meter ? 1000 : 100, field.name());
        return result;
    }

    private static org.springframework.web.server.ResponseStatusException missing() {
        return SubmissionErrors.error(404, "사케를 찾을 수 없습니다.");
    }
}
