# LumiViewer

안드로이드에서 만화, 소설, 문서를 읽는 오프라인 뷰어입니다. 이미지, TXT, PDF, EPUB을 열고 ZIP에 든 만화를 압축 해제 없이 넘겨 볼 수 있습니다. 최근 목록에서 파일을 고르면 지난번 읽던 위치로 돌아갑니다.

- **설치** · Android 9 이상에서 [0.2.4 APK](https://github.com/Lum1n0us2/LumiViewer/releases/download/v0.2.4/LumiViewer-0.2.4.apk)를 설치하세요. 0.2.0부터는 그대로 업데이트할 수 있습니다. 0.1.0은 서명이 달라 삭제 후 설치해야 하며 기존 열람 기록이 지워집니다.
- **파일 열기** · **폴더** 탭에서 **접근 허용** 또는 **선택한 폴더만 보기**를 선택하세요. 폴더의 첫 이미지가 표지로 표시됩니다. 읽던 책은 **최근 파일** 탭에서 다시 여세요.
- **설정** · 오른쪽 위 톱니바퀴에서 글자 크기, 읽기 방식과 양면 보기를 바꿀 수 있습니다. **종이 넘김** 효과는 텍스트와 이미지 뷰어에서 따로 선택하세요.
- **0.2.5 개발 빌드** · 파일은 전체화면으로 열립니다. 가운데를 한 번 누르면 도구 모음이 나타납니다. 넓은 화면에서 TXT와 EPUB을 두 쪽씩 읽고 손가락으로 책장을 넘길 수 있습니다. [미리보기와 사용법](docs/0.2.5-report.md)
- **개발** · JDK 17과 Android SDK 35에서 `./gradlew testDebugUnitTest lintDebug assembleDebug`를 실행하세요.

[버전별 기능과 지원 범위](LumiViewer.md) · [0.2.4 프리릴리즈](https://github.com/Lum1n0us2/LumiViewer/releases/tag/v0.2.4) · [종이 넘김 미리보기와 검증 결과](docs/0.2.4-report.md) · [서명과 배포 안내](docs/0.2.0-report.md)
