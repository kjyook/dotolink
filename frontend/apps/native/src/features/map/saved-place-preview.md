# 저장 장소 zero-provider 검증 화면

기존 Map Lab의 `저장 장소 시트 미리보기`에서 사용합니다. 합성 장소·GeoJSON과
저장소의 Kakao 글꼴 subset만 사용하며 실제 로그인·위치·지도 provider 요청은 없습니다.

Native 앱 디렉터리에서 아래 글꼴 서버와 기존 Metro 개발 서버를 실행합니다.

```sh
node src/features/map/serve-saved-place-preview-glyphs.mjs
EXPO_NO_DOTENV=1 EXPO_OFFLINE=1 EXPO_PUBLIC_PINPOP_DEV_VALIDATION_SURFACE=MAP EXPO_PUBLIC_PINPOP_BASEMAP=local EXPO_PUBLIC_MAPTILER_API_KEY='' pnpm exec expo start --port 8082 --localhost
```

Android emulator는 설치된 development build를 사용하고 `adb reverse tcp:8082 tcp:8082`,
`adb reverse tcp:8083 tcp:8083`으로 두 loopback 포트를 연결합니다. iOS simulator는
host loopback을 그대로 사용합니다. 글꼴 서버는 127.0.0.1에만 bind하며 알려진 글꼴
GET 경로 외에는 404를 반환합니다. 앱 설정·manifest·credential은 바꾸지 않습니다.

`확대 14`는 숫자 클러스터, `확대 15`는 도토리 핀, `확대 17`은 장소명·카테고리와
여섯 바탕지도 글씨 그룹을 확인합니다. `스타일 재등록` 이후 핀과 글씨가 복구되고
지도 조회 횟수가 늘지 않아야 합니다. 이 버튼들은 제스처 검증을 대신하지 않습니다.

글꼴 subset은 `generate-saved-place-preview-glyphs.py`를 Python/Pillow/NumPy로 실행해
재생성합니다. 기존 `assets/fonts/KakaoOTFBold.otf`의 해시와 합성 문자열을 JSON에
기록하며 제품의 Noto Sans/provider glyph 처리는 변경하지 않습니다.
