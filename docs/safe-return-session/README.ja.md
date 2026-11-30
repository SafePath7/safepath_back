# 安全帰宅のアクティブセッション

[한국어](README.md) | [日本語](README.ja.md)

## 概要

`ActiveSessionStore` は、セッション ID、ユーザー ID、開始時刻、選択経路、安全状態をアプリケーションのメモリに保持します。JPA エンティティとは別のモデルであり、ユーザーごとにアクティブセッションは一つだけ作成できます。新しいセッションの安全状態は `SAFE` です。

セッションと安全状態はサーバー再起動時に失われ、複数のサーバーインスタンス間では共有されません。終了時には既存のリスクセッションスナップショットの終了処理が実行されます。アカウントや保護者権限の検証には既存のデータアクセスを使用します。

## 経路と保護者

セッション開始時に、経路推薦 `POST /api/routes` の結果から選んだ経路を任意の `selectedRoute` として渡せます。`guardianIds` には、本人以外の、承諾済みかつ位置情報の共有権限（`LOCATION`）を持つ保護者を 1 人以上指定します。重複 ID は一つにまとめられます。

```json
{
  "guardianIds": [2, 3],
  "selectedRoute": {
    "type": "SAFEST",
    "coordinates": [
      {"latitude": 35.8564, "longitude": 128.4938},
      {"latitude": 35.865, "longitude": 128.505}
    ],
    "distanceMeters": 1800,
    "durationSeconds": 1200,
    "safetyScore": 65,
    "destinationName": "CU 대구신당점"
  }
}
```

`destinationName` は任意で最大 200 文字です。サーバーは経路の座標、点数、種類、距離、時間などの範囲を検証しますが、送信された経路が推薦結果と一致するかは検証しません。

経路逸脱の質問に `YES` と回答すると、最後に受信した位置から既存経路の終点まで再検索し、元と同じ種類の経路をセッションに適用します。回答 API は再検索成功後に `204` を返します。アプリはセッション照会 API を再度呼び出して更新後の `selectedRoute` を確認できます。再検索に失敗した場合は既存経路を保持し、同じ質問に再回答できます。目的地の座標は別途保存されないため、既存経路の最後の座標を使用します。

所有者のセッション照会では `selectedRoute` も返されます。選択された保護者は `GET /api/guardian/monitoring/sessions/{sessionId}/route` で経路を照会できます。認証、承諾関係、選択状態および現在の `LOCATION` 権限が検証され、経路がない場合は `204` が返されます。

## REST API

セッション API は `Authorization: Bearer <Firebase ID token>` を使用します。Firebase 認証フィルターがトークンを検証し、Controller は UID から登録済みユーザーの内部 ID を取得します。リクエストのユーザー ID を認証情報として使用しません。

| API | メソッドとパス | リクエスト | 成功時 |
|---|---|---|---|
| セッション開始 | `POST /api/safe-return/sessions` | `{"guardianIds":[2,3]}`、`selectedRoute` は任意 | `201 Created`: `id`, `startedAt`, `channelId` |
| セッション照会 | `GET /api/safe-return/sessions/{sessionId}/status` | なし | `200 OK`: `id`, `startedAt`, `selectedRoute` |
| 安全状態変更 | `PATCH /api/internal/sessions/{sessionId}/safety-status` | `{"safetyStatus":"RISK_SUSPECTED"}` | `200 OK`: `sessionId`, `safetyStatus` |
| セッション終了 | `PATCH /api/safe-return/sessions/{sessionId}/end` | なし | `204 No Content` |

開始レスポンス例:

```json
{
  "id": "550e8400-e29b-41d4-a716-446655440000",
  "startedAt": "2026-11-15T09:00:00Z",
  "channelId": "generated-channel-id"
}
```

セッション照会レスポンスには `safetyStatus` は含まれません。位置メッセージで安全状態を確認できます。

### 安全状態変更

対象のアクティブセッション所有者の Firebase ID トークンを使用します。`X-Internal-Key` は不要です。AI サーバーが直接呼び出す場合は所有者の有効なトークンを受け取る必要があり、実際の AI サーバーとの連携は別途確認が必要です。

