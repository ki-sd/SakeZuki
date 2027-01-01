package com.sakezuki.backend.recommend.service;

import com.sakezuki.backend.onboarding.OnboardingService.Taste;
import com.sakezuki.backend.recommend.RecommendationCondition;
import com.sakezuki.backend.recommend.CandidateRecommendationPolicy;
import com.sakezuki.backend.recommend.PairingFood;
import com.sakezuki.backend.recommend.dto.*;
import com.sakezuki.backend.recommend.mapper.RecommendMapper;
import com.sakezuki.backend.sake.dto.SakeDetailResponse;
import com.sakezuki.backend.sake.service.SakeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import static com.sakezuki.backend.recommend.observation.RecommendationObservation.*;
@Slf4j
@Service
@RequiredArgsConstructor
public class RecommendServiceImpl implements RecommendService {
    private final RecommendMapper rMapper;
    private final SakeService sService;
    private final GeminiRecommendService gService;
    private final GenerationGuard generationGuard;
    private final PersonalizedSakeOrder personalizedOrder;
    private final CandidateRecommendationPolicy candidatePolicy;
    private final CandidateRecommendationService candidateRecommendations;

    // 같은 sakeNo의 추천을 먼저 DB에서 찾는다. 이미 생성된 결과가 있으면 Gemini 호출을 건너뛴다.
    @Override
    public FoodRecommendResponse foodRecommendList(Long sakeNo) {
        if (sakeNo == null || sakeNo < 1) throw new IllegalArgumentException("사케를 선택해 주세요.");
        cache(Cache.NOT_APPLICABLE);
        List<RecommendedFoodResponse> recommends=timed(Stage.CACHE, () -> rMapper.getFoodRecommendList(sakeNo));
        if (!recommends.isEmpty()) reusedLegacy();
        if(recommends.isEmpty()){
            recommends=generationGuard.generate(() -> {
                var cached = timed(Stage.CACHE, () -> rMapper.getFoodRecommendList(sakeNo));
                if (!cached.isEmpty()) reusedLegacy();
                return cached.isEmpty() ? null : cached;
            }, () -> {
            SakeDetailResponse sake=sService.getSakeDetail(sakeNo);
            // DB의 실제 상세 정보를 AI에 전달해 제품 고유 사실을 임의로 만들지 않도록 한다.
            // AI 호출
            var generated=gService.recommendFood(sake);
            // 첫 요청의 결과를 저장해 다음 요청은 같은 음식 추천을 재사용한다.
            // DB 저장
            rMapper.insertFoodRecommend(sakeNo,generated);
            return generated;
            });
        }
        return FoodRecommendResponse.builder()
                .sakeNo(sakeNo)
                .recommends(recommends)
                .build();
    }

    // 음식명은 공백만 정리해 캐시 키로 쓰며, 최초 요청에서만 분석→DB 후보→재선정을 수행한다.
    @Override
    public SakeRecommendResponse sakeRecommendList(String food){
        return sakeRecommendList(food, null);
    }

    @Override
    public SakeRecommendResponse sakeRecommendList(String food, Taste taste) {
        if (candidatePolicy.enabled()) return candidateRecommendations.recommend(PairingFood.parse(food),taste);
        cache(Cache.NOT_APPLICABLE);
        if(food==null || food.isBlank() || food.trim().length()>200){
            throw new IllegalArgumentException("음식명이 비어있습니다.");
        }

        String normalizedFood=food.trim();

        List<RecommendedSakeResponse> recommendations=timed(Stage.CACHE, () -> rMapper.getSakeRecommendList(normalizedFood));
        if (!recommendations.isEmpty()) reusedLegacy();

        log.info("기존 사케 추천 조회: count={}",recommendations.size());

        if(recommendations.isEmpty()){
            recommendations=generationGuard.generate(() -> {
                var cached = timed(Stage.CACHE, () -> rMapper.getSakeRecommendList(normalizedFood));
                if (!cached.isEmpty()) reusedLegacy();
                return cached.isEmpty() ? null : cached;
            }, () -> {
            // Gemini는 후보 검색 조건을 만들고, 실제 후보 제품은 MyBatis가 DB에서 가져온다.
            SakeRecommendCondition condition=gService.analyzeFood(normalizedFood);

            List<SakeRecommendCandidate> candidates=timed(Stage.CANDIDATES, () -> rMapper.getSakeRecommendCandidates(condition));

            log.info("사케 추천 후보 조회: count={}",candidates.size());

            if(candidates.isEmpty()){
                failure(Failure.NO_CANDIDATES);
                throw new IllegalStateException("추천 가능한 사케 후보가 없습니다.");
            }

            // 후보 안에서 고른 식별자와 추천 이유만 저장한다. 응답의 제품 정보는 다시 DB에서 읽는다.
            List<SakeRerankItem> rerankItems=gService.rerankSake(normalizedFood,condition,candidates);

            log.info("Gemini 재선정 결과: count={}",rerankItems.size());

            rMapper.insertSakeRecommend(normalizedFood,rerankItems);

            return rMapper.getSakeRecommendList(normalizedFood);
            });
        }

        if(recommendations.size()!=3){
            throw new IllegalStateException("사케 추천 결과가 3개가 아닙니다.");
        }

        boolean personalized = false;
        if (taste == Taste.SWEET || taste == Taste.DRY) {
            var second = recommendations.get(1);
            var third = recommendations.get(2);
            var evidence = rMapper.getTasteEvidence(second.getNo(), third.getNo());
            if (evidence.size() == 2) {
                var secondEvidence = evidence.getFirst();
                var thirdEvidence = evidence.getLast();
                var conditionHash = RecommendationCondition.of("SAKE", normalizedFood, null).hash();
                personalized = personalizedOrder.promoteThird(conditionHash, taste, secondEvidence, thirdEvidence);
                if (personalized) recommendations = List.of(recommendations.getFirst(), third, second);
            }
        }

        return SakeRecommendResponse.builder()
                .food(normalizedFood)
                .recommendations(recommendations)
                .personalized(personalized ? true : null)
                .build();
    }
}
