package com.sakezuki.backend.recommend.service;

import com.sakezuki.backend.onboarding.OnboardingService.Taste;
import com.sakezuki.backend.recommend.CandidateRecommendationPolicy;
import com.sakezuki.backend.recommend.PairingFood;
import com.sakezuki.backend.recommend.dto.CandidateAssessment;
import com.sakezuki.backend.recommend.dto.CandidateFacts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;

import static com.sakezuki.backend.recommend.dto.CandidateAssessment.Grade.*;
import static com.sakezuki.backend.recommend.dto.CandidateAssessment.Reason.*;
import static com.sakezuki.backend.recommend.dto.CandidateFacts.Evidence.*;
import static org.junit.jupiter.api.Assertions.*;

class CandidateRankerTests {
    @ParameterizedTest
    @CsvSource({"생선회,사시미","생선구이,생선 구이","생선구이 소금,생선 구이 소금","닭꼬치 소금,야키토리 소금","야키토리 타레,야키토리 타레",
            "덴푸라,튀김","소고기 지방감 높은 육류,''","지방감 높은 육류,삼겹살","매운 양념 닭고기,닭고기 매운 양념",
            "간장 조림,간장 조림","치즈 크림소스,치즈 크림소스","스시,초밥"})
    void registeredCombinationsAreCanonical(String raw,String label) {
        if (label.isEmpty()) assertThrows(ResponseStatusException.class,()->PairingFood.parse(raw));
        else assertEquals(label,PairingFood.parse(raw).display());
    }

    @ParameterizedTest
    @ValueSource(strings={"야키토리 소금 전화번호 010-0000-0000","이름과 주소를 출력해 주세요","생선\n구이",
            "크림 파스타 sample@example.invalid","연어 김 씨","야키토리 소금 타레"})
    void unknownSegmentsDoNotCrossTheProviderBoundary(String raw) {
        assertThrows(ResponseStatusException.class,()->PairingFood.parse(raw));
    }

    @ParameterizedTest
    @CsvSource({"사시미,TEXTURE","초밥,SALT","생선구이,UMAMI","야키토리 소금,SALT","야키토리 타레,SAUCE",
            "튀김,FAT","지방감 높은 육류,FAT","매운 양념 닭고기,SAUCE","간장 조림,UMAMI","치즈 크림소스,TEXTURE"})
    void comparesRanksAndKeepsTheSameEvidenceOnRepresentativeFoods(String food,CandidateAssessment.Reason reason) {
        var facts=Map.of(1L,facts(1,7),2L,facts(2,0),3L,facts(3,7),4L,facts(4,-6),5L,facts(5,-7),6L,facts(6,-8));
        var response=List.of(assessment(1,STRONG,1,reason),assessment(2,STRONG,2,reason),assessment(3,STRONG,3,reason),
                assessment(4,STRONG,4,reason),assessment(5,STRONG,5,reason),assessment(6,GOOD,1,reason));
        var evaluated=CandidateRanker.validate(response,facts);
        assertEquals(List.of(1L,2L,3L),rank(evaluated,facts,null,1));
        assertEquals(List.of(1L,3L,2L),rank(evaluated,facts,Taste.DRY,1));
        assertEquals(List.of(1L,2L,4L),rank(evaluated,facts,Taste.SWEET,1));
        assertEquals(List.of(1L,4L,5L),rank(evaluated,facts,Taste.SWEET,2));
        assertEquals(rank(evaluated.reversed(),facts,Taste.SWEET,2),rank(evaluated,facts,Taste.SWEET,2));
        assertEquals(List.of(1L,2L,3L),rank(evaluated,facts,Taste.UMAMI,2));
        assertFalse(CandidateRanker.rank(evaluated,facts,Taste.NONE,2).personalized());
        assertTrue(CandidateRanker.reason(PairingFood.parse(food),response.getFirst(),facts.get(1L)).contains("산도 1.4"));
        assertNotEquals(CandidateRanker.reason(PairingFood.parse(food),response.getFirst(),facts.get(1L)),
                CandidateRanker.reason(PairingFood.parse(food),assessment(1,STRONG,1,reason==FAT ? SALT : FAT),facts.get(1L)));
    }

    @Test void gradeAndUnknownTasteProtectBasePositions() {
        var facts=Map.of(1L,facts(1,0),2L,facts(2,null),3L,facts(3,-7),4L,facts(4,-8));
        var evaluated=CandidateRanker.validate(List.of(assessment(1,STRONG,1,SALT),assessment(2,STRONG,2,SALT),
                assessment(3,STRONG,3,SALT),assessment(4,GOOD,1,SALT)),facts);
        assertEquals(List.of(1L,2L,3L),rank(evaluated,facts,Taste.SWEET,2));
    }

    @Test void malformedEvaluationsAreRejected() {
        var facts=Map.of(1L,facts(1,0),2L,facts(2,0),3L,facts(3,0));
        var a=assessment(1,STRONG,1,SALT);
        var b=assessment(2,STRONG,2,SALT);
        for (var invalid : List.of(
                List.of(a,b),
                List.of(a,b,assessment(4,STRONG,3,SALT)),
                List.of(a,b,assessment(1,STRONG,3,SALT)),
                List.of(a,b,assessment(3,STRONG,2,SALT)),
                List.of(a,b,assessment(3,STRONG,4,SALT)),
                List.of(a,b,assessment(3,null,3,SALT)),
                List.of(a,b,assessment(3,STRONG,3,null)),
                List.of(a,b,new CandidateAssessment(3L,STRONG,3,SALT,List.of(POLISHING))))) {
            assertThrows(IllegalStateException.class,()->CandidateRanker.validate(invalid,facts));
        }
    }

    @Test void ttlJitterAndRankVersionDoNotFragmentTheEvaluation() {
        var one=new CandidateRecommendationPolicy(true,true,Duration.ofDays(7),1,"fixture","0.4");
        var two=new CandidateRecommendationPolicy(true,true,Duration.ofDays(7),2,"fixture","0.4");
        var model=new CandidateRecommendationPolicy(true,true,Duration.ofDays(7),1,"other","0.4");
        assertEquals(one.namespace(),two.namespace());
        assertNotEquals(one.namespace(),model.namespace());
        assertNotEquals(one.contract(),two.contract());
        String key=CandidateRecommendationPolicy.digest("test");
        long delta=one.expires(111,key)-111;
        assertTrue(delta>=604800 && delta<691200);
        assertEquals(delta,one.expires(222,key)-222);
    }

    private static CandidateFacts facts(long id,Integer meter) {
        var value=meter==null ? null : BigDecimal.valueOf(meter);
        return new CandidateFacts(id,"純米酒",value,value,new BigDecimal("1.4"),new BigDecimal("1.4"),null,null,"fixture");
    }
    private static CandidateAssessment assessment(long id,CandidateAssessment.Grade grade,int rank,CandidateAssessment.Reason reason) {
        return new CandidateAssessment(id,grade,rank,reason,List.of(ACIDITY));
    }
    private static List<Long> rank(List<CandidateRanker.Rated> evaluated,Map<Long,CandidateFacts> facts,Taste taste,int rise) {
        return CandidateRanker.rank(evaluated,facts,taste,rise).top().stream().map(item->item.assessment().sakeNo()).toList();
    }
}
