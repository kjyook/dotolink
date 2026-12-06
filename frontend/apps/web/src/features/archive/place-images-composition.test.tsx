import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { renderToStaticMarkup } from 'react-dom/server';
import type { ArchiveLibraryState, ArchiveLibraryPort } from './library-ux-controller';
import { ArchiveLibraryScreen, type ArchiveLibraryScreenProps } from './archive-library-screen';
import { imageTestId, imageTestPhotos } from '../auth/place-images-test-fixtures';

const model = vi.hoisted(() => ({ state: null as unknown as ArchiveLibraryState }));
vi.mock('./library-ux-controller', async (original) => ({
  ...(await original<typeof import('./library-ux-controller')>()),
  useArchiveLibraryController: () => ({ state: model.state, clearToast: vi.fn() }),
}));
const preview = 'https://private-preview.example.test/source.jpg';
const cardId = imageTestId(1);
const render = (renderPlaceImages?: ArchiveLibraryScreenProps['renderPlaceImages']) =>
  renderToStaticMarkup(
    <ArchiveLibraryScreen
      authMode="authenticated"
      principalEpoch={7}
      port={{} as ArchiveLibraryPort}
      onLogin={vi.fn()}
      onPolicy={vi.fn()}
      onTutorial={vi.fn()}
      renderPlaceImages={renderPlaceImages}
    />,
  );
beforeEach(() => {
  model.state = {
    imageGeneration: 4,
    query: { q: null, primary: 'ALL', execution: 'ALL', sort: 'RECENT' },
    phase: 'loaded',
    response: null,
    append: 'end',
    sheet: null,
    keywords: 'idle',
    pendingCardIds: [],
    frozenMutations: [],
    toast: null,
    items: [
      {
        cardId,
        displayName: '테스트 카페',
        region: { status: 'AVAILABLE', code: 'SEOUL', label: '서울', reason: null },
        address: { displayLabel: '서울 성동구', road: '서울 성동구', lot: null },
        category: { displayLabel: '카페', name: '카페', groupCode: 'CE7', groupName: '카페' },
        lastSavedAt: '2026-09-13T00:00:00Z',
        thumbnail: { kind: 'SOURCE_PREVIEW', url: preview },
        libraryCategory: 'CAFE',
        displayCategoryLabel: '카페',
        displayKeywords: [],
        executionStatus: 'PENDING',
        visitCount: 0,
        lastVisitedAt: null,
        nextPlannedForDate: null,
        favorite: false,
        keywordCount: 0,
        hasAdditionalKeywords: false,
        revision: 3,
      },
    ],
  };
});
afterEach(() => vi.unstubAllEnvs());

describe('Archive image composition', () => {
  it('keeps flag-off preview and uses a local image when the enabled renderer is missing', () => {
    const injected = vi.fn(() => null);
    vi.stubEnv('NEXT_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED', '0');
    expect(render(injected)).toContain(preview);
    expect(injected).not.toHaveBeenCalled();
    vi.stubEnv('NEXT_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED', '1');
    const html = render();
    expect(html).not.toContain(preview);
    expect(html).toContain('/placeholders/acorn.png');
  });
  it('passes loaded IDs once with the owner/generation and uses only the first shared photo', () => {
    vi.stubEnv('NEXT_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED', '1');
    const photos = imageTestPhotos();
    const injected = vi.fn<NonNullable<ArchiveLibraryScreenProps['renderPlaceImages']>>((options) =>
      options.children({ [cardId]: { cardId, status: 'READY', images: photos } }),
    );
    const html = render(injected);
    expect(injected).toHaveBeenCalledTimes(1);
    expect(injected.mock.calls[0]![0]).toMatchObject({
      cardIds: [cardId],
      generation: 4,
      ownerEpoch: 7,
    });
    expect(html).toContain(photos[0]!.url);
    expect(html).not.toContain(photos[1]!.url);
    expect(html).not.toContain(preview);
    Object.assign(model.state, { phase: 'loading', imageGeneration: 5 });
    render(injected);
    expect(injected.mock.calls.at(-1)![0]).toMatchObject({ cardIds: [], generation: 5 });
  });
});
