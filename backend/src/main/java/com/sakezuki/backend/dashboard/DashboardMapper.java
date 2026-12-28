package com.sakezuki.backend.dashboard;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
interface DashboardMapper {
    record Members(long total, long active, long onboarded) {}
    record AccountMix(long general, long available, long onboarded, long suspended, long classifiedGeneral, long operations, long tests,
                      long unclassified, long demos, long allSuspended, long withdrawn) {}
    record Catalog(long total, long breweries, long withImage, long withoutImage) {}
    record Credits(long issued, long spent, long expired, long valid) {}
    record Reviews(long pending, long revision, long approved, long rejected) {}
    record Signups(int dayIndex, long amount) {}
    record Requests(int dayIndex, long total, long completed, long failed) {}

    Members members();
    AccountMix accountMix();
    Catalog catalog();
    Credits credits(@Param("now") long now, @Param("general") boolean general);
    Reviews reviews();
    List<Signups> signups(@Param("start") long start, @Param("now") long now, @Param("general") boolean general);
    List<Requests> requests(@Param("start") long start, @Param("now") long now, @Param("cohort") String cohort);
}
