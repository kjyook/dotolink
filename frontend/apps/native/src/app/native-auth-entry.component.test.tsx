import { createElement, useEffect } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { mountReact } from '../features/app-launch/react-mount.test-support';

const auth = vi.hoisted(() => ({
  state: { phase: 'bootstrapping' } as { phase: string },
  residualRecovery: null as object | null,
}));
vi.mock('../features/auth', () => ({
  useNativeAuth: () => auth,
  NativeAuthSurface: (props: object) => createElement('AuthSurface', props),
  NativeAuthLoadingScreen: () => createElement('AuthLoading'),
}));
const back = vi.hoisted(() => ({ handlers: [] as Array<() => boolean> }));
vi.mock('react-native', () => ({ BackHandler: { addEventListener: (_: string, handler: () => boolean) => {
  back.handlers.push(handler); return {remove: () => {back.handlers = back.handlers.filter(value => value !== handler);}};
} } }));
vi.mock('../components/ui', () => ({ Surface: 'Surface', Text: 'Text' }));
import { NativeAuthEntry } from './native-auth-entry';

let host: ReturnType<typeof mountReact>;
let required: ReturnType<typeof vi.fn<() => void>>;
let ready: ReturnType<typeof vi.fn<() => void>>;
let mounted: ReturnType<typeof vi.fn<() => void>>;
function Product() {
  useEffect(() => {
    mounted();
  }, []);
  return createElement('Product');
}
function render(generation: number | null = null, enabled = true) {
  host.render(
    createElement(NativeAuthEntry, {
      enabled,
      presentationGeneration: generation,
      onAuthenticationRequired: required,
      onSessionReady: ready,
      children: createElement(Product),
    }),
  );
}
const product = () => host.all().some((node) => node.type === 'Product');
const screen = () => host.all().find((node) => node.type === 'AuthSurface');
beforeEach(() => {
  host = mountReact();
  auth.state = { phase: 'bootstrapping' };
  auth.residualRecovery = null;
  required = vi.fn();
  ready = vi.fn();
  mounted = vi.fn();
});
afterEach(() => host.unmount());

describe('initial Native authentication presentation', () => {
  it('waits for session recovery without mounting product features or creating a login return', () => {
    render();
    expect(product()).toBe(false);
    expect(screen()?.props.closeDisabled).toBe(true);
    auth.state = { phase: 'refreshing' };
    render();
    expect(required).not.toHaveBeenCalled();
    auth.state = { phase: 'authenticated' };
    render();
    expect(product()).toBe(true);
    expect(ready).toHaveBeenCalledOnce();
    expect(required).not.toHaveBeenCalled();
    expect(mounted).toHaveBeenCalledOnce();
  });

  it('presents cold anonymous login with the root generation and no close escape', () => {
    auth.state = { phase: 'anonymous' };
    render();
    expect(required).toHaveBeenCalledOnce();
    expect(product()).toBe(false);
    expect(screen()).toBeUndefined(); // no unbound login action before the root responds
    expect(host.all().some((node) => node.type === 'AuthLoading')).toBe(true);
    render(7);
    expect(screen()?.props).toMatchObject({ presentationGeneration: 7, closeDisabled: true });
    expect(screen()?.props.onClose).toBeUndefined();
    expect(required).toHaveBeenCalledOnce();
    auth.state = { phase: 'authenticated' };
    render(7);
    expect(product()).toBe(true);
    expect(ready).toHaveBeenCalledOnce();
  });

  it.each([
    'policy-required',
    'signup-policy-required',
    'retryable-error',
    'storage-unavailable',
    'terminal-error',
  ])('keeps %s inside the existing recovery UI', (phase) => {
    auth.state = { phase };
    render(3);
    expect(screen()).toBeDefined();
    expect(product()).toBe(false);
    expect(ready).not.toHaveBeenCalled();
    expect(required).toHaveBeenCalledOnce();
    auth.state = { phase: 'authenticated' };
    render(3);
    expect(product()).toBe(true);
    expect(ready).toHaveBeenCalledOnce();
  });

  it('preserves an existing browser handoff through ticket exchange', () => {
    auth.state = { phase: 'login-recovery' };
    render();
    expect(screen()).toBeDefined();
    expect(required).not.toHaveBeenCalled();
    auth.state = { phase: 'exchanging-ticket' };
    render();
    expect(screen()).toBeDefined();
    expect(required).not.toHaveBeenCalled();
    auth.state = { phase: 'authenticated' };
    render();
    expect(product()).toBe(true);
    expect(ready).toHaveBeenCalledOnce();
  });

  it('binds a fresh login after an existing browser handoff is cancelled', () => {
    auth.state = { phase: 'login-recovery' };
    render();
    auth.state = { phase: 'anonymous' };
    render();
    expect(required).toHaveBeenCalledOnce();
    render(8);
    expect(screen()?.props.presentationGeneration).toBe(8);
  });

  it('does not release entry before residual session cleanup is resolved', () => {
    auth.state = { phase: 'authenticated' };
    auth.residualRecovery = { phase: 'residual-session-warning' };
    render(2);
    expect(product()).toBe(false);
    expect(screen()).toBeDefined();
    auth.residualRecovery = null;
    render(2);
    expect(product()).toBe(true);
  });

  it('preserves warm refresh but gates logout and Android Back until a new session', () => {
    auth.state = { phase: 'authenticated' }; render();
    auth.state = { phase: 'refreshing' }; render();
    expect(product()).toBe(true);
    expect(mounted).toHaveBeenCalledOnce();
    auth.state = { phase: 'anonymous' }; render();
    expect(product()).toBe(false);
    expect(required).toHaveBeenCalledOnce();
    expect(back.handlers.at(-1)!()).toBe(true);
    render(9);
    expect(screen()?.props.closeDisabled).toBe(true);
    auth.state = { phase: 'authenticated' }; render(9);
    expect(product()).toBe(true);
    expect(ready).toHaveBeenCalledTimes(2);
    expect(mounted).toHaveBeenCalledTimes(2);
    expect(back.handlers).toHaveLength(0);
  });

  it('rebinds incoming share login without granting anonymous entry', () => {
    auth.state = { phase: 'anonymous' }; render(4);
    render(null);
    expect(product()).toBe(false);
    expect(required).toHaveBeenCalledTimes(2);
    render(5);
    expect(screen()?.props.presentationGeneration).toBe(5);
    auth.state = {phase: 'authenticated'}; render(5);
    expect(product()).toBe(true);
  });

  it('preserves explicit validation/tutorial review entries', () => {
    render(null, false);
    expect(product()).toBe(true);
    expect(required).not.toHaveBeenCalled();
    expect(ready).not.toHaveBeenCalled();
  });
});
