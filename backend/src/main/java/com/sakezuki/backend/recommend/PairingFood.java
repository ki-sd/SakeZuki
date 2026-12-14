package com.sakezuki.backend.recommend;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.text.Normalizer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public record PairingFood(String name, String preparation, String seasoning) {
    public static final String VERSION = "food-ko-v2";

    private record Qualifiers(String preparation, String seasoning) {}
    private static final Qualifiers PLAIN = new Qualifiers("", "");

    private static final Map<String, String> DISHES = vocabulary(
            "야키토리|닭꼬치|닭 꼬치", "사시미|생선회|생선 회|회", "초밥|스시",
            "생선", "연어", "고등어", "장어", "새우", "참치", "굴", "해산물",
            "방어", "광어", "도미", "가리비", "오징어", "문어", "게", "조개|조개류",
            "튀김|덴푸라|텐푸라", "치킨|닭튀김", "닭고기", "닭다리살|닭 다리살", "닭가슴살|닭 가슴살",
            "삼겹살|지방감 높은 육류|기름진 고기", "소고기", "스테이크", "돼지고기", "목살", "담백한 육류|살코기",
            "두부", "치즈", "크림 파스타|크림파스타", "크림 스튜|크림스튜|크림 요리", "파스타", "카레", "라멘|라면",
            "김치찌개", "떡볶이", "스키야키", "나베", "오뎅", "가라아게", "타코야키", "돈카츠", "샤부샤부|샤브샤브",
            "불고기", "제육볶음|제육 볶음", "보쌈", "족발", "파전", "버섯", "감자",
            "간장 조림|간장조림|간장 기반 조림");

    private static final Map<String, String> METHODS = vocabulary(
            "구이|구운", "숯불 구이|숯불구이|숯불|숯불에 구운", "튀김|튀긴", "조림|조린",
            "찜|찐", "회|생", "볶음|볶은", "데침|데친");

    private static final Map<String, String> SEASONINGS = vocabulary(
            "소금", "타레", "간장|간장 양념|간장 소스|간장소스|간장 기반", "고추장 양념|고추장",
            "된장", "미소", "폰즈", "유자 폰즈|유자폰즈", "크림소스|크림 소스|크림", "와사비",
            "매운 양념|매운맛|매운|매콤한", "단 양념|단맛이 강한 양념|달콤한 양념|달콤한");

    private static final Map<String, Set<Qualifiers>> QUALIFIERS = qualifiers();
    private static final Map<String, Qualifiers> SEASONED_PREFIXES = seasonedPrefixes();

    public static PairingFood parse(String raw) {
        if (raw == null || raw.length() > 200 || raw.codePoints().anyMatch(PairingFood::isForbidden)) throw invalid();
        String input = Normalizer.normalize(raw, Normalizer.Form.NFC).replaceAll("\\p{Zs}+", " ").strip();
        Set<PairingFood> matches = new HashSet<>();
        matchDish(input, PLAIN, matches);
        SEASONED_PREFIXES.forEach((prefix, modifier) -> {
            if (input.startsWith(prefix)) matchDish(input.substring(prefix.length()), modifier, matches);
        });
        // 허용된 문법이 입력 전체를 소비하고, 그 해석이 같은 음식으로 수렴할 때만 승인한다.
        if (matches.size() != 1) throw invalid();
        return matches.iterator().next();
    }

    private static boolean isForbidden(int ch) {
        int type = Character.getType(ch);
        return Character.isISOControl(ch) || type == Character.FORMAT || type == Character.LINE_SEPARATOR
                || type == Character.PARAGRAPH_SEPARATOR;
    }

    private static void matchDish(String input, Qualifiers prefix, Set<PairingFood> matches) {
        String exact = DISHES.get(input);
        if (exact != null) {
            // 등록된 복합 음식명은 한 어휘로 취급한다. 예를 들어 크림 파스타는 파스타와 별개의 음식명이다.
            add(exact, prefix, PLAIN, matches);
            return;
        }
        DISHES.forEach((alias, dish) -> {
            if (input.startsWith(alias)) {
                addQualified(dish, input.substring(alias.length()).stripLeading(), prefix, matches);
            }
            if (input.endsWith(" " + alias)) {
                addQualified(dish, input.substring(0, input.length() - alias.length() - 1), prefix, matches);
            }
        });
    }

    private static void addQualified(String dish, String expression, Qualifiers prefix, Set<PairingFood> matches) {
        for (Qualifiers qualifier : QUALIFIERS.getOrDefault(expression, Set.of())) {
            add(dish, prefix, qualifier, matches);
        }
    }

    private static void add(String dish, Qualifiers prefix, Qualifiers suffix, Set<PairingFood> matches) {
        if (!prefix.preparation().isEmpty() && !suffix.preparation().isEmpty()
                || !prefix.seasoning().isEmpty() && !suffix.seasoning().isEmpty()) return;
        String preparation = prefix.preparation().isEmpty() ? suffix.preparation() : prefix.preparation();
        String seasoning = prefix.seasoning().isEmpty() ? suffix.seasoning() : prefix.seasoning();
        // 닭꼬치의 기본 구이는 음식명에 내포된다. 숯불과 같은 별도 조리 정보는 보존한다.
        if ("야키토리".equals(dish) && "구이".equals(preparation)) preparation = "";
        if ("생선".equals(dish) && "회".equals(preparation)) {
            dish = "사시미";
            preparation = "";
        }
        matches.add(new PairingFood(dish, preparation, seasoning));
    }

    private static Map<String, Set<Qualifiers>> qualifiers() {
        Map<String, Set<Qualifiers>> forms = new HashMap<>();
        METHODS.forEach((form, method) -> register(forms, form, new Qualifiers(method, "")));
        SEASONINGS.forEach((form, seasoning) -> register(forms, form, new Qualifiers("", seasoning)));
        METHODS.forEach((methodForm, method) -> SEASONINGS.forEach((seasoningForm, seasoning) -> {
            var value = new Qualifiers(method, seasoning);
            register(forms, methodForm + " " + seasoningForm, value);
            register(forms, seasoningForm + " " + methodForm, value);
        }));
        register(forms, "소금구이", new Qualifiers("구이", "소금"));
        register(forms, "타레구이", new Qualifiers("구이", "타레"));
        register(forms, "간장조림", new Qualifiers("조림", "간장"));
        forms.replaceAll((form, meanings) -> Set.copyOf(meanings));
        return Map.copyOf(forms);
    }

    private static void register(Map<String, Set<Qualifiers>> forms, String form, Qualifiers meaning) {
        forms.computeIfAbsent(form, unused -> new HashSet<>()).add(meaning);
    }

    private static Map<String, Qualifiers> seasonedPrefixes() {
        Map<String, Qualifiers> forms = new HashMap<>();
        SEASONINGS.forEach((form, seasoning) -> {
            int finalSound = (form.charAt(form.length() - 1) - '가') % 28;
            String object = finalSound == 0 ? "를" : "을";
            String instrument = finalSound == 0 || finalSound == 8 ? "로" : "으로";
            forms.put(form + object + " 곁들인 ", new Qualifiers("", seasoning));
            forms.put(form + object + " 입힌 ", new Qualifiers("", seasoning));
            forms.put(form + instrument + " 간한 ", new Qualifiers("", seasoning));
            forms.put(form + instrument + " 구운 ", new Qualifiers("구이", seasoning));
            forms.put(form + "에 조린 ", new Qualifiers("조림", seasoning));
        });
        return Map.copyOf(forms);
    }

    private static Map<String, String> vocabulary(String... entries) {
        Map<String, String> terms = new HashMap<>();
        for (String entry : entries) {
            String[] aliases = entry.split("\\|");
            for (String alias : aliases) {
                if (terms.putIfAbsent(alias, aliases[0]) != null) throw new IllegalStateException("중복 음식 어휘");
            }
        }
        return Map.copyOf(terms);
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "음식 한 가지의 이름과 조리법 또는 양념만 입력해 주세요. 예: 소금으로 구운 닭꼬치, 유자 폰즈를 곁들인 방어회. 이 요청은 크레딧이 차감되지 않았어요.");
    }

    public String display() {
        return String.join(" ", name, preparation, seasoning).replaceAll(" +", " ").strip();
    }
}
