# 회원가입·로그인·로그아웃 테스트

범위:

- `943652a`의 회원가입 이메일 인증: 발급·검증, 가입 전 인증 확인과 성공 후 정리,
  회원가입 API/CSRF, 메일 템플릿 및 SMTP 메시지 구성.
- 현재 작업 트리의 이메일 로그인·로그아웃: 인증 성공·실패, 입력 검증, 계정·인증 수단 상태와
  USER/ADMIN 역할, 세션 조회, 로그인 시 세션 ID 및 CSRF 갱신, 로그아웃 후 접근 차단.
- Redis 세션: 실제 쿠키로 인증 복원, 자격 증명 제거 후 직렬화, 6시간 TTL과 요청 시 갱신,
  세션 만료, 로그아웃 시 Redis 데이터 삭제와 쿠키 만료, 환경별 네임스페이스.

Java 25에서 서비스·API·메일 테스트만 실행:

```sh
./gradlew test --tests 'com.covia.api.auth.controller.*' --tests 'com.covia.api.auth.service.*' --tests 'com.covia.api.auth.security.*' --tests 'com.covia.api.auth.repository.*' --tests 'com.covia.api.user.*' --tests 'com.covia.api.global.mail.*'
```

API 테스트는 실제 컨트롤러, 입력 검증, 예외 처리기, `SecurityConfig`를 함께 사용한다.
로그인 테스트는 실제 인증 공급자와 비밀번호 인코더도 사용한다. 계정 조회와 외부 서비스는
mock으로 대체하므로 MySQL, Redis, SMTP 환경 변수 없이 실행할 수 있다.
기존 `BackendApplicationTests`는 이 명령의 실행 범위에 포함되지 않는다.

전체 애플리케이션 컨텍스트 테스트까지 실행하려면 로컬 MySQL·Redis를 준비하고,
`backend` 디렉터리에서 `.env.local`을 환경변수로 내보낸 뒤 실행한다.
Spring Boot와 Gradle은 `.env.local`을 자동으로 읽지 않는다.

```sh
set -a
source .env.local
set +a
./gradlew test redisIntegrationTest
```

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
일반 인증 요청은 회원 상태를 별도 조회하지 않는다. Workspace 목록은 기존 조회에서 활성 회원만 허용한다.

`WithdrawalIntegrationTest`는 실행 가능한 MySQL·Redis와 위의 환경 설정이 필요하다. 테스트용 DB에서
`./gradlew test --tests '*WithdrawalIntegrationTest'`를 실행하면, 로그인 우선·탈퇴 우선 경합과
세션 회수 실패 중의 접근 범위를 검사한다. 다른 서비스 테스트만 실행할 경우 이 클래스는 제외한다.
