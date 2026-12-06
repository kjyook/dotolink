import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const hooks = vi.hoisted(() => {
  const runtime = {
    cursor: 0,
    values: [] as unknown[],
    reset() {
      runtime.cursor = 0;
      runtime.values = [];
    },
    useState<Value>(initial: Value | (() => Value)) {
      const index = runtime.cursor++;
      if (index >= runtime.values.length) {
        runtime.values[index] =
          typeof initial === 'function' ? (initial as () => Value)() : initial;
      }
      return [
        runtime.values[index] as Value,
        (next: Value | ((current: Value) => Value)) => {
          runtime.values[index] =
            typeof next === 'function'
              ? (next as (current: Value) => Value)(runtime.values[index] as Value)
              : next;
        },
      ] as const;
    },
  };
  return runtime;
});

const sideEffects = vi.hoisted(() => ({ openURL: vi.fn(), request: vi.fn() }));
vi.mock('react', async (importOriginal) => ({
  ...(await importOriginal<typeof import('react')>()),
  useState: hooks.useState,
}));
vi.mock('react-native', () => ({
  Image: 'Image',
  Pressable: 'Pressable',
  ScrollView: 'ScrollView',
  View: 'View',
  Linking: { openURL: sideEffects.openURL },
  StyleSheet: {
    create: <Value,>(value: Value) => value,
    absoluteFill: { position: 'absolute', top: 0, bottom: 0, left: 0, right: 0 },
  },
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 47, bottom: 34, left: 0, right: 0 }),
}));
vi.mock('../../components/ui', () => ({ Surface: 'Surface', Text: 'Text' }));
vi.mock('../../components/ui/pill-action', () => ({ PillAction: 'PillAction' }));
vi.mock('../../components/ui/image-scrim', () => ({ ImageScrim: 'ImageScrim' }));
vi.mock('./place-candidate-selection-screen', () => ({
  PlaceCandidateReadOnlyCard: 'PlaceCandidateReadOnlyCard',
}));

import { PlaceCandidateTutorialPreview } from './place-candidate-tutorial-preview';

interface Element {
  readonly type: unknown;
  readonly props: Record<string, any>;
}
function findAll(node: unknown, predicate: (element: Element) => boolean): Element[] {
  if (Array.isArray(node)) return node.flatMap((child) => findAll(child, predicate));
  if (!node || typeof node !== 'object' || !('props' in node)) return [];
  const element = node as Element;
  return [...(predicate(element) ? [element] : []), ...findAll(element.props.children, predicate)];
}
function required(element: Element | undefined): Element {
  if (!element) throw new Error('Expected tutorial control was not rendered');
  return element;
}
function render(onTutorialShare: () => void) {
  hooks.cursor = 0;
  const tree = PlaceCandidateTutorialPreview({ onTutorialShare });
  return {
    tree,
    choices: findAll(tree, (node) => node.props.accessibilityRole === 'checkbox'),
    cards: findAll(tree, (node) => node.type === 'PlaceCandidateReadOnlyCard'),
    action: required(findAll(tree, (node) => node.type === 'PillAction')[0]),
    count: required(
      findAll(
        tree,
        (node) =>
          node.type === 'Text' &&
          Array.isArray(node.props.children) &&
          node.props.children[1] === '곳 선택',
      )[0],
    ),
  };
}

describe('Tutorial-only candidate selection rehearsal', () => {
  afterEach(() => vi.unstubAllGlobals());
  beforeEach(() => {
    hooks.reset();
    vi.clearAllMocks();
    vi.stubGlobal('fetch', sideEffects.request);
  });

  it('toggles multiple choices and their count, then completes only on the explicit action', () => {
    const onComplete = vi.fn();
    let preview = render(onComplete);
    expect(preview.choices.map((choice) => choice.props.accessibilityState.checked)).toEqual([
      true,
      false,
      false,
    ]);

    required(preview.choices[1]).props.onPress();
    preview = render(onComplete);
    expect(preview.choices.map((choice) => choice.props.accessibilityState.checked)).toEqual([
      true,
      true,
      false,
    ]);
    expect(preview.cards.map((card) => card.props.selected)).toEqual([true, true, false]);
    expect(preview.count.props.children[0]).toBe(2);
    expect(onComplete).not.toHaveBeenCalled();

    required(preview.choices[0]).props.onPress();
    preview = render(onComplete);
    expect(preview.cards.map((card) => card.props.selected)).toEqual([false, true, false]);
    expect(preview.count.props.children[0]).toBe(1);
    expect(preview.action.props.disabled).toBe(false);
    preview.action.props.onPress();
    expect(onComplete).toHaveBeenCalledOnce();
    expect(sideEffects.request).not.toHaveBeenCalled();
    expect(sideEffects.openURL).not.toHaveBeenCalled();
    for (const card of preview.cards) {
      expect(card.props.onToggle).toBeUndefined();
      expect(card.props.onCommit).toBeUndefined();
      expect(card.props.onOpenProviderLink).toBeUndefined();
    }
  });

  it('blocks empty selection even if the action handler is invoked, and resets on a fresh rehearsal', () => {
    const onComplete = vi.fn();
    let preview = render(onComplete);
    required(preview.choices[0]).props.onPress();
    preview = render(onComplete);
    expect(preview.count.props.children[0]).toBe(0);
    expect(preview.action.props.disabled).toBe(true);
    preview.action.props.onPress();
    expect(onComplete).not.toHaveBeenCalled();

    required(preview.choices[2]).props.onPress();
    preview = render(onComplete);
    expect(preview.cards.map((card) => card.props.selected)).toEqual([false, false, true]);
    preview.action.props.onPress();
    expect(onComplete).toHaveBeenCalledOnce();

    // A5 unmounts when the existing reducer returns to the social-content stage on repeat.
    hooks.reset();
    preview = render(onComplete);
    expect(preview.cards.map((card) => card.props.selected)).toEqual([true, false, false]);
    expect(sideEffects.request).not.toHaveBeenCalled();
    expect(sideEffects.openURL).not.toHaveBeenCalled();
  });

  it('keeps the candidate example vertical with no horizontal paging', () => {
    const preview = render(vi.fn());
    const scrollers = findAll(preview.tree, (node) => node.type === 'ScrollView');
    expect(scrollers).toHaveLength(1);
    expect(required(scrollers[0]).props.horizontal).toBe(false);
    expect(required(scrollers[0]).props.directionalLockEnabled).toBe(true);
    expect(required(scrollers[0]).props.alwaysBounceHorizontal).toBe(false);
    expect(required(scrollers[0]).props.pagingEnabled).not.toBe(true);
  });

  it('fills the padded tutorial hero through an unpadded edge-pinned image layer', () => {
    const preview = render(vi.fn());
    const hero = required(
      findAll(
        preview.tree,
        (node) => node.props.accessibilityLabel === '연습용 릴스: 성수에서 찾은 카페와 맛집 3곳',
      )[0],
    );
    const image = required(findAll(hero, (node) => node.type === 'Image')[0]);
    const layer = required(findAll(hero, (node) => node.props.children === image)[0]);
    expect(image.props.resizeMode).toBe('cover');
    expect(image.props.cssInterop).toBe(false);
    expect(layer.props.style).toEqual({
      position: 'absolute',
      top: 0,
      bottom: 0,
      left: 0,
      right: 0,
    });
    expect(image.props.style).toMatchObject({ width: '100%', height: '100%' });
  });
});
