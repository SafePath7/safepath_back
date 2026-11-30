# 안전귀가 활성 세션 저장소

[한국어](README.md) | [日本語](README.ja.md)

## 선택 경로 연동

경로 추천 `POST /api/routes` 응답에서 선택한 경로를 세션 시작 요청의 `selectedRoute`로 전달할 수 있습니다. 기존 `guardianIds` 검증은 그대로이며, 기존 클라이언트와의 호환을 위해 `selectedRoute`는 선택 사항입니다.

```json
{
  "guardianIds": [2, 3],
  "selectedRoute": {
    "type": "SAFEST",
    "coordinates": [
      { "latitude": 35.8564, "longitude": 128.4938 },
      { "latitude": 35.865, "longitude": 128.505 }
    ],
    "distanceMeters": 1800,
    "durationSeconds": 1200,
    "safetyScore": 65,
    "destinationName": "CU 대구신당점"
  }
}
```

소유자의 `GET /api/safe-return/sessions/{sessionId}/status`는 `selectedRoute`를 함께 반환합니다. 선택된 보호자는 `GET /api/guardian/monitoring/sessions/{sessionId}/route`로 조회하며, 기존 인증과 수락 관계, 선택 보호자 여부 및 현재 LOCATION 권한을 검사합니다. 경로가 없는 세션은 보호자 경로 조회에서 204를 반환합니다.

`destinationName`은 프런트가 선택한 목적지 이름이며 선택 사항이고 최대 200자입니다. 생략하면 `null`입니다. 목적지 이름을 포함한 경로는 프런트가 보낸 값이며 서버가 추천 결과와 일치하는지 검증하지 않습니다. 좌표 범위, 좌표 수, 유형 및 거리·시간·점수 범위는 검증합니다. 세션과 같이 메모리에만 유지되므로 종료 또는 서버 재시작 시 사라지고 서버 인스턴스 간 공유되지 않습니다.

경로 이탈 질문에 `YES`로 응답하면 마지막으로 수신한 위치에서 기존 경로의 마지막 좌표까지 다시 탐색하고, 기존에 선택한 유형의 새 경로를 세션에 적용합니다. 응답 API는 재탐색 성공 후 `204`를 반환하며, 앱은 세션 조회 API를 다시 호출해 갱신된 `selectedRoute`를 확인할 수 있습니다. 재탐색이 실패하면 기존 경로를 유지하고 같은 질문에 다시 응답할 수 있습니다. 목적지 좌표는 별도로 저장하지 않으므로 기존 경로의 마지막 좌표를 사용합니다.

## 목적 및 범위

`ActiveSessionStore`는 일반적인 활성 안전귀가 세션을 애플리케이션 프로세스의 메모리에 보관합니다. 저장소 자체는 데이터베이스를 사용하거나 HTTP 엔드포인트를 구현하지 않습니다.

메모리 기반 모델은 JPA 엔티티와 별개입니다. 세션 ID, 사용자 ID, 시작 시각, 선택 경로와 안전 상태를 보관합니다. 새 세션의 기본 안전 상태는 `SAFE`입니다.

## 프로젝트 구조

- `src/main/java/com/safepath/backend/session/model/ActiveSession.java` — 안전 상태를 갱신할 수 있는 메모리 기반 세션 모델
- `src/main/java/com/safepath/backend/session/store/ActiveSessionStore.java` — 메모리 저장 및 조회 기능을 제공하는 Spring 컴포넌트
- `src/main/java/com/safepath/backend/session/service/SafeReturnSessionService.java` — 세션 시작, 활성 세션 조회, 종료 비즈니스 로직
- `src/main/java/com/safepath/backend/session/controller/SafeReturnSessionController.java` — REST API 요청 처리
- `src/main/java/com/safepath/backend/session/controller/SessionSafetyStatusController.java` — 안전 상태 변경 API
- `src/main/java/com/safepath/backend/session/service/SessionSafetyStatusService.java` — 안전 상태 검증 및 변경
- `src/main/java/com/safepath/backend/session/exception/SafeReturnSessionExceptionHandler.java` — 세션 Controller 범위 예외 처리
- `src/main/java/com/safepath/backend/session/dto/ActiveSessionResponse.java` — 활성 세션 응답 DTO
- `src/main/java/com/safepath/backend/session/dto/SessionApiErrorResponse.java` — 오류 응답 DTO
- `src/test/java/com/safepath/backend/session/store/ActiveSessionStoreTest.java` — 저장소 단위 테스트
- `src/test/java/com/safepath/backend/session/service/SafeReturnSessionServiceTest.java` — 세션 서비스 단위 테스트

