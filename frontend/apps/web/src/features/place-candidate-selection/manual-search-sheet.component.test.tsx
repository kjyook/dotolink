import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import type { ManualSearchDraft } from '@pinpop/shared';
import { ManualSearchSheet } from './manual-search-sheet';

vi.mock('./candidate-map', () => ({ CandidateMap: () => null }));
describe('provider-only manual place search', () => {
  it.each(['INPUT', 'RESULTS'] as const)('has no arbitrary place registration in %s', status => {
    const draft: ManualSearchDraft = { generation: 'g', rowKey: 'pc-1', query: '카페', requestRevision: 0,
      status, result: null, selectedCandidateId: null, error: null };
    const html = renderToStaticMarkup(createElement(ManualSearchSheet, { draft, addressHint: null, replacing: true,
      onEvent: vi.fn(), onSearch: vi.fn(), onApply: vi.fn(), onClose: vi.fn() }));
    expect(html).not.toContain('게시글 정보로 등록');
    expect(html).not.toContain('직접 등록');
    expect(html).toContain('검색');
  });
});
