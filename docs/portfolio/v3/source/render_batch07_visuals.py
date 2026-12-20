"""Render the two Batch 7 data-driven SVG assets using the Python standard library."""

import json
from html import escape
from pathlib import Path
from textwrap import wrap

ROOT = Path(__file__).resolve().parent.parent
INK = "#142a43"
MUTED = "#425c77"


class Canvas:
    def __init__(self, width, height, title):
        self.parts = [
            f'<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="{height}" '
            f'viewBox="0 0 {width} {height}" role="img" aria-label="{escape(title, quote=True)}">'
        ]
        self.box(0, 0, width, height, "#ffffff")

    def box(self, x, y, w, h, fill, stroke="none", radius=0):
        self.parts.append(
            f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{radius}" '
            f'fill="{fill}" stroke="{stroke}"/>'
        )

    def text(self, x, y, value, size, color=INK, bold=False):
        weight = 700 if bold else 400
        self.parts.append(
            f'<text x="{x}" y="{y}" font-family="DejaVu Sans, sans-serif" '
            f'font-size="{size}" font-weight="{weight}" fill="{color}">{escape(value)}</text>'
        )

    def save(self, stem):
        target = ROOT / "rendered" / "svg" / f"{stem}.svg"
        target.write_text("\n".join([*self.parts, "</svg>", ""]), encoding="utf-8")


def load(stem):
    return json.loads((ROOT / "source" / f"{stem}.json").read_text(encoding="utf-8"))


def performance(stem):
    data = load(stem)
    miss, hit = data["cache_miss"], data["cache_hit"]
    chart = Canvas(1200, 630, "Historical cache response time")
    chart.text(65, 69, data["measurement"].upper(), 22, MUTED, True)
    chart.text(65, 128, "Cache response time", 45, bold=True)
    chart.text(65, 173, data["condition"], 23, MUTED)
    x, width, max_ms = 270, 690, 35000
    for ms in (0, 10000, 20000, 30000):
        tick = x + width * ms / max_ms
        chart.box(tick, 223, 1, 210, "#cad6e2")
        chart.text(tick, 465, f"{ms:,}", 19, MUTED)
    for y, label, value, fill in (
        (247, "Cache Miss", miss, "#46668f"),
        (352, "Cache Hit", hit, "#327b73"),
    ):
        bar = width * value / max_ms
        chart.text(65, y + 41, label, 25, bold=True)
        chart.box(x, y, bar, 62, fill)
        chart.text(x + bar + 16, y + 41, f'{value:,} {data["unit"]}', 28, bold=True)
    chart.text(1010, 465, "Milliseconds", 19, MUTED)
    chart.text(65, 533, f"{miss/hit:.1f}× miss-to-hit ratio  ·  {(1-hit/miss)*100:.2f}% lower response time", 25, bold=True)
    chart.text(65, 579, "Historical comparison only. Current service performance may differ.", 19, MUTED)
    chart.save(stem)


def evidence(stem):
    cards = load(stem)
    image = Canvas(1600, 900, "Test and QA evidence cards")
    image.text(46, 65, "Test & QA Evidence", 41, bold=True)
    image.text(46, 105, "Technical SHA 717f164  ·  CI and independent QA use the listed PR evidence", 20, MUTED)
    for index, card in enumerate(cards):
        x, y = 46 + index % 4 * 382, 146 + index // 4 * 362
        image.box(x, y, 362, 336, "#f5f8fc", "#bacbdc", 14)
        image.text(x + 18, y + 38, card["artifacts"], 17, MUTED, True)
        image.text(x + 18, y + 77, card["title"], 24, bold=True)
        for field, label, top in (("risk", "Risk", 115), ("evidence", "Evidence", 197)):
            image.text(x + 18, y + top, label, 17, MUTED, True)
            for line, text in enumerate(wrap(card[field], 32)):
                image.text(x + 18, y + top + 24 + line * 21, text, 19)
        image.text(x + 18, y + 275, card["result"], 17, "#216158", True)
        for line, text in enumerate(wrap(card["source"], 39)):
            image.text(x + 18, y + 299 + line * 19, text, 15, MUTED)
        image.text(x + 18, y + 321, card["scope"], 14, MUTED)
    image.save(stem)


if __name__ == "__main__":
    performance("SZ-13_historical_cache_performance")
    evidence("SZ-14_test_qa_evidence_cards")
