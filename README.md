# 담아 (Dama)

유튜브 영상을 MP3나 MP4로 저장하는 안드로이드 앱. 서버 없이 폰 안에서 [yt-dlp](https://github.com/yt-dlp/yt-dlp)와 ffmpeg로 처리한다.

*An Android app that saves YouTube videos as MP3 or MP4, on the device, with yt-dlp and ffmpeg. The UI is in English and Korean.*

## 기능

- 주소 붙여넣기, 또는 유튜브의 공유 메뉴에서 담아를 골라 보던 화면 위 팝업으로 받기
- 받기 전에 썸네일(해상도·용량)과 품질별 예상 파일 크기 확인
- 파일 이름과 아티스트 수정. 태그에도 함께 들어간다
- 재생목록 주소를 넣으면 받을 영상을 골라 한꺼번에 받기. 총 용량을 미리 보여 준다
- 여러 영상을 대기열에 넣어 차례로 받기. 유튜브가 막으면 멈췄다가 이어받는다
- MP3 128~320kbps, MP4는 영상에 실제로 있는 화질만 표시
- 썸네일을 표지로 넣기
- 화면을 꺼도 계속 받기
- 저장 위치는 기본이 내장 메모리의 `Download`이고, 설정에서 바꾸거나 영상마다 따로 고를 수 있다

안드로이드 10 이상, 64비트 ARM 기기에서 동작한다.

## 설치

[다운로드 페이지](https://dama.wkim.dev)의 초록 버튼을 누르거나 [Releases](../../releases)에서 `dama.apk`를 받는다. 그다음부터는 앱의 설정에서 새 버전을 받아 설치한다.

## 네트워크와 개인정보

접속하는 곳은 유튜브와 GitHub뿐이다. GitHub에는 yt-dlp 업데이트(3일마다)와 앱 업데이트(하루 한 번, 설정에서 끌 수 있음)를 확인하러 접속한다. 계정, 광고, 분석 도구가 없다.

## 빌드

`main`에 올리면 GitHub Actions가 테스트하고 APK를 만든다. `v버전` 태그를 올리면 Releases에 공개되고, 웹페이지와 앱이 새 버전을 알아본다.
버전을 올릴 때는 `app/build.gradle.kts`의 `versionCode`와 `versionName`을 함께 바꾸고, `notes/버전.md`에 바뀐 점을 `## 한국어`와 `## English`로 나눠 쓴다.

포크해서 서명된 APK를 만들려면 저장소 Secrets에 `SIGNING_KEYSTORE_B64`(별칭 `dama`)와 `SIGNING_PASSWORD`를 넣는다. 없으면 시험판이 나온다.

로컬 빌드는 JDK 17과 Android SDK 35에서 `./gradlew :app:assembleDebug`.

Termux에서는 `tools/dama.sh`가 올리기, 빌드 대기, 내려받기를 한 번에 한다.

## 구조

- `core/` 형식 선택, 크기 계산, 재생목록, 대기열, yt-dlp 옵션 (안드로이드에 의존하지 않고 테스트가 있다)
- `Engine.kt` yt-dlp·ffmpeg 실행과 업데이트
- `Session.kt` 불러온 영상·재생목록과 고른 옵션
- `Downloads.kt`, `DownloadService.kt` 대기열과 백그라운드 다운로드
- `Folders.kt` 저장 위치 고르기와 파일 저장
- `Updates.kt`, `UpdateService.kt` 앱 업데이트 확인과 내려받기
- `Language.kt` 앱 언어
- `PanelActivity.kt` 앱 화면과 공유 팝업이 함께 쓰는 옵션 패널
- `MainActivity.kt`, `ShareActivity.kt`, `SettingsActivity.kt` 앱 화면, 공유 팝업, 설정
- `site/` 다운로드 웹페이지 (`site/`를 고쳐 `main`에 올리면 자동 배포)

## 이용 범위

직접 만든 영상, 자유 이용이 허락된 영상, 권리자에게 허락받은 영상에 쓰기 위한 도구다. 유튜브 약관과 저작권을 지키는 책임은 사용자에게 있다. YouTube나 Google과 관계없는 프로젝트다.

## 라이선스

[GPL-3.0](LICENSE). 포함된 구성요소는 [THIRD_PARTY.md](THIRD_PARTY.md) 참고.
