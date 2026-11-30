# 사용자 음성 프로필

## 현재 API

| 요청 | 결과 |
|---|---|
| `POST /api/voice-profiles` | 본인 신규 등록, `201`. 이미 등록돼 있으면 `409` |
| `GET /api/voice-profiles/me` | `200`과 `registered`, `consentedAt`, `createdAt`, `updatedAt`. 미등록 시 `registered=false`, 나머지는 null |
| `PUT /api/voice-profiles/me` | 본인 기존 프로필 갱신, `204`. 프로필 부재 `404` |
| `DELETE /api/voice-profiles/me` | 본인 프로필 삭제, `204`. 미등록이면 `404` |
| `GET /api/voice-profiles/me/features` | 인증된 본인과 `X-Internal-Key` 확인 후 특징 응답 `200`, 키 불일치 `403`, 프로필 부재 `404`. `Cache-Control: no-store` |

모든 요청은 Firebase ID 토큰을 사용합니다. 등록·수정은 multipart `profile` JSON, `file` 필수, `urgentFile` 선택입니다. `profile`의 주요 필드는 `speakerEmbedding`, `baselineVolume`, `baselinePitch`, `modelVersion`, 선택적 `baselineDetails`입니다. 잘못된 입력은 `400`, 미인증은 `401`, DB 등 내부 실패는 공개 메시지가 제한된 `500 INTERNAL_ERROR`입니다. 공개 본인 조회에는 임베딩, 기준 특징, 오디오 저장 경로가 포함되지 않습니다. 내부 특징 조회는 임베딩과 기준 특징·모델 정보를 반환하며 실제 외부 AI 실행을 의미하지 않습니다.

### 등록·수정의 `profile` 파트

`speakerEmbedding`은 192차원 벡터입니다. 모든 원소는 유한한 실수여야 하며 `NaN`과 양·음의 `Infinity`는 허용하지 않습니다. L2 norm은 1이어야 하며 허용 오차는 **±0.001**입니다. 이 조건을 충족하지 않으면 `400 INVALID_REQUEST`와 공개 오류 상세 메시지 “음성 프로필 입력값이 유효하지 않습니다.”를 반환합니다.

아래는 등록과 수정에 공통으로 사용할 수 있는 **완전한 `profile` JSON 파트 예시**입니다. 임베딩은 형식 검증용 합성 벡터입니다. 실제 multipart 요청에는 유효한 음성 `file` 파트도 필요합니다.

```json
{
  "speakerEmbedding": [
    1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
  ],
  "baselineVolume": 0.1,
  "baselinePitch": 120.0,
  "modelVersion": "example-model-v1"
}
```

### 내부 특징 조회 인증

`GET /api/voice-profiles/me/features`는 Firebase ID 토큰으로 인증된 본인만 조회할 수 있으며, `X-Internal-Key` 헤더 값도 서버 환경변수 `SAFEPATH_AI_INTERNAL_KEY`에 설정한 값과 일치해야 합니다. 헤더 누락·불일치 또는 서버 키 미설정은 인증된 요청에 대해 `403 FORBIDDEN`으로 처리합니다. 미인증 요청은 `401`입니다.

```dotenv
SAFEPATH_AI_INTERNAL_KEY=<your-internal-ai-key>
```

```http
GET /api/voice-profiles/me/features
Authorization: Bearer <your-firebase-id-token>
X-Internal-Key: <your-internal-ai-key>
```

공개 `GET /api/voice-profiles/me` 응답에는 임베딩, 기준 음성 특징, 오디오 파일 참조나 경로가 포함되지 않습니다.

## 구현과 저장

- `VoiceProfileController`는 쓰기를 `VoiceProfileRegistrationService`에, 본인 조회를 `VoiceProfileService`에, 특징 조회를 `VoiceProfileFeatureService`에 위임합니다.
- `VoiceProfileRegistrationService`는 `VoiceAudioStorage`와 DB 변경을 조율하고 사용자 잠금으로 쓰기를 직렬화합니다. 실패 시 새 파일을, 성공한 교체·삭제 후에는 참조가 끊긴 이전 파일을 정리합니다. 재시도 상태는 프로세스 메모리에 있으며 자동 스케줄러나 영속 복구 큐는 없습니다.
- `VoiceProfileRepository`는 `JpaRepository<VoiceProfile, Long>`을 상속합니다. `voice_profiles.user_id`는 PK 및 사용자 FK입니다. 임베딩은 **Java `float[]` / PostgreSQL `REAL[]`**입니다. V3에서 `baseline_details`와 `urgent_audio_file_url`이 추가됐습니다.
- STEP 07-4에서 음성 관련 실행 대상 153건이 통과했습니다. 기존 주소 조건의 음성 DB 33건과 Windows 조건부 2건은 Skip됐습니다.

## 로컬 음성 저장소

로컬 저장소는 파일당 최대 10 MiB의 WAV·M4A·MP3를 구조 검증하고 AES-256-GCM으로 암호화합니다. 전역 multipart 요청 한도는 11 MB입니다. 내부 파일 참조 형식은 `voice-audio:<UUID>`이며 공개 다운로드 API는 제공하지 않습니다.

### 로컬 설정

실행 계정만 접근할 수 있는 애플리케이션 외부의 전용 절대 경로를 먼저 생성한다. 공개 웹 폴더나 심볼릭 링크를 쓰지 않으며, 파일시스템은 하드 링크를 지원해야 한다. 전용 디렉터리와 상위 경로는 신뢰된 관리자가 제한된 권한으로 관리한다.

```dotenv
SAFEPATH_VOICE_AUDIO_STORAGE_ENABLED=false
SAFEPATH_VOICE_AUDIO_STORAGE_TYPE=local
SAFEPATH_VOICE_AUDIO_STORAGE_PATH=
SAFEPATH_VOICE_AUDIO_ENCRYPTION_KEY=
```

기본은 비활성이다. 활성화하면 잘못된 타입·키·경로 또는 쓰기/게시 불가로 시작이 실패한다. 로컬 설정 파일에서 표준 Spring 프로퍼티 이름을 사용하려면 각각 `safepath.voice.audio.storage.enabled`, `safepath.voice.audio.storage.type`, `safepath.voice.audio.storage.path`, `safepath.voice.audio.encryption.key`에 대응한다. 실제 키는 Git에 넣지 않는다. PowerShell에서 프로세스 환경변수로 키를 만들고 출력 없이 다음처럼 설정할 수 있다. 기존 파일 복호화가 필요하면 발급한 키를 승인된 비밀관리 시스템에 보존한다.

```powershell
$voiceKey = New-Object byte[] 32
$voiceRandom = [Security.Cryptography.RandomNumberGenerator]::Create()
try {
    $voiceRandom.GetBytes($voiceKey)
    $env:SAFEPATH_VOICE_AUDIO_ENCRYPTION_KEY = [Convert]::ToBase64String($voiceKey)
} finally {
    $voiceRandom.Dispose()
    [Array]::Clear($voiceKey, 0, $voiceKey.Length)
}
```

## 개발 이력

내부 CRUD, 저장소 포맷, 파일 정리와 단계별 검증 원문은 [기준 커밋의 이전 문서](https://github.com/SafePath7/safepath_back/blob/28858bdccf4d89ff237b1a51a688208eeec3d3e6/docs/voice-profile/README.md)에 보존돼 있습니다. 위 API 표는 현재 develop 기준입니다.
