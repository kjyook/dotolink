import { createElement, useEffect, useState } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { startShareEntryRuntime, type ShareLinkEvent } from '../share-intent/share-entry';
import { createSharePreviewController } from '../share-intent/share-preview-controller';
import { mountReact } from './react-mount.test-support';

const artwork = vi.hoisted(() => ({ reduced: false, motion: vi.fn() }));
vi.mock('react-native', () => ({
  View: 'View',
  Image: 'Image',
  StyleSheet: {
    create: (value: unknown) => value,
    absoluteFillObject: { position: 'absolute', top: 0, bottom: 0, left: 0, right: 0 },
  },
  useWindowDimensions: () => ({ width: 402, height: 874 }),
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 44, bottom: 34, left: 0, right: 0 }),
}));
vi.mock('../../components/ui', () => ({ useSquirrelReducedMotion: () => artwork.reduced }));
vi.mock('../my-home', () => ({
  NativeBrandSquirrel: (props: { fallback: unknown }) => {
    artwork.motion(props);
    return props.fallback;
  },
}));
vi.mock('../../../assets/app-launch/squirrel.png', () => ({ default: 1 }));
vi.mock('../../../assets/app-launch/wordmark.png', () => ({ default: 2 }));
vi.mock('../../../assets/app-launch/tagline.png', () => ({ default: 3 }));

import { AppLaunchPresentation } from './app-launch';

let host: ReturnType<typeof mountReact>;
beforeEach(() => {
  vi.useFakeTimers();
  artwork.reduced = false;
  artwork.motion.mockClear();
  host = mountReact();
});
afterEach(() => {
  host.unmount();
  vi.useRealTimers();
});
const launch = () => host.all().find((node) => node.props.testID === 'app-launch-screen');
const shell = () => host.all().find((node) => node.type === 'Shell');

