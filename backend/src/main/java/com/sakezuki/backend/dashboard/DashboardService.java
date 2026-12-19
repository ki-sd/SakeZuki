package com.sakezuki.backend.dashboard;

import com.sakezuki.backend.ugc.AdminReviewAccess;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
class DashboardService {
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private final AdminReviewAccess access;
    private final DashboardMapper mapper;
    private final Clock clock;

    record Day(LocalDate date, long signups, long requests) {}
    record Period(long today, long last7, long last30) {}
    record Report(long asOfEpoch, DashboardMapper.Members members, DashboardMapper.Catalog catalog,
                  DashboardMapper.Credits credits, DashboardMapper.Reviews reviews,
                  Period signups, Period requests, long completed30, long failed30, List<Day> days) {}

    // 권한과 각 영역의 합계를 같은 MySQL 스냅샷에서 조회한다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Report read(long actor) {
        access.requireCurrent(actor);
        var instant = clock.instant();
        long now = instant.getEpochSecond();
        LocalDate first = instant.atZone(KST).toLocalDate().minusDays(29);
        long start = first.atStartOfDay(KST).toEpochSecond();
        long[] signups = new long[30];
        long[] requests = new long[30];
        long completed = 0;
        long failed = 0;
        for (var row : mapper.signups(start, now)) signups[row.dayIndex()] = row.amount();
        for (var row : mapper.requests(start, now)) {
            requests[row.dayIndex()] = row.total();
            completed += row.completed();
            failed += row.failed();
        }
        // 두 추이의 빈 날짜를 함께 채우고 기간 합계도 같은 일별 값에서 계산한다.
        var days = IntStream.range(0, 30).mapToObj(i -> new Day(first.plusDays(i), signups[i], requests[i])).toList();
        return new Report(now, mapper.members(), mapper.catalog(), mapper.credits(now), mapper.reviews(),
                period(signups), period(requests), completed, failed, days);
    }

    private static Period period(long[] values) {
        return new Period(values[29], java.util.Arrays.stream(values, 23, 30).sum(), java.util.Arrays.stream(values).sum());
    }
}
