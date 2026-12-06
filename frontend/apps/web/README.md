# PinPop Web

PinPop Web은 Next.js를 build-time framework로만 사용합니다. 배포 가능한 결과는 `out/`의 정적 파일이며 request-time Next.js 서버나 Web 컨테이너를 요구하지 않습니다.

## Local development

저장소 루트에서 다음 명령을 실행합니다.

```bash
pnpm --filter @pinpop/web dev
```

개발 서버는 UI 작업용입니다. Browser API 요청은 모든 환경에서 relative same-origin
`/api/v1/**`와 `/api/v2/**`를 사용하므로, Backend와 함께 확인할 때는 별도 로컬 edge 구성이
필요합니다.

## Static build

```bash
pnpm --filter @pinpop/web build
```

이 명령은 `out/`을 만들고 즉시 route inventory, server-capability 부재, 금지 문자열 및 Native fallback byte 계약을 검증합니다. `out/`만 정적 배포 입력입니다.

저장 카드 상세는 arbitrary `/archive/{cardId}`마다 HTML을 만들지 않습니다. Build는
`/archive/__pinpop-detail-shell__` 하나만 내보내고, loopback edge가 exact one-segment detail
document request를 그 동일 object에 내부 매핑합니다. Client는 visible pathname의 raw segment를
정확히 한 번 decode한 뒤 Shared validator에 전달합니다.

`/auth/kakao/native`의 정적 원본은 `public/auth/kakao/native`이며, 실제 serving layer가 정의된 cache/privacy header를 적용해야 합니다. 저장소의 loopback emulator와 browser test는 source 계약을 확인하기 위한 일회성 로컬 도구일 뿐 production 서버가 아닙니다.

Cloudflare routing, S3 배포, production header 적용 및 `/api/v1/**`·`/api/v2/**` Backend
routing은 후속 승인된 deployment 작업의 범위입니다. 정적 build 성공만으로 production 배포
준비가 완료된 것은 아닙니다.
