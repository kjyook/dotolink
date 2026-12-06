import { describe, expect, it, vi } from 'vitest';
import { isValidElement, type ReactElement } from 'react';
import type { SourceInformationChoiceSheetProps } from './source-information-choice-sheet';
vi.mock('react', async original => ({ ...await original<typeof import('react')>(), useEffect: () => undefined, useRef: (value: unknown) => ({ current: value }) }));
vi.mock('react-native', () => ({ AccessibilityInfo: { setAccessibilityFocus: vi.fn(), announceForAccessibility: vi.fn() }, findNodeHandle: () => null,
  Linking: { openURL: vi.fn().mockResolvedValue(undefined) }, Modal: 'Modal', Pressable: 'Pressable', ScrollView: 'ScrollView', View: 'View', StyleSheet: { create: (value: unknown) => value } }));
vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ top: 44, bottom: 34 }) }));
vi.mock('../../components/ui', () => ({ Text: 'Text' }));
vi.mock('./candidate-v2-icon', () => ({ CandidateV2Icon: 'CandidateV2Icon' }));
import { SourceInformationChoiceSheet } from './source-information-choice-sheet';
const info = { sourceUrl: 'https://www.instagram.com/p/OldPost/', summary: '긴 소개\n'.repeat(40), displayTexts: ['조용한 공간'] };
function props(total: number, position = 1): SourceInformationChoiceSheetProps { return {
  item: { candidateId: 'pc-1:kakao:123', expectedCardId: '00000000-0000-4000-8000-000000000210', expectedRevision: 1, action: 'CHOOSE',
    existingInformation: info, incomingInformation: { ...info, sourceUrl: 'https://www.instagram.com/p/NewPost/', summary: '새 소개' } },
  placeName: '이얼즈 킷사', address: '대구 중구', selected: null, position, total,
  onSelect: vi.fn(), onApply: vi.fn(), onApplyAllIncoming: vi.fn(), onClose: vi.fn(),
}; }
type Node = ReactElement<Record<string, any>>;
function nodes(value: unknown): Node[] {
  if (Array.isArray(value)) return value.flatMap(nodes);
  if (!isValidElement(value)) return [];
  const n = value as Node; return [n, ...nodes(n.props.children)];
}
function text(value: unknown): string { if (typeof value === 'string' || typeof value === 'number') return String(value);
  if (Array.isArray(value)) return value.map(text).join(''); return isValidElement(value) ? text((value as Node).props.children) : ''; }
function button(root: unknown, label: string) { return nodes(root).find(n => n.type as unknown === 'Pressable' && text(n) === label)!; }
describe('Native comparison footer and accessible source choices', () => {
  it('keeps both descriptions intact with separate 44-point source links and no initial choice', () => {
    const p = props(1); const all = nodes(SourceInformationChoiceSheet(p));
    const radios = all.filter(n => n.props.accessibilityRole === 'radio');
    expect(radios).toHaveLength(2); expect(radios.every(n => n.props.accessibilityState.checked === false)).toBe(true);
    expect(text(radios[0])).toContain(info.summary);
    const links = all.filter(n => n.props.accessibilityRole === 'link'); expect(links).toHaveLength(2);
    for (const link of links) expect(link.props.style.minHeight).toBeGreaterThanOrEqual(44);
    radios[1]!.props.onPress(); expect(p.onSelect).toHaveBeenCalledWith('USE_INCOMING'); expect(p.onApply).not.toHaveBeenCalled();
    expect(button(SourceInformationChoiceSheet(p), '선택한 정보로 저장').props.disabled).toBe(true);
    expect(button(SourceInformationChoiceSheet(p), '모두 새 정보로 저장')).toBeUndefined();
  });
  it('intermediate apply and final save are distinct while all-new is enabled without a selection', () => {
    const p = props(3); let root = SourceInformationChoiceSheet(p);
    expect(button(root, '적용하고 다음').props.disabled).toBe(true);
    const all = button(root, '모두 새 정보로 저장'); expect(all.props.accessibilityHint).toContain('충돌 3곳');
    expect(all.props.disabled).not.toBe(true); all.props.onPress(); expect(p.onApplyAllIncoming).toHaveBeenCalledOnce();
    root = SourceInformationChoiceSheet({ ...p, position: 3, selected: 'KEEP_EXISTING' });
    expect(button(root, '선택한 정보로 저장').props.disabled).toBe(false);
    expect(button(root, '모두 새 정보로 저장').props.accessibilityHint).toContain('앞서 고른 기존 정보도 포함해 충돌 3곳');
    button(root, '선택한 정보로 저장').props.onPress(); expect(p.onApply).toHaveBeenCalledOnce();
  });
});
