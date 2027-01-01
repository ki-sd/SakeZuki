package com.sakezuki.backend.recommend.service;

import com.sakezuki.backend.onboarding.OnboardingService.Taste;
import com.sakezuki.backend.recommend.CandidateRecommendationPolicy;
import com.sakezuki.backend.recommend.PairingFood;
import com.sakezuki.backend.recommend.dto.*;
import com.sakezuki.backend.recommend.mapper.RecommendMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.sakezuki.backend.recommend.CandidateRecommendationPolicy.INPUT_LIMIT;

@Service @RequiredArgsConstructor @Slf4j
class CandidateRecommendationService {
    private final CandidateRecommendationPolicy policy;
    private final CandidateEvaluationCache cache;
    private final RecommendMapper mapper;
    private final GeminiRecommendService gemini;
    private final GenerationGuard guard;

    private record Usable(List<CandidateRanker.Rated> rated,Map<Long,CandidateSnapshot> snapshots) {}

    SakeRecommendResponse recommend(PairingFood food,Taste taste) {
        long started=System.nanoTime();
        String key=CandidateRecommendationPolicy.digest("SAKE\nko\n"+food.name()+"\n"+food.preparation()+"\n"+food.seasoning());
        Usable usable=usable(cache.fresh(cache.read(key)));
        boolean hit=usable!=null;
        if (!hit) usable=guard.generate(()->usable(cache.fresh(cache.read(key))),()->generate(food,key));
        Map<Long,CandidateSnapshot> snapshots=usable.snapshots();
        Map<Long,CandidateFacts> facts=snapshots.values().stream()
                .collect(Collectors.toMap(CandidateSnapshot::sakeNo,CandidateSnapshot::facts));
        long rankingStarted=System.nanoTime();
        var result=CandidateRanker.rank(usable.rated(),facts,taste,policy.rise());
        long rankingNanos=System.nanoTime()-rankingStarted;
        var recommendations=result.top().stream().map(item->{
            var assessment=item.assessment();
            long id=assessment.sakeNo();
            return snapshots.get(id).display(CandidateRanker.reason(food,assessment,facts.get(id)));
        }).toList();
        log.debug("공용 후보 추천 hit={} 후보={} rankNanos={} totalNanos={}",hit,usable.rated().size(),
                rankingNanos,System.nanoTime()-started);
        return SakeRecommendResponse.builder().food(food.display()).recommendations(recommendations)
                .personalized(result.personalized() ? true : null).build();
    }

    private Usable generate(PairingFood food,String key) {
        var observed=cache.read(key);
        var existing=usable(cache.fresh(observed));
        if (existing!=null) return existing;
        String generation=cache.claim(key,food,observed);
        SakeRecommendCondition condition=structured(gemini.analyzeFood(food.display()));
        var ids=mapper.getSakeRecommendCandidates(condition).stream().limit(INPUT_LIMIT).map(SakeRecommendCandidate::getNo).toList();
        if (ids.size()<3) throw unavailable();
        var facts=facts(ids);
        var offered=ids.stream().map(facts::get).filter(Objects::nonNull).toList();
        if (offered.size()<3) throw unavailable();
        var rated=CandidateRanker.validate(gemini.assessCandidates(food,offered),facts);
        var evaluation=new CandidateEvaluationCache.Evaluation(condition,rated);
        var verified=usable(evaluation);
        if (verified==null || verified.rated().size()!=rated.size()) throw unavailable();
        cache.publish(key,generation,evaluation);
        return verified;
    }

    private Usable usable(CandidateEvaluationCache.Evaluation evaluation) {
        if (evaluation==null || evaluation.candidates()==null || evaluation.candidates().size()<3
                || evaluation.candidates().size()>CandidateRecommendationPolicy.OUTPUT_LIMIT) return null;
        var ids=evaluation.candidates().stream().map(item->item.assessment().sakeNo()).toList();
        // 지문과 표시를 같은 SELECT에서 읽어 캐시 발행이나 순위 계산 뒤의 카탈로그 변경과 섞이지 않게 한다.
        var snapshots=mapper.getCandidateSnapshots(ids).stream()
                .collect(Collectors.toMap(CandidateSnapshot::sakeNo,Function.identity()));
        var valid=evaluation.candidates().stream().filter(item->{
            var row=snapshots.get(item.assessment().sakeNo());
            return row!=null && row.facts().fingerprint().equals(item.fingerprint());
        }).toList();
        // 변경된 상품만 제외하고 세 개 이상의 검증된 평가가 있으면 기존 세대를 재사용한다.
        return valid.size()>=3 ? new Usable(valid,snapshots) : null;
    }

    private Map<Long,CandidateFacts> facts(List<Long> ids) {
        return mapper.getCandidateFacts(ids).stream().collect(Collectors.toMap(CandidateFacts::sakeNo,Function.identity()));
    }

    private static SakeRecommendCondition structured(SakeRecommendCondition input) {
        if (input==null || !range(input.getSakeMeterMin(),input.getSakeMeterMax(),-100,100)
                || !range(input.getAcidityMin(),input.getAcidityMax(),0,20)
                || !range(input.getPolishingRatioMin(),input.getPolishingRatioMax(),1,100)) throw unavailable();
        List<String> types=input.getSakeTypes()==null ? List.of() : input.getSakeTypes().stream().distinct().toList();
        if (types.stream().anyMatch(type->type==null || !CandidateFacts.TYPES.contains(type))) throw unavailable();
        // 검색 조건의 수치와 분류만 캐시한다. 분석 이유의 자유 문장은 폐기한다.
        return new SakeRecommendCondition(types,input.getSakeMeterMin(),input.getSakeMeterMax(),
                input.getAcidityMin(),input.getAcidityMax(),input.getPolishingRatioMin(),input.getPolishingRatioMax(),null);
    }

    private static boolean range(Double min,Double max,double floor,double ceiling) {
        return min==null && max==null || min!=null && max!=null && min>=floor && max<=ceiling && min<=max;
    }

    private static IllegalStateException unavailable() {
        return new IllegalStateException("음식과 어울리는 사케 후보를 충분히 확인하지 못했습니다.");
    }
}
