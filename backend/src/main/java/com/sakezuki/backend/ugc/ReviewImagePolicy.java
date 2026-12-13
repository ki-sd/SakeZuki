package com.sakezuki.backend.ugc;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ReviewImagePolicy {
    static final String DEVELOPMENT = "ugc-dev-v1";
    private final boolean enabled;
    private final String version;
    private final int validDays;

    ReviewImagePolicy(@Value("${ugc.image-review.enabled:false}") boolean enabled,
                      @Value("${ugc.image-review.policy-version:ugc-dev-v1}") String version,
                      @Value("${ugc.image-review.approved-policy:false}") boolean approved,
                      @Value("${ugc.image-review.development:false}") boolean development,
                      @Value("${ugc.image-review.license-valid-days:0}") int validDays) {
        if (enabled && !((DEVELOPMENT.equals(version) && development && !approved)
                || (!version.startsWith("ugc-dev-") && version.matches("[a-z0-9-]{1,32}") && approved && !development))) {
            throw new IllegalStateException("UGC 이미지 검수 정책 승인이 필요합니다.");
        }
        if (validDays<0 || validDays>36500) throw new IllegalArgumentException("invalid UGC license validity");
        this.validDays=validDays;
        this.enabled = enabled;
        this.version = version;
    }

    record Terms(String information, String image, boolean development) {}
    record Presentation(boolean enabled, String policyVersion, Terms terms) {}

    @Value("${ugc.image-review.terms-version:}") private String termsVersion;
    @Value("${ugc.image-review.information-terms:}") private String informationTerms;
    @Value("${ugc.image-review.image-terms:}") private String imageTerms;

    Presentation presentation() {
        if (!enabled()) return new Presentation(false,null,null);
        if (DEVELOPMENT.equals(version)) return new Presentation(true,version,new Terms(
                "제보 정보의 서비스 내 저장·복제·공개와 정보 정정을 허용합니다. 탈퇴 이후에도 유효한 허락 범위에서 계속 이용할 수 있습니다.",
                "첨부 이미지의 서비스 내 저장·복제·공개와 편집·가공을 허용합니다. 탈퇴 이후에도 유효한 허락 범위에서 계속 이용할 수 있습니다.",
                true));
        // 승인한 문구 버전과 쓰기 정책 버전이 맞을 때만 동의 문구를 제공한다.
        var terms=version.equals(termsVersion) && !informationTerms.isBlank() && !imageTerms.isBlank()
                ? new Terms(informationTerms,imageTerms,false) : null;
        return new Presentation(true,version,terms);
    }

    boolean enabled() { return enabled; }
    String version() { return version; }
    int validDays() { return validDays; }
    public String contract() { return "ugc-next-01b:v28:"+(enabled ? version+":"+validDays : "off"); }
    void require() {
        if (!enabled()) throw SubmissionErrors.error(503,"이미지 검수 확장 기능이 비활성화되어 있습니다.");
    }
}
