"""Check the identity and privacy boundary of the recommendation evaluation artifacts."""
import json
import re
import uuid

CONTACT = re.compile(r"https?://|www\.|[\w.+-]+@[\w.-]+\.[\w-]+|(?:\+\d{1,3}[- ])?\d{2,4}[- ]\d{2,4}[- ]\d{4}|AIza[\w-]{25,}|\bBearer\s+\S+", re.I)
PUBLIC_FIELDS = {"no", "name", "type", "meter", "acidity", "polishing", "reason"}
ARMS = {"LEGACY", "OFF", "SWEET_1", "SWEET_2", "DRY_1", "DRY_2", "WARM"}
SCORING_FIELDS = ["적합성", "사실 오류", "자연스러움", "반복 횟수", "다양성", "취향 반영"]


def index(rows):
    if not isinstance(rows, list):
        raise ValueError("Artifact rows must be an array")
    result = {}
    for row in rows:
        identity = row["id"]
        if str(uuid.UUID(identity)) != identity or identity in result:
            raise ValueError("Duplicate or invalid evaluation ID")
        result[identity] = row
    return result


def verify_artifacts(directory, foods, pilot, unsupported, *, require_complete):
    filenames = ("blind.json", "private-mapping.json", "metrics.json")
    blind, mapping, metrics = (json.loads((directory / name).read_bytes()) for name in filenames)
    if (set(blind) != {"synthetic", "rows", "scoringFields"} or type(blind["synthetic"]) is not bool
            or blind["scoringFields"] != SCORING_FIELDS):
        raise ValueError("Unexpected blind document")
    public = index(blind["rows"])
    private = index(mapping)
    measured = index(metrics["samples"])
    if set(private) != set(measured):
        raise ValueError("Metrics and mapping ID sets differ")
    if set(public) != {identifier for identifier, row in measured.items() if row["status"] == 200}:
        raise ValueError("Blind IDs must match exactly the successful requests")
    observed = set()
    for identity, row in private.items():
        sample = measured[identity]
        if set(row) != {"id", "arm", "phase", "foodId"} or any(row[k] != sample[k] for k in row):
            raise ValueError("Mapping differs from metrics")
        food_id, arm, phase = row["foodId"], row["arm"], row["phase"]
        key = (food_id, arm)
        if key in observed:
            raise ValueError("Repeated evaluation arm")
        observed.add(key)
        if food_id in unsupported:
            if (phase, sample["status"], sample["attempts"]) != ("INPUT_UNSUPPORTED", 400, 0):
                raise ValueError("Unsupported input should be isolated from scored requests")
        elif food_id not in pilot or arm not in ARMS:
            raise ValueError("Unexpected food or evaluation arm")
    for identity, row in public.items():
        if set(row) != {"id", "food", "top"} or row["food"] != foods[private[identity]["foodId"]] or len(row["top"]) != 3:
            raise ValueError("Blind row exposes metadata or is incomplete")
        ids = set()
        for product in row["top"]:
            if (type(product.get("no")) is not int or product["no"] < 1 or product["no"] in ids
                    or type(product.get("reason")) is not str or not product["reason"].strip()
                    or set(product) - PUBLIC_FIELDS or any(v is not None and type(v) not in (str, int, float)
                                                          for v in product.values())):
                raise ValueError("Unexpected fields or products in blind ranking")
            ids.add(product["no"])
        # UUID은 위에서 형식을 검사했다. 연락처 감지는 평가자에게 전달되는 자유 문구에만 적용한다.
        texts = [row["food"], *(value for sake in row["top"] for value in sake.values() if isinstance(value, str))]
        if any(CONTACT.search(value) for value in texts):
            raise ValueError("Contact or credential pattern in blind output")
    planned = {(food, arm) for food in pilot for arm in ARMS}.union((food, "OFF") for food in unsupported)
    if require_complete and (observed != planned or len(public) != len(pilot) * len(ARMS)):
        raise ValueError("Incomplete MOCK comparison")
    quality = {**blind, "rows": [row for row in blind["rows"] if private[row["id"]]["arm"] != "WARM"]}
    report = {"blindRows": len(public), "qualityRows": len(quality["rows"]),
              "warmRows": len(public) - len(quality["rows"]), "mappedRequests": len(private)}
    return report, quality
