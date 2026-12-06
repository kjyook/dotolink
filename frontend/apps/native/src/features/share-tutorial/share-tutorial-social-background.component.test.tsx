import { beforeEach, describe, expect, it, vi } from 'vitest';

const hooks = vi.hoisted(() => {
  interface EffectSlot {
    cleanup?: () => void;
    deps?: readonly unknown[];
  }

  const runtime = {
    effectIndex: 0,
    effectSlots: [] as EffectSlot[],
    pendingEffects: [] as Array<{
      deps?: readonly unknown[];
      effect: () => void | (() => void);
      index: number;
    }>,
    stateIndex: 0,
    stateSlots: [] as unknown[],
    beginRender() {
      runtime.effectIndex = 0;
      runtime.pendingEffects = [];
      runtime.stateIndex = 0;
    },
    flushEffects() {
      for (const pending of runtime.pendingEffects) {
        runtime.effectSlots[pending.index]?.cleanup?.();
        const cleanup = pending.effect();
        runtime.effectSlots[pending.index] = {
          cleanup: typeof cleanup === 'function' ? cleanup : undefined,
          deps: pending.deps,
        };
      }
      runtime.pendingEffects = [];
    },
    reset() {
      for (const effect of runtime.effectSlots) {
        effect.cleanup?.();
      }
      runtime.effectSlots = [];
      runtime.stateSlots = [];
      runtime.beginRender();
    },
    useEffect(effect: () => void | (() => void), deps?: readonly unknown[]) {
      const index = runtime.effectIndex++;
      const previous = runtime.effectSlots[index];
      const unchanged =
        previous?.deps !== undefined &&
        deps !== undefined &&
        previous.deps.length === deps.length &&
        previous.deps.every((value, dependencyIndex) => value === deps[dependencyIndex]);
      if (!unchanged) {
        runtime.pendingEffects.push({ deps, effect, index });
      }
    },
    useState<Value>(initialValue: Value | (() => Value)) {
      const index = runtime.stateIndex++;
      if (!(index in runtime.stateSlots)) {
        runtime.stateSlots[index] =
          typeof initialValue === 'function' ? (initialValue as () => Value)() : initialValue;
      }
      const setValue = (nextValue: Value | ((current: Value) => Value)) => {
        const current = runtime.stateSlots[index] as Value;
        runtime.stateSlots[index] =
          typeof nextValue === 'function'
            ? (nextValue as (current: Value) => Value)(current)
            : nextValue;
      };
      return [runtime.stateSlots[index] as Value, setValue] as const;
    },
  };

  return runtime;
});

const mediaHarness = vi.hoisted(() => {
  type StatusListener = (payload: { status: string }) => void;

  const makePlayer = (source: number | null) => {
    const listeners = new Set<StatusListener>();
    return {
      addListener: vi.fn((_event: string, listener: StatusListener) => {
        listeners.add(listener);
        return { remove: vi.fn(() => listeners.delete(listener)) };
      }),
      allowsExternalPlayback: true,
      emitStatus(status: string) {
        for (const listener of listeners) {
          listener({ status });
        }
      },
      keepScreenOnWhilePlaying: true,
      loop: false,
      muted: false,
      pause: vi.fn(),
      play: vi.fn(() => {
        if (runtime.playThrows) {
          throw new Error('forced play failure');
        }
      }),
      showNowPlayingNotification: true,
      source,
      staysActiveInBackground: true,
      volume: 1,
    };
  };

  const runtime = {
    appStateListener: undefined as ((state: string) => void) | undefined,
    appStateRemove: vi.fn(),
    motionListener: undefined as ((enabled: boolean) => void) | undefined,
    motionRemove: vi.fn(),
    motionReject: undefined as ((reason?: unknown) => void) | undefined,
    motionResolve: undefined as ((enabled: boolean) => void) | undefined,
    playThrows: false,
    players: new Map<string, ReturnType<typeof makePlayer>>(),
    requestedSources: [] as Array<number | null>,
    reset() {
      runtime.appStateListener = undefined;
      runtime.appStateRemove = vi.fn();
      runtime.motionListener = undefined;
      runtime.motionRemove = vi.fn();
      runtime.playThrows = false;
      runtime.players = new Map();
      runtime.requestedSources = [];
      const preference = new Promise<boolean>((resolve, reject) => {
        runtime.motionResolve = resolve;
        runtime.motionReject = reject;
      });
      return preference;
    },
    useVideoPlayer(source: number | null, setup?: (player: ReturnType<typeof makePlayer>) => void) {
      runtime.requestedSources.push(source);
      const key = String(source);
      let player = runtime.players.get(key);
      if (player === undefined) {
        player = makePlayer(source);
        runtime.players.set(key, player);
        setup?.(player);
      }
      return player;
    },
  };

  return runtime;
});

