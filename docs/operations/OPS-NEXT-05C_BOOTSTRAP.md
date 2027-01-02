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

## OPS-NEXT-05D 혼합 DEFINER 전환

운영자의 기존 A1-2에서 검토된 설치기를 보호된 root 경로에 스테이징한다. 아래 예시 경로는 기존 DBA 클라이언트 파일을 가리킨다. 이 경로와 파일을 사용할 수 있는지 권한 담당자가 먼저 확인한다. CLI는 이미 존재하는 root 소유 0600 일반 파일의 `[client]`, `user`, `password`만 받는다. 기존 DB 네트워크와 TLS VERIFY_IDENTITY를 사용한다. 현재 지원하는 DBA 세션은 직접 부여된 계정 관리·뷰 DDL·권한 위임과 DEFINER 지정 권한을 사전점검으로 증명해야 한다. 지원되는 기존 경로가 없으면 BLOCKED다. Jenkins, runtime, migrator, fence의 권한을 확대하지 않는다.

새 기준의 조회 DEFINER는 `sakezuki_view_definer@localhost`이며 조회용 4개 뷰의 직접 의존 객체에만 SELECT를 갖는다. 쓰기 DEFINER는 `sakezuki_catalog_definer@localhost`이며 `CATALOG_IMAGE_JOB`, `IMAGE_ASSET`, `IMAGE_OBJECT`를 조회하고 이미지 작업자가 실제로 변경하는 열에만 INSERT·UPDATE가 있다. 두 계정은 잠겨 있으며 역할, 전역 권한, DDL, DELETE, GRANT OPTION을 갖지 않는다. 운영에 접속할 수 있는 계정으로 만들지 않는다. 정확한 열과 의존 객체는 `migration_driver.py`의 권한 목록과 일치해야 한다. 네트워크가 없는 복원 컨테이너에서 덤프의 중첩 뷰를 만드는 동안에만 잠긴 DEFINER에 스키마 SELECT를 부여한다. 로드 후 이를 회수하고 정확한 객체·열 권한을 확인한 뒤 리허설과 후보 기동을 진행한다.

### 1. 준비

정상 운영에서 활성 릴리스와 최신 main SHA가 같은지 확인한다. 예시의 두 값은 운영자가 검토한 값으로 지정한다.

```bash
export APPROVED_MAIN='<현재 활성화된 검증 완료 main 전체 SHA>'
export EXISTING_DBA_CNF='/root/reviewed/existing-dba.cnf'
sudo /usr/bin/python3 -I -B /root/reviewed/install_ops05c.py prepare \
  --sha "$APPROVED_MAIN" --dba-defaults "$EXISTING_DBA_CNF"
```

출력은 `transition_sha256`, `expires`, `independent`, `backup_sha256`, `version`이다. 기존 승인 키로 SHA·설정·Flyway·백업과 권한 상태를 결합한다. 기존 V32에서 보호된 백업을 작성해 별도 네트워크의 같은 이름 스키마에 복원한다. 또한 운영 백업과 별개인 빈 MySQL에서 승인된 Git의 V1–V32를 Flyway로 적용·검증하고, 지문이 일치하는 `shared-schema.sql`도 격리 DB에 적용한다. 세션·OAuth·예산 공유 테이블을 포함한 전체 테이블 구조와 목표 뷰 정의·의존성을 비교한다. 준비는 운영 스키마나 계정을 변경하지 않는다.

### 2. 승인한 전환 적용과 설치

준비 결과와 비공개 권한·역전환 증거의 독립 검토 후 만료 전 지문을 입력한다.

```bash
export APPROVED_MAIN='<현재 활성화된 검증 완료 main 전체 SHA>'
export EXISTING_DBA_CNF='/root/reviewed/existing-dba.cnf'
export APPROVED_TRANSITION_SHA256='<독립 검토한 transition_sha256>'
sudo /usr/bin/python3 -I -B /root/reviewed/install_ops05c.py apply \
  --sha "$APPROVED_MAIN" --dba-defaults "$EXISTING_DBA_CNF" \
  --approved-transition "$APPROVED_TRANSITION_SHA256"
```

