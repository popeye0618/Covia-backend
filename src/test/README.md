# 회원가입·로그인·로그아웃 테스트

범위:

- `943652a`의 회원가입 이메일 인증: 발급·검증, 가입 전 인증 확인과 성공 후 정리,
  회원가입 API/CSRF, 메일 템플릿 및 SMTP 메시지 구성.
- 현재 작업 트리의 이메일 로그인·로그아웃: 인증 성공·실패, 입력 검증, 계정·인증 수단 상태와
  USER/ADMIN 역할, 세션 조회, 로그인 시 세션 ID 및 CSRF 갱신, 로그아웃 후 접근 차단.
- Redis 세션: 실제 쿠키로 인증 복원, 자격 증명 제거 후 직렬화, 6시간 TTL과 요청 시 갱신,
  세션 만료, 로그아웃 시 Redis 데이터 삭제와 쿠키 만료, 환경별 네임스페이스.
- 게스트 로그인: 스터디 공개 ID와 이메일·비밀번호로 인증, 게스트 세션 복원,
  회원 전용 API 및 다른 스터디 접근 차단, 삭제·강퇴 후 접근 거절과 세션 발급 경합.

Java 25에서 서비스·API·메일 테스트만 실행:

```sh
./gradlew test --tests 'com.covia.api.auth.controller.*' --tests 'com.covia.api.auth.service.*' --tests 'com.covia.api.auth.security.*' --tests 'com.covia.api.auth.repository.*' --tests 'com.covia.api.user.*' --tests 'com.covia.api.global.mail.*'
```

API 테스트는 실제 컨트롤러, 입력 검증, 예외 처리기, `SecurityConfig`를 함께 사용한다.
로그인 테스트는 실제 인증 공급자와 비밀번호 인코더도 사용한다. 계정 조회와 외부 서비스는
mock으로 대체하므로 MySQL, Redis, SMTP 환경 변수 없이 실행할 수 있다.
기존 `BackendApplicationTests`는 이 명령의 실행 범위에 포함되지 않는다.

전체 테스트는 전용 MySQL 데이터베이스와 Redis를 사용한다. 앱 부팅 시 Flyway가 V20까지 적용되어 스터디 권한, 회차, 준비 기록, 첨부 객체, 회차별 강퇴 기록, 입장 자리와 화상 연결 끊기 작업을 저장한다. `backend` 디렉터리에서 설정을 내보내고 `DB_URL`을 테스트 전용 데이터베이스로 지정한다.
Spring Boot와 Gradle은 `.env.local`을 자동으로 읽지 않는다.

```sh
set -a
source .env.local
set +a
export DB_URL="jdbc:mysql://127.0.0.1:3306/covia_test"
export TZ=Asia/Seoul
./gradlew test redisIntegrationTest
```

`main` 대상 PR을 올리면 GitHub에서 같은 테스트를 MySQL 8.4와 Redis로 실행한다. 마이그레이션 테스트용 빈 DB도 준비하며, 건너뛴 테스트가 있으면 실패한다. 초안 PR에서는 실행하지 않고 검토 준비 상태로 바꾸면 시작한다. 설정은 `.github/workflows/pr.yml`에 있다.

환경변수 값에 공백이 있으면 `.env` 파일에서 따옴표로 감싸야 셸이 값을 온전히 읽는다.

Redis Lua 스크립트 및 로그인 세션 통합 테스트 실행:

```sh
./gradlew redisIntegrationTest
```

`redis-server`가 PATH에 있어야 한다. 다른 위치에 설치했다면 실행 파일을 지정한다.

```sh
REDIS_SERVER=/absolute/path/to/redis-server ./gradlew redisIntegrationTest
```

테스트는 임의의 로컬 포트와 임시 디렉터리로 Redis 프로세스를 시작하고 종료 시 정리한다.
기존 Redis에 접속하지 않으며 영속화도 사용하지 않는다. 실행 파일이 없으면 명시적으로 실패한다.
코드 5분, 재발송 제한 1분, 인증 완료 30분의 TTL을 확인하고, 실제 만료 검증에서는
해당 테스트 키의 TTL을 단축한다. 코드 소비와 실패 제한, 재발송 제한에는 동시 요청 검증도 포함한다.
로그인 세션 테스트는 실제 `application.yaml`의 세션 설정을 Spring Boot 자동 구성에 적용한다.

`redisIntegrationTest`는 별도 실행 작업이다. 기본 `test`에서는 해당 태그를 제외하므로
검증 시 위 두 명령을 모두 실행해야 한다. 실제 메일 발송이나 기존 회원 저장 로직 전체는
이 테스트 범위에 포함되지 않는다. `BackendApplicationTests`는 로컬 MySQL을 사용하는
애플리케이션 부팅 테스트이며, 마이그레이션별 데이터 정합성 테스트를 대신하지 않는다.

## 2026-11-09 검증 결과

- 서비스·웹·메일 테스트: 133건 통과.
- 로컬 환경변수를 로드한 애플리케이션 컨텍스트 테스트: 1건 통과.
- Redis 통합 테스트: 23건 통과.
- 총 157건 통과. 실패하거나 생략한 테스트는 없다.
- 이번 로그인 변경에서 추가·보완한 시나리오: 58건.

기존 네임스페이스 실패는 `application.yaml`의 설정 키를
`spring.session.data.redis.namespace`로 수정한 뒤 해소되었다.
이후 기본 `test` 작업에서 발생한 `contextLoads` 실패는 `.env.local`을 내보내지 않아
`SPRING_PROFILES_ACTIVE`가 전달되지 않은 것이 원인이었다.
로컬 환경변수를 로드한 전체 테스트 실행에서 통과를 확인했다.

환경별 Redis 세션 네임스페이스만 검증:

```sh
./gradlew redisIntegrationTest --tests '*RedisLoginSessionIntegrationTest.configuredNamespaceSeparatesSessionKeysByProfile'
```


## 로그인·탈퇴 경합

로그인과 탈퇴는 같은 회원 행을 잠근다. 비밀번호 확인 후 세션 발급 트랜잭션에서 회원 상태를
재확인하고, Spring Session의 즉시 저장 모드로 인증 정보와 회원 ID 인덱스를 Redis에 저장한다.
일반 인증 요청은 회원 상태를 별도 조회하지 않는다. 내 스터디 목록과 상세는 현재 계정과 멤버십 상태를 확인한다.