let motionPreference = mediaHarness.reset();

vi.mock('react', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react')>();
  return {
    ...actual,
    useEffect: hooks.useEffect,
    useState: hooks.useState,
  };
});

vi.mock('react-native', () => ({
  AccessibilityInfo: {
    addEventListener: (_event: string, listener: (enabled: boolean) => void) => {
      mediaHarness.motionListener = listener;
      return { remove: mediaHarness.motionRemove };
    },
    isReduceMotionEnabled: () => motionPreference,
  },
  AppState: {
    addEventListener: (_event: string, listener: (state: string) => void) => {
      mediaHarness.appStateListener = listener;
      return { remove: mediaHarness.appStateRemove };
    },
    currentState: 'active',
  },
  Image: 'mock-image',
  StyleSheet: {
    create: <Value,>(value: Value) => value,
  },
  View: 'mock-view',
}));

vi.mock('expo-video', () => ({
  useVideoPlayer: mediaHarness.useVideoPlayer,
  VideoView: 'mock-video-view',
}));

import { View } from 'react-native';

import {
  ShareTutorialSocialBackgroundLayer,
  type ShareTutorialSocialBackground,
} from './share-tutorial-social-background';

interface TestElement {
  readonly props: Readonly<Record<string, unknown>>;
  readonly type: unknown;
}

function isTestElement(value: unknown): value is TestElement {
  return typeof value === 'object' && value !== null && 'type' in value && 'props' in value;
}

function resolveTree(node: unknown): unknown {
  if (Array.isArray(node)) {
    return node.map(resolveTree);
  }
  if (!isTestElement(node)) {
    return node;
  }
  if (typeof node.type === 'function') {
    return resolveTree(node.type(node.props));
  }
  return {
    ...node,
    props: {
      ...node.props,
      children: resolveTree(node.props.children),
    },
  };
}

function findAll(root: unknown, predicate: (element: TestElement) => boolean): TestElement[] {
  const matches: TestElement[] = [];
  const visit = (node: unknown) => {
    if (Array.isArray(node)) {
      node.forEach(visit);
      return;
    }
    if (!isTestElement(node)) {
      return;
    }
    if (predicate(node)) {
      matches.push(node);
    }
    visit(node.props.children);
  };
  visit(root);
  return matches;
}

const fallback = <View testID="synthetic-fallback" />;

function render(background?: ShareTutorialSocialBackground) {
  hooks.beginRender();
  return resolveTree(
    <ShareTutorialSocialBackgroundLayer background={background} fallback={fallback} />,
  );
}

function findByTestId(root: unknown, testID: string) {
  return findAll(root, (element) => element.props.testID === testID);
}

async function settleMotion(enabled: boolean) {
  mediaHarness.motionResolve?.(enabled);
  await motionPreference;
  await Promise.resolve();
}

