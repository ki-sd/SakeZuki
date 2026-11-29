import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import vm from "node:vm";
import ts from "typescript";

function load(path, require) {
    const body = readFileSync(new URL(path, import.meta.url), "utf8");
    const { outputText } = ts.transpileModule(body, { compilerOptions: { module: ts.ModuleKind.CommonJS } });
    const exports = {};
    vm.runInNewContext(outputText, { exports, require, crypto });
    return exports;
}

const dates = load("../commons/submission-date.ts");
const rules = load("../components/admin/review-state.ts", () => dates);

test("review state and image work state are independent", () => {
    assert.equal(rules.reviewLabels.PENDING, "검수 대기");
    assert.equal(rules.jobLabels.PROCESSING, "이미지 승격 중");
    assert.equal(rules.reviewActions("PENDING", false).edit, true);
    assert.equal(rules.reviewActions("PENDING", true, "PROCESSING", true).edit, false);
    assert.equal(rules.reviewActions("APPROVED", false, "COMPLETED", true).cancel, false);
});

test("only original requester can retry and any admin can cancel active work", () => {
    assert.equal(rules.reviewActions("PENDING", true, "RETRYABLE_FAILURE", false).retry, false);
    assert.equal(rules.reviewActions("PENDING", true, "RETRYABLE_FAILURE", true).retry, true);
    assert.equal(rules.reviewActions("PENDING", true, "RETRYABLE_FAILURE", false).cancel, true);
    assert.equal(rules.reviewActions("PENDING", false, "REQUIRES_REVIEW", true).cancel, false);
});

test("active job polling backs off and stops at terminal states", () => {
    assert.equal(rules.jobInterval("PENDING", 0), 5000);
    assert.equal(rules.jobInterval("RETRYABLE_FAILURE", 1), 10000);
    assert.equal(rules.jobInterval("PROCESSING", 12), 40000);
    for (const state of [undefined, "COMPLETED", "REQUIRES_REVIEW", "CANCELLED"])
        assert.equal(rules.jobInterval(state, 0), false);
});

test("UTC rights input rejects calendar rollovers and invalid offsets", () => {
    assert.equal(rules.rightsUtc("2026-11-29T07:30"), "2026-11-29T07:30:00.000Z");
    for (const value of ["2026-02-29T07:30", "2026-11-29T24:00", "2026-11-29T07:30+09:00", "0999-12-01T00:00", ""])
        assert.equal(rules.rightsUtc(value), null);
});

test("review comparison distinguishes zero, null, empty values, and ranges", () => {
    assert.equal(rules.displayValue({ min: 0 }), "0");
    assert.equal(rules.displayValue({ min: 0, max: 0 }), "0 ~ 0");
    assert.equal(rules.displayValue(null), "미입력");
    assert.equal(rules.displayValue(""), "빈 문자열");
    assert.equal(rules.hasChanged(null, 0), true);
    assert.equal(rules.hasChanged("", null), true);
    assert.equal(rules.hasChanged({ min: 0 }, { min: 0, max: 0 }), true);
    assert.equal(rules.hasChanged(false, "아니요"), true);
    assert.equal(rules.hasChanged(null, undefined), false);
});

test("a retry preserves the original serialized body and key after draft edits", () => {
    const input = { expectedVersion: 2, revisionNo: 3, identityConfirmed: true, reason: "검수" };
    const write = rules.keyedWrite("/approvals", input);
    input.reason = "다른 요청";
    assert.equal(JSON.parse(write.body).reason, "검수");
    const newWrite = rules.keyedWrite("/approvals", input);
    assert.notEqual(newWrite.key, write.key);
    assert.notEqual(newWrite.body, write.body);
    assert.equal(rules.sameReview({ version: 2, jobId: 1 }, 2, 1), true);
    assert.equal(rules.sameReview({ version: 2, jobId: 1 }, 3, 1), false);
    assert.equal(rules.sameReview({ version: 2, jobId: 1 }, 2, 2), false);
});