`WithdrawalIntegrationTest`는 실행 가능한 MySQL·Redis와 위의 환경 설정이 필요하다. 테스트용 DB에서
`./gradlew test --tests '*WithdrawalIntegrationTest'`를 실행하면, 로그인 우선·탈퇴 우선 경합과
세션 회수 실패 중의 접근 범위를 검사한다. 다른 서비스 테스트만 실행할 경우 이 클래스는 제외한다.


## 스터디와 DB 전환 검증

`StudyApiIntegrationTest`는 회원의 빈 목록, 개설과 여덟 권한, 역할별 조회, 다른 스터디 데이터의 격리, 권한 INSERT 실패 시 전체 롤백, 폐기된 보관 경로의 접근 차단을 검증한다.
정보 수정 테스트는 생략한 필드 보존, 소개 지우기, 서로 다른 필드의 동시 수정, 입력 오류 시 변경 거절, 현재 장·운영자·스터디원·비멤버의 접근 차이를 검증한다.
권한 설정 테스트는 부분 변경과 재시도, 다른 스터디의 설정 보존, 멤버 조회에 즉시 반영되는 허용 행동, 장 전용 권한, 입력 오류 시 전체 변경 거절, 동시 변경의 보존을 검증한다.

### 운영자 지정·해제

1. 스터디장으로 `GET /api/studies/{studyId}/members`를 호출해 대상 회원의 `userId`를 확인한다. 회차 생성 권한을 `LEADER_AND_OPERATORS`로 설정한다.
2. 장의 세션 쿠키와 `X-CSRF-TOKEN`을 보내 `PATCH /api/studies/{studyId}/members/{userId}/role`에 `{"role":"OPERATOR"}`를 요청한다. 응답은 200이고 `data`는 멤버 목록과 같은 형식의 대상 회원 한 명이다.
3. 대상자의 기존 세션으로 스터디 상세를 읽는다. `myRole`은 `OPERATOR`이고 `allowedActions`에 `CREATE_SESSION`이 있다. 장이 같은 경로에 `{"role":"MEMBER"}`를 보내면 다음 조회에서 역할이 `MEMBER`로 바뀌고 해당 행동이 빠진다. 같은 역할을 다시 보내도 200이다.

유효한 CSRF를 보낸 미인증 요청은 401, 게스트와 CSRF 검증 실패는 403이다. 서비스는 현재 장을 먼저 확인한다. 장이 아닌 활성 멤버는 `403 / STUDY_ERR-005`, 스터디 접근 자격이 없는 요청자는 `404 / STUDY_ERR-001`을 받는다. 장이 지정한 대상이 같은 스터디의 활성 회원이 아니면 `404 / STUDY_ERR-006`, 장 자신을 지정·해제하면 `409 / STUDY_ERR-007`이다. 잘못된 본문은 `400 / COM_ERR-001`이다.

권한, 입력 오류, 스터디 간 격리와 역할 변경·회원 탈퇴 경합은 [역할 통합 테스트](java/com/covia/api/study/StudyMemberRoleIntegrationTest.java)에서 검증한다. 초대로 참여한 회원이 같은 Redis 세션 쿠키로 지정·해제를 확인하는 시나리오는 [초대 통합 테스트](java/com/covia/api/study/StudyInviteApiIntegrationTest.java)에 있다.

운영자 지정·해제 구현 당시인 2026-11-22에 기본 테스트 223건과 Redis 통합 테스트 23건이 통과했다.

### 스터디장 승계·스터디 종료·나가기

먼저 로그인 쿠키로 `GET /api/studies/{studyId}`에서 `leaderVersion`을 읽는다. 아래 변경 요청에는 현재 CSRF 토큰을 보낸다.

| 요청 | 본문 예시 | 확인할 결과 |
| --- | --- | --- |
| `PATCH /api/studies/{studyId}/leader` | `{"newLeaderUserId":17,"expectedLeaderVersion":0}` | 대상은 같은 스터디의 활성 정회원이다. 응답의 장 ID는 17, 버전은 1, 요청자인 전임 장의 역할은 MEMBER다. 후임의 기존 세션에서는 LEADER다. |
| `POST /api/studies/{studyId}/close` | `{"expectedLeaderVersion":1}` | 현재 장이 종료하면 상태는 CLOSED, 허용 행동은 빈 배열이다. 같은 버전으로 다시 요청하면 최초 `closedAt`을 반환한다. |
| `DELETE /api/studies/{studyId}/members/me` | 없음 | 본인의 멤버십이 LEFT가 된다. 정회원은 다른 스터디와 로그인을 계속 이용한다. 게스트는 자기 스터디에서만 나갈 수 있으며 모든 기기의 게스트 세션을 회수한다. |
| `POST /api/auth/withdrawal` | `{"password":"현재 비밀번호"}` | 운영 중인 스터디의 장인 곳이 남으면 `409 / STUDY_ERR-003`이다. 모두 정리하면 종료된 스터디의 멤버십까지 정리하고 계정을 탈퇴한다. |

장 권한이 없는 활성 멤버의 승계·종료는 403, 접근할 수 없는 스터디·부적격 후임은 404다. 종료 후 쓰기는 `STUDY_ERR-008`, 현재 장의 오래된 버전은 `009`, 자기 승계는 `010`, 운영 중인 장의 나가기는 `011`로 모두 409다. 현재 임기 초대만 미리보기·수락·조회할 수 있다. A → B → A 순으로 승계해도 처음 A가 발급한 코드, 이메일 토큰, 목록 ID는 404다.

**배포 순서** — V14를 적용하고 모든 API 인스턴스를 새 버전으로 전환한 뒤 `STUDY_LIFECYCLE_ENABLED=true`로 재시작해 세 경로를 연다. 전환 중에는 이 값을 `false`로 둔다. 로컬·테스트 프로필의 기본값은 `true`, 그 밖의 프로필은 `false`다. 기능을 잠시 내릴 때도 종료 상태·장 버전을 검사하는 바이너리를 유지한다. 기존 DB 초대와 버전 필드가 없는 Redis 코드는 버전 0으로 읽고 원래 만료 시각을 따른다.

