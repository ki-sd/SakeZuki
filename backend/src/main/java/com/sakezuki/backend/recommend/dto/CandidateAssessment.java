package com.sakezuki.backend.recommend.dto;

import java.util.List;

public record CandidateAssessment(Long sakeNo, Grade grade, Integer rank, Reason reason, List<CandidateFacts.Evidence> evidence) {
    public enum Grade { STRONG, GOOD }
    public enum Reason { FAT, SALT, SAUCE, UMAMI, TEXTURE }
    public record Response(List<CandidateAssessment> candidates) {}
}
