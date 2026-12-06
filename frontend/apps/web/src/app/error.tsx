'use client';

/**
 * PP-108 R26, R27, R29. route 단위 공통 error 상태입니다. Next.js `reset()`으로 retry하고
 * raw Error의 message, digest, stack을 화면, attribute 또는 새 log sink에 넣지 않습니다.
 * boundary는 `error` prop을 받기만 하고 어디에도 전달하지 않습니다.
 */
export default function Error({ reset }: { readonly error: Error; readonly reset: () => void }) {
  return (
    <main
      id="main-content"
      className="flex flex-1 flex-col items-center justify-center gap-3 px-4 py-5 text-center text-[var(--pp-color-content-primary)]"
    >
      <div role="alert" className="flex flex-col gap-3">
        <h1 className="text-xl font-bold">화면을 표시하지 못했습니다</h1>
        <p className="text-[var(--pp-color-content-secondary)]">잠시 후 다시 시도해 주세요.</p>
      </div>
      <button
        type="button"
        onClick={reset}
        className="inline-flex min-h-11 min-w-11 items-center justify-center rounded-[var(--pp-radius-md)] border border-[var(--pp-color-focus-ring)] px-4 font-bold text-[var(--pp-color-focus-ring)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-color-focus-ring)]"
      >
        다시 시도
      </button>
    </main>
  );
}