**회차 기능의 출시 조건** — 회차 시작과 스터디 전체 종료를 같은 스터디 행의 잠금으로 직렬화한다. 진행 중 회차가 있으면 전체 종료를 거절하고, 종료된 스터디에서는 새 회차를 시작할 수 없는지 검증한다.

**2026-11-22 검증 결과** — 격리된 MySQL·Redis에서 기본 테스트 236건과 Redis 통합 테스트 23건, 총 259건이 실패·생략 없이 통과했다. 별도 빈 DB의 V13→V14 이관과 `bootJar`도 성공했다. 종료와 초대 수락, 승계와 후임의 계정 탈퇴가 겹치는 경우와 Redis 게스트 세션 회수 실패를 따로 재실행해 확인했다.

### 스터디원 강퇴·강퇴 목록·해제

정회원 로그인 쿠키를 보내고, DELETE 요청에는 `X-CSRF-TOKEN`을 함께 보낸다. 요청 본문은 없다. 유효한 CSRF 토큰을 보낸 미인증 요청은 401, 게스트와 CSRF 검증 실패는 403이다.
스터디장은 운영자와 일반 스터디원을 강퇴할 수 있다. `REMOVE_STUDY_MEMBER`를 `LEADER_AND_OPERATORS`로 설정하면 운영자도 일반 스터디원을 강퇴하고 강퇴 목록을 볼 수 있다.

| 요청 | 확인할 결과 |
| --- | --- |
| `DELETE /api/studies/{studyId}/members/{userId}` | 200, `data` 없음. 대상의 멤버십은 `REMOVED`가 되고 `left_at`에 강퇴 시각이 기록된다. |
| `GET /api/studies/{studyId}/removed-members` | 200, `data`는 `userId`, `displayName`, `removedAt`을 담은 배열이다. 최근 강퇴 순이며 같은 시각이면 멤버십 ID가 큰 순이다. |
| `DELETE /api/studies/{studyId}/removed-members/{userId}` | 스터디장만 해제할 수 있다. 200, `data` 없음. 기존 멤버십은 `LEFT`가 되고 `left_at`은 해제 시각으로 바뀐다. |

1. 멤버 목록의 `userId`로 강퇴한 뒤 대상의 기존 세션으로 조회한다. 내 스터디 목록에서 해당 스터디만 사라지고 상세·멤버·회차 조회는 404다. 진행 중 회차의 화상 자리는 비워지고 기존 준비·질문·답변은 남는다.
2. 강퇴 목록에 대상이 있는지 확인한다. 스스로 나간 회원, 탈퇴한 계정과 게스트는 빠진다. 이용 정지 계정은 목록에 남고 해제할 수 있다. 강퇴 중에는 이메일 초대 발급과 공유 코드 참여가 모두 409다.
3. 장이 강퇴를 해제하면 목록에서 빠진다. 대상은 여전히 스터디를 볼 수 없고, 해제 전에 발급한 초대로는 참여할 수 없다. 해제 뒤 발급한 초대로 참여하면 이전 운영자도 일반 스터디원이 된다. 본인이 작성했던 준비·질문·답변을 다시 수정할 수 있는지 확인한다.

요청자가 활성 멤버가 아니면 `404 / STUDY_ERR-001`이다. 종료된 스터디에서는 같은 권한으로 목록만 볼 수 있고 강퇴·해제는 `409 / STUDY_ERR-008`이다.
강퇴·목록 권한이 없거나 운영자가 자신이나 다른 운영자를 강퇴하려 하면 `403 / STUDY_ERR-012`다. 권한이 있어도 장을 강퇴하려 하면 `409 / STUDY_ERR-013`, 대상이 활성 정회원이 아니면 `404 / STUDY_ERR-006`이다.
장이 아닌 멤버가 해제하면 `403 / STUDY_ERR-005`, 장이 목록에 없는 회원을 해제하면 `404 / STUDY_ERR-014`다.

[강퇴·재참여 테스트](java/com/covia/api/study/StudyMemberRemovalIntegrationTest.java)와 [회차·경합 테스트](java/com/covia/api/studysession/StudyMemberRemovalSessionIntegrationTest.java)는 위의 테스트 전용 DB·Redis 환경에서 실행한다. 경합 확인에는 MySQL `performance_schema`의 `data_lock_waits`와 `threads` 조회 권한이 필요하다.

```sh
./gradlew test --tests '*StudyMemberRemovalIntegrationTest' --tests '*StudyMemberRemovalSessionIntegrationTest'
```

## 첫 회차와 학습 준비

V15 적용 후 모든 API 인스턴스가 진행 중 회차의 스터디 종료를 차단하는 버전인지 확인하고 `STUDY_SESSION_START_ENABLED=true`를 적용한다. local/test 프로필에서는 기본으로 열린다. 전체 종료 동작에는 기존 `STUDY_LIFECYCLE_ENABLED` 설정도 적용된다.

정회원은 `/api/studies/{studyId}/sessions`에서 회차를 조회·생성한다. 생성 POST에는 UUID 형식의 `Idempotency-Key` 헤더와 제목·목표를 보낸다. 선택 필드인 `commonTasks`와 `personalTasks`까지 한 요청으로 저장할 수 있다. 동일 키와 본문은 기존 회차를 반환한다. 준비 화면의 변경·삭제는 조회한 항목의 버전을 사용한다. 충돌 응답을 받으면 다시 조회한다.

파일 업로드에는 비공개 S3 버킷과 ClamAV의 clamd TCP 서비스가 필요하다. `STUDY_S3_BUCKET`, `AWS_REGION`, `STUDY_CLAM_HOST`, `STUDY_CLAM_PORT`를 설정한다. S3 호환 서버는 `STUDY_S3_ENDPOINT`도 설정한다. 백엔드의 AWS 자격 증명에 해당 버킷의 `study-materials/*` 객체 읽기·쓰기·삭제 권한을 준다. ClamAV의 스트림·파일 검사 한도는 20 MiB 이상으로 설정하고 서명 DB를 갱신한다. 버킷을 비공개로 유지하고 다운로드는 API를 통해 제공한다.

회차와 첨부 경합, 화상에서 강퇴된 회원의 같은 회차 재입장 차단은 [회차 통합 테스트](java/com/covia/api/studysession/StudySessionIntegrationTest.java)에서 검증한다. `COVIA_MIGRATION_TEST_URL`에 별도의 **빈 검증 DB**를 지정하면 V15 이관 시 기존 스터디·초대 보존과 V16 이관 시 기존 회차 보존도 검증한다. 실제 로그인·파일 검사·다운로드의 브라우저 인수 절차는 [웹 실행 안내](../../../frontend/README.md)에 있다.

