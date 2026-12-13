package com.sakezuki.backend.recommend;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.text.Normalizer;
import java.util.*;

public record PairingFood(String name, String preparation, String seasoning) {
    public static final String VERSION="food-ko-v1";
    private record Term(String label, List<String> aliases) {}

    private static final List<Term> DISHES=List.of(
            term("야키토리","닭꼬치"), term("사시미","생선회","회"), term("초밥","스시"),
            term("생선","생선구이"), term("연어"), term("고등어"), term("장어"),
            term("새우"), term("참치"), term("굴"), term("해산물"), term("튀김","덴푸라","텐푸라"),
            term("치킨","닭튀김"), term("닭고기"), term("삼겹살","지방감 높은 육류","기름진 고기"),
            term("소고기","스테이크"), term("돼지고기"), term("담백한 육류","살코기"), term("두부"),
            term("치즈"), term("크림 파스타","크림파스타"), term("크림 스튜","크림스튜","크림 요리"), term("파스타"), term("카레"), term("라멘","라면"),
            term("김치찌개"), term("떡볶이"), term("스키야키"), term("나베"), term("버섯"), term("감자"));
    private static final List<Term> METHODS=List.of(
            term("구이","구운","숯불"),term("튀김","튀긴"),term("조림","조린"),
            term("찜","찐"),term("회","생"),term("볶음","볶은"));
    private static final List<Term> SEASONINGS=List.of(
            term("소금","소금구이"),term("타레","타레구이"),term("간장","간장 양념","간장 소스","간장소스","간장 기반","간장조림"),
            term("크림소스","크림 소스","크림"),term("매운 양념","매운맛","매운","매콤한"),
            term("단 양념","단맛이 강한 양념","달콤한 양념","달콤한"));

    private static Term term(String label,String... aliases) {
        var all=new ArrayList<>(List.of(aliases));
        all.add(label);
        return new Term(label, List.copyOf(all));
    }

    public static PairingFood parse(String raw) {
        if (raw==null || raw.length()>200 || raw.codePoints().anyMatch(Character::isISOControl)) throw invalid();
        String input=Normalizer.normalize(raw,Normalizer.Form.NFC).strip().replaceAll(" +"," ");
        if (input.equals("생선구이")) return new PairingFood("생선","구이","");
        // 전체가 등록된 음식·조리·양념 조합일 때만 서버의 고정 문구로 바꾼다.
        for (var dish : DISHES) {
            for (String alias : dish.aliases()) {
                if (input.equals(alias)) return new PairingFood(dish.label(),"","");
                if (input.startsWith(alias+" ") || input.endsWith(" "+alias) || input.startsWith(alias)) {
                    String rest=input.startsWith(alias) ? input.substring(alias.length()).strip()
                            : input.substring(0,input.length()-alias.length()).strip();
                    var qualified=qualifiers(dish.label(),rest);
                    if (qualified!=null) return qualified;
                }
            }
        }
        // 일반적으로 음식명으로 쓰이는 붙여쓰기만 명시적으로 지원한다.
        if (input.equals("간장조림") || input.equals("간장 조림") || input.equals("간장 기반 조림"))
            return new PairingFood("간장 조림","","");
        throw invalid();
    }

    private static PairingFood qualifiers(String dish,String rest) {
        for (var method : METHODS) {
            for (String alias : method.aliases()) {
                if (rest.equals(alias)) return new PairingFood(dish,method.label(),"");
                String extra=rest.startsWith(alias+" ") ? rest.substring(alias.length()).strip()
                        : rest.endsWith(" "+alias) ? rest.substring(0,rest.length()-alias.length()).strip() : "";
                if (!extra.isEmpty()) {
                    String seasoning=lookup(SEASONINGS,extra);
                    if (seasoning!=null) return new PairingFood(dish,method.label(),seasoning);
                }
            }
        }
        String seasoning=lookup(SEASONINGS,rest);
        return seasoning==null ? null : new PairingFood(dish,"",seasoning);
    }

    private static String lookup(List<Term> terms,String value) {
        return terms.stream().filter(term->term.aliases().contains(value)).map(Term::label).findFirst().orElse(null);
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "음식명과 조리법 또는 양념만 입력해 주세요. 예: 야키토리 소금, 생선 구이, 치즈 크림소스");
    }

    public String display() {
        return String.join(" ", name, preparation, seasoning).replaceAll(" +"," ").strip();
    }
}