유지보수, 작업 배수, writer 동결, 최종 보호 백업 이후에만 계정과 뷰를 변경한다. 기존 호출자 ACL은 유지한다. 승인된 대상만 있는지 확인한 뒤 파일시스템 교환으로 실행기를 설치한다. readiness와 공개 HTTPS 확인 후 이전 writer 상태를 복구한 결과를 기록한다. 출력은 `baseline_sha256`, 독립 재현 지문 및 비교 판정이다. 이때 기준은 등록되지 않는다.

### 3. 독립 기준 등록

`/opt/.sakezuki-ops05c/view-independent-comparison.json`의 비교 결과와 기존 `independent-evidence.json`을 보호 경로에서 따로 검토한다. 독립 격리 재현의 V1–V32 이력, 구조 및 정규화 목표와 실제 증거가 일치해야 한다.

```bash
export APPROVED_MAIN='<현재 활성화된 검증 완료 main 전체 SHA>'
export APPROVED_BASELINE_SHA256='<독립 검토한 baseline_sha256>'
sudo /usr/bin/python3 -I -B /root/reviewed/install_ops05c.py enroll \
  --sha "$APPROVED_MAIN" --approved-baseline "$APPROVED_BASELINE_SHA256"
```

### 예외 복구

DDL 이후 실패 시 유지보수 상태를 보존하고, 운영자가 동일 승인 지문으로 복구한다. 기존 실행기가 활성 상태이면 승인된 이전 뷰 정의를 역순으로 되돌린다. 새 실행기가 이미 활성 상태이면 검증된 목표 상태와 설치 증거를 재검사한 뒤 서비스 복원 단계만 마친다. 예상 밖의 권한 또는 뷰 상태는 차단한다. 잠긴 전용 계정은 역전환 후에도 자동 삭제하지 않는다. 계정 생성과 일부 GRANT 사이에서 끊어져 권한이 정확히 맞지 않는 계정은 다음 적용 전에 DBA가 별도 검토해야 한다.

```bash
export APPROVED_MAIN='<최초 계획에서 승인한 main 전체 SHA>'
export EXISTING_DBA_CNF='/root/reviewed/existing-dba.cnf'
export APPROVED_TRANSITION_SHA256='<최초 계획에서 승인한 transition_sha256>'
sudo /usr/bin/python3 -I -B /root/reviewed/install_ops05c.py recover \
  --sha "$APPROVED_MAIN" --dba-defaults "$EXISTING_DBA_CNF" \
  --approved-transition "$APPROVED_TRANSITION_SHA256"
```

일반 로그의 `code`는 최초 실패를 표시한다. 서비스 복원, maintenance 재진입 또는 writer 재차단 중 추가 실패가 발생하면 `recovery_failed`와 `recovery_errors`에 시도한 작업과 공개용 코드가 따로 나온다. `fencing_verified`가 `null`이면 writer 차단 확인을 완료한 증거가 없다. 복구 저널과 실제 상태를 확인한 뒤 같은 승인 지문으로 복구한다. SQL, 전체 권한 원문, 인증정보, 덤프는 root 전용 상태·백업 경로에만 보관한다. 운영 밖에는 지문과 판정만 공유한다. 이 작업은 V33 복원·배포에 대한 승인을 포함하지 않는다.

## FINAL 실행기 반영

먼저 **기존 48b6bd2 운영 SHA**에서 위 `enroll`을 실행해 승인된 V32 기준을 등록하고, 서명과 Flyway 이력 결합 성공 메시지를 확인한다. 운영자 보고의 비교 증거와 승인 지문을 재사용한다. 이후 FINAL PR 검토·병합 및 동일 Flyway tree의 Jenkins 앱 배포를 완료한다. 제한 SSH receiver는 이미 설치된 `/opt/sakezuki-release/release.py`를 실행하므로 이 단계까지 실행기 바이트는 그대로다.