화상 입장 자리는 한 회차에 6개다. 서비스 테스트에서는 같은 기기의 재요청이 동일한 예약을 반환하고, 다른 기기는 현재 예약 ID로 전환을 확인해야 교체되는지 검증한다. 미확정 예약은 2분 후 재사용할 수 있다. 연결 확정·해제에는 해당 예약 ID를 사용한다. 교체된 기기의 늦은 확정·해제 요청은 새 자리에 영향을 주지 않는다. V17 이관 테스트에는 진행 중 회차와 기존 강퇴 기록을, V18 이관 테스트에는 예약·확정·빈 자리를 포함한다. 화상 강퇴·웹훅·알림 유실 보정 테스트의 잠금 검사는 `performance_schema`의 `data_lock_waits`와 `threads`를 조회하므로 DB 계정에 그 권한이 필요하다.

화상 입장은 `POST /api/studies/{studyId}/sessions/{sessionId}/live/join`이다. 정상 응답은 `READY`(LiveKit 주소와 토큰) 또는 `SWITCH_REQUIRED`(현재 예약 ID)다. 기기를 바꾸려면 받은 예약 ID를 `confirmedReservationId`로 다시 보낸다. 같은 기기의 재요청은 기존 예약 ID를 돌려주므로, 화상에서 나간 뒤 다시 입장하려면 나가기 응답을 받은 다음에 요청한다. [서비스 테스트](java/com/covia/api/studysession/service/LiveJoinServiceTest.java)는 토큰의 서명·권한·만료를, [API 테스트](java/com/covia/api/studysession/LiveJoinApiIntegrationTest.java)는 응답과 거절, 예약 롤백을 LiveKit 서버 없이 검증한다. 실제 화상 연결은 이 테스트의 범위가 아니다. 직접 확인할 때는 `LIVEKIT_URL`, `LIVEKIT_API_KEY`, `LIVEKIT_API_SECRET`을 LiveKit 서버에 등록한 값으로 설정한다.

LiveKit의 참가 알림은 `POST /api/livekit/webhook`으로 받는다. 로그인과 CSRF 대신 LiveKit의 서명을 확인한다. 접속하면 자격을 다시 확인해 자리를 확정하고, 자격이 없거나 예약이 바뀌었으면 내보낸다. 종료 사유가 `PARTICIPANT_REMOVED`, `ROOM_DELETED`, `ROOM_CLOSED`면 자리를 바로 비운다. 중복 접속과 직접 나가기를 포함한 그 밖의 종료는 자리를 2분 동안 맡아 둔다. 웹 클라이언트가 재연결할 때도 직접 나갈 때와 같은 사유를 보내기 때문이다. 늦게 처리된 옛 연결의 알림은 참가자의 `joinedAtMs`로 구분해 무시한다. LiveKit 1.14.1에서 확인했으며, 이 값을 보내지 않는 버전은 쓸 수 없다. [알림 처리 테스트](java/com/covia/api/studysession/service/LiveEventServiceTest.java), [LiveKit 요청 테스트](java/com/covia/api/studysession/service/LiveRoomClientTest.java), [웹훅 API 테스트](java/com/covia/api/studysession/LiveWebhookApiIntegrationTest.java)는 LiveKit 서버 없이 실행된다. 실제 서버로 확인할 때는 LiveKit 설정의 `webhook.urls`에 이 주소를, `webhook.api_key`에 `LIVEKIT_API_KEY`와 같은 값을 넣는다.

스터디 나가기·스터디원 강퇴, 회원 탈퇴, 화상 참가자 강퇴는 진행 중인 회차에서 자리를 비웠거나 LiveKit이 설정돼 있으면 `live_disconnect_tasks`에 끊기 작업을 남긴다. 화상 입장(기존 예약을 그대로 돌려줄 때는 제외)과 화상 나가기(`POST /api/studies/{studyId}/sessions/{sessionId}/live/leave`, 본문은 `reservationId`)도 자리를 바꿀 때 작업을 남긴다. 회차 종료 시에는 DB에서 지운 자리 행이 있을 때만 방 삭제 작업을 남긴다.

회원별 끊기 작업에는 자리에서 빠진 예약 ID를 함께 저장한다. 다른 회원의 만료된 자리를 가져가면 그 회원의 예약도 별도 작업으로 남긴다. 작업에 저장된 예약은 참가자 목록에 없어도 LiveKit에 내보내기를 요청한다. 토큰 무효화를 켜 두면 접속 중이 아닌 사람의 토큰도 이때 무효가 된다.

LiveKit이 설정돼 있으면 1초 간격의 예약 실행이 이 작업을 LiveKit에 요청하고, 실패하면 10초 뒤 다시 시도한다. 참가자 identity는 예약마다 다르다(`member-{회원 ID}-{예약 ID}`). 참가자 목록을 받은 뒤 현재 자리의 예약을 확인해 끊기 대상에서 뺀다. 목록과 작업에 같은 예약이 있으면 한 번만 내보낸다. 기기를 바꾸거나 나갔다가 바로 다시 들어온 새 연결은 유지된다. 첫 입장에도 작업을 남기는 것은, 참가 알림을 놓쳐 예약만 만료된 옛 연결이 남아 있을 수 있기 때문이다. 테스트를 실행하면 셸의 `LIVEKIT_*` 값은 무시한다. [작업 처리 테스트](java/com/covia/api/studysession/service/LiveDisconnectServiceTest.java)와 [통합 테스트](java/com/covia/api/studysession/LiveDisconnectIntegrationTest.java)는 LiveKit 서버 없이 실행된다. 통합 테스트는 예약 실행을 멈추고 작업을 직접 처리한다.

