import { describe, expect, it, vi } from 'vitest';
import type { ReactElement } from 'react';

const dimensions = vi.hoisted(() => ({ width: 390, fontScale: 1 }));
vi.mock('react-native', () => ({
  Image: 'Image',
  View: 'View',
  StyleSheet: { create: (styles: unknown) => styles },
  useWindowDimensions: () => dimensions,
}));
vi.mock('../ui', () => ({ Text: 'Text' }));
import { FeatureHeader } from './feature-header';

type Node = ReactElement<{ children?: unknown; numberOfLines?: number; style?: unknown }>;
function textNode(node: Node): Node | undefined {
  if (node.type === 'Text') return node;
  for (const child of [node.props.children].flat(Infinity)) {
    if (child && typeof child === 'object' && 'props' in child) {
      const found = textNode(child as Node);
      if (found) return found;
    }
  }
}

describe('shared Native header title admission', () => {
  it.each(['마이페이지', '다람쥐 꾸미기', '도토리 퀘스트', '내 방문 발자국'])(
    'allows %s to wrap below the chrome at the supported 320dp width', (title) => {
      dimensions.width = 320;
      dimensions.fontScale = 1;
      const node = textNode(FeatureHeader({ title, leading: 'back', trailing: 'balance' }));
      expect(node?.props.children).toBe(title);
      expect(node?.props.numberOfLines).toBeUndefined();
    },
  );
  it.each([
    { width: 390, fontScale: 1, lines: 1 },
    { width: 390, fontScale: 1.4, lines: undefined },
  ])('retains title presentation for $width dp at $fontScale font scale', (value) => {
    dimensions.width = value.width;
    dimensions.fontScale = value.fontScale;
    expect(textNode(FeatureHeader({ title: '마이페이지' }))?.props.numberOfLines).toBe(value.lines);
  });
});