후속 승인에서 병합된 SHA와 일치하는 검토본 `install_ops05c.py`를 기존 절차로 `/root/reviewed/install_ops05c-final.py`에 스테이징한다. 검토자가 독립적으로 계산한 설치기 SHA-256을 사용한다. 두 잠금과 원자적 교환을 재사용하며, V32 서명 영수증은 교체 전후에 검증한다. 미완료 마이그레이션·승인·복구가 있으면 중단한다. 이 단계는 V33을 시작하기 전에 한 번 수행한다.

```bash
sudo /usr/bin/python3 -I -B - '<승인된 활성 main SHA>' '<독립 검토한 FINAL 설치기 SHA-256>' <<'PY'
from pathlib import Path
import hashlib
import json
import os
import sys
import types

sha, expected = sys.argv[1:]
program = Path("/root/reviewed/install_ops05c-final.py")
for path in (*reversed(program.parents), program):
    info = path.lstat()
    if path.is_symlink() or info.st_uid != 0 or info.st_mode & 0o022:
        sys.exit("Unprotected reviewed installer")
raw = program.read_bytes()
if not program.is_file() or program.stat().st_nlink != 1 or hashlib.sha256(raw).hexdigest() != expected:
    sys.exit("Reviewed installer checksum differs")
r = types.ModuleType("reviewed_ops05_final")
r.__file__ = str(program)
exec(compile(raw, r.__file__, "exec"), r.__dict__)
r.require(os.geteuid() == 0 and bool(r.SHA.fullmatch(sha)), "Verified main SHA required")
os.umask(0o077)
config = json.loads(r.protected(r.CONFIG, mode=0o600).read_bytes())
r.require(Path(config["deployment"]) == r.DEPLOYMENT, "Unexpected deployment directory")
storage = r.protected(Path(config["storage"]), directory=True, mode=0o700)
parent = r.protected(r.INSTALL.parent / ".sakezuki-ops05c", directory=True, mode=0o700)
work = parent / "final-runtime"
old = r.UPGRADE | {
    "release.py": "818a4afe759e3ec8364736dcb56d471cf68e613a06ec291f92866f0e3117c5bf",
    "migration.py": "59b86719ad54b1909a4d2dc7384d3568e241193736a589daa45081610964a066",
    "migration_driver.py": "3f4742dadd09f92b6b5ca78d7ba074e216619ce044597a9eceef08d71032ebdb",
}

def verify(pins):
    with r.api(r.INSTALL, r.sources(r.INSTALL, pins)) as (release, migration, driver, _, retention):
        with r.driver_session(driver, config) as session:
            history = r.approved_release(release, migration, retention, session, sha)
            session.check_anchor(history)

with r.lock(r.DEPLOYMENT / "lock"), r.lock(storage / "driver.lock"):
    r.require_idle(storage)
    r.require(not any(os.path.lexists(parent / name) for name in
                      ("view-transition.json", "transaction.json")), "Bootstrap operation outstanding")
    work.mkdir(mode=0o700, exist_ok=True)
    r.protected(work, directory=True, mode=0o700)
    tx = r.InstallTransaction(r.INSTALL, work,
                              verify=lambda path, pins: r.sources(path, old if pins == r.LEGACY else pins))
    pins = r.UPGRADE if r.current_pins() == r.UPGRADE else old
    verify(pins)
    if tx.journal.exists():
        tx.recover()
        verify(old)
        sys.exit("Previous runtime safely restored. Verify state and repeat this command.")
    if pins == old:
        stage = r.stage_release(work, sha)
        try:
            tx.begin(stage)
            verify(r.UPGRADE)
        except BaseException:
            if tx.journal.exists():
                tx.recover()
            raise
        tx.finish()
    print("FINAL runtime and signed V32 anchor verified")
PY
```

기존 실행기 사본은 `final-runtime` 아래에 남긴다. 성공 후 스키마 변경 계획은 새 호스트 봉인으로 생성한다. 예전 계획은 재사용하지 않는다. 실제 V33 복원 PR과 Jenkins 승인은 별도 단계다.