LiveKit의 알림을 놓칠 수 있으므로 30초마다 LiveKit의 실제 참가자와 DB의 자리를 비교한다. 알림이 오지 않은 접속은 참가 알림을 받은 것과 같은 규칙으로 자리를 확정하거나 내보낸다. 예약이 만료된 뒤에 처리해도 만료 전에 접속했고 예약이 자리에 남아 있으면 확정한다. 자리는 확정됐는데 참가자가 없으면 2분 동안 맡아 두고, 그 안에 같은 접속이 목록에 다시 보이면 되돌린다. 맡아 둔 자리에서 이미 끝났거나 목록에 없던 접속은 참가 알림이 늦게 와도 확정하거나 내보내지 않고 다음 비교에 맡긴다. 종료 알림을 처리한 접속은 목록에 남아 있어도 내보내지 않는다. 그 순간 같은 예약으로 다시 접속한 연결이 끊길 수 있기 때문이다. 끝난 회차의 방은 삭제하고, DB에 없는 회차의 방은 건드리지 않는다. 방 목록 조회가 실패하면 이번 비교를 모두 멈추고, 한 회차의 참가자 조회가 실패하면 그 회차만 건너뛴다. 참가자를 자기 DB와 비교하므로 LiveKit은 환경마다 따로 써야 한다. [통합 테스트](java/com/covia/api/studysession/LiveReconcileIntegrationTest.java)는 LiveKit 서버 없이 실행된다. 화상 통합 테스트의 계정·스터디·회차는 [LiveFixture](java/com/covia/api/studysession/LiveFixture.java)로 준비한다.

2026-11-23에 격리된 MySQL 8과 Redis에서 기본 테스트 254건, Redis 통합 테스트 23건이 실패·생략 없이 통과했다. 최종 JAR와 웹 빌드를 연결한 Chrome 인수 테스트에서는 두 계정의 동시 편집, 발표 순서 변경, 준비 체크, SeaweedFS S3·ClamAV를 통한 첨부, 회차·스터디 종료와 탈퇴 직후 다운로드 차단을 확인했다.

### 화상 참가자 강퇴

스터디장은 진행 중인 회차에서 운영자와 일반 스터디원을 내보낼 수 있다. 장이 `PATCH /api/studies/{studyId}/permissions`에 `{"permissions":{"REMOVE_VIDEO_PARTICIPANT":"LEADER_AND_OPERATORS"}}`를 보내면 운영자도 일반 스터디원을 내보낼 수 있다. 스터디원 강퇴 권한(`REMOVE_STUDY_MEMBER`)과는 따로 설정한다.

내보낸 사람이 기존 토큰으로 다시 접속하지 못하도록 LiveKit 설정에서 `token_revocation.enabled`를 `true`로, `token_revocation.ttl`을 갱신된 토큰의 유효시간(약 10분)보다 긴 `15m`으로 설정한다. 토큰 무효화가 꺼져 있으면(기본값) 기존 토큰으로 다시 접속해 백엔드가 참가 알림을 처리할 때까지 영상과 음성을 받을 수 있다.

LiveKit 설정의 `redis`에 LiveKit이 쓸 Redis도 연결한다. 연결하지 않으면 무효화 기록이 LiveKit의 메모리에만 있어, 재시작하면 만료되지 않은 토큰이 다시 통한다. Redis가 기록을 잃어도 같다. 기록을 잃었다면 LiveKit을 멈추고 15분 뒤에 다시 켠다.

백엔드와 LiveKit의 시계 차이는 25초 이내로 맞춘다. 백엔드는 갱신된 토큰까지 무효로 만들기 위해 내보내기 요청 시각보다 30초 뒤의 값을 epoch 초 단위로 `revoke_token_ts`에 보낸다. LiveKit은 초 단위로 이 값보다 먼저 발급된 토큰만 막으므로, 차이가 30초에 가까우면 내보내기 직전에 갱신된 토큰이 남을 수 있다. 이 값과 LiveKit 시각의 차이가 60초를 넘으면 LiveKit이 내보내기 요청을 400으로 거절한다.

**배포 순서** — V20을 적용하고 모든 API 인스턴스를 새 버전으로 전환한 뒤 `LIVEKIT_*`를 설정한다. V19까지의 버전은 끊기 작업의 예약 ID를 읽지 않아, LiveKit이 설정된 채 새 버전과 함께 실행되면 접속 중이 아닌 사람의 작업을 토큰 무효화 없이 지울 수 있다.

**되돌리는 순서** — 외부 요청을 막고, 새 버전을 `LIVEKIT_*`가 설정된 채로 계속 실행해 `live_disconnect_tasks`가 빌 때까지 기다린 뒤 이전 버전으로 전환한다. `LIVEKIT_*`를 비우는 것으로 대신할 수 없다. 설정이 없으면 끊기 작업, 참가자 비교, 참가 알림 처리가 모두 멈춰 강퇴된 사람의 연결과 토큰이 그대로 남는다. 작업을 처리할 수 없으면 LiveKit 서버를 멈추고 15분 뒤에 다시 켠다. 갱신된 토큰의 유효시간은 약 10분이고 LiveKit은 만료 뒤에도 1분을 더 받아 준다.

1. 멤버 목록의 `userId`로 `DELETE /api/studies/{studyId}/sessions/{sessionId}/live/participants/{userId}`를 요청한다. 정회원 로그인 쿠키와 `X-CSRF-TOKEN`을 보내고 본문은 비운다. 대상이 접속 중이 아니어도 응답은 200이고 `data`는 없다. LiveKit identity나 예약 ID를 보내면 `400 / COM_ERR-001`이다.
2. 다른 회원이 빈 자리에 바로 입장할 수 있는지, 예약 실행이 대상의 연결만 끊는지 확인한다. 같은 대상을 다시 강퇴해도 200이고 `session_entry_bans`에는 최초 `banned_at`으로 한 건만 남는다. 화상 강퇴는 취소할 수 없다.
3. 대상의 기존 세션으로 같은 회차에 다시 입장을 요청한다. 기기를 바꾸거나 녹화 동의와 `confirmedReservationId`를 보내도 `403 / SES_ERR-015`다. 토큰 무효화를 켜고 끊기 작업이 끝나면 한 번도 접속하지 않은 사람이 강퇴 전에 받은 입장 토큰(최대 2분)도 무효가 된다. 작업이 끝나기 전에 접속하면 백엔드가 참가 알림을 처리할 때 자리를 확정하지 않고 내보낸다.
4. 대상은 스터디와 회차 상세를 계속 볼 수 있고 종료 뒤 질문·답변을 쓰거나 다음 회차에 입장할 수 있다. 역할이 바뀌거나 스터디를 나갔다가 새 초대로 돌아와도 강퇴된 회차의 화상에는 들어갈 수 없다.

