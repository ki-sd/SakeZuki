package com.sakezuki.backend.recommend.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Builder;
import lombok.Getter;

import java.util.List;

@Getter
@Builder
public class SakeRecommendResponse {
    private String food;
    private List<RecommendedSakeResponse> recommendations;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Boolean personalized;
}
