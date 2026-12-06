import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
vi.mock('react', async (original) => {
  const actual = await original<typeof import('react')>();
  const { hooks } = await import('../auth/place-images-lifecycle-test-support');
  return { ...actual, useState: hooks.useState.bind(hooks) };
});

import { PlaceImageGallery } from './place-image-gallery';
import {
  hooks,
  elements,
  renderedText,
  type TestElement,
} from '../auth/place-images-lifecycle-test-support';
import { imageTestPhotos } from '../auth/place-images-test-fixtures';
const expand = (node: unknown): unknown => {
  if (Array.isArray(node)) return node.map(expand);
  if (!node || typeof node !== 'object' || !('props' in node)) return node;
  const element = node as TestElement;
  if (typeof element.type === 'function') return expand(element.type(element.props));
  return { ...element, props: { ...element.props, children: expand(element.props.children) } };
};
const photo = (tree: unknown) => elements(tree, (node) => node.props.alt?.includes('번째'))[0];
const button = (tree: unknown, label: string) =>
  elements(tree, (node) => node.props['aria-label'] === label)[0];
beforeEach(() => hooks.reset());
afterEach(() => hooks.reset());
describe('web saved place gallery', () => {
  it.each([0, 1, 2, 3])(
    'shows %s images in one stable frame with only needed navigation',
    (count) => {
      const render = () =>
        hooks.render(() => expand(PlaceImageGallery({ images: imageTestPhotos(count) })));
      const tree = render();
      expect(Boolean(photo(tree))).toBe(count > 0);
      expect(Boolean(button(tree, '다음 장소 사진'))).toBe(count > 1);
      expect(Boolean(button(tree, '이전 장소 사진'))).toBe(count > 1);
      if (count > 0) expect(photo(tree)!.props.src).toEqual(imageTestPhotos(count)[0]!.url);
      if (count === 0)
        expect(elements(tree, (node) => node.props.alt === '장소 기본 이미지')).toHaveLength(1);
      if (count > 1) expect(renderedText(tree).replaceAll('|', '')).toContain(`1 / ${count}`);
    },
  );
  it('navigates in order, announces ordinal and falls back only for the failed image', () => {
    const render = () =>
      hooks.render(() => expand(PlaceImageGallery({ images: imageTestPhotos(3) })));
    let tree = render();
    expect(button(tree, '이전 장소 사진')!.props.disabled).toBe(true);
    button(tree, '다음 장소 사진')!.props.onClick();
    tree = render();
    expect(photo(tree)!.props.alt).toContain('2번째');
    photo(tree)!.props.onError();
    tree = render();
    expect(photo(tree)).toBeUndefined();
    expect(elements(tree, (node) => node.props.alt === '장소 기본 이미지')).toHaveLength(1);
    button(tree, '다음 장소 사진')!.props.onClick();
    tree = render();
    expect(photo(tree)!.props.alt).toContain('3번째');
    expect(button(tree, '다음 장소 사진')!.props.disabled).toBe(true);
    button(tree, '이전 장소 사진')!.props.onClick();
    tree = render();
    expect(photo(tree)).toBeUndefined();
    expect(elements(tree, (node) => node.props['aria-live'] === 'polite')).toHaveLength(1);
  });
});
