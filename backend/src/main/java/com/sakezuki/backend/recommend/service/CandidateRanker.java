package com.sakezuki.backend.recommend.service;

import com.sakezuki.backend.onboarding.OnboardingService.Taste;
import com.sakezuki.backend.recommend.PairingFood;
import com.sakezuki.backend.recommend.dto.CandidateAssessment;
import com.sakezuki.backend.recommend.dto.CandidateFacts;

import java.util.*;

import static com.sakezuki.backend.recommend.CandidateRecommendationPolicy.OUTPUT_LIMIT;

final class CandidateRanker {
    record Rated(CandidateAssessment assessment,String fingerprint) {}
    record Ranked(List<Rated> top,boolean personalized) {}

    static List<Rated> validate(List<CandidateAssessment> response,Map<Long,CandidateFacts> candidates) {
        if (response==null || response.size()<3 || response.size()>Math.min(candidates.size(),OUTPUT_LIMIT))
            throw invalid();
        var seen=new HashSet<Long>();
        var ranks=new EnumMap<CandidateAssessment.Grade,Set<Integer>>(CandidateAssessment.Grade.class);
        var rated=new ArrayList<Rated>();
        for (var item : response) {
            if (item==null || item.sakeNo()==null || !seen.add(item.sakeNo()) || item.grade()==null
                    || item.rank()==null || item.rank()<1 || item.rank()>OUTPUT_LIMIT || item.reason()==null
                    || item.evidence()==null || item.evidence().size()>CandidateFacts.Evidence.values().length)
                throw invalid();
            CandidateFacts facts=candidates.get(item.sakeNo());
            if (facts==null || item.evidence().stream().anyMatch(ref->ref==null || !facts.has(ref))
                    || item.evidence().stream().distinct().count()!=item.evidence().size()
                    || !ranks.computeIfAbsent(item.grade(),ignored->new HashSet<>()).add(item.rank()))
                throw invalid();
            rated.add(new Rated(item,facts.fingerprint()));
        }
        for (var inGrade : ranks.values()) {
            if (Collections.max(inGrade)!=inGrade.size()) throw invalid();
        }
        return List.copyOf(rated);
    }

    static Ranked rank(List<Rated> valid,Map<Long,CandidateFacts> facts,Taste taste,int maxRise) {
        var ordered=new ArrayList<>(valid);
        ordered.sort(Comparator.comparing((Rated item)->item.assessment().grade())
                .thenComparing(item->item.assessment().rank())
                .thenComparing(Comparator.comparingInt((Rated item)->item.assessment().evidence().size()).reversed())
                .thenComparing(item->item.assessment().sakeNo()));
        var base=List.copyOf(ordered.subList(0,3));
        if (taste==Taste.SWEET || taste==Taste.DRY) {
            var original=List.copyOf(ordered);
            for (int initial=1;initial<Math.min(original.size(),3+maxRise);initial++) {
                var item=original.get(initial);
                var evidence=facts.get(item.assessment().sakeNo()).taste();
                if (!PersonalizedSakeOrder.hasEvidence(evidence) || !PersonalizedSakeOrder.matches(evidence,taste)) continue;
                int index=ordered.indexOf(item);
                // 최초 기본 순위 기준으로 상승 폭을 제한한다. 근거가 없는 후보의 순서는 보호한다.
                while (index>Math.max(0,initial-maxRise)) {
                    var previous=ordered.get(index-1);
                    var previousEvidence=facts.get(previous.assessment().sakeNo()).taste();
                    if (previous.assessment().grade()!=item.assessment().grade()
                            || !PersonalizedSakeOrder.hasEvidence(previousEvidence)
                            || PersonalizedSakeOrder.matches(previousEvidence,taste)) break;
                    Collections.swap(ordered,index,index-1);
                    index--;
                }
            }
        }
        var top=List.copyOf(ordered.subList(0,3));
        return new Ranked(top,!top.equals(base));
    }

    static String reason(PairingFood food,CandidateAssessment item,CandidateFacts facts) {
        String pairing=switch(item.reason()) {
            case FAT -> "기름진 한입 뒤에 곁들여 입안을 정돈하는 조합이에요.";
            case SALT -> "간이 있는 한입과 번갈아 곁들여 짠맛의 여운을 조절해 보세요.";
            case SAUCE -> "소스를 곁들인 한입과 함께 맛보며 양념과 사케의 균형을 살펴보기 좋아요.";
            case UMAMI -> "음식의 감칠맛이 남을 때 사케를 곁들여 여운을 이어가는 조합이에요.";
            case TEXTURE -> "음식의 질감이 또렷하게 느껴지도록 한입씩 번갈아 즐겨 보세요.";
        };
        if (item.evidence().isEmpty()) return food.display()+"에 "+pairing;
        String detail=item.evidence().stream().map(ref->switch(ref) {
            case STYLE -> "특정명칭 "+facts.describe(ref);
            case ACIDITY -> "산도 "+facts.describe(ref);
            case METER -> "일본주도 "+facts.describe(ref);
            case POLISHING -> "정미보합 "+facts.describe(ref)+"%";
        }).collect(java.util.stream.Collectors.joining(", "));
        return food.display()+"에 곁들일 사케를 고를 때 "+detail+"을 참고했어요. "+pairing;
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("후보 평가의 형식 또는 카탈로그 근거를 확인할 수 없습니다.");
    }
}
