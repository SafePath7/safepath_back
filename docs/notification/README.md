# 알림 모듈

Firebase Cloud Messaging(FCM)을 통해 사용자와 보호자에게 푸시 알림을 전송한다.

## 구성

- `NotificationController`: 외부 알림 API 제공
- `NotificationService`: FCM 토큰 관리 및 내부 알림 발송
- `notification.exception.NotificationExceptionHandler`: 알림 API의 FCM 전송 예외 처리
- `FirebaseAuthenticationFilter`: Firebase ID 토큰을 검증해 요청자의 Firebase UID를 Spring Security 인증 정보에 저장

FCM 초기화는 `config/FirebaseConfig`가 담당한다. `GOOGLE_APPLICATION_CREDENTIALS`에는 Firebase 서비스 계정 JSON 파일의 경로가 설정되어야 한다.

## 외부 API

모든 API는 Firebase ID 토큰이 필요하다.

```http
Authorization: Bearer <Firebase ID token>
```

### FCM 토큰 갱신

기기 변경, 앱 재설치, 앱 데이터 초기화, `onNewToken()` 호출 또는 로그인 시 현재 기기의 FCM 토큰을 갱신한다.

```http
PUT /api/notifications/fcm-token
Content-Type: application/json

{
  "fcmToken": "현재_기기의_FCM_토큰"
}
```

- 성공: `204 No Content`
- 토큰 누락 또는 공백: `400 Bad Request`
- 로컬 DB 사용자가 없음: `404 Not Found`

### SOS 알림

로그인 사용자의 `ACCEPTED` 보호자에게 긴급 SOS 알림을 전송한다.

```http
POST /api/notifications/sos
```

성공 시 `202 Accepted`와 전송 결과를 반환한다.

```json
{
  "successCount": 2,
  "failureCount": 0
}
```

전송 가능한 보호자 토큰이 없으면 `202 Accepted`와 성공·실패 건수 `0`을 반환한다. 개별 발송 실패가 포함된 배치 응답은 `failureCount`에 반영되므로 `202`만으로 모든 기기의 수신을 보장하지 않는다. 로컬 DB에서 요청자를 찾지 못하면 `404`를 반환한다.

FCM 배치 호출 자체가 `FirebaseMessagingException`으로 실패하면 `502 Bad Gateway`와 다음 ProblemDetail을 반환한다. FCM 토큰이나 예외 상세는 응답에 포함하지 않는다.

```json
{
  "status": 502,
  "detail": "알림 서비스에 전송하지 못했습니다.",
  "code": "NOTIFICATION_DELIVERY_FAILED"
}
```

이 처리는 SOS API의 해당 예외에 적용된다. Firebase 초기화 실패 등 모든 종류의 장애를 `502`로 변환한다는 의미는 아니다.

## 내부 함수

다른 도메인 서비스는 아래 메서드를 호출해 알림을 보낸다. 알림 전송용 공개 API를 추가하지 않는다.

| 메서드 | 호출 시점 | 대상 |
| --- | --- | --- |
| `registerFcmToken(userId, fcmToken)` | 사용자 ID로 토큰을 등록하는 내부 메서드 | 사용자 본인 |
| `updateFcmToken(firebaseUid, fcmToken)` | FCM 토큰 갱신 API | 사용자 본인 |
| `sendGuardianRequestNotification(requesterId, guardianId)` | 보호자 연결 요청 DB 저장 직후 | 요청받은 보호자 |
| `sendSessionStartedNotification(userId, sessionId, guardianIds)` | 귀가 세션 시작 후 | 선택된 보호자 |
| `sendSessionEndedNotification(userId, sessionId, guardianIds)` | 귀가 세션 종료 후 | 선택된 보호자 |
| `sendDeletionReminderNotification(userId)` | 삭제 예정 알림을 보내는 내부 메서드 | 사용자 본인 |
| `notifyRiskEventUpdate(userId, eventType)` | 위험 이벤트 확정 후 알림 처리 | 수락된 보호자 |

`sendGuardianRequestNotification`, `sendDeletionReminderNotification`, `notifyRiskEventUpdate`는 전송 실패를 결과값으로 반환한다. 따라서 FCM 장애가 이미 저장된 요청·이벤트·삭제 작업을 롤백하지 않는다.

세션 시작·종료 알림은 선택된 보호자별 전송을 시도하고 실패 건수를 반환한다. 삭제 예정 알림 메서드는 존재하지만 현재 호출하는 스케줄러는 연결되어 있지 않다. `registerFcmToken` 역시 현재 운영 코드에서 호출하는 곳이 없으며, 외부 토큰 갱신 API는 `updateFcmToken`을 사용한다.

## 앱 연동

Android 앱은 로그인 후 및 `FirebaseMessagingService.onNewToken()`에서 FCM 토큰을 받아 `PUT /api/notifications/fcm-token`으로 전송해야 한다.

```kotlin
FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
    // Firebase ID 토큰을 Authorization 헤더에 넣어 서버로 전송
}

override fun onNewToken(token: String) {
    // 서버에 새 FCM 토큰 전송
}
```

## 테스트

단위 테스트:

```powershell
.\gradlew.bat test --tests "com.safepath.backend.notification.*"
```

이 테스트에는 컨트롤러, 세션 알림 및 예외 응답 테스트가 포함된다. 테스트 통과만으로 실제 푸시 수신이 검증되는 것은 아니다. 실제 수신 테스트에는 보호자 기기에서 발급된 FCM 토큰, `ACCEPTED` 보호자 관계, 동일 Firebase 프로젝트의 서비스 계정 키가 필요하다. Firebase ID 토큰과 FCM 토큰은 공유하거나 로그에 남기지 않는다.
