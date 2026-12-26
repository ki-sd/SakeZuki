package com.sakezuki.backend.ugc;

import java.net.URI;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@Transactional(readOnly = true)
class AdminImageRightsReadController {
    private static final Set<String> STATES = Set.of("", "PUBLIC", "STOPPED", "NOT_PUBLIC", "PRIVATE", "UNKNOWN", "NONE");
    private static final Set<String> SOURCES = Set.of("", "ADMIN", "USER_SUBMISSION", "BREWERY_OFFICIAL", "SAKE_GUIDE", "LEGACY", "NONE");

    private final AdminSakeMapper catalog;
    private final AdminReviewAccess access;
    private final ReviewImagePolicy policy;
    private final JdbcClient sql;

    record Page(List<AdminSakeMapper.RightsItem> items, Long next, List<String> regions) {}
    record Event(String decision, String scope, String policy, String reason, boolean hasEvidence,
                 LocalDateTime occurredAt, LocalDateTime validFrom, LocalDateTime validUntil) {}
    record Detail(AdminSakeMapper.RightsItem item, String sourceHost, List<Event> events) {}

    @GetMapping("/api/admin/sakes/image-rights")
    ResponseEntity<Page> list(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "") String q,
                              @RequestParam(defaultValue = "") String region, @RequestParam(required = false) Boolean image,
                              @RequestParam(defaultValue = "") String state, @RequestParam(defaultValue = "") String source,
                              @RequestParam(defaultValue = "0") long after) {
        requireAccess(jwt);
        if (q.length() > 100 || region.length() > 100 || after < 0 || !STATES.contains(state) || !SOURCES.contains(source))
            throw SubmissionInput.invalid("filter");
        var rows = catalog.rightsList(q.strip(), AdminSakeService.searchNumber(q), region, image, after, source, state);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Page(rows.stream().limit(20).toList(), rows.size() > 20 ? rows.get(19).no() : null, catalog.regions()));
    }

    @GetMapping("/api/admin/sakes/{no}/image-rights")
    ResponseEntity<Detail> detail(@AuthenticationPrincipal Jwt jwt, @PathVariable long no) {
        requireAccess(jwt);
        var item = catalog.rightsItem(no);
        if (item == null) throw SubmissionErrors.error(404, "상품을 찾을 수 없습니다.");
        // 출처 URL의 경로와 쿼리, 권리 근거 원문, 작성자 식별자는 응답에 포함하지 않는다.
        var sourceHost = sql.sql("""
                SELECT j.source_url FROM SAKE_IMAGE h JOIN SAKE_IMAGE_CHANGE_JOB j ON j.id=h.asset_id
                WHERE h.sake_no=:no AND h.is_primary AND j.source_url IS NOT NULL
                  AND h.id=COALESCE((SELECT current_link.id FROM SAKE_IMAGE current_link WHERE current_link.active_primary_sake=:no),
                      (SELECT MAX(last_link.id) FROM SAKE_IMAGE last_link WHERE last_link.sake_no=:no AND last_link.is_primary))
                """).param("no", no).query(String.class).optional().map(URI::create).map(URI::getHost).orElse(null);
        var events = sql.sql("""
                SELECT decision,scope,policy,reason,has_evidence,occurred_at,valid_from,valid_until FROM (
                    SELECT r.decision,r.scope,r.ugc_policy_version policy,NULL AS reason,
                           NULLIF(TRIM(r.evidence_ref),'') IS NOT NULL AS has_evidence,
                           r.decided_at occurred_at,r.valid_from,r.valid_until,r.id seq
                    FROM IMAGE_RIGHTS_EVENT r
                    WHERE EXISTS(SELECT 1 FROM SAKE_IMAGE h JOIN IMAGE_ASSET a ON a.id=h.asset_id
                        WHERE h.sake_no=:no AND (h.asset_id=r.asset_id OR a.ugc_root_asset_id=r.asset_id))
                    UNION ALL
                    SELECT 'STOPPED','PRODUCT',NULL,x.reason_code,FALSE,x.stopped_at,NULL,NULL,0
                    FROM UGC_IMAGE_STOP x WHERE x.sake_no=:no
                    UNION ALL
                    SELECT 'STOPPED','ROOT',NULL,x.reason_code,FALSE,x.stopped_at,NULL,NULL,0
                    FROM UGC_IMAGE_STOP x WHERE x.sake_no=0 AND EXISTS (
                        SELECT 1 FROM SAKE_IMAGE h JOIN IMAGE_ASSET a ON a.id=h.asset_id
                        WHERE h.sake_no=:no AND x.root_or_asset=COALESCE(a.ugc_root_asset_id,a.id))
                    UNION ALL
                    SELECT 'REMOVED','PRODUCT',NULL,NULL,FALSE,j.created_at,NULL,NULL,0
                    FROM SAKE_IMAGE_CHANGE_JOB j WHERE j.sake_no=:no AND j.state='REMOVED'
                ) events ORDER BY occurred_at DESC,seq DESC,scope,decision LIMIT 30
                """).param("no", no).query((rs,n) -> new Event(rs.getString(1),rs.getString(2),rs.getString(3),
                rs.getString(4),rs.getBoolean(5),rs.getObject(6,LocalDateTime.class),rs.getObject(7,LocalDateTime.class),
                rs.getObject(8,LocalDateTime.class))).list();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Detail(item, sourceHost, events));
    }

    private void requireAccess(Jwt jwt) {
        access.requireCurrent(Long.parseLong(jwt.getSubject()));
        policy.require();
    }
}
