import { afterEach, describe, expect, it, vi } from 'vitest';
const native = vi.hoisted(() => ({ module: null as any, get: vi.fn(), sequence: 0 }));
vi.mock('expo-crypto', () => ({ randomUUID: () => '00000000-0000-4000-8000-' + String(++native.sequence).padStart(12, '0') }));
vi.mock('../../../modules/pinpop-kakao-login', () => ({ getPinPopKakaoLoginModule: () => { native.get(); return native.module; } }));
import { createKakaoAuthenticationPort } from './kakao-authentication-platform';

describe('Kakao native platform custody', () => {
  afterEach(() => { vi.clearAllMocks(); native.module = null; });
  it('does not load the module on unrelated Android origins, HTTP, or Debug', () => {
    expect(createKakaoAuthenticationPort('android', 'https://api.pinpop.test', false)).toBeUndefined();
    expect(createKakaoAuthenticationPort('ios', 'http://127.0.0.1:8080', false)).toBeUndefined();
    expect(createKakaoAuthenticationPort('ios', 'https://api.pinpop.test', true)).toBeUndefined();
    expect(native.get).not.toHaveBeenCalled();
    expect(createKakaoAuthenticationPort('ios', 'https://api.pinpop.test', false)).toBeUndefined();
  });
  it('selects Android only for the exact production origin and follows native availability', async () => {
    native.module = { availability: vi.fn(async () => 'unavailable') };
    expect(createKakaoAuthenticationPort('android', 'https://dotolink.example', true)).toBeUndefined();
    expect(createKakaoAuthenticationPort('android', 'https://dotolink.example.example', false)).toBeUndefined();
    expect(createKakaoAuthenticationPort('android', 'https://dotolink.example/', false)).toBeUndefined();
    expect(native.get).not.toHaveBeenCalled();
    const port = createKakaoAuthenticationPort('android', 'https://dotolink.example', false)!;
    expect(await port.availability()).toBe('unavailable');
    native.module.availability.mockResolvedValue('available');
    expect(await port.availability()).toBe('available');
  });
  it('settles logical cancellation immediately and drops a late proof', async () => {
    let resolve!: (value: unknown) => void;
    native.module = { availability: vi.fn(async () => 'available'), authenticate: vi.fn(() => new Promise(r => { resolve = r; })), cancel: vi.fn(() => new Promise(() => undefined)) };
    const port = createKakaoAuthenticationPort('ios', 'https://api.pinpop.test', false)!;
    const operation = port.authenticate();
    void operation.cancel();
    expect(await operation.result).toEqual({ kind: 'cancelled' });
    resolve({ kind: 'credential', accessToken: 'late-proof' });
    expect(await operation.result).toEqual({ kind: 'cancelled' });
    expect(native.module.cancel).toHaveBeenCalledWith(native.module.authenticate.mock.calls[0][0]);
  });
  it.each([
    { kind: 'credential', accessToken: 'proof', refreshToken: 'must-not-cross' },
    { kind: 'credential', accessToken: 'bad proof' },
    { kind: 'credential', accessToken: 'x'.repeat(2049) },
  ])('rejects widened or invalid proof without retaining it', async (value) => {
    native.module = { availability: vi.fn(async () => 'available'), authenticate: vi.fn(async () => value), cancel: vi.fn() };
    const port = createKakaoAuthenticationPort('ios', 'https://api.pinpop.test', false)!;
    expect(await port.authenticate().result).toEqual({ kind: 'failed' });
  });
  it('passes only the access token and gives each attempt its own cancellation identifier', async () => {
    native.module = { availability: vi.fn(async () => 'available'), authenticate: vi.fn(async () => ({ kind: 'credential', accessToken: 'synthetic-proof' })), cancel: vi.fn(async () => undefined) };
    const port = createKakaoAuthenticationPort('ios', 'https://api.pinpop.test', false)!;
    expect(await port.availability()).toBe('available');
    const one = port.authenticate(); const two = port.authenticate();
    expect(await one.result).toEqual({ kind: 'credential', accessToken: 'synthetic-proof' });
    await two.result;
    await one.cancel();
    expect(native.module.authenticate.mock.calls[0][0]).not.toBe(native.module.authenticate.mock.calls[1][0]);
    expect(native.module.cancel).toHaveBeenCalledWith(native.module.authenticate.mock.calls[0][0]);
  });
});
