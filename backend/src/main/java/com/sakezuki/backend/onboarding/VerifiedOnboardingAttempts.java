package com.sakezuki.backend.onboarding;

import java.util.UUID;

/**
 * AUTH-NEXT-06 server-side adapter. The implementation must use the caller's database transaction.
 * It must atomically consume only an unconsumed, current, purpose-bound verified attempt belonging
 * to the member and progress version. It must enforce the approved verification provider and expiry checks, and return
 * false if any check fails. Production has no implementation in AUTH-NEXT-05.
 */
public interface VerifiedOnboardingAttempts {
    boolean consume(long memberNo, UUID attemptId, long progressVersion);
}
