import { readFileSync } from 'node:fs';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';

import {
  ArchiveLibraryScreen,
  archiveSearchEntryQuery,
  buildArchiveLibraryCardDetailHref,
  restoreArchiveSheetFocus,
  selectArchiveNotice,
  shouldRenderArchiveThumbnail,
} from './archive-library-screen';
import type { ArchiveLibraryPort } from './library-ux-controller';

const pageSource = readFileSync(new URL('../../app/archive/page.tsx', import.meta.url), 'utf8');
const pending = (): Promise<never> => new Promise(() => undefined);
const port: ArchiveLibraryPort = {
  list: vi.fn(() => pending()),
  keywords: vi.fn(() => pending()),
  favorite: vi.fn(() => pending()),
  remove: vi.fn(() => pending()),
  onAuthProblem: vi.fn(async () => false),
};

describe('archive library screen contract', () => {
  it('composes the archive header and actionable auth boundaries', () => {
    const login = renderToStaticMarkup(
      <ArchiveLibraryScreen
        authMode="login"
        principalEpoch={0}
        port={port}
        onLogin={() => undefined}
        onPolicy={() => undefined}
        onTutorial={() => undefined}
      />,
    );
    expect(login).toContain('DotoLink');
    expect(login).toContain('보관함');
    expect(login).toContain('로그인이 필요해요');
    expect(login).toContain('저장한 장소를 보려면 로그인해 주세요.');
    expect(login).toContain('<button');

    const policy = renderToStaticMarkup(
      <ArchiveLibraryScreen
        authMode="policy"
        principalEpoch={0}
        port={port}
        onLogin={() => undefined}
        onPolicy={() => undefined}
        onTutorial={() => undefined}
      />,
    );
    expect(policy).toContain('약관 확인이 필요해요');
    expect(policy).toContain('약관 확인');
  });

  it('starts authenticated loading with the real search and filter controls', () => {
    const html = renderToStaticMarkup(
      <ArchiveLibraryScreen
        authMode="authenticated"
        principalEpoch={1}
        port={port}
        onLogin={() => undefined}
        onPolicy={() => undefined}
        onTutorial={() => undefined}
      />,
    );
    expect(html).toContain('장소명, 주소, 키워드 검색');
    expect(html).toContain('aria-pressed="true"');
    expect(html).toContain('최근 저장순');
    expect(html).toContain('보관함을 불러오는 중');
  });

  it('clears a hidden execution filter when search mode starts', () => {
    expect(
      archiveSearchEntryQuery({
        q: null,
        primary: 'CAFE',
        execution: 'THIS_WEEK',
        sort: 'NAME',
      }),
    ).toEqual({ q: null, primary: 'CAFE', execution: 'ALL', sort: 'NAME' });
  });

  it('keeps detail, heart and more independent and ellipsizes long addresses', () => {
    const source = readFileSync(new URL('./archive-library-screen.tsx', import.meta.url), 'utf8');
    expect(source).toContain(
      '<a\n        aria-label={`${item.displayName}, ${address} 상세 보기`}',
    );
    expect(source).not.toContain('prefetch={false}');
    expect(source).toContain('referrerPolicy="no-referrer"');
    expect(source).toContain('src="/placeholders/acorn.png"');
    expect(source).toContain('overflow-hidden text-ellipsis whitespace-nowrap');
    expect(source).toContain('items-center pr-[88px]');
    expect(source).toContain('max-w-full truncate rounded-full');
    expect(source).toContain('truncate pr-[88px]');
    expect(source).toContain('key={principalEpoch}');
    expect(source).toContain('aria-pressed={item.favorite}');
    expect(source).toContain('disabled={mutationBlocked}');
    expect(source).not.toContain('disabled={busy}');
    expect(source).not.toMatch(
      /aria-label=\{`\$\{item\.displayName\} 더보기`\}[\s\S]{0,300}disabled=/,
    );
    expect(source).toContain('키워드 전체 보기');
    expect(source).toContain('보관함에서 삭제');
    expect(source).not.toMatch(/from ['"]next\/image['"]/);
  });

  it('keeps the action rail clear of long titles and retries a changed thumbnail URL', () => {
    expect(shouldRenderArchiveThumbnail('https://example.test/old.jpg', null)).toBe(true);
    expect(
      shouldRenderArchiveThumbnail('https://example.test/old.jpg', 'https://example.test/old.jpg'),
    ).toBe(false);
    expect(
      shouldRenderArchiveThumbnail('https://example.test/new.jpg', 'https://example.test/old.jpg'),
    ).toBe(true);
  });

  it('reuses the Figma local notice for mutation and header feedback for 2000ms', () => {
    const source = readFileSync(new URL('./archive-library-screen.tsx', import.meta.url), 'utf8');
    const controllerSource = readFileSync(
      new URL('./library-ux-controller.ts', import.meta.url),
      'utf8',
    );
    expect(source).toContain('LOCAL_NOTICE_DURATION_MS = 2_000');
    expect(source).toContain('function LocalNotice');
    expect(source.match(/<LocalNotice/g)).toHaveLength(2);
    expect(source).toContain('h-[48px]');
    expect(source).toContain("role={tone === 'error' ? 'alert' : 'status'}");
    expect(controllerSource).toContain("tone: staleResult ? 'neutral' : 'success'");
    expect(controllerSource).toContain("tone: outcomeUnknown ? 'neutral' : 'error'");
    expect(source).toContain("tone: 'neutral'");
    expect(source).toContain("state.toast === null ? 'header' : 'mutation'");
    expect(source).toContain('key={headerNotice.id}');
    expect(source).toContain('current?.id === noticeId ? null : current');
  });

  it('renders one notice host and gives mutation feedback precedence over the header notice', () => {
    const header = { id: 1, message: '준비 중이에요.', tone: 'neutral' as const };
    const mutation = { id: 1, message: '찜했어요.', tone: 'success' as const };

    expect(selectArchiveNotice(null, header)).toBe(header);
    expect(selectArchiveNotice(mutation, header)).toBe(mutation);
    expect(selectArchiveNotice(null, null)).toBeNull();
  });

  it('rechecks the IME composition fence when a scheduled search debounce expires', () => {
    const source = readFileSync(new URL('./archive-library-screen.tsx', import.meta.url), 'utf8');
    const debounce = source.slice(
      source.indexOf('const timeout = window.setTimeout(() => {'),
      source.indexOf('}, 300);'),
    );

    expect(debounce).toContain('if (composing.current) return;');
    expect(debounce.indexOf('if (composing.current) return;')).toBeLessThan(
      debounce.indexOf('validatedSearch(draft)'),
    );
  });

  it('uses the canonical card validator before detail navigation', () => {
    expect(buildArchiveLibraryCardDetailHref('10000000-0000-4000-8000-000000000001')).toBe(
      '/archive/10000000-0000-4000-8000-000000000001',
    );
    expect(() => buildArchiveLibraryCardDetailHref('not-a-card-id')).toThrow();
    expect(() =>
      buildArchiveLibraryCardDetailHref('10000000-0000-4000-8000-000000000001/extra'),
    ).toThrow();
  });

  it('returns sheet focus to the list when a removed card trigger is detached', () => {
    const restore = { isConnected: false, focus: vi.fn() };
    const fallback = { isConnected: true, focus: vi.fn() };

    restoreArchiveSheetFocus(restore, fallback);

    expect(restore.focus).not.toHaveBeenCalled();
    expect(fallback.focus).toHaveBeenCalledOnce();
  });

  it('restarts the focus trap when the active sheet identity changes', () => {
    const source = readFileSync(new URL('./archive-library-screen.tsx', import.meta.url), 'utf8');

    expect(source).toContain('}, [fallback, identity, onClose, restore]);');
    expect(source).toContain('identity={`more:${selected.cardId}`}');
    expect(source).toContain('identity={`keywords:${selected.cardId}`}');
    expect(source).toContain('identity={`delete:${selected.cardId}`}');
    expect(source).toContain('identity="sort"');
    expect(source).not.toContain('identity="import"');
  });

  it('composes the new request seam and bounded existing auth recovery at the route', () => {
    expect(pageSource).toContain('requestSavedPlaceLibrary');
    expect(pageSource).toContain('requestSavedPlaceLibraryFavorite');
    expect(pageSource).toContain('requestSavedPlaceLibraryRemoval');
    expect(pageSource).toContain('recoverSavedPlaceLibraryAuth');
    expect(pageSource).toContain('alreadyRanAutomaticAuth');
  });

  it('keeps private UI state memory-only and telemetry free', () => {
    const sources = [
      readFileSync(new URL('./archive-library-screen.tsx', import.meta.url), 'utf8'),
      readFileSync(new URL('./library-ux-controller.ts', import.meta.url), 'utf8'),
    ].join('\n');
    expect(sources).not.toMatch(
      /localStorage|sessionStorage|indexedDB|sendBeacon|analytics|console\./,
    );
  });
});
