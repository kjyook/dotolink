import { createElement, type ReactNode } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';

vi.mock('react-native', () => ({
  Platform: { OS: 'ios' },
  StyleSheet: { flatten: (style: unknown) => (Array.isArray(style) ? Object.assign({}, ...style) : style) },
  Text: 'NativeText',
}));

import { installDisplayLanguage, plural, type EnglishCopy } from './localization';
import { Text } from './text';

const copy: EnglishCopy = {
  owner: 'test',
  status: 'complete',
  entries: {
    저장: 'Save',
    카페: 'Cafe',
    '장소 {0:n}곳': ([count = '']) => `${count} ${plural(count, 'place', 'places')}`,
    '{0} 저장됨': '{0} saved',
    '<0/>에 동의합니다': 'I agree to the <0/>',
    '방문 <0/> · <1/>': '<1/> · visited <0/>',
    전체: 'All',
  },
};

interface Rendered {
  readonly type: unknown;
  readonly props: { readonly children?: ReactNode; readonly translate?: unknown };
}
const render = (props: Parameters<typeof Text>[0]) => Text(props) as unknown as Rendered;
const flat = (children: ReactNode): string =>
  (Array.isArray(children) ? children : [children])
    .map((child) =>
      typeof child === 'string' || typeof child === 'number'
        ? String(child)
        : `<${String((child as Rendered).props.children)}>`,
    )
    .join('');
const inner = (label: string) => createElement('NativeText', null, label);

afterEach(() => installDisplayLanguage('ko'));

describe('Text display language boundary', () => {
  it('passes children through untouched in Korean', () => {
    installDisplayLanguage('ko', [copy]);
    const children = ['장소 ', 3, '곳'];
    expect(render({ children }).props.children).toBe(children);
    expect(render({ children: '저장' }).props.children).toBe('저장');
  });

  it('translates a UI phrase and leaves unregistered text', () => {
    installDisplayLanguage('en', [copy]);
    expect(render({ children: '저장' }).props.children).toBe('Save');
    expect(render({ children: '등록되지 않은 문구' }).props.children).toBe('등록되지 않은 문구');
  });

  it('joins text and number children into one variable phrase', () => {
    installDisplayLanguage('en', [copy]);
    expect(render({ children: ['장소 ', 1, '곳'] }).props.children).toBe('1 place');
    expect(render({ children: ['장소 ', 12, '곳'] }).props.children).toBe('12 places');
    expect(render({ children: ['Blue Bottle', ' 저장됨'] }).props.children).toBe('Blue Bottle saved');
  });

  it('keeps content verbatim when translation is turned off, even if it equals a UI phrase', () => {
    installDisplayLanguage('en', [copy]);
    expect(render({ children: '카페', translate: false }).props.children).toBe('카페');
    expect(render({ children: '카페' }).props.children).toBe('Cafe');
  });

  it('does not forward the translate prop to the native element', () => {
    installDisplayLanguage('en', [copy]);
    expect(render({ children: '카페', translate: false }).props.translate).toBeUndefined();
  });

  it('reorders nested elements to English word order', () => {
    installDisplayLanguage('en', [copy]);
    expect(flat(render({ children: [inner('terms'), '에 동의합니다'] }).props.children)).toBe(
      'I agree to the <terms>',
    );
    expect(
      flat(render({ children: ['방문 ', inner('3'), ' · ', inner('Seongsu')] }).props.children),
    ).toBe('<Seongsu> · visited <3>');
  });

  it('translates text runs separately when the whole phrase is not registered', () => {
    installDisplayLanguage('en', [copy]);
    expect(flat(render({ children: ['전체', inner('12'), '저장'] }).props.children)).toBe('All<12>Save');
  });

  it('translates each child when the joined phrase is not registered', () => {
    installDisplayLanguage('en', [copy]);
    expect(flat(render({ children: ['전체', ' ', 12] }).props.children)).toBe('All 12');
    const unknown = ['성수 다락', ' ', 12];
    expect(render({ children: unknown }).props.children).toBe(unknown);
  });

  it('leaves children without Korean untouched in English', () => {
    installDisplayLanguage('en', [copy]);
    const children = ['Blue Bottle', inner('x')];
    expect(render({ children }).props.children).toBe(children);
    expect(render({ children: 42 }).props.children).toBe(42);
  });
});