describe('ShareTutorialSocialBackgroundLayer', () => {
  beforeEach(() => {
    hooks.reset();
    motionPreference = mediaHarness.reset();
  });

  it('uses synthetic fallback for omission, explicit synthetic, and invalid runtime URI input', () => {
    expect(findByTestId(render(), 'synthetic-fallback')).toHaveLength(1);

    hooks.reset();
    expect(findByTestId(render({ kind: 'synthetic' }), 'synthetic-fallback')).toHaveLength(1);

    hooks.reset();
    const invalidRemote = {
      kind: 'bundled-image',
      source: { uri: 'https://example.invalid/background.png' },
    } as unknown as ShareTutorialSocialBackground;
    expect(findByTestId(render(invalidRemote), 'synthetic-fallback')).toHaveLength(1);
  });

  it('renders a decorative cover image with a contrast scrim and falls back on load error', () => {
    let tree = render({ kind: 'bundled-image', source: 41 });
    hooks.flushEffects();

    const image = findByTestId(tree, 'share-tutorial-social-background-image')[0]!;
    expect(image.type).toBe('mock-image');
    expect(image.props.resizeMode).toBe('cover');
    expect(image.props.source).toBe(41);
    const decorativeLayer = findAll(
      tree,
      (element) => element.props.importantForAccessibility === 'no-hide-descendants',
    )[0]!;
    expect(decorativeLayer.props.accessibilityElementsHidden).toBe(true);
    expect(decorativeLayer.props.pointerEvents).toBe('none');
    expect(
      findAll(tree, (element) => {
        const style = element.props.style;
        return (
          Array.isArray(style) &&
          style.some(
            (value) =>
              typeof value === 'object' &&
              value !== null &&
              'backgroundColor' in value &&
              value.backgroundColor === 'rgba(0, 0, 0, 0.26)',
          )
        );
      }),
    ).toHaveLength(1);

    (image.props.onError as () => void)();
    tree = render({ kind: 'bundled-image', source: 41 });
    hooks.flushEffects();
    expect(findByTestId(tree, 'share-tutorial-social-background-image')).toHaveLength(0);
    expect(findByTestId(tree, 'synthetic-fallback')).toHaveLength(1);
  });

  it('waits for motion preference, shows the poster, and configures silent foreground video', async () => {
    const background = { kind: 'bundled-video', posterSource: 52, source: 51 } as const;
    let tree = render(background);
    hooks.flushEffects();

    expect(mediaHarness.requestedSources.at(-1)).toBeNull();
    expect(findByTestId(tree, 'share-tutorial-social-background-poster')).toHaveLength(1);
    expect(findByTestId(tree, 'share-tutorial-social-background-video')).toHaveLength(0);

    await settleMotion(false);
    tree = render(background);
    hooks.flushEffects();

    expect(mediaHarness.requestedSources.at(-1)).toBe(51);
    const player = mediaHarness.players.get('51')!;
    expect(player.loop).toBe(true);
    expect(player.muted).toBe(true);
    expect(player.volume).toBe(0);
    expect(player.allowsExternalPlayback).toBe(false);
    expect(player.staysActiveInBackground).toBe(false);
    expect(player.showNowPlayingNotification).toBe(false);
    expect(player.keepScreenOnWhilePlaying).toBe(false);
    expect(player.play).toHaveBeenCalledTimes(1);

    const video = findByTestId(tree, 'share-tutorial-social-background-video')[0]!;
    expect(video.props).toMatchObject({
      allowsPictureInPicture: false,
      allowsVideoFrameAnalysis: false,
      contentFit: 'cover',
      fullscreenOptions: { enable: false },
      nativeControls: false,
      requiresLinearPlayback: true,
      showsTimecodes: false,
      startsPictureInPictureAutomatically: false,
      surfaceType: 'textureView',
    });
    expect(findByTestId(tree, 'share-tutorial-social-background-poster')).toHaveLength(1);

    (video.props.onFirstFrameRender as () => void)();
    tree = render(background);
    hooks.flushEffects();
    expect(findByTestId(tree, 'share-tutorial-social-background-poster')).toHaveLength(0);
  });

  it('keeps poster-only presentation for reduced motion and preference query failure', async () => {
    const background = { kind: 'bundled-video', posterSource: 62, source: 61 } as const;
    let tree = render(background);
    hooks.flushEffects();
    await settleMotion(true);
    tree = render(background);
    hooks.flushEffects();

    expect(mediaHarness.requestedSources.at(-1)).toBeNull();
    expect(findByTestId(tree, 'share-tutorial-social-background-poster')).toHaveLength(1);
    expect(findByTestId(tree, 'share-tutorial-social-background-video')).toHaveLength(0);

    hooks.reset();
    motionPreference = mediaHarness.reset();
    tree = render(background);
    hooks.flushEffects();
    mediaHarness.motionReject?.(new Error('forced preference failure'));
    await motionPreference.catch(() => undefined);
    await Promise.resolve();
    tree = render(background);
    hooks.flushEffects();
    expect(mediaHarness.requestedSources.at(-1)).toBeNull();
    expect(findByTestId(tree, 'share-tutorial-social-background-poster')).toHaveLength(1);
  });

  it('pauses and detaches video in background and during unmount', async () => {
    const background = { kind: 'bundled-video', posterSource: 72, source: 71 } as const;
    render(background);
    hooks.flushEffects();
    await settleMotion(false);
    render(background);
    hooks.flushEffects();

    const player = mediaHarness.players.get('71')!;
    mediaHarness.appStateListener?.('background');
    const backgroundTree = render(background);
    hooks.flushEffects();

    expect(mediaHarness.requestedSources.at(-1)).toBeNull();
    expect(player.pause).toHaveBeenCalled();
    expect(findByTestId(backgroundTree, 'share-tutorial-social-background-video')).toHaveLength(0);
    expect(findByTestId(backgroundTree, 'share-tutorial-social-background-poster')).toHaveLength(1);

    hooks.reset();
    expect(mediaHarness.appStateRemove).toHaveBeenCalledTimes(1);
    expect(mediaHarness.motionRemove).toHaveBeenCalledTimes(1);
    expect(player.pause).toHaveBeenCalled();
  });

  it('uses poster for video failure and synthetic fallback for poster failure', async () => {
    const background = { kind: 'bundled-video', posterSource: 82, source: 81 } as const;
    let tree = render(background);
    hooks.flushEffects();
    await settleMotion(false);
    tree = render(background);
    hooks.flushEffects();

    mediaHarness.players.get('81')!.emitStatus('error');
    tree = render(background);
    hooks.flushEffects();
    expect(mediaHarness.requestedSources.at(-1)).toBeNull();
    expect(findByTestId(tree, 'share-tutorial-social-background-video')).toHaveLength(0);
    expect(findByTestId(tree, 'share-tutorial-social-background-poster')).toHaveLength(1);

    const poster = findByTestId(tree, 'share-tutorial-social-background-poster')[0]!;
    (poster.props.onError as () => void)();
    tree = render(background);
    hooks.flushEffects();
    expect(findByTestId(tree, 'share-tutorial-social-background-poster')).toHaveLength(0);
    expect(findByTestId(tree, 'synthetic-fallback')).toHaveLength(1);
  });

  it('uses the poster when synchronous playback startup fails', async () => {
    const background = { kind: 'bundled-video', posterSource: 92, source: 91 } as const;
    mediaHarness.playThrows = true;
    let tree = render(background);
    hooks.flushEffects();
    await settleMotion(false);
    tree = render(background);
    hooks.flushEffects();
    tree = render(background);
    hooks.flushEffects();

    expect(mediaHarness.requestedSources.at(-1)).toBeNull();
    expect(findByTestId(tree, 'share-tutorial-social-background-video')).toHaveLength(0);
    expect(findByTestId(tree, 'share-tutorial-social-background-poster')).toHaveLength(1);
  });
});
