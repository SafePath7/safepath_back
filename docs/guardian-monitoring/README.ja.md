# 保護者モニタリング

[한국어](README.md) | [日本語](README.ja.md)

この文書は現在の Controller と Service に基づく概要です。[韓国語版](README.md)には過去の実装・検討記録も含まれ、一部は現在の動作と異なります。

## 概要

安全帰宅のセッション開始時に、ユーザーが位置共有する保護者を選択します。保護者は Firebase ID トークンで認証され、許可されたセッションの情報・経路・位置共有用チャンネルを利用します。位置は WebSocket/STOMP を通じて配信されます。

セッション、選択保護者、チャンネルの対応関係はアプリケーションのメモリに保持されます。サーバー再起動後は失われ、複数インスタンス間では共有されません。

## セッション開始

帰宅ユーザーが `POST /api/safe-return/sessions` に Firebase ID トークンと保護者の内部 DB ID を送ります。保護者は本人以外で、位置共有の権限を持つ必要があります。`selectedRoute` は任意です。

```http
POST /api/safe-return/sessions
Authorization: Bearer <帰宅ユーザーの Firebase ID token>
Content-Type: application/json

{"guardianIds":[2,3]}
```

成功すると `201 Created` とセッションの `id`、`startedAt`、`channelId` を返します。1 ユーザーにつきアクティブセッションは 1 件です。終了は所有者が `PATCH /api/safe-return/sessions/{sessionId}/end` を呼びます。開始と終了の詳細は[セッション文書](../safe-return-session/README.ja.md)を参照してください。

## 保護者向け REST API

いずれも保護者本人の Firebase ID トークンを使用します。`guardianId` をリクエストから受け取らず、認証済み UID をサーバーが内部 DB ID に変換します。`userId` は帰宅ユーザーの内部 DB ID、`sessionId` はセッション開始時に発行された UUID です。

| メソッドとパス | 成功時 | 主な確認 |
|---|---|---|
| `GET /api/guardian/monitoring/sessions/users/{userId}/active` | `200 {id, startedAt}`、対象のセッションがなければ `204` | 所有者本人ではないこと、`LOCATION` 権限、セッションでの保護者選択 |
| `GET /api/guardian/monitoring/sessions/{sessionId}/status` | `200 {id, startedAt}` | 所有者本人ではないこと、`LOCATION` 権限、保護者選択 |
| `GET /api/guardian/monitoring/sessions/{sessionId}/route` | `200` で選択経路、経路がなければ `204` | status と同じ権限確認 |
| `GET /api/guardian/monitoring/sessions/{sessionId}/channel` | `200 {channelId}` | アクティブセッション、所有者本人ではないこと、保護者選択、チャンネルの対応関係 |

`status` レスポンスはセッションの ID と開始時刻であり、`safetyStatus` を含みません。位置情報は STOMP を通じて受信します。

### チャンネル取得例

```http
GET /api/guardian/monitoring/sessions/{sessionId}/channel
Authorization: Bearer <保護者の Firebase ID token>
```

```json
{"channelId":"generated-channel-id"}
```

取得した `channelId` は位置情報の WebSocket 購読に使用します。チャンネル API の実装は選択保護者と対応関係を確認しますが、呼び出し時に `LOCATION` 権限を再確認していません。権限の扱いは実際のコードを基準に確認してください。

## WebSocket による位置共有

`ws://<host>/ws` に接続し、STOMP `CONNECT` の `Authorization` ヘッダーに Firebase ID トークンを指定します。保護者は `/topic/connections/{channelId}/locations` を購読し、帰宅ユーザーは `/app/connections/{channelId}/locations` に位置を送信します。接続・認証・購読の詳細は [WebSocket 文書](../websocket/README.ja.md)を参照してください。

位置メッセージには緯度、経度、測定時刻などとともに `safetyStatus` が含まれます。新しいセッションの初期値は `SAFE` で、`RISK_SUSPECTED`、`EMERGENCY` に変更できます。変更後の状態は次に中継される位置メッセージに反映されます。状態変更だけで独立した WebSocket メッセージが送信されるわけではありません。位置 SUBSCRIBE は開始時のチャンネル参加者を確認します。現在の DB 関係・LOCATION は再照会しません。権限撤回後の既存 Broker 購読停止、WS-01・WS-02 は今後の対象です。STEP 07-2 で保護者 2 名の REST、STEP 07-3 で同じ位置の同時受信と未選択保護者の拒否を確認しました。

## 主な実装

- `monitoring/controller/GuardianMonitoringController.java`：保護者向け REST API。
- `monitoring/service/GuardianMonitoringQueryService.java`：認証済み Firebase UID から保護者の DB ID を解決。
- `monitoring/service/GuardianMonitoringService.java`：セッション、保護者選択、権限、チャンネル対応関係の検証。
- `session/store/ActiveSessionStore.java`：アクティブセッションのメモリ内保持。
- `session/store/SelectedGuardianStore.java`：セッションごとの選択保護者の保持。
- `session/store/SessionChannelStore.java`：セッション ID とチャンネル ID の対応付け。
- `websocket/LocationUpdateController.java`：認証された帰宅ユーザーの位置をチャンネルへ中継。

## エラーとテスト

不正な ID・リクエストは `400`、認証なしは `401`、権限不足は `403`、存在しない／終了したセッションは `404` が基本です。Controller のエラーは既存の `{code, message}` 形式を使用し、フィルターで拒否された場合は本文がないことがあります。

関連テストの実行例（Windows）:

```powershell
.\gradlew.bat test --tests "com.safepath.backend.session.service.GuardianMonitoringServiceTest" --tests "com.safepath.backend.session.service.GuardianMonitoringQueryServiceTest" --tests "com.safepath.backend.session.controller.SafeReturnSessionControllerTest"
```

Firebase 検証やデータアクセスをモックするテストは、実際の Firebase アカウント・DB・AI サーバーとの接続を確認する E2E テストではありません。
