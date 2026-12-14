"""Validate a private operator approval document before evaluating outbound eligibility."""
import json
import re

ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent"
MODEL = "gemini-3.5-flash-lite"
PRICING_DATE = "2026-12-14"
LIMITS = {
    "generateContentAttempts": 16,
    "countTokensAttempts": 0,
    "inputTokensPerCall": 12000,
    "outputAndThinkingTokensPerCall": 2048,
    "timeoutSeconds": 20,
    "automaticRetries": 0,
    "costLimitNanoUsd": 150_000_000,
}
RATE = {"inputNanoUsd": 300, "cachedInputNanoUsd": 30, "outputNanoUsd": 2500}


def unique_fields(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate approval field")
        result[key] = value
    return result


def read_approval(path):
    with path.open("rb") as approval:
        content = approval.read(16 * 1024 + 1)
    if len(content) > 16 * 1024:
        raise ValueError("Approval document is oversized")
    try:
        return json.loads(content, object_pairs_hook=unique_fields)
    except (ValueError, UnicodeError):
        raise ValueError("Malformed approval document") from None


def expected_approval(manifest):
    return {
        "mode": "LIVE",
        **{key: manifest[key] for key in ("runId", "codeSha", "fixtureSha256", "foodInputSha256")},
        "endpoint": ENDPOINT,
        "model": MODEL,
        "modelOptions": {"temperature": 0.4, "thinkingLevel": "MINIMAL", "candidateCount": 1},
        "serviceTier": "standard",
        "pricingReviewDate": PRICING_DATE,
        "rate": RATE,
        "limits": LIMITS,
    }


def verify_approval(approval, manifest):
    expected = expected_approval(manifest)
    references = ("userApproval", "dataProcessingReview", "catalogTransferReview", "projectReview", "qaReview")
    if not isinstance(approval, dict) or set(approval) != set(expected).union(references):
        raise ValueError("Missing or unexpected LIVE approval fields")
    # JSON 직렬화 비교로 boolean과 정수의 동등 비교를 허용하지 않는다.
    for key, value in expected.items():
        if json.dumps(approval[key], sort_keys=True) != json.dumps(value, sort_keys=True):
            raise ValueError(f"LIVE approval does not match {key}")
    for key in references:
        reference = approval[key]
        if not isinstance(reference, str) or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._/-]{2,119}", reference):
            raise ValueError(f"Missing valid {key} reference")


def stop_before_live(approval_path, manifest):
    if approval_path is None:
        raise ValueError("LIVE requires a private operator approval document")
    verify_approval(read_approval(approval_path), manifest)
    # 임의의 승인 문서나 키가 있어도 아직 검증하지 못한 공급자 계약과 egress를 활성화할 수 없다.
    raise ValueError("LIVE blocked: exact input tokens, output plus thinking bound, and restricted egress are unverified")