```http
PATCH /api/internal/sessions/{sessionId}/safety-status
Authorization: Bearer <セッション所有者の Firebase ID token>
Content-Type: application/json

{"safetyStatus":"RISK_SUSPECTED"}
```

成功時は `200 OK` と以下を返します。

```json
{"sessionId":"550e8400-e29b-41d4-a716-446655440000","safetyStatus":"RISK_SUSPECTED"}
```

指定できる値は `SAFE`（安全）、`RISK_SUSPECTED`（危険の疑い）、`EMERGENCY`（緊急）です。`UNKNOWN` は予約されていますが、この API では指定できず、例外時に自動設定される機能もありません。

状態変更時に通知は直ちに送信されません。その後に送信される WebSocket 位置メッセージの `safetyStatus` に反映されます。購読と位置送信の手順は [WebSocket 文書](../websocket/README.ja.md) を参照してください。

### エラー

Controller のエラーは `{ "code": String, "message": String }` 形式です。セキュリティフィルターが Controller に到達する前に拒否した場合は、ステータスコードのみを返すことがあります。

| HTTP | コード | 状況 |
|---|---|---|
| `400` | `INVALID_SESSION_ID` または `INVALID_REQUEST` | UUID またはリクエストが不正 |
| `401` | `UNAUTHENTICATED` | 認証なし、または無効な認証 |
| `403` | `USER_NOT_REGISTERED` 等 | 未登録ユーザー、または保護者の選択・照会権限なし |
| `404` | `SESSION_NOT_FOUND` | セッションが存在しない、終了済み、または所有者が異なる |
| `409` | `ACTIVE_SESSION_CONFLICT` | 同一ユーザーのアクティブセッションが既に存在する |
| `500` | `INTERNAL_ERROR` | 予期しない内部エラー |

所有者が異なる場合も `404` を返し、他人のセッションの存在を公開しません。

## セッションと WebSocket のライフサイクル

開始時には保護者の権限を検証してからセッション、保護者の選択情報、ユーザーと選択された保護者のためのチャンネルを作成し、セッション ID とチャンネル ID を関連付けます。開始レスポンスの `channelId` を位置情報の購読に使用できます。作成に失敗した場合は作成済みリソースを整理します。

終了時には所有者を検証し、スナップショット、チャンネル、関連付け、アクティブセッション、選択保護者を処理します。チャンネルの整理に失敗した場合は再試行できるよう情報を保持します。詳細は[保護者モニタリング文書](../guardian-monitoring/README.md)を参照してください。

## 主な実装

- `session/model/ActiveSession.java`：メモリ上のセッションと変更可能な安全状態。
- `session/store/ActiveSessionStore.java`：セッションの保存、検索、所有者を確認した状態変更・削除。
- `session/service/SafeReturnSessionService.java`：セッションの開始、照会、終了。
- `session/service/SessionSafetyStatusService.java`：安全状態の検証と変更。
- `session/controller/SafeReturnSessionController.java`：セッション開始・照会・終了 API。
- `session/controller/SessionSafetyStatusController.java`：安全状態変更 API。
- `session/exception/SafeReturnSessionExceptionHandler.java`：セッション関連 Controller の例外処理。

ストアはセッション UUID とユーザー ID をキーにしたインデックスを同期して更新し、同一ユーザーの重複セッションを防ぎます。アカウントと保護者の検証には既存のサービスを使用します。

## 永続化と例外処理

通常セッションは ActiveSession としてメモリに保持します。最初の PENDING イベントのトランザクションで RiskSessionBridge が同じ UUID の RiskSessionSnapshot とイベントを永続化します。終了時は既存のスナップショットを ENDED に更新し、メモリ上のセッション・選択保護者・チャンネルを整理します。通常セッションの DB 行は作成しません。初期 safetyStatus は SAFE で、状態は UNKNOWN、SAFE、RISK_SUSPECTED、EMERGENCY です。UNKNOWN は状態変更リクエストに使えません。セッションのライフサイクル、安全状態、リスクイベント状態は独立しています。PR #60 は重複開始に 409 ACTIVE_SESSION_CONFLICT、内部エラーに固定の公開メッセージと 500 INTERNAL_ERROR を返します。