describe('the cold app entry presentation', () => {
  it('mounts the shell immediately and removes only its overlay after one second', () => {
    const mounted = vi.fn();
    const removed = vi.fn();
    function Shell() {
      const [identity] = useState(() => ({}));
      useEffect(() => {
        mounted();
        return removed;
      }, []);
      return createElement('Shell', { identity });
    }
    const entry = createElement(AppLaunchPresentation, { children: createElement(Shell) });
    host.render(entry);
    const initialShell = shell();
    expect(mounted).toHaveBeenCalledOnce();
    expect(launch()).toBeDefined();
    const wrapper = host.all().find((node) => node.props.pointerEvents === 'none');
    expect(wrapper?.props).toMatchObject({
      accessibilityElementsHidden: true,
      importantForAccessibility: 'no-hide-descendants',
    });
    host.flush(() => vi.advanceTimersByTime(999));
    host.render(entry);
    expect(launch()).toBeDefined();
    expect(shell()).toBe(initialShell);
    host.flush(() => vi.advanceTimersByTime(1));
    expect(launch()).toBeUndefined();
    expect(shell()).toBe(initialShell);
    expect(wrapper?.props).toMatchObject({
      pointerEvents: 'auto',
      accessibilityElementsHidden: false,
      importantForAccessibility: 'auto',
    });
    host.render(entry);
    host.flush(() => vi.advanceTimersByTime(60_000));
    expect(launch()).toBeUndefined();
    expect(mounted).toHaveBeenCalledOnce();
    expect(removed).not.toHaveBeenCalled();
    expect(vi.getTimerCount()).toBe(0);
  });

  it.each([true, false])(
    'preserves intake during the overlay with matching warm=%s',
    async (matching) => {
      const order: string[] = [];
      let warm: ((event: ShareLinkEvent) => void) | undefined;
      let resolveCold!: (url: string) => void;
      const cold = new Promise<string>((resolve) => {
        resolveCold = resolve;
      });
      const remove = vi.fn();
      const consume = vi.fn(() => ({
        kind: 'ACCEPTED_URL' as const,
        url: 'https://www.instagram.com/p/launch_fixture/',
      }));
      const controller = createSharePreviewController({
        begin: vi.fn(),
        canCommit: vi.fn(),
        invalidate: vi.fn(),
      });
      function ShareShell() {
        const [snapshot, setSnapshot] = useState(controller.getCurrentSnapshot());
        useEffect(() => {
          controller.activate();
          const unsubscribe = controller.subscribe(setSnapshot);
          const runtime = startShareEntryRuntime({
            controller,
            consume,
            enabled: true,
            linkSource: {
              addEventListener: (_event, listener) => {
                order.push('warm');
                warm = listener;
                return { remove };
              },
              getInitialURL: () => {
                order.push('cold');
                return cold;
              },
            },
          });
          return () => {
            unsubscribe();
            runtime.stop();
          };
        }, []);
        return createElement('Shell', { snapshot });
      }
      host.render(createElement(AppLaunchPresentation, { children: createElement(ShareShell) }));
      const initialShell = shell();
      expect(order).toEqual(['warm', 'cold']);
      expect(launch()).toBeDefined();
      warm!({ url: matching ? 'pinpop://expo-sharing' : 'pinpop://unrelated' });
      await Promise.resolve();
      host.flush();
      expect(consume).toHaveBeenCalledTimes(matching ? 1 : 0);
      resolveCold('pinpop://expo-sharing');
      await Promise.resolve();
      await Promise.resolve();
      host.flush();
      expect(consume).toHaveBeenCalledOnce();
      expect(controller.getCurrentSnapshot().initial).toEqual({
        kind: 'ACCEPTED_URL',
        url: 'https://www.instagram.com/p/launch_fixture/',
      });
      expect(launch()).toBeDefined();
      host.flush(() => vi.advanceTimersByTime(1_000));
      expect(launch()).toBeUndefined();
      expect(shell()).toBe(initialShell);
      expect(shell()?.props.snapshot).toEqual(controller.getCurrentSnapshot());
      expect(remove).not.toHaveBeenCalled();
      host.unmount();
      expect(remove).toHaveBeenCalledOnce();
    },
  );

  it('cancels the timer when the root unmounts before one second', () => {
    host.render(createElement(AppLaunchPresentation, { children: createElement('Shell') }));
    expect(vi.getTimerCount()).toBe(1);
    host.unmount();
    expect(vi.getTimerCount()).toBe(0);
    host.flush(() => vi.advanceTimersByTime(1_000));
    expect(shell()).toBeUndefined();
  });

  it('bypasses the artwork and timer immediately for review or validation surfaces', () => {
    host.render(
      createElement(AppLaunchPresentation, { enabled: false, children: createElement('Shell') }),
    );
    expect(shell()).toBeDefined();
    expect(launch()).toBeUndefined();
    expect(artwork.motion).not.toHaveBeenCalled();
    expect(vi.getTimerCount()).toBe(0);
  });

  it.each([false, true])('keeps the exact Figma artwork and reduced motion: %s', (reduced) => {
    artwork.reduced = reduced;
    host.render(createElement(AppLaunchPresentation, { children: createElement('Shell') }));
    expect(artwork.motion).toHaveBeenCalledWith(
      expect.objectContaining({
        enabled: !reduced,
        source: expect.objectContaining({ module: 1 }),
      }),
    );
    expect(launch()?.props).toMatchObject({
      accessibilityLabel: '도토링크. 공유 한 번으로 방문 준비까지',
      accessibilityRole: 'image',
    });
    expect(launch()?.props.style).toMatchObject({
      position: 'absolute',
      backgroundColor: '#F7F3EC',
    });
    const images = host.all().filter((node) => node.type === 'Image');
    expect(images.find((node) => node.props.source === 2)?.props.style).toMatchObject({
      width: 120,
      height: 51,
    });
    expect(images.find((node) => node.props.source === 3)?.props.style).toMatchObject({
      width: 120,
      height: 40,
      top: -10,
    });
  });
});
