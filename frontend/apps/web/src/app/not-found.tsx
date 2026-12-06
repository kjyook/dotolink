import Link from 'next/link';

/**
 * PP-108 R26. 존재하지 않는 route의 공통 상태입니다. 안전한 한국어 문구와 지도 복귀
 * action만 제공합니다.
 */
export default function NotFound() {
  return (
    <main
      id="main-content"
      className="flex flex-1 flex-col items-center justify-center gap-3 px-4 py-5 text-center text-[var(--pp-color-content-primary)]"
    >
      <h1 className="text-xl font-bold">페이지를 찾을 수 없습니다</h1>
      <p className="text-[var(--pp-color-content-secondary)]">
        주소가 바뀌었거나 삭제된 페이지일 수 있습니다.
      </p>
      <Link
        href="/"
        className="inline-flex min-h-11 min-w-11 items-center justify-center rounded-[var(--pp-radius-md)] border border-[var(--pp-color-focus-ring)] px-4 font-bold text-[var(--pp-color-focus-ring)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-color-focus-ring)]"
      >
        지도로 이동
      </Link>
    </main>
  );
}
