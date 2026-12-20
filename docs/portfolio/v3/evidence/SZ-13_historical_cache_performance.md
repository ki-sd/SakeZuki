# SZ-13 Historical Cache Performance

[데이터](../source/SZ-13_historical_cache_performance.json) · [SVG](../rendered/svg/SZ-13_historical_cache_performance.svg) · [PNG](../rendered/png/SZ-13_historical_cache_performance.png)

Batch 7 제작 지시에서 확정한 동일 요청의 과거 두 관측값을 사용했다. Cache Miss 31,449 ms, Cache Hit 89 ms다. 비율은 `31,449 ÷ 89 = 353.3595…`, 감소율은 `(31,449 − 89) ÷ 31,449 × 100 = 99.7170…%`다. 0부터 시작하는 공통 선형 축에 두 막대를 표시하고 작은 값은 텍스트로 직접 읽을 수 있게 했다.

측정 시점, 표본 수, 환경, 모델 및 세부 요청은 확인되지 않았다. 관측값의 적용 범위는 과거 동일 요청 한 쌍이다. 현행 SZ-05 후보 캐시의 성능, 평균, p95와 SLA는 이 자료에서 산정할 수 없다. 신규 측정을 수행하지 않았다.

## 재현

docs/portfolio/v3에서 실행한다. Python 표준 라이브러리로 SVG를 만들고 기존 Cloud Playwright와 Chromium으로 PNG를 캡처한다.

```bash
python3 source/render_batch07_visuals.py
export NODE_PATH=/opt/codex/runtimes/codex-primary-runtime/dependencies/node/node_modules
node source/render_batch07_png.cjs
```