유효한 CSRF 토큰을 보낸 미인증 요청은 401, 게스트와 CSRF 검증 실패는 403이다. 강퇴 요청은 아래 순서로 검사한다. 권한이 없으면 대상과 회차의 상태에 관계없이 `403 / SES_ERR-002`다.

| 거절 사유 | 응답 |
| --- | --- |
| 스터디가 없거나 삭제됨, 요청자가 활성 멤버가 아님 | `404 / STUDY_ERR-001` |
| 종료된 스터디 | `409 / STUDY_ERR-008` |
| 요청자에게 화상 강퇴 권한이 없음 | `403 / SES_ERR-002` |
| 대상이 해당 스터디의 활성 정회원이 아님 | `404 / STUDY_ERR-006` |
| 대상이 현재 스터디장임(본인 포함) | `409 / STUDY_ERR-013` |
| 운영자가 자신이나 다른 운영자를 강퇴하려 함 | `403 / SES_ERR-002` |
| 회차가 없거나 다른 스터디의 회차임 | `404 / SES_ERR-001` |
| 준비 중이거나 종료된 회차 | `409 / SES_ERR-003` |

[화상 강퇴 통합 테스트](java/com/covia/api/studysession/LiveParticipantRemovalIntegrationTest.java)는 위의 테스트 전용 DB·Redis 환경에서 LiveKit 서버 없이 실행한다. 끊기 작업 저장 실패 시 전체 롤백과 입장·회차 종료·역할 변경·탈퇴가 강퇴와 겹치는 경우도 검증한다.

```sh
./gradlew test --tests '*LiveParticipantRemovalIntegrationTest'
```

## 스터디 초대·참여와 멤버 목록

새 멤버 목록 API는 `GET /api/studies/{studyId}/members`다. 로그인 세션 쿠키를 보내며 요청 본문과 CSRF 헤더는 필요 없다.
현재 계정과 대상 스터디의 멤버십이 모두 활성 상태인 회원만 조회할 수 있다. 응답의 `data`는
`memberId`, `userId`, `displayName`, `role`, `joinedAt`을 가진 배열이며 이메일·인증 정보는 포함하지 않는다.
활성 계정·활성 멤버십만 스터디장 → 운영자 → 스터디원 순으로 표시하고, 같은 역할에서는 참여 시각·멤버 ID 순으로 정렬한다.
스터디장은 `studies.leader_user_id`로 판정한다. 비로그인은 401, 비멤버·비활성 계정·삭제되었거나 없는 스터디는 404다. 스터디를 나갔거나 스터디에서 강퇴된 회원은 404를 받지만 화상에서만 강퇴된 회원은 목록을 볼 수 있다.

초대·참여 요청은 다음과 같다. POST 요청에는 CSRF 토큰을 함께 보낸다.

| 메서드·경로 | 요청 본문 | 동작 |
| --- | --- | --- |
| `POST /api/studies/{studyId}/invite-codes` | 없음 | 장이 1시간 유효한 8자리 공유 코드를 발급한다. |
| `POST /api/studies/{studyId}/email-invites` | `{"email":"member@example.com"}` | 장이 24시간 유효한 이메일 초대를 DB에 저장하고 발송한다. 발송 시 가입 여부를 요구하지 않는다. |
| `POST /api/study-invites/preview` | `{"code":"ABCD2345"}` | Redis 공유 코드의 미리보기. 비로그인도 가능하며 코드를 소비하지 않는다. |
| `POST /api/study-invites/join` | `{"code":"ABCD2345"}` | 로그인한 활성 회원이 Redis 공유 코드로 스터디원이 된다. |
| `POST /api/study-invites/email/preview` | `{"token":"메일 링크의 토큰"}` | DB의 이메일 초대를 미리보기 한다. 비로그인도 가능하다. |
| `POST /api/study-invites/email/accept` | `{"token":"메일 링크의 토큰"}` | 로그인 계정이 수신자와 일치하면 DB의 만료·취소·수락 상태를 확인하고 참여한다. |
| `POST /api/study-invites/{inviteId}/accept` | 없음 | 받은 초대 목록의 ID로 수락한다. 토큰 경로와 같은 수신자·상태 검사를 적용한다. |
| `GET /api/studies/{studyId}/invites` | 없음 | 현재 스터디장이 보낸 이메일 초대 목록을 조회한다. |
| `GET /api/study-invites/received` | 없음 | 로그인 회원의 활성 이메일 인증 수단에 해당하는 받은 초대 목록을 조회한다. |

공유 코드는 로그인한 회원이 참여할 때 쓴다. 만료 전 여러 회원이 사용할 수 있고,
참여 후에는 코드 만료와 관계없이 DB의 활성 멤버십으로 접근한다. 기존 활성 멤버의 재요청은 같은 멤버십을 반환한다.
초대를 통한 게스트 최초 참여는 아직 지원하지 않으며, 초대받은 비회원은 동일 이메일로 가입·로그인한 뒤 초대가 만료되기 전에 참여할 수 있다.

공유 코드·이메일 토큰·받은 초대 목록 ID 모두 초대의 유효성을 먼저 확인한다. 이메일 초대는 수신자도 확인한다. 이후 세 경로에 같은 재참여 규칙을 적용한다.

- 강퇴 중(`REMOVED`)에는 발급 시각과 관계없이 참여를 거절한다. 이메일 초대 발급은 `409 / INVITE_ERR-008`이며 초대 행을 저장하거나 메일을 보내지 않는다.
- 스스로 나갔거나 강퇴가 해제된 회원(`LEFT`)은 나간 시각 또는 해제 시각(`left_at`)보다 **뒤에** 발급된 초대로만 참여할 수 있다. 같은 시각도 거절한다. `left_at`이 없는 옛 기록은 유효한 초대면 허용한다.
- 공유 코드 발급 시각은 Redis에 저장된 만료 시각에서 유효시간을 뺀 값이고, 이메일 초대는 `created_at`이다. 강퇴 중이거나 발급 시각이 `left_at`과 같거나 앞서면 `409 / INVITE_ERR-005`이며 멤버십은 바뀌지 않는다.
- 재참여하면 기존 멤버십을 `ACTIVE`로 되돌리고 역할은 `MEMBER`, `joined_at`은 재참여 시각, `left_at`은 null로 바꾼다. 이전에 쓴 준비·질문·답변도 계속 본인 것이다.

