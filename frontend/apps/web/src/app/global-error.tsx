'use client';

import './globals.css';

/**
 * PP-108 R26, R27, R29. root layout까지 실패했을 때의 공통 상태입니다. 자체 `html`과
 * `body`를 렌더해야 하므로 shell을 사용하지 않고, raw Error의 message, digest, stack을
 * 노출하지 않습니다.
 */
export default function GlobalError({
  reset,
}: {
  readonly error: Error & { readonly digest?: string };
  readonly reset: () => void;
}) {
  return (
    <html lang="ko" className="h-full antialiased">
      <body className="flex min-h-full flex-col bg-[var(--pp-color-canvas)]">
        <main
          id="main-content"
          className="mx-auto flex min-h-screen w-full max-w-[480px] flex-1 flex-col items-center justify-center gap-3 px-4 py-5 text-center text-[var(--pp-color-content-primary)]"
        >
          <div role="alert" className="flex flex-col gap-3">
            <h1 className="text-xl font-bold">앱을 표시하지 못했습니다</h1>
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
      </body>
    </html>
  );
}
