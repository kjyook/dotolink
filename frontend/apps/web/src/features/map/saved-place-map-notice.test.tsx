import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import {
  createSavedPlaceMapPreviewController,
  type SavedPlaceMapPreviewSnapshot,
} from '@pinpop/shared/saved-place-map-preview';
import { SavedPlaceMapPreviewPanel } from './saved-place-map-preview-panel';

function render(snapshot: SavedPlaceMapPreviewSnapshot) {
  return renderToStaticMarkup(
    <SavedPlaceMapPreviewPanel
      snapshot={snapshot}
      pinnedCardId={null}
      onPinCard={vi.fn()}
      onClosePinnedCard={vi.fn()}
      onRetry={vi.fn()}
    />,
  );
}

describe('saved-place failure notice', () => {
  it('shows the retry instruction and action only after an actual request failure', () => {
    const controller = createSavedPlaceMapPreviewController();
    expect(render(controller.snapshot())).not.toContain('처음부터 다시 불러');
    const loading = controller.start(7, 'initial-mount');
    const loadingHtml = render(loading.snapshot);
    expect(loadingHtml).toContain('저장한 장소를 불러오는 중');
    expect(loadingHtml).not.toContain('처음부터 다시 불러');
    expect(loadingHtml).not.toContain('<button');
    const failed = controller.failPage(loading.dispatch!.fence, 'HTTP', 7);
    const errorHtml = render(failed.snapshot);
    expect(errorHtml).toContain('잠시 후 처음부터 다시 불러와 주세요.');
    expect(errorHtml).toContain('처음부터 다시 불러오기');
    expect(errorHtml).not.toContain('aria-busy="true"');
    expect(render(controller.retry(7).snapshot)).not.toContain('처음부터 다시 불러');
  });

  it('does not mistake an empty successful response for a load failure', () => {
    const controller = createSavedPlaceMapPreviewController();
    const loading = controller.start(7, 'initial-mount');
    const empty = controller.completePage(
      loading.dispatch!.fence,
      {
        schemaVersion: 'pinpop-saved-place-map-preview.v1',
        page: { limit: 100, nextCursor: null },
        items: [],
      },
      7,
    );
    const html = render(empty.snapshot);
    expect(html).toContain('아직 저장한 장소가 없어요');
    expect(html).not.toContain('처음부터 다시 불러');
    expect(html).not.toContain('<button');
  });
});