## ユーザーの安全帰宅履歴

`RiskSessionHistoryController → RiskSessionHistoryService` が認証済み会員のスナップショットとイベントを取得します。メモリにのみ存在する通常セッションは履歴に含まれません。

| リクエスト | 成功レスポンス |
|---|---|
| `GET /api/safe-return/sessions/history?page=0&size=20` | `200 {items, hasNext}` |
| `GET /api/safe-return/sessions/{sessionId}?page=0&size=20` | `200` セッション詳細と `events: {items, hasNext}` |

`page` は 0 以上、`size` は 1～100、既定値は 0 と 20 です。詳細ではイベントをページングします。入力不正は `400`、未認証は `401`、対象なし・他人の履歴は `404` です。リクエストと JSON の例は[韓国語版](README.md#사용자-안전귀가-기록)を参照してください。

## 管理者の安全帰宅履歴

| リクエスト | 成功レスポンス |
|---|---|
| `GET /api/admin/safe-return/sessions` | `200 {items, hasNext}`、各項目に `userId` |
| `GET /api/admin/safe-return/sessions/{sessionId}` | `200` セッション詳細とイベントページ |
| `DELETE /api/admin/safe-return/sessions/{sessionId}` | `204`、本文なし |

`AdminRiskSessionHistoryController` は照会を `AdminRiskSessionHistoryService`、削除を `AdminRiskSessionDeletionService` に委譲します。サーバーが Firebase 管理者権限を確認し、一般会員は `403`、対象なしは `404` です。DB が `ENDED` でメモリ上にアクティブセッションがない場合のみ削除でき、それ以外は `409` です。

ユーザー → セッション → イベント → メディアの順にロックします。`EventMediaService` でファイルとメディア行を処理してから、イベントとセッションを削除します。同じユーザーの別履歴と他のユーザーの履歴は保持します。既定 **7 日**のメディア保持期限切れではファイルを削除し `storage_url` を空にしますが、イベントとメタデータ行は保持します。

## 最終統合検証

| 実行 | 結果 |
|---|---|
| STEP 07-2、以前の SHA `1924d6d` | 実 HTTP 72/72、アサーション 131/131 |
| STEP 07-3、`28858bd` | HTTP 32/32、HTTP アサーション 41/41、STOMP 65/65、CONNECTED 7/7、位置 MESSAGE 45 件、DB アサーション 8/8 |
| STEP 07-4、`28858bd` | Gradle 722 件、成功 687、失敗・エラー 0、Skip 35。bootJar 成功 |
| STEP 07-5A 別フィクスチャの Newman | リクエスト 12/12、アサーション 34/34 |
| STEP 07-5B ユーザー Desktop | リクエスト 12/12、アサーション 34/34 |
| 第 13 週のユーザー Desktop 成功累計 | 67 リクエスト、アサーション 177/177 |
| 隔離 DB | 孤児イベント・孤児メディア・重複 event_key は各 0 件 |

実行種別ごとの集計です。音声 DB 条件付き 33 件、Windows 条件付き 2 件、WS-01・WS-02、Android 実機、実外部 AI・Firebase・FCM・S3、本番デプロイとヘルスチェック、経路逸脱の YES 再探索、SUBSCRIBE・SEND・UNSUBSCRIBE receipt と Broker 内部の購読整理は未検証または保留です。

## テスト

Windows でのセッションサービス・ストアのテスト:

```powershell
.\gradlew.bat test --tests "com.safepath.backend.session.service.SafeReturnSessionServiceTest" --tests "com.safepath.backend.session.store.ActiveSessionStoreTest" --tests "com.safepath.backend.session.service.SessionSafetyStatusServiceTest"
```

Firebase 認証フィルターを通す Controller テスト:

```powershell
.\gradlew.bat test --tests "com.safepath.backend.session.controller.SafeReturnSessionControllerTest"
```

Controller テストは Firebase トークン検証結果とユーザー DB 照会をモック化し、実際の認証フィルターとセキュリティチェーンを使用します。認証情報や PostgreSQL は必要ありません。
