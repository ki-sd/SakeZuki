# UGC-04B Windows Native 인수인계

Cloud 실측은 Linux다. 아래는 Windows Local Codex의 실기 체크리스트다. Windows에서 Job Object 할당이 호스트 정책에 의해 거부되는 경우 오류와 Docker 버전, Python 버전, 터미널 호스트를 기록한다.

1. 합성 fixture 전용 Docker 컨텍스트에서 `py -3 scripts/test_auth_harness_cleanup.py`와 `py -3 scripts/test_auth_integration.py --e2e`를 실행한다. 브라우저는 lockfile의 관리 Chromium을 사용한다.
2. 정상 종료와 자식 실패에 이어, 부모 예외와 제한 시간 초과 케이스에서 테스트가 소유한 자식·손자 프로세스 그룹이 제거되는지 확인한다. 별도 터미널에서 공식 하네스에 Ctrl+C를 전달하고 종료 상태와 소유 자원만 정리됐는지 확인한다.
3. 출력된 정확한 Compose 프로젝트 라벨로 컨테이너·네트워크·볼륨을 확인한다. 3001·3308·8081 리스너가 해제됐는지 확인하고, 테스트 전 존재한 다른 프로젝트와 임의의 별도 포트 리스너는 그대로인지 비교한다. 다음 실행에서 같은 포트를 다시 확보하고 E2E가 정상 기동하는지 반복한다.
4. 강제 종료로 Python cleanup 실행 자체가 불가능한 경우 실행이 종료됐는지와 정확한 Compose 라벨을 확인하고 해당 프로젝트만 내린다. Windows 작업 트리에서 이름 일괄 종료나 전체 Docker 청소는 사용하지 않는다.

Antigravity VM에서 hydration을 진단할 때 로그인과 계정 라우트의 최초 컴파일을 확인한다. 필요 시 동일한 스펙과 인증 단언을 유지한 분할 실행으로 진단하고 공식 전체 실행 결과와 구분한다. [Linux 리허설 및 판정](UGC-04B_OPERATIONAL_READINESS.md)
