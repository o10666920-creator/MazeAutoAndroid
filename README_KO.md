# MazeAuto Android - 실험용 자동화 프로젝트

## 추가된 코드
- MediaProjection 기반 화면 프레임 수신
- Android 접근성 서비스 좌표 탭
- OpenCV 의존성 추가
- 삼각형 윤곽 기반 화살표 머리 후보 검출(방향 추정 포함)
- 안전한 후보만 한 개씩 처리하는 자동 실행 상태 머신
- 화살표 간 의존성 제거 순서 계산기

## 아직 자동 클리어가 보장되지 않는 이유
게임판의 통로는 굽어 있고, 화살표의 진행은 통로 중심선을 따라가는 것으로 보입니다.
현재 `ArrowVision`은 화살표 머리 후보를 찾는 실험적 검출기일 뿐,
굽은 통로를 끝까지 추적해 출구/다른 화살표와의 충돌을 판정하는 검증된
`TrackTracer`는 아직 없습니다. 따라서 `AutoPlayController`는 routeClear와
routeConfidence가 외부에서 검증되어 전달되지 않으면 절대 터치하지 않습니다.

제공된 영상에서는 정상 선택 후 제거 애니메이션 및 잘못된 선택 시 생명 페널티를
확인할 수 있지만, 영상만으로 모든 통로 추적 규칙을 확정할 수는 없습니다.
오인식 터치로 목숨을 잃지 않도록 fail-closed로 설계했습니다.

## 빌드
Android Studio/AndroidIDE, JDK 17, Android SDK 35 필요.
프로젝트를 열고 Gradle Sync 후 APK를 빌드합니다.
OpenCV Maven artifact 다운로드를 위해 첫 빌드에는 인터넷 연결이 필요합니다.

## 테스트 순서
1. 먼저 화면 캡처 권한을 승인하고 프레임 수신을 확인합니다.
2. 화살표 검출 결과를 오버레이로 표시하고 실제 화살표와 일치하는지 확인합니다.
3. 트랙 중심선 추적 및 장애물 판정 결과를 여러 판에서 검증합니다.
4. 마지막으로 자동 터치를 활성화합니다.

현재 산출물은 **완성 APK가 아닌 소스 프로젝트**입니다.

## AndroidIDE Gradle 실행 파일
프로젝트 루트에 `gradlew` 런처와 `gradle/wrapper/gradle-wrapper.properties`를 추가했습니다.
이 런처는 AndroidIDE 환경에 설치된 `gradle` 명령을 호출하는 간단한 스크립트입니다.
AndroidIDE 배포판/환경에 따라 전역 `gradle` 명령이 없을 수 있으며, 그 경우 터미널에서 Gradle 환경을 먼저 설정해야 합니다.
표준 Gradle Wrapper JAR를 포함한 공식 wrapper와 동일하다고 보장하지 않습니다.