## 세션 시작

`startSession(Long userId, Collection<Long> guardianIds, SelectedRoute selectedRoute)`는 보호자와 위치 공유 권한을 검증한 뒤 UUID와 UTC 기준 시작 시각을 생성하고 활성 세션을 저장합니다. 선택 경로는 생략할 수 있습니다.

동일 사용자에게 이미 활성 세션이 있다면 저장소가 `IllegalStateException`을 발생시킵니다. 서비스는 별도로 조회한 뒤 저장하는 방식 대신 저장소의 원자적 중복 검사를 이용합니다.

Controller는 Firebase 인증 필터가 검증한 UID를 `UserService`로 조회한 뒤 DB의 `Long userId`를 전달합니다.

## REST API

모든 세션 요청은 `Authorization: Bearer <Firebase ID token>`을 사용합니다. Firebase 인증 필터가 토큰을 검증하고 principal에 UID 문자열을 설정합니다. Controller는 `UserService.findUserIdByFirebaseUid(String)`으로 가입된 사용자의 DB `Long userId`를 조회합니다. 인증되지 않은 요청은 `401`, Firebase 인증은 됐지만 가입되지 않은 UID는 `403 USER_NOT_REGISTERED`를 받습니다. 사용자 ID는 요청 본문, 쿼리 또는 임의 헤더에서 가져오지 않습니다.

| API 이름 | HTTP Method 및 경로 | Request JSON | 성공 Response JSON |
|---|---|---|---|
| 세션 시작 | `POST /api/safe-return/sessions` | `{"guardianIds":[2,3]}` | `201 Created`, `{id, startedAt, channelId}` |
| 세션 상태 조회 | `GET /api/safe-return/sessions/{sessionId}/status` (`sessionId`: UUID) | 없음 | `200 OK`, 아래 세션 JSON |
| 안전 상태 변경 (`updateSessionSafetyStatus`) | `PATCH /api/internal/sessions/{sessionId}/safety-status` | `{"safetyStatus":"RISK_SUSPECTED"}` | `200 OK`, `{sessionId, safetyStatus}` |
| 세션 종료 | `PATCH /api/safe-return/sessions/{sessionId}/end` (`sessionId`: UUID) | 없음 | `204 No Content`, body 없음 |

세션 조회 응답은 `id`, `startedAt`, `selectedRoute`를 포함하며 `safetyStatus`는 포함하지 않습니다. 시작 응답에는 생성된 채널의 `channelId`도 포함됩니다.

시작 요청의 `guardianIds`는 최소 1명 이상이어야 하며, 전체 보호자가 수락 관계와 LOCATION 권한을 통과해야 합니다. 본인·유효하지 않은 ID를 거부하고, 중복 ID는 기존 Service 정책대로 하나로 합칩니다. 인증된 사용자의 ID만 사용합니다. Body 없는 요청은 `400 INVALID_REQUEST`를 받습니다.

시작 성공 응답 예시(실제 값은 요청마다 생성):

```json
{
  "id": "550e8400-e29b-41d4-a716-446655440000",
  "startedAt": "2026-11-15T09:00:00Z",
  "channelId": "generated-channel-id"
}
```

### 안전 상태 변경

활성 세션 소유자의 Firebase ID 토큰으로 호출합니다. `X-Internal-Key`는 필요하지 않습니다. AI 서버가 직접 호출하려면 해당 소유자의 유효한 토큰을 전달받아야 하며, AI 서버와의 실제 연동은 별도로 확인해야 합니다.

```http
PATCH /api/internal/sessions/{sessionId}/safety-status
Authorization: Bearer <세션 소유자의 Firebase ID token>
Content-Type: application/json

{"safetyStatus":"RISK_SUSPECTED"}
```

