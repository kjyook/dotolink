/**
 * PP-108 R25, R26. route 전환 중 표시되는 공통 loading 상태입니다.
 *
 * fallback이 route content를 대체하는 동안에도 document에 main landmark가 하나 있어야
 * "본문으로 건너뛰기" link가 존재하는 대상을 가리킵니다. 단, `role="status"`를 `<main>`에
 * 직접 두면 암묵 landmark role을 덮어써 landmark가 사라지므로 `error.tsx`와 같은 방식으로
 * status live region을 내부 요소가 소유합니다.
 */
export default function Loading() {
  return (
    <main
      id="main-content"
      className="flex flex-1 items-center justify-center px-4 py-5 text-[var(--pp-color-content-secondary)]"
    >
      <p role="status" aria-live="polite">
        불러오는 중입니다
      </p>
    </main>
  );
}
