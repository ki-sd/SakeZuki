package com.sakezuki.backend.credit;

import lombok.Getter;

@Getter
public class CreditApprovalChanged extends RuntimeException {
    private final CreditSummary credits;

    CreditApprovalChanged(CreditSummary credits) {
        super("사용할 크레딧 조건이 바뀌었습니다. 잔액을 확인한 뒤 다시 선택해 주세요.");
        this.credits = credits;
    }
}
