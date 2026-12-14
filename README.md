# 네이버 원고 (naver-wongo) — 안드로이드 앱

네이버 블로그 **폰 발행 흐름의 앞뒤를 편하게 하는 네이티브 앱**이다. 원고 파일은 PC 쪽 도구(별도 프로젝트,
이 레포에 없음)가 개인 OneDrive 에 올린다.
네이버 로그인과 편집기 채우기는 앱 밖(Chrome + 기존 북마클릿 `nea폰`)에서 한다 — 앱은 네이버 계정을
만지지 않는다.

APK 는 이 레포의 [Releases](https://github.com/yunhyuk-choi/naver-wongo/releases) 에서 받는다.

```
[앱]    OneDrive outbox 원고 목록(예정일순 · 오늘/지난/발행됨) → 미리보기
        → 「네이버로 넘기기」: 원고를 폰 「다운로드」 폴더에 저장 + Chrome 글쓰기 열기
[Chrome] 주소창 nea폰 → 📂 원고 파일 고르기(다운로드) → 본문 넣기 → 발행(사람)
        → 발행된 글 ⋮ 공유 → 「네이버 원고」
[앱]    주소 + 원고 번호 → OneDrive outbox/published.txt 에 기록
[PC]    PC 도구가 published.txt 를 읽어 발행 기록을 반영
```

## 기능

| 기능 | 어디서 |
|---|---|
| OneDrive 로그인 유지 — 개인 계정(`/consumers/`) · PC 와 같은 공개 클라이언트·권한(`Files.ReadWrite offline_access`) · device-code(리디렉트 URI 불필요) · refresh token 은 Android Keystore AES-GCM 로 암호화 저장, 회전 토큰 저장 | `data/OneDrive.kt` · `data/TokenStore.kt` |
| 원고 목록 · 오프라인 캐시(「전부 받아 두기」) · 다시 내보내 이름이 바뀐 옛 파일은 캐시에서 지움 | `data/Repo.kt` |
| 미리보기 — 제목·인용구(세로줄/가로줄)·소제목·단락(굵게·색·형광펜)·사진+포스트잇 캡션+출처·지도 카드·링크 카드·출처·해시태그 | `ui/Preview.kt` (블록 계약 정본은 PC 도구 쪽) |
| 네이버로 넘기기 — MediaStore 「다운로드」 저장(8~9 는 저장 권한) → Chrome 글쓰기 | `Repo.saveToDownloads` · `MainActivity` |
| 발행 기록 — Chrome 「공유」(text/plain) → 원고 번호와 묶어 `published.txt` 동기화(로컬 먼저, 주소가 키) | `data/PublishLog.kt` |
| 업데이트 — GitHub `yunhyuk-choi/naver-wongo` **최신 릴리스**의 `version.json` versionCode 가 크면 APK 자산을 받아 크기·sha256 대조 후 설치 화면. 인증 없음(공개 API) · OneDrive 로그인과 무관 | `data/Releases.kt` · `data/AppVersion.kt` · `MainActivity.install` |

쓰는 OneDrive 자리는 `naver-ent-autopost/outbox` 하나뿐이다(코드가 다른 경로를 거부한다).
토큰·device code·다운로드 주소는 로그·예외 문구에 싣지 않는다(이 앱은 `android.util.Log` 를 쓰지 않는다).

## 폰에 설치 (GitHub Releases)

1. 폰 브라우저로 <https://github.com/yunhyuk-choi/naver-wongo/releases/latest> 를 연다.
2. Assets 의 `naver-wongo-<버전>.apk` 를 받는다 → 다운로드 알림(또는 파일 앱)에서 연다.
3. 「출처를 알 수 없는 앱」 허용 묻는 화면에서 그 브라우저(또는 파일 앱)에 허용 → 설치.
4. 앱 → 「로그인」 → 코드 복사 → 「브라우저 열기」 → 개인 Microsoft 계정으로 로그인.
5. 이후 업데이트는 앱이 알린다(설정 화면 「업데이트 확인」도 있다). 처음 한 번 「이 출처의 앱 허용」을
   「네이버 원고」에 켠다.

> v1.0.0(OneDrive 업데이트판)을 쓰던 폰은 v1.0.1 을 **한 번만 손으로** 위 방법으로 설치한다 — 같은 서명·같은
> 패키지라 기존 앱 위에 업데이트로 깔린다(기록·캐시 유지). 그 뒤부터는 앱이 GitHub 에서 업데이트를 찾는다.

## 빌드

필요: JDK 21, Android SDK(`platforms;android-36`, `build-tools;36.0.0`, `platform-tools`).

```
# local.properties (gitignore):  sdk.dir=C\:\\Users\\<you>\\AppData\\Local\\Android\\Sdk
gradlew testDebugUnitTest releaseAssets
# → app/build/release-assets/naver-wongo-<versionName>.apk + version.json
```

- 버전의 단일 원천: `version.properties` — **새 릴리스마다 `versionCode` 를 올린다.**
- `releaseAssets` = `assembleRelease` + 서명된 APK 를 `naver-wongo-<versionName>.apk` 로 복사 + `version.json` 생성.
  서명이 안 됐으면 실패한다.
- `gradle.properties` 가 데몬을 끈다(빌드가 끝나면 프로세스가 남지 않는다).

## 서명 (중요)

릴리스 키스토어와 비밀번호는 **레포 밖**(기본 `%USERPROFILE%\.nea-android\`)에 두며 이 레포에는 없다
(`nea-mobile-release.jks` + `keystore.properties`). 다른 자리면 env `NEA_KEYSTORE_PROPERTIES` 로 가리킨다.
없으면 release 가 서명 없이(`-unsigned.apk`) 만들어지고 `releaseAssets` 가 실패한다.

> ⚠️ **키스토어를 잃으면 폰에 설치된 앱을 업데이트할 수 없다**(지우고 새로 깔아야 하고, 앱 안 기록·캐시도
> 사라진다). 그 폴더 전체를 개인 저장소(USB·개인 클라우드의 비공개 폴더 등)에 따로 백업해 둔다.
> 비밀번호가 든 파일이므로 레포·공유 폴더에는 두지 않는다.

## 새 버전 내기 (GitHub Release)

1. `version.properties` 의 `versionCode` 를 올리고(+1) `versionName` 을 바꾼다(예: `3` / `1.0.2`).
2. `gradlew testDebugUnitTest releaseAssets`
3. GitHub 에 릴리스를 만든다 — **태그 `v<versionName>`**(예: `v1.0.2`), 자산 **두 개**:
   `app/build/release-assets/naver-wongo-<versionName>.apk` 와 `app/build/release-assets/version.json`.
   gh CLI 를 쓰면:

   ```
   gh release create v1.0.2 app/build/release-assets/naver-wongo-1.0.2.apk app/build/release-assets/version.json --repo yunhyuk-choi/naver-wongo --title "v1.0.2" --notes "변경 내용"
   ```
4. 초안(draft)·프리릴리스로 두면 앱이 보지 않는다(`releases/latest` 는 정식 릴리스만 준다).

앱이 대조하는 것(하나라도 어긋나면 설치하지 않는다): 태그 == `v` + version.json 의 versionName ·
version.json 의 `apk` 이름의 자산이 같은 릴리스에 있고 크기가 같음 · GitHub 자산 digest(있으면) == sha256 ·
내려받은 바이트의 크기·sha256.

## 확인하지 못한 것

실기기·에뮬레이터에서 돌려 보지 않았다(단위 테스트와 빌드만). 특히:
Chrome 공유 문구 모양, `m.blog.naver.com/PostWriteForm.naver` 가 모바일 글쓰기로 바로 가는지
(안 되면 설정에서 `https://m.blog.naver.com/<블로그ID>/postwrite` 로), 북마클릿 파일 선택기에서
「다운로드」에 저장한 원고가 보이는지, device-code 로그인이 이 공개 클라이언트로 폰에서도 통하는지,
GitHub 자산 리디렉트(githubusercontent)를 폰에서 실제로 따라가 받는지.