성공하면 `200 OK`와 함께 다음 형식으로 반환합니다.

```json
{"sessionId":"550e8400-e29b-41d4-a716-446655440000","safetyStatus":"RISK_SUSPECTED"}
```

요청 가능한 값은 `SAFE`(안전), `RISK_SUSPECTED`(위험 의심), `EMERGENCY`(긴급)입니다. `UNKNOWN`은 예외용으로 유지되지만 변경 API에서는 허용하지 않으며, 예외 시 자동 설정하는 기능은 없습니다. 상태 변경은 알림을 즉시 발송하지 않고, 이후 전달되는 WebSocket 위치 메시지의 `safetyStatus`에 반영됩니다. 상태는 메모리에만 보관되어 서버 재시작 시 사라집니다.

현재 `session.exception.SafeReturnSessionExceptionHandler`는 세션 Controller, 안전 상태 변경 Controller와 GuardianMonitoringController에 적용됩니다. 오류 JSON은 `{ "code": String, "message": String }` 형식입니다. 보안 필터가 Controller 진입 전에 거부한 요청은 기존 설정대로 상태 코드만 반환할 수 있습니다.

```json
{
  "code": "SESSION_NOT_FOUND",
  "message": "The active session was not found."
}
```

| HTTP 상태 코드 | 오류 코드 | 발생 상황 |
|---|---|---|
| `400 Bad Request` | `INVALID_SESSION_ID` 또는 `INVALID_REQUEST` | UUID 형식 오류 또는 잘못된 요청 |
| `401 Unauthorized` | `UNAUTHENTICATED` | 인증 누락 또는 지원되지 않는 인증 |
| `403 Forbidden` | `USER_NOT_REGISTERED` | 미가입 또는 보호자 선택·모니터링 권한 거부. 기존 AccessDeniedException 매핑 유지로 코드·메시지가 권한 거부 사유를 세분하지 않음 |
| `404 Not Found` | `SESSION_NOT_FOUND` | 세션 없음, 이미 종료됨, 또는 소유자가 다름 |
| `409 Conflict` | `ACTIVE_SESSION_CONFLICT` | 동일 사용자의 활성 세션 중복 시작 |
| `500 Internal Server Error` | `INTERNAL_ERROR` | 예상하지 못한 서버 오류(내부 예외 상세 내용은 노출하지 않음) |

소유권 불일치에 대한 `404` 응답은 현재 구현 정책으로, 다른 사용자의 세션 존재 여부를 노출하지 않습니다.

### Postman 요청 예시

요청에는 Firebase ID token을 사용하며 사용자 ID를 별도로 전달하지 않습니다.

```http
POST http://127.0.0.1:8080/api/safe-return/sessions
Authorization: Bearer <Firebase ID token>
Content-Type: application/json

{"guardianIds":[2,3]}
```

```http
GET http://127.0.0.1:8080/api/safe-return/sessions/{반환된-session-id}/status
Authorization: Bearer <Firebase ID token>
```

```http
PATCH http://127.0.0.1:8080/api/internal/sessions/{반환된-session-id}/safety-status
Authorization: Bearer <세션 소유자의 Firebase ID token>
Content-Type: application/json

{"safetyStatus":"EMERGENCY"}
```

```http
PATCH http://127.0.0.1:8080/api/safe-return/sessions/{반환된-session-id}/end
Authorization: Bearer <Firebase ID token>
```

조회와 종료에는 요청 본문이 필요하지 않습니다. 안전 상태의 기본값과 변경 후 값은 WebSocket 위치 메시지에서 확인할 수 있습니다. 구독과 위치 전송 방법은 [WebSocket 문서](../websocket/README.md)를 참고하세요.

## 주요 메서드