이메일 초대는 발급·만료·취소·수락을 모두 DB 기준으로 처리하며 Redis 초대 키를 생성하거나 조회하지 않는다.
32바이트 난수로 만든 43자 토큰의 SHA-256 해시만 DB에 저장한다. 신규 메일은 `/invite#token=...`로 연결된다.
로그인 전에는 이메일 미리보기 API를 호출하고, 로그인·가입 후 새 CSRF 토큰을 받아 이메일 수락 API를 호출한다.
이메일 초대의 `expiresAt`은 발급 시각부터 정확히 24시간 뒤다. 로그인 세션의 Redis 사용은 기존과 같다.

두 초대 목록은 이메일 초대 이력을 DB에서 읽고 최근 발급 순으로 반환한다. 유효한 초대는 `PENDING`,
`expiresAt`이 지난 초대는 `EXPIRED`이며 만료된 행을 유지한다. 목록에는 코드·토큰·해시를 노출하지 않는다.
`PENDING` 응답의 `id`를 목록 수락 API에 보내면 된다. 별도 만료 스케줄러는 사용하지 않는다.
응답 필드는 `id`, `studyId`, `studyTitle`, `inviterUserId`, `inviterDisplayName`, `recipientEmail`, `status`,
`createdAt`, `expiresAt`이다. GET 요청에는 로그인 쿠키만 필요하다.

참여 성공 시 같은 스터디·수신자의 현재 임기에 발급된 미수락·미취소 이메일 초대에 `used_at`·`used_by_user_id`를 기록하고,
보낸·받은 목록에서 제외한다. 공유 코드로 참여하거나 재발송한 초대 중 하나를 수락해도 동일하게 처리한다.
멤버십 저장과 수락 기록은 같은 DB 트랜잭션으로 묶인다. 스터디에서 나간 뒤에도 이전 수락 초대가 다시 나타나지 않는다.
이미 참여한 회원에게 새 이메일 초대를 보내면 409(`INVITE_ERR-007`)다.
메일 발송 실패 시 DB의 초대를 취소 처리한다. 수락은 회원 → 스터디 → 초대 순서로 잠그고 DB의 최신 상태를 확인한다.
토큰 또는 목록 ID로 수락할 때 모두 만료·취소·수신자·기존 수락자를 검사한다. 취소되었거나 이전 장이 발급한 초대,
삭제된 스터디의 초대는 목록에서 제외한다. 일반 스터디원·운영자는 보낸 목록을 조회할 수 없으며,
받은 목록은 세션 이메일 문자열 대신 DB의 회원 ID·활성 계정·이메일 인증 수단으로 범위를 제한한다.

V10은 기존 `study_invites` 행을 유지하면서 `recipient_email`을 추가한다. 코드가 만료 후 재사용되어도 이전 이력을
보존하도록 DB의 코드 단독 UNIQUE 제약을 일반 인덱스로 변경한다. 공유 코드의 충돌 방지는 Redis의 SET NX로 유지한다.
V11은 `token_hash`와 UNIQUE 인덱스를 추가하고 신규 이메일 초대의 `code_value`를 null로 저장한다.
기존 DB 이메일 초대는 코드별 가장 최근 행에 해시를 채워 이메일 토큰 API에서 검증할 수 있게 한다.
이전 초대의 만료 시각은 늘리지 않는다. 이전 메일의 `#code=...` 값은 이메일 API의 `token`으로 전달하거나 받은 목록의 ID로 수락한다.
DB 이력이 없이 Redis에만 남아 있는 과거 이메일 초대는 재발급해야 한다. 공유 코드 API는 이러한 이메일용 Redis 데이터를 거절한다.

`StudyInviteApiIntegrationTest`는 전용 MySQL·Redis에서 실제 컨트롤러·보안 필터·서비스·DB·Redis를 연결한다.
SMTP 발송만 mock으로 대체해 외부로 메일을 보내지 않는다. 검증 항목은 다음과 같다.

- 공유 코드 TTL과 미리보기, 여러 회원의 참여, 코드 유지와 반복 요청의 멱등성.
- 이메일 대상 제한과 인증 수단 상태, 수신자 이메일의 정규화.
- 미가입 이메일 초대 → 실제 가입 이메일 인증 → 회원가입 → 로그인 → 새 CSRF 토큰 → 참여·멤버 목록 조회. 이 흐름은 실제 Redis 세션 쿠키를 사용한다.
- 실제 Redis TTL 만료와 만료된 저장 데이터, 잘못된 입력, 인증·CSRF 및 발급 권한 거절.
- 동일 회원·동일 코드, 동일 회원·서로 다른 코드, 서로 다른 회원·동일 코드의 동시 요청.
- 멤버십 INSERT 이후 실패 시 DB 롤백과 코드 재사용, 비활성 계정의 참여와 이전 멤버의 옛 초대 사용 차단, 삭제된 스터디·이전 장의 초대 차단.
- 멤버 목록의 응답 필드, 현재 장의 역할과 정렬, 비활성 대상 제외 및 다른 스터디·비멤버·전역 ADMIN의 접근 차단.
- 보낸·받은 이메일 초대의 조회 범위, 미가입 수신자의 가입 후 목록 조회, DB 만료 시각에 따른 `EXPIRED` 표시.
- 이메일·공유 코드 참여 후 양쪽 초대 목록에서 제외, 여러 번 발송한 초대의 일괄 수락 및 멤버십과 함께 롤백.
- 메일 실패 시 DB 취소, 이미 참여한 대상의 재초대 거절, 초대 발급·참여 경합 후 대기 초대가 남지 않음.
- 이메일 초대의 정확한 24시간 수명과 1시간 이후 수락, 초대 Redis 장애와 무관한 이메일 처리, 토큰 원문 미저장.
- 이메일 토큰·목록 ID 수락의 동일한 권한·만료·취소 검사, 두 수락 경로의 동시 요청, 기존 8자리 이메일 토큰의 DB 검증.

위의 테스트 전용 DB·Redis 환경변수를 설정한 뒤 다음 명령으로 실행한다.

```sh
./gradlew --offline test --tests '*StudyInviteApiIntegrationTest' --tests '*StudyInviteEmailTest'
```

