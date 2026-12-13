package com.sakezuki.backend.recommend.service;

import com.sakezuki.backend.recommend.PairingFood;
import com.sakezuki.backend.recommend.dto.CandidateAssessment;
import com.sakezuki.backend.recommend.dto.CandidateFacts;
import com.sakezuki.backend.recommend.dto.RecommendedFoodResponse;
import com.sakezuki.backend.recommend.dto.SakeRecommendCandidate;
import com.sakezuki.backend.recommend.dto.SakeRecommendCondition;
import com.sakezuki.backend.recommend.dto.SakeRerankItem;
import com.sakezuki.backend.sake.dto.SakeDetailResponse;

import java.util.List;

public interface GeminiRecommendService {
    public List<RecommendedFoodResponse> recommendFood(SakeDetailResponse sake);
    public SakeRecommendCondition analyzeFood(String food);
    List<CandidateAssessment> assessCandidates(PairingFood food, List<CandidateFacts> candidates);
    public List<SakeRerankItem> rerankSake(String food, SakeRecommendCondition condition, List<SakeRecommendCandidate> candidates);
}