- `void saveSession(ActiveSession session)` — 세션 저장. 동일 UUID 또는 동일 사용자의 활성 세션이 존재하면 `IllegalStateException` 발생
- `Optional<ActiveSession> findById(UUID sessionId)` — UUID로 세션 조회
- `Optional<ActiveSession> findByUserId(Long userId)` — 사용자의 활성 세션 조회
- `void remove(UUID sessionId)` — 세션 제거. 존재하지 않는 ID를 제거해도 영향 없음
- `void endSession(UUID sessionId, Long userId)` — 소유자가 일치할 때만 활성 세션 제거. 입력값이 유효하지 않으면 `IllegalArgumentException`, 세션이 없거나 이미 종료되었으면 `NoSuchElementException`, 다른 사용자의 세션이면 `SecurityException` 발생
- `ActiveSession getSessionStatus(UUID sessionId, Long userId)` — 소유권을 검사한 후 활성 세션 반환
- `removeIfOwned(UUID, Long)` — 저장소에서 존재 여부 및 소유권을 확인하고 두 인덱스에서 세션 제거
- `SessionSafetyStatusService.update(UUID, Long, SafetyStatus)` — 소유자의 활성 세션 안전 상태 변경
- `SafeReturnSessionController` — 세션 시작·조회·종료를 제공하며, Firebase UID를 공용 `UserService`로 DB 사용자 ID에 매핑

사용 예시:

```java
ActiveSession session = safeReturnSessionService.startSession(42L, List.of(2L));
Optional<ActiveSession> found = activeSessionStore.findById(session.id());
safeReturnSessionService.endSession(session.id(), 42L);
```

## 데이터 일관성 및 제한 사항

저장소는 세션 UUID와 사용자 ID를 각각 키로 하는 동시성 해시 맵을 사용합니다. 공개 메서드에서 접근을 동기화하여 두 인덱스를 원자적으로 갱신하고, 동일 사용자의 동시 세션 생성 요청이 기존 값을 조용히 덮어쓰지 못하도록 합니다. 사용자당 활성 세션은 하나만 허용됩니다.

세션 종료 시 동기화된 `removeIfOwned(UUID, Long)` 작업으로 세션 존재 여부와 소유권을 검사한 뒤, 하나의 잠금 구간에서 두 인덱스의 값을 제거합니다. 다른 사용자는 세션을 삭제할 수 없습니다. 동일 세션에 종료 요청이 동시에 발생하면 하나만 성공하며, 이후 요청은 이미 종료된 세션과 동일한 조회 실패 오류를 받습니다. 종료 후에는 해당 사용자가 새 활성 세션을 시작할 수 있습니다.

메모리 데이터는 애플리케이션 프로세스 재시작 시 사라지고, 여러 서버 인스턴스 간에 공유되지 않습니다. 다중 인스턴스 간 조정은 별도 설계가 필요합니다.

## 영속화 및 예외 처리

정상 세션은 ActiveSession으로 메모리에 보관합니다. 첫 위험 이벤트 PENDING 트랜잭션에서 RiskSessionBridge가 같은 UUID의 RiskSessionSnapshot과 이벤트를 영속화합니다. 종료 시 기존 스냅샷을 ENDED로 갱신하고 메모리 세션·선택 보호자·채널을 정리합니다. 정상 세션은 DB에 행을 만들지 않습니다. 초기 safetyStatus는 SAFE이며 상태 집합은 UNKNOWN, SAFE, RISK_SUSPECTED, EMERGENCY입니다. UNKNOWN은 안전 상태 변경 요청에 사용할 수 없습니다. 세션 생명주기, safetyStatus, 위험 이벤트 상태는 독립입니다. PR #60은 중복 시작에 409 ACTIVE_SESSION_CONFLICT, 내부 오류에 고정 공개 메시지와 500 INTERNAL_ERROR를 반환합니다.

## 데이터베이스 및 설정

활성 세션과 안전 상태는 메모리에 보관합니다. 세션 종료 시 기존 위험 세션 스냅샷 종료 처리를 수행하며, 계정 및 보호자 권한 검증에는 기존 데이터 접근이 사용됩니다. 안전 상태 변경을 위한 별도 DB 스키마는 없습니다.

## 사용자 안전귀가 기록

Firebase 인증에서 해석한 사용자 ID로 `RiskSessionHistoryController → RiskSessionHistoryService`가 스냅샷과 이벤트를 조회합니다. 정상 메모리 세션은 기록 목록에 포함되지 않습니다.

