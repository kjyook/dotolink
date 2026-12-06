# Shared Surface Rules

`frontend/packages/*`는 별도 surface 계약이 없는 한 Web과 Native가 함께 소비하는 shared surface로 분류합니다. `frontend/packages/shared`에는 작은 application contract를, `frontend/packages/design-system`에는 presentation vocabulary를 둡니다.

- `@pinpop/shared`는 API DTO, enum, validation helper, 순수 formatting utility와 provider-neutral map contract를 소유합니다.
- `@pinpop/design-system`은 semantic token, primitive variant vocabulary와 Web/Native adapter만 소유하며 application DTO나 map contract를 소유하지 않습니다.
- 두 package에는 React component, platform API, storage/network side effect를 넣지 않습니다.
- 실제 React DOM/React Native component와 accessibility prop은 각 app이 소유합니다.
- UI 타입·토큰·표현 helper의 small 여부와 나머지 Shared 계약 변경의 분류는 [SDD](../../harness/sdd.md#change-classes)를 따릅니다. 아래 실제 검사 범위는 small에도 적용합니다.
- Shared contract를 소비하는 Web/Native package의 typecheck를 `TURBO_FORCE=true`로 함께 실행합니다. Work의 exact path 및 export-only eligibility와 command 계약은 [ADR 0019](../../decisions/0019-harness-shared-work-validation.md)를 따릅니다.
- 기존 infra/root/workspace/lock/nested manifest 우선순위 뒤 `frontend/packages/shared/src/map/cartography-assets/`와 `map/user-approved-theme-assets/`는 확장자와 무관하게 Frontend 전체 검사를 유지합니다. 그 밖의 Shared src lowercase `.ts`와 exact `fixtures` directory segment 아래 `.json`만 focused이며 나머지 Shared src/non-src와 Design System은 Frontend baseline입니다. Unknown package는 ADR 0027의 검사 등록 누락으로 실패합니다. Exact workspace manifest/config/lock은 등록된 내용과 실제 소비자로 분류하며 filename만으로 Backend를 추가하지 않습니다.
- Fixture 위치는 test-only 사용 계약이며 runtime 비사용을 자동 증명하지 않습니다. Runtime 데이터는 일반 src 경로에 두고 실제 fixture runtime 사용이 확인되면 경로나 Approved 추가 검사를 정리합니다.
- Focused Work는 아래 고정 명령을 사용합니다. Export-only manifest도 base 및 relevant Git snapshot의 non-export 동일성과 canonical regular target이 검증돼야 같은 경로를 사용합니다. Shared package의 mutable script로 literal tsc를 대체하지 않습니다.

```bash
pnpm --dir frontend/apps/web exec tsc --noEmit -p ../../packages/shared/tsconfig.json
pnpm run map:shared:test
node scripts/harness/select-shared-checks.mjs validate-exports
TURBO_FORCE=true pnpm run web:typecheck
TURBO_FORCE=true pnpm run native:typecheck
```

삭제·이동은 이전 경로의 검사 하한도 보존합니다. Nonregular representation·해석 불가능 manifest와 미등록 의미는 실패합니다. 정상 Shared export-only는 유지하고 그 밖의 등록된 Shared manifest 변경은 Frontend 소비자로 검사합니다. Content/secret 실패는 실패로 남습니다. Spec-gated Closure는 [ADR 0020](../../decisions/0020-harness-spec-scoped-validation.md)의 실제 Work 하한과 승인 targets를 따릅니다.

## Naver 공용 장소 식별 successor

Naver successor의 기본 계약은 neutral-v2, resolution v6/selection v4이며 public v5와 OWNER_PRIVATE_V1 v4를 identityScheme으로 검증한다. 기존 v5·구 selection/receipt decoder는 별도 entrypoint로 닫고 새 version의 lenient fallback으로 사용하지 않는다.
