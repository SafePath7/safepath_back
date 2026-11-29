# 通知モジュール

Firebase Cloud Messaging（FCM）を利用し、ユーザーと保護者へプッシュ通知を送信します。

## 構成

- `NotificationController`: 外部向け通知 API を提供
- `NotificationService`: FCM トークン管理と内部通知の送信
- `notification.exception.NotificationExceptionHandler`: 通知 API の FCM 送信例外を処理
- `FirebaseAuthenticationFilter`: Firebase ID トークンを検証し、リクエスト元の Firebase UID を Spring Security の認証情報に保存

FCM の初期化は `config/FirebaseConfig` が担当します。`GOOGLE_APPLICATION_CREDENTIALS` には Firebase サービスアカウント JSON ファイルのパスを設定する必要があります。

## 外部 API

すべての API には Firebase ID トークンが必要です。

```http
Authorization: Bearer <Firebase ID token>
```

### FCM トークンの更新

機種変更、アプリ再インストール、アプリデータ初期化、`onNewToken()` の呼び出し、またはログイン時に現在の端末の FCM トークンを更新します。

```http
PUT /api/notifications/fcm-token
Content-Type: application/json

{
  "fcmToken": "現在の端末の_FCM_トークン"
}
```

- 成功: `204 No Content`
- トークンの欠落または空白: `400 Bad Request`
- ローカル DB にユーザーが存在しない: `404 Not Found`

### SOS 通知

ログイン中のユーザーに紐づく `ACCEPTED` 状態の保護者へ、緊急 SOS 通知を送信します。

```http
POST /api/notifications/sos
```

成功時は `202 Accepted` と送信結果を返します。

```json
{
  "successCount": 2,
  "failureCount": 0
}
```

送信可能な保護者トークンがない場合は、成功・失敗件数がともに `0` の `202 Accepted` を返します。バッチ内の個別送信失敗は `failureCount` に反映されるため、`202` だけでは全端末への受信を保証しません。ローカル DB にリクエスト元のユーザーがいない場合は `404` を返します。

FCM のバッチ呼び出し自体が `FirebaseMessagingException` で失敗した場合は、`502 Bad Gateway` と次の ProblemDetail を返します。FCM トークンや例外の詳細はレスポンスに含めません。

```json
{
  "status": 502,
  "detail": "알림 서비스에 전송하지 못했습니다.",
  "code": "NOTIFICATION_DELIVERY_FAILED"
}
```

この処理は SOS API の該当例外に適用されます。Firebase の初期化失敗など、すべての障害を `502` に変換するものではありません。

## 内部メソッド

他ドメインのサービスは、以下のメソッドを呼び出して通知を送信します。通知送信用の公開 API は追加しません。

| メソッド | 呼び出すタイミング | 宛先 |
| --- | --- | --- |
| `registerFcmToken(userId, fcmToken)` | ユーザー ID でトークンを登録する内部メソッド | ユーザー本人 |
| `updateFcmToken(firebaseUid, fcmToken)` | FCM トークン更新 API | ユーザー本人 |
| `sendGuardianRequestNotification(requesterId, guardianId)` | 保護者連携リクエストを DB に保存した直後 | リクエストを受けた保護者 |
| `sendSessionStartedNotification(userId, sessionId, guardianIds)` | 帰宅セッション開始後 | 選択された保護者 |
| `sendSessionEndedNotification(userId, sessionId, guardianIds)` | 帰宅セッション終了後 | 選択された保護者 |
| `sendDeletionReminderNotification(userId)` | 削除予定通知を送信する内部メソッド | ユーザー本人 |
| `notifyRiskEventUpdate(userId, eventType)` | リスクイベント確定後の通知処理 | 承認済み保護者 |

`sendGuardianRequestNotification`、`sendDeletionReminderNotification`、`notifyRiskEventUpdate` は、送信失敗を結果値として返します。そのため FCM 障害によって、すでに保存済みのリクエスト・イベント・削除処理がロールバックされることはありません。

セッション開始・終了通知は選択された保護者ごとに送信を試み、失敗件数を返します。削除予定通知のメソッドはありますが、現在これを呼び出すスケジューラは接続されていません。`registerFcmToken` も現在の運用コードからは呼び出されず、外部トークン更新 API は `updateFcmToken` を使用します。

## アプリ連携

Android アプリはログイン後、および `FirebaseMessagingService.onNewToken()` 実行時に FCM トークンを取得し、`PUT /api/notifications/fcm-token` に送信する必要があります。

```kotlin
FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
    // Firebase ID トークンを Authorization ヘッダーに設定してサーバーへ送信
}

override fun onNewToken(token: String) {
    // 新しい FCM トークンをサーバーへ送信
}
```

## テスト

単体テスト:

```powershell
.\gradlew.bat test --tests "com.safepath.backend.notification.*"
```

このテストにはコントローラー、セッション通知、例外レスポンスのテストが含まれます。テストの成功だけでは実際のプッシュ受信を検証できません。実機での受信テストには、保護者端末の FCM トークン、`ACCEPTED` 状態の保護者関係、同じ Firebase プロジェクトのサービスアカウントキーが必要です。Firebase ID トークンと FCM トークンは共有せず、ログにも出力しないでください。