| 요청 | 응답 |
|---|---|
| `GET /api/safe-return/sessions/history?page=0&size=20` | `200 {items, hasNext}` |
| `GET /api/safe-return/sessions/{sessionId}?page=0&size=20` | `200` 세션 상세와 `events: {items, hasNext}` |

`page`는 0부터, `size`는 1~100이며 기본값은 0과 20입니다. 상세에서는 이벤트를 페이징합니다. 유효하지 않은 입력은 `400`, 미인증은 `401`, 없는 기록이나 타인 기록은 `404`입니다.

```http
GET /api/safe-return/sessions/history?page=0&size=20
Authorization: Bearer <Firebase ID token>
```

```json
{"items":[{"sessionId":"12345678-1234-4234-8234-123456789abc","startedAt":"2026-11-29T12:00:00","endedAt":"2026-11-29T12:15:00","sessionStatus":"ENDED"}],"hasNext":false}
```

```http
GET /api/safe-return/sessions/12345678-1234-4234-8234-123456789abc?page=0&size=20
Authorization: Bearer <Firebase ID token>
```

```json
{"sessionId":"12345678-1234-4234-8234-123456789abc","startedAt":"2026-11-29T12:00:00","endedAt":"2026-11-29T12:15:00","sessionStatus":"ENDED","events":{"items":[],"hasNext":false}}
```

## 관리자 안전귀가 기록

| 요청 | 성공 응답 |
|---|---|
| `GET /api/admin/safe-return/sessions` | `200 {items, hasNext}`, 세션별 `userId` 포함 |
| `GET /api/admin/safe-return/sessions/{sessionId}` | `200` 세션 상세 및 이벤트 페이지 |
| `DELETE /api/admin/safe-return/sessions/{sessionId}` | `204`, 빈 응답 본문 |

`AdminRiskSessionHistoryController`는 조회를 `AdminRiskSessionHistoryService`, 삭제를 `AdminRiskSessionDeletionService`에 위임합니다. 서버가 확인한 Firebase 관리자 권한이 필요하며 일반 사용자는 `403`, 없는 대상은 `404`입니다. DB가 `ENDED`이고 메모리 활성 세션이 없을 때만 삭제하며 그 외 상태는 `409`입니다.

사용자 → 세션 → 이벤트 → 미디어 순으로 잠금을 획득합니다. `EventMediaService`를 통해 관련 파일과 메타데이터를 처리한 뒤 이벤트와 세션을 삭제합니다. 동일 사용자의 다른 기록 및 다른 사용자의 기록은 대상에 포함되지 않습니다. 미디어 보존 만료는 기본 **7일**이 지나면 저장 파일을 제거하고 `storage_url`을 비우며 이벤트와 메타데이터 행을 유지하는 별도 정책입니다.

## 최종 통합 검증

| 실행 | 결과 |
|---|---|
| STEP 07-2, 이전 SHA `1924d6d` | 실제 HTTP 72/72, assertion 131/131 |
| STEP 07-3, `28858bd` | HTTP 32/32, HTTP assertion 41/41, STOMP assertion 65/65, CONNECTED 7/7, 위치 MESSAGE 45개, DB assertion 8/8 |
| STEP 07-4, `28858bd` | Gradle 722건 중 687건 성공, 실패·오류 0, Skip 35. bootJar 성공 |
| STEP 07-5A 별도 Newman | 요청 12/12, assertion 34/34 |
| STEP 07-5B 사용자 Desktop | 요청 12/12, assertion 34/34 |
| 13주차 사용자 Desktop 성공 누적 | 요청 67개, assertion 177/177 |
| 격리 DB | 고아 이벤트·고아 미디어·중복 event_key 각각 0건 |

실행 종류별 수치입니다. 음성 DB 조건부 33건, Windows 조건부 2건, WS-01·WS-02, Android 실기, 실제 외부 AI·Firebase·FCM·S3, 운영 배포·헬스체크, 경로 이탈 YES 재탐색, SUBSCRIBE·SEND·UNSUBSCRIBE receipt와 Broker 내부 구독 정리는 미검증 또는 보류입니다.

## 테스트 실행 방법

