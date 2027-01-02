# OPS-NEXT-05C 최초 설치 및 V32 등록

대상은 기존 A1-2 Blue/Green 한 대다. PR #98 이후 운영은 V32이고 V33 운영 SQL은 제거된 상태다. 도구는 기존 root 보관 Git·토큰·TLS·드라이버 권한을 재사용한다. 운영에 적용하기 전 설치 도구 자체를 독립 검토하고 승인된 SHA의 파일을 기존 신뢰 절차로 root 전용 위치에 스테이징한다. Jenkins나 SSH receiver에 도구를 등록하지 않는다.

## 운영자 실행 두 단계

기존 관리 창에서 배포·승인·백업·복구가 진행 중이지 않은 시간을 사용한다. `APPROVED_MAIN`은 그 시점에 최신 main이며 이미 실제 활성화된 전체 40자리 SHA다. 아래 스크립트는 검토된 바이트를 예시 보호 경로에 배치한 뒤 로컬 root로 실행한다.

```bash
sudo /usr/bin/python3 -I -B /root/reviewed/install_ops05c.py install --sha "$APPROVED_MAIN"
```

설치는 기존 배포 잠금 → 드라이버 잠금 순으로 비차단 획득한다. 실제 Nginx와 공개 readiness, 원격 main의 성공 검증·발행 증적, 현재 활성 릴리스, V1–V32 Git SQL과 MySQL Flyway 성공 이력·체크섬의 정확한 일치, 설치 파일의 승인 체크섬·root 소유·권한을 확인한다. SQL tree에 V33이 있거나 이력에 실패·누락·초과 버전이 있으면 중단한다. 기존 inspect/backup/fence 역할로 MySQL UUID·TLS·뷰 권한의 지원 범위를 확인한다. 네 설치 파일은 같은 검증된 활성 SHA의 Git blob에서 확보하고 PR #97 승인 바이트의 SHA-256과 각각 비교한다.

설치 성공 후 stdout에는 해시와 버전만 나온다. `/opt/.sakezuki-ops05c/review.json`과 `independent-evidence.json`은 root 전용이다. 이때 기준은 아직 등록되지 않는다.

### 독립 검토 및 승인

PR #96의 이전 수집기는 특정 V33 Git SHA와 교체 전 설치본의 해시를 요구하므로 이번 절차에서 바로 실행할 수 없다. 이 도구는 V32만 조회하고 기존 OPS-NEXT-05C 드라이버의 뷰 검증과 기준 등록 함수를 사용한다. 보호된 증거의 스키마 정의, Flyway 행과 체크섬, 뷰 의존성 및 계정 잠금·권한 조회 결과를 운영자와 검토자가 A1-2에서만 대조한다. 운영 DB에는 스키마나 테스트 객체를 생성하지 않는다.

독립 검토자는 검증된 활성 SHA의 V1–V32 SQL을 같은 MySQL 8.4 패치 버전의 별도 격리 인스턴스에서 재현하거나 승인된 기존 기준과 비교한다. 정확한 Flyway 이력과 `migration_contract.digest(schema(query)["tables"])`를 대조한다. 뷰는 승인된 V32 뷰 정의와 실제 스키마 이름, SQL SECURITY, DEFINER 주체·유효 권한·의존성을 각 항목별로 확인한다. 합성 DEFINER의 권한을 운영 권한 증거로 사용하지 않는다. 운영에서 막 읽은 값만 보고 승인하지 않는다. 기본 역할·외부 의존성 등 기존 지원 범위 밖의 권한은 BLOCKED이며, 계정이나 권한을 변경해 통과시키지 않는다.

독립 검토에서 일치한 경우에만, 검토자가 확인한 64자리 `baseline_sha256`을 승인하고 실행한다.

```bash
sudo /usr/bin/python3 -I -B /root/reviewed/install_ops05c.py enroll \
  --sha "$APPROVED_MAIN" --approved-baseline "$APPROVED_BASELINE_SHA256"
```

승인 대기에는 잠금을 유지하지 않는다. 두 번째 명령이 잠금을 다시 잡고 최신 main·실제 활성 SHA·설치 해시·기존 설정 봉인·증거 파일 무결성과 전체 V32 기준을 재검증한다. 설치 도구가 잠금을 보유한 상태에서 기존 등록 함수로 이어지며 잠금을 중첩 획득하지 않는다. 설치 이후 SHA나 기준이 바뀌면 다시 검증과 승인을 받아야 한다. 기존 드라이버가 등록한 기준의 HMAC과 정확한 Flyway 이력 결합을 재검증한다. 동일 기준의 재실행은 멱등이며, 다른 기준으로 기존 서명을 덮어쓰지 않는다.

증거 공유는 판정, 릴리스 SHA, 파일 또는 기준의 SHA-256, Flyway 버전으로 제한한다. 비공개 증거 원문, 뷰 SQL, 운영 권한 원문, 계정·인증정보, 덤프·업무 데이터는 GitHub·채팅·Jenkins에 게시하지 않는다.

## 원자적 교체와 복구

설치 루트의 보호된 파일들을 같은 파일시스템의 root 전용 세대 디렉터리에 준비한다. 파일 바이트를 바꾸는 대상은 `migration.py`, `migration_driver.py`, `migration_contract.py`, `retention.py` 네 개다. 기존 파일의 승인 해시와 새 파일의 0644·root 소유를 점검한다. 복구 저널을 먼저 내구화하고 Linux의 `renameat2(RENAME_EXCHANGE)`를 사용해 디렉터리를 한 번에 교체한다. 이전 실행기 전체는 보호된 세대 디렉터리에 남는다. Linux 또는 설치 파일시스템이 이 교환을 지원하지 않으면 개별 교체로 우회하지 않는다. 신뢰 경로 안의 심볼릭 링크·다른 마운트·보호되지 않은 파일은 중단 대상으로 처리한다.

일반 실패·종료 시 이전 방향으로 교환하고 체크섬을 검증한다. SIGKILL 또는 호스트 재시작 후에는 다음 실행에서 저널, 기존·신규 디렉터리 inode, 네 파일의 해시를 확인해 이전 실행기로 복구하고 일단 종료한다. 명시적으로 확인하려면 다음 명령을 사용한다.

```bash
sudo /usr/bin/python3 -I -B /root/reviewed/install_ops05c.py recover
```

동시 작업·승인 대기·복구 표식·알 수 없는 설치 상태에서는 중단한다. 오류 후 저널이나 보호된 백업을 임의로 삭제하지 않는다. 복구가 끝난 뒤 동일 릴리스를 다시 점검하고 설치한다. DB 쓰기, 슬롯·서비스 재시작, 설정 변경과 자동 기준 승인은 설치 작업에 포함되지 않는다.

## 검증 범위

기존 CI와 OPS-NEXT-05C Docker QA가 마이그레이션과 권한 동작을 검증한다. 설치기 표적 검증은 임시 파일시스템의 실제 원자 교체와 합성 드라이버를 사용한다. 제어 흐름, 바이트 보존, 중단 복구와 승인 불일치 차단을 순서대로 검사한다.

```bash
python3 -B deploy/blue-green/test_migration_driver.py
```

운영 A1-2의 파일시스템 교환, 실제 설치 체크섬·소유권, 운영 V32 기준과 DEFINER 유효 권한, 최초 등록은 승인된 작업에서 확인할 항목이다. 이번에는 V33과 QUALITY-03A를 복원하지 않는다.
