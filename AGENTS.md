# Covia 백엔드

온라인 스터디 서비스의 Spring Boot 4 · Java 25 API. 단일 Gradle 모듈이며 MySQL, Redis, S3 호환 저장소, ClamAV를 쓴다.

## 명령

```sh
./gradlew checkstyleMain checkstyleTest   # 린트
./gradlew build redisIntegrationTest       # 린트와 전체 Java 테스트. MySQL, Redis, 환경변수가 필요하다
python3 -m unittest discover -s .github/scripts   # 검증·머지 스크립트 테스트
```

`redisIntegrationTest`는 기본 `test`에 포함되지 않는다. 마이그레이션 테스트는 `COVIA_MIGRATION_TEST_URL`에 빈 DB를 지정해야 실행된다. 준비 방법과 API별 확인 순서는 `src/test/README.md`에 있다.

## 구조

- `user` 계정, `auth` 인증·세션, `study` 스터디·멤버십·권한·초대, `studysession` 회차·학습 준비, `global` 공통 기능.
- 도메인 간 호출은 상대 도메인의 `api` 패키지에 있는 계약을 쓴다. HTTP 진입점은 `controller`다.

## 규칙

- 응답은 `ResponseEntity<ApiResponse<T>>`. 실패를 HTTP 200으로 감싸지 않는다.
- 업무 거절은 `BizException`과 도메인별 `ErrorCode`로 표현한다.
- 영속 데이터는 MySQL, 세션·가입 인증·공유 초대코드는 Redis에 둔다. DB 트랜잭션은 Redis·메일·S3를 묶지 못하므로 실패 시 처리를 따로 둔다.
- 앱은 `TZ=Asia/Seoul`에서 실행한다. `LocalDateTime.now()`와 Hibernate 시간대 설정이 이를 전제로 하며, UTC 서버에서는 API의 시각이 DB와 9시간 어긋난다.
- 적용된 Flyway 파일은 수정하지 않고 새 버전을 추가한다.
- Redis 세션과 쿠키로 인증하고 상태 변경 요청은 CSRF를 검사한다. `permitAll`은 CSRF 면제가 아니다.
- Security 역할은 API 종류를 제한한다. 스터디 접근은 서비스에서 현재 계정·멤버십·역할로 다시 확인한다. 접근할 수 없는 스터디 상세는 404다.
- 현재 스터디장의 원본은 `studies.leader_user_id`다. 멤버십 역할에 LEADER를 저장하지 않는다.
- 게스트는 스터디별 계정이며 자기 스터디 범위만 접근한다.
- 잠금 순서는 회원 → 스터디 → 초대, 여러 회원은 ID 오름차순이다.

## 작업 흐름

1. 브랜치에서 개발하고 `main`을 대상으로 PR을 만든다. `main`에 직접 푸시하지 않는다. 작업 중이면 초안 PR로 둔다.
2. PR 본문은 `.github/pull_request_template.md`의 제목을 그대로 쓴다. 사람은 코드를 거의 보지 않고 본문과 댓글로 판단하므로 쉬운 말로 사실만 쓰고, 무엇을 하라고 안내하지 않는다. 개발하며 정한 것, 되돌릴 수 없는 것, 확인하지 못한 것을 숨기지 않는다. `기술 상세`를 뺀 여섯 항목 중 하나라도 비어 있으면 검증이 시작되지 않는다.
3. 초안이 아닌 PR을 만들었을 때, 초안을 검토 준비 상태로 바꿨을 때, 그 뒤 새로 푸시하거나 PR 본문을 고칠 때마다 `python3 .github/scripts/review.py <PR 번호>`를 실행한다. 분야별 Codex 에이전트가 검증하고 결과를 PR 댓글로 남긴다. 몇 분 걸리므로 백그라운드로 실행한다. 컴퓨터가 잠자기에 들어가면 검증이 미완료로 끝날 수 있다. 종료 코드가 2면 원인을 확인하고 다시 실행한다.
4. `gh pr checks <번호>`로 빌드·테스트, 린트, 비밀값 검사를 확인한다.
5. 실패하면 댓글의 `[Blocker]` 항목이나 실패한 작업의 로그를 보고, 코드로 사실인지 검토한 뒤 고쳐 푸시하고 3번부터 반복한다. `[Major]`는 머지를 막지 않지만 자동으로 머지되지 않는다. 고치거나, 고치지 않는 이유를 PR 본문의 `확인하지 못한 것`에 적는다.
6. AI의 지적이 틀렸다면 억지로 고치지 말고 근거를 PR 본문에 적은 뒤 3번을 다시 실행한다. 같은 지적으로 다시 막히면(`반복`) 지적과 개발 쪽 근거를 정리해 사람에게 묻는다. `ai-review` 상태를 직접 기록해 우회하지 않는다.
7. 모두 통과하면 자동으로 머지되고 원격 작업 브랜치는 삭제된다. 자동 머지는 `.github/scripts/merge.py`가 허용한 일반 기능 코드, 메일 템플릿, 테스트, `.env.example`에만 적용된다. 인증·계정, DB 마이그레이션, 설정, 워크플로와 검증 기준, 그 밖의 파일은 사람이 머지한다. 경로에 드러나지 않아도 AI 검증자가 접근 권한, 데이터, 설정·비용, 검증 기준의 변경으로 판단하거나 `[Major]`를 남기면 사람에게 넘긴다. 대신 머지하지 않는다.

커밋은 `feat(study): 한국어 요약` 형식으로, 기능·테스트·문서를 나눠서 남긴다. 머지 시 커밋이 그대로 `main`에 올라간다.
