# 보호자 모니터링

[한국어](README.md) | [日本語](README.ja.md)

귀가 사용자는 세션 시작 시 현재 수락 관계와 LOCATION 권한이 있는 보호자를 선택합니다. `SelectedGuardianStore`는 세션별 선택을, `SessionChannelStore`는 세션 UUID와 채널 ID 매핑을 메모리에 보관합니다.

## 보호자 REST API

공통 접두사는 `/api/guardian/monitoring/sessions`입니다. 보호자의 Firebase 토큰에서 서버가 내부 ID를 해석합니다. 경로의 `userId`는 귀가 사용자의 내부 ID이고 `sessionId`는 UUID입니다.

| 요청 | 성공 응답 | 확인 범위 |
|---|---|---|
| `GET /users/{userId}/active` | `200 {id, startedAt}`. 해당 활성 세션이 없거나 선택되지 않았으면 `204` | 현재 ACCEPTED·LOCATION, 활성 세션과 선택 |
| `GET /{sessionId}/status` | `200 {id, startedAt}` | 활성 세션, 현재 ACCEPTED·LOCATION, 선택 |
| `GET /{sessionId}/route` | `200 SelectedRoute`, 선택 경로가 없으면 `204` | 상태 조회와 동일 |
| `GET /{sessionId}/channel` | `200 {channelId}` | 활성 세션, 소유자 제외, 선택과 양방향 채널 매핑. 현재 관계·LOCATION 재조회 없음 |

`GuardianMonitoringController → GuardianMonitoringQueryService → GuardianMonitoringService`가 처리합니다. 잘못된 ID·입력은 `400`, 미인증은 `401`, 권한 부족은 `403`, 없는 활성 세션은 `404`입니다. 활성 사용자 조회는 현재 권한 확인을 먼저 수행합니다.

## STOMP 위치 수신

보호자는 반환된 채널 ID로 `/topic/connections/{channelId}/locations`를 구독합니다. 귀가 사용자의 위치와 `safetyStatus`는 [WebSocket](../websocket/README.md)으로 전달됩니다. 현재 위치 SUBSCRIBE는 세션 시작 시 등록한 채널 참가자를 확인하며, 현재 DB 관계·LOCATION을 다시 읽지 않습니다. 권한 철회 후 기존 Broker 구독 차단과 WS-01·WS-02 개선은 후속 범위입니다.

STEP 07-2에서 두 보호자의 REST 조회를, STEP 07-3에서 두 보호자의 동일 위치 수신과 미선택 보호자의 구독 거부를 확인했습니다.

## 개발 이력

보호자 선택·채널 매핑의 단계별 설계와 초기 검증 기록은 [기준 커밋의 이전 문서](https://github.com/SafePath7/safepath_back/blob/28858bdccf4d89ff237b1a51a688208eeec3d3e6/docs/guardian-monitoring/README.md)에 보존돼 있습니다. 현재 API에는 위 표를 사용합니다.
