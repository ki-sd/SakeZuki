package com.sakezuki.backend.recommend.service;

import com.sakezuki.backend.onboarding.OnboardingService.Taste;
import com.sakezuki.backend.recommend.dto.FoodRecommendResponse;
import com.sakezuki.backend.recommend.dto.SakeRecommendResponse;

public interface RecommendService {
    public FoodRecommendResponse foodRecommendList(Long sakeNo);
    public SakeRecommendResponse sakeRecommendList(String food);
    public SakeRecommendResponse sakeRecommendList(String food, Taste taste);
}
