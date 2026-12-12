# SRT 송출기

안드로이드 휴대폰 카메라나 USB-C 캡처 장치 영상을 SRT · RTMP · RTSP · UDP · WebRTC · 유튜브로 보내는 앱과, PC에서 받는 프로그램입니다.

- `app/` 안드로이드 앱 (Kotlin, RootEncoder). 여러 회선 묶음 송출(SRTLA), 촬영 모니터, 카메라 직접 조절
- `수신기/` PC 수신 프로그램 (Python 3.11 + PySide6). 화면 미리보기에는 ffmpeg 이 따로 필요합니다
- `도구/` 창 없는 SRTLA 수신기
- `설명서/` 사용 설명서

앱 빌드: JDK 17, Android SDK, Gradle 8.11.1 → `gradle assembleRelease`
