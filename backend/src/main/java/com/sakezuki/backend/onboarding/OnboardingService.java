package com.sakezuki.backend.onboarding;

import com.sakezuki.backend.recommend.examples.PublicRecommendationExamples;
import com.sakezuki.backend.recommend.examples.PublicRecommendationExamples.Example;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class OnboardingService {
    enum Stage { OPTIONAL, PROFILE, PREFERENCES, EXPERIENCE, VERIFICATION_PENDING, COMPLETE }
    public enum Taste { SWEET, DRY, UMAMI, NONE, UNSURE }
    enum Purpose { PAIRING, EXPLORING, NONE, UNSURE }

    record ProfileInput(Long version, String displayName) {}
    record PreferencesInput(Long version, String taste, String purpose, Boolean personalization) {}
    record StartInput(Long version, String exampleSlug) {}
    record FinishInput(Long version, String experienceId, String exampleVersion) {}
    record Experience(String id, String version, Example example) {}
    record State(Stage stage, long version, String suggestedName, String displayName, Taste taste,
                 Purpose purpose, boolean personalization, Experience experience, boolean experienceRefreshRequired) {}

    private record Member(long no, String name, boolean cohort) {}
    private record Progress(Stage stage, long version, String name, Taste taste, Purpose purpose,
                            boolean personalization, String entry, String slug, String kind, String digest,
                            Long started, Long completed) {}

    private static final long EXPERIENCE_SECONDS = 1800;
    private final JdbcTemplate db;
    private final PublicRecommendationExamples examples;

    @Value("${recommend.personalization.enabled:false}")
    private boolean personalizationEnabled;

    // Credit reservation holds the same MEMBER lock as the preferences writer.
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Taste recommendationTaste(long memberNo) {
        if (!personalizationEnabled) return null;
        return db.query("""
                SELECT taste FROM MEMBER_ONBOARDING
                WHERE member_no=? AND personalization=TRUE AND taste IN ('SWEET','DRY')
                """, (rs, row) -> Taste.valueOf(rs.getString(1)), memberNo).stream().findFirst().orElse(null);
    }

    public State read(long memberNo) {
        var member = member(memberNo, false);
        return view(member, progress(member));
    }

    @Transactional
    public State profile(long memberNo, ProfileInput input) {
        requireVersion(input.version());
        String name = OnboardingDisplayName.validate(input.displayName());
        var member = member(memberNo, true);
        var current = progress(member);
        if (name.equals(current.name)) return view(member, current);
        checkVersion(input.version(), current);
        create(member, current);
        Stage next = current.stage == Stage.PROFILE ? Stage.PREFERENCES : current.stage;
        db.update("UPDATE MEMBER_ONBOARDING SET display_name=?,stage=?,version=version+1 WHERE member_no=?",
                name, next.name(), member.no);
        return view(member, progress(member));
    }

    @Transactional
    public State preferences(long memberNo, PreferencesInput input) {
        requireVersion(input.version());
        Taste taste;
        Purpose purpose;
        try {
            taste = Taste.valueOf(Objects.requireNonNullElse(input.taste(), ""));
            purpose = Purpose.valueOf(Objects.requireNonNullElse(input.purpose(), ""));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("취향과 이용 목적을 확인해 주세요.");
        }
        if (input.personalization() == null) throw new IllegalArgumentException("개인화 설정을 확인해 주세요.");
        var member = member(memberNo, true);
        var current = progress(member);
        require(current.stage != Stage.PROFILE);
        if (taste == current.taste && purpose == current.purpose
                && input.personalization() == current.personalization) return view(member, current);
        checkVersion(input.version(), current);
        create(member, current);
        Stage next = current.stage == Stage.PREFERENCES ? Stage.EXPERIENCE : current.stage;
        db.update("""
                UPDATE MEMBER_ONBOARDING SET taste=?,purpose=?,personalization=?,stage=?,version=version+1
                WHERE member_no=?
                """, taste.name(), purpose.name(), input.personalization(), next.name(), member.no);
        return view(member, progress(member));
    }

    @Transactional
    public State start(long memberNo, StartInput input) {
        requireVersion(input.version());
        var member = member(memberNo, true);
        var current = progress(member);
        boolean refresh = current.stage == Stage.VERIFICATION_PENDING && !completedEvidence(current);
        require(member.cohort && (current.stage == Stage.EXPERIENCE || refresh));
        var example = examples.find(input.exampleSlug());
        if (!Set.of("SAKE", "FOOD").contains(example.kind()))
            throw new IllegalArgumentException("체험 예시를 확인해 주세요.");
        var existing = experience(current);
        if (existing != null && example.slug().equals(existing.example.slug())) return view(member, current);
        checkVersion(input.version(), current);
        db.update("""
                UPDATE MEMBER_ONBOARDING SET experience_id=?,example_slug=?,example_kind=?,example_version=?,
                    started_epoch=UNIX_TIMESTAMP(),completed_epoch=NULL,stage='EXPERIENCE',version=version+1 WHERE member_no=?
                """, UUID.randomUUID().toString(), example.slug(), example.kind(), examples.version(example), member.no);
        return view(member, progress(member));
    }

    @Transactional
    public State finish(long memberNo, FinishInput input) {
        requireVersion(input.version());
        var member = member(memberNo, true);
        var current = progress(member);
        require(member.cohort && current.entry != null && current.entry.equals(input.experienceId())
                && current.digest.equals(input.exampleVersion()));
        if (current.stage == Stage.VERIFICATION_PENDING && completedEvidence(current)) return view(member, current);
        require(current.stage == Stage.EXPERIENCE && experience(current) != null);
        checkVersion(input.version(), current);
        int changed = db.update("""
                UPDATE MEMBER_ONBOARDING SET stage='VERIFICATION_PENDING',completed_epoch=UNIX_TIMESTAMP(),
                    version=version+1 WHERE member_no=? AND started_epoch > UNIX_TIMESTAMP() - ?
                """, member.no, EXPERIENCE_SECONDS);
        require(changed == 1);
        return view(member, progress(member));
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void requireCreditCompletionEligibility(long memberNo, long version) {
        var member = member(memberNo, true);
        var current = progress(member);
        require(member.cohort && current.stage == Stage.VERIFICATION_PENDING);
        checkVersion(version, current);
        OnboardingDisplayName.validate(current.name);
        require(current.taste != null && current.purpose != null && completedEvidence(current));
    }

    private boolean completedEvidence(Progress current) {
        if (current.entry == null || current.slug == null || current.started == null || current.completed == null
                || current.completed < current.started || current.completed >= current.started + EXPERIENCE_SECONDS)
            return false;
        var example = examples.available(current.slug);
        return example != null && example.kind().equals(current.kind) && examples.version(example).equals(current.digest);
    }

    private Member member(long no, boolean lock) {
        // Lock MEMBER first, including before inserting the first per-member row.
        return db.query("SELECT no,name,onboarding_signup FROM MEMBER WHERE no=? AND status='ACTIVE'"
                        + " AND demo_expires_at_epoch IS NULL" + (lock ? " FOR UPDATE" : ""),
                (rs, row) -> new Member(rs.getLong(1), rs.getString(2), rs.getBoolean(3)), no)
                .stream().findFirst().orElseThrow(() ->
                        new ResponseStatusException(HttpStatus.FORBIDDEN, "이 계정에서는 프로필을 설정할 수 없습니다."));
    }

    private Progress progress(Member member) {
        return db.query("""
                SELECT stage,version,display_name,taste,purpose,personalization,experience_id,example_slug,
                       example_kind,example_version,started_epoch,completed_epoch
                FROM MEMBER_ONBOARDING WHERE member_no=?
                """, (rs, row) -> new Progress(Stage.valueOf(rs.getString(1)), rs.getLong(2), rs.getString(3),
                rs.getString(4) == null ? null : Taste.valueOf(rs.getString(4)),
                rs.getString(5) == null ? null : Purpose.valueOf(rs.getString(5)), rs.getBoolean(6),
                rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10),
                rs.getObject(11, Long.class), rs.getObject(12, Long.class)), member.no)
                .stream().findFirst().orElseGet(() -> new Progress(member.cohort ? Stage.PROFILE : Stage.OPTIONAL,
                        0, null, null, null, false, null, null, null, null, null, null));
    }

    private void create(Member member, Progress current) {
        if (current.version == 0) db.update("INSERT INTO MEMBER_ONBOARDING(member_no,stage) VALUES (?,?)",
                member.no, current.stage.name());
    }

    private State view(Member member, Progress current) {
        return new State(current.stage, current.version, member.name, current.name, current.taste, current.purpose,
                current.personalization, experience(current),
                current.stage == Stage.VERIFICATION_PENDING && !completedEvidence(current));
    }

    private Experience experience(Progress current) {
        if (current.stage != Stage.EXPERIENCE || current.entry == null
                || current.started <= db.queryForObject("SELECT UNIX_TIMESTAMP()", Long.class) - EXPERIENCE_SECONDS) return null;
        var example = examples.available(current.slug);
        return example != null && example.kind().equals(current.kind) && examples.version(example).equals(current.digest)
                ? new Experience(current.entry, current.digest, example) : null;
    }

    private static void requireVersion(Long version) {
        if (version == null || version < 0) throw new IllegalArgumentException("진행 버전을 확인해 주세요.");
    }

    private static void checkVersion(Long supplied, Progress current) {
        if (!Objects.equals(supplied, current.version))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "다른 화면에서 변경됐습니다. 최신 진행을 불러와 주세요.");
    }

    private static void require(boolean allowed) {
        if (!allowed) throw new ResponseStatusException(HttpStatus.CONFLICT, "현재 단계 또는 체험을 확인해 주세요.");
    }
}