수동 확인은 장 계정으로 코드 발급 → 다른 두 회원의 참여 → 멤버 목록 조회 → 같은 회원의 재참여 →
다른 스터디의 목록 접근 거절 순으로 진행한다. 이메일 초대는 다른 이메일 계정의 거절과 대상 계정의 성공을 함께 확인한다.
실제 SMTP 수신과 프런트의 `/invite#token=...` 화면 이동은 별도 수동 검증 대상이다.

2026-11-17에 격리된 MySQL·Redis에서 초대·멤버·초대 목록 통합 테스트 30건을 포함한 기본 테스트 195건과
Redis 통합 테스트 23건이 모두 통과했다. 실패·오류·생략은 없으며, 별도 빈 DB의 Flyway 이관 검증과 `bootJar` 빌드도 통과했다.

## 게스트 로그인 API와 확인 순서

먼저 Postman에 새 요청을 등록한다.

| 항목 | 값 |
|---|---|
| Method / URL | `POST {{baseUrl}}/api/auth/guest/login` |
| Headers | `Content-Type: application/json`, `X-CSRF-TOKEN: {{csrfToken}}` |
| Body | `{"studyPublicId":"스터디의 32자리 publicId","email":"게스트 이메일","password":"게스트 비밀번호"}` |

로그인 대상은 이미 저장된 `study_guests` 계정과 활성 `study_members`다. 아직 초대로 게스트를 생성하는 API는 없다.
`GuestLoginApiIntegrationTest`는 검증용 계정·멤버십을 직접 만들고 각 테스트 후 정리한다.

기존 `GET /api/auth/csrf`, `GET /api/auth/session`, `GET /api/studies/{studyId}`, `POST /api/auth/logout` 요청을 재사용한다.

1. 기존 회원 세션이 있다면 CSRF 토큰을 받아 로그아웃한다.
2. CSRF 토큰을 새로 받아 게스트 로그인한다. 성공하면 세션 ID가 바뀐다.
3. 로그인 후 CSRF 토큰을 다시 받는다.
4. 세션 조회의 `accountType=GUEST`, `authorities=[ROLE_GUEST]`를 확인한다.
5. 자기 스터디 상세는 200, 다른 스터디 상세는 404인지 확인한다.
6. 유효한 CSRF를 보내도 스터디 생성·수정 등 회원 전용 API는 403이다.
7. 로그인된 상태에서 재로그인은 409, 로그아웃 후 세션 조회는 401이다.

전용 DB·Redis 환경에서 통합 테스트를 실행한다.

```sh
./gradlew test --tests 'com.covia.api.auth.guest.GuestLoginApiIntegrationTest'
```

이 테스트는 실제 Redis 쿠키·인덱스·6시간 세션, 잘못된 자격 정보, 다른 스터디 접근,
탈퇴·강퇴와 삭제 후 차단, 로그아웃, 발급 트랜잭션 요구, 삭제가 먼저 잠금을 잡은 경우의 발급 거절을 검증한다.
`GuestAuthenticationProviderTest`와 `GuestLoginServiceTest`는 DB 없이 비밀번호 제거와 발급 실패 정리를 검증한다.

흐름을 익힐 때는 통합 테스트의 `loginRotatesSessionPersistsGuestIndexAndRestrictsApiAndStudy`를 디버그 실행하고
다음 세 곳에 중단점을 둔다.

1. `GuestAuthenticationProvider.authenticate`: 비밀번호를 검사하고 `ROLE_GUEST`가 담긴 인증 결과를 만든다.
2. `GuestLoginSessionIssuer.issue`: 활성 상태를 다시 확인하고 인증 결과를 세션에 저장한다.
3. `StudyService.detailForGuest`: 세션의 게스트가 요청한 스터디의 활성 멤버인지 검사한다.

첫 로그인 요청에서는 1·2가 실행된다. 이후 세션 쿠키를 가진 스터디 조회 요청에서는 비밀번호를 다시 확인하지 않고 3을 실행한다.
`ROLE_GUEST`는 API 종류를 제한하고, `studyId`와 현재 멤버십은 접근 가능한 스터디를 제한한다.

종료된 스터디에도 기존 활성 게스트는 로그인해 상세를 읽을 수 있다. 직접 나가면 DB의 LEFT 상태가 기존 세션의 열람과 다음 로그인을 차단한다. 게스트 최초 참여, 회원 계정 연결, 영구 삭제 시의 처리는 후속 범위다.

## DB 전환 검증

`StudyMigrationIntegrationTest`는 `COVIA_MIGRATION_TEST_URL`에 별도의 **빈** MySQL DB를 지정한 경우에 실행한다. 인증은 `DB_USERNAME`·`DB_PASSWORD`를 공유한다. V3에 표본 데이터를 만들고 V7까지 올린 뒤, 장 미지정으로 인한 V8 중단, 명시적인 장 지정 후 재실행, V10까지 적용 후 행·접근권·초대 보존과 보관 전용 컬럼 제거를 검사한다. V10에서는 기존 초대의 수신 이메일이 null로 보존되고 같은 코드의 새 이력을 별도로 저장할 수 있는지도 검증한다. 이어 V11에서 기존 이메일 코드의 최신 행만 토큰 해시를 부여받고, 기존 만료 시각·이력이 유지되며 신규 초대는 원문 코드 없이 저장되는지 확인한다. 검증 후 스키마를 남기므로 새 검증에는 새 빈 DB를 지정한다.

V13에서 V14로 올릴 때는 기존 미삭제 스터디의 운영 상태와 버전 0, 삭제된 스터디의 삭제 상태, 이메일 초대의 해시·만료·사용·취소 이력을 대조한다. V19에서 V20으로 올릴 때는 기존 끊기 작업의 보존과 예약 ID의 형식·초깃값(`NULL`), 회원 ID 인덱스 제거, 회차 삭제 시 작업의 연쇄 삭제를 확인한다.

```sh
COVIA_MIGRATION_TEST_URL='jdbc:mysql://127.0.0.1:3306/covia_migration_test' \
  ./gradlew --rerun-tasks test redisIntegrationTest
```

2026-11-15에 격리된 MySQL·Redis에서 기본 테스트 149건(스터디 이관 테스트 포함)과 Redis 통합 테스트 23건이 모두 통과했다.