Windows에서 세션 서비스 및 저장소 단위 테스트 실행:

```powershell
.\gradlew.bat test --tests "com.safepath.backend.session.service.SafeReturnSessionServiceTest" --tests "com.safepath.backend.session.store.ActiveSessionStoreTest"
```

Firebase 인증 필터를 통한 세션 Controller 테스트 실행:

```powershell
.\gradlew.bat test --tests "com.safepath.backend.session.controller.SafeReturnSessionControllerTest"
```

Controller 테스트는 Firebase 토큰 검증 결과와 사용자 DB 조회를 mock으로 대체하지만, 실제 `FirebaseAuthenticationFilter`와 공통 `SecurityConfig` 체인을 사용합니다. Firebase 인증 정보나 PostgreSQL 연결은 필요하지 않습니다.

단위 및 통합 테스트에서는 세션 저장과 두 ID 기준 조회, 미존재 세션 조회, 제거, 중복 UUID·사용자 차단, 모델의 null 검증, 세션 시작과 저장, UUID·시작 시각 생성, 잘못된 사용자 ID, 동시 세션 시작, 소유자 조회, 삭제된 세션, 잘못된 인자, 타 사용자 접근 거부를 검증합니다.

종료 테스트에서는 소유자만 제거 가능한지, 두 인덱스에서 제거되는지, 종료 후 재시작이 가능한지, 존재하지 않거나 이미 종료된 세션 처리, 잘못된 입력, 동시 종료 요청 등을 확인합니다.

### Firebase 인증 연동 전의 테스트 기록 (참고용)

다음 결과는 임시 로컬 인증을 사용하던 이전 코드의 기록이며 현재 인증 경로의 검증 결과가 아닙니다.
- 실행 명령어: `.\gradlew.bat test`
- 기록된 결과: **총 25개 테스트 중 25개 통과, 실패 0개, 오류 0개, 건너뜀 0개**
- `SafeReturnSessionServiceTest`: 15개 통과
- `ActiveSessionStoreTest`: 9개 통과
- `BackendApplicationTests.contextLoads()`: 1개 통과
- `local` 프로필로 Spring Boot를 시작하여 Docker PostgreSQL에 정상 연결
- Flyway V1 마이그레이션 정상 적용
- 이전 `contextLoads()` 실패는 기본 프로필에 DataSource URL이 없어서 발생했으며, `local` 프로필 및 DB 환경변수를 설정한 후 통과

## 현재 구현 상태

- 세션 시작·조회·종료와 안전 상태 변경을 지원합니다.
- 소유권 불일치 및 활성 세션 미존재는 `404 SESSION_NOT_FOUND`로 처리합니다.
- 상태 변경 API는 Firebase 토큰과 세션 소유권을 검증합니다.
- 활성 세션과 안전 상태는 서버 재시작 시 유지되지 않습니다.

## 선택 보호자 종료 정리

SafeReturnSessionService는 SelectedGuardianStore도 생성자로 주입받는다.
정상 종료 시 기존 소유권 검사와 두 활성 세션 인덱스 제거를 유지하면서,
같은 세션 UUID의 선택 보호자 목록도 삭제한다. 종료 실패 시 목록은 변경하지 않는다.
선택 저장의 활성 확인과 종료 정리는 동일 ActiveSessionStore 잠금으로 조정한다.
자세한 내부 계약과 테스트는 ../guardian-monitoring/README.md를 참고한다.
기존 REST URL, Request, Response 및 Firebase 인증 흐름은 변경하지 않는다.
## WebSocket 채널 연동

세션 시작 시 사용자와 선택한 보호자가 참여할 수 있는 채널을 생성하고 세션 ID에 매핑합니다. 시작 응답의 `channelId`를 사용해 위치를 구독할 수 있습니다. 생성·매핑 실패 시 생성한 리소스를 정리하며, 종료 시 채널과 매핑, 활성 세션, 선택 보호자 정보를 정리합니다. 채널 정리에 실패하면 종료 재시도를 위해 정보를 보존합니다. 자세한 내용은 [보호자 모니터링 문서](../guardian-monitoring/README.md)를 참고하세요.
