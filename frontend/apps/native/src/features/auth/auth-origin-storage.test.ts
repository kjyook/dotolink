import { createHash } from 'node:crypto';
import { describe, expect, it, vi } from 'vitest';
import { createOriginScopedAuthStorage } from './auth-origin-storage';
import { NativeAuthVault, NATIVE_AUTH_VAULT_KEY, NATIVE_AUTH_INSTALL_MARKER_KEY } from './auth-vault';

const digest = async (bytes: Uint8Array) => Uint8Array.from(createHash('sha256').update(bytes).digest('hex').match(/../g)!, pair => parseInt(pair, 16));
function ports() {
  const values = new Map<string,string>([[NATIVE_AUTH_VAULT_KEY, 'legacy bytes'], [NATIVE_AUTH_INSTALL_MARKER_KEY, '1']]);
  return { values, secure: { isAvailable: vi.fn(async()=>true), read: vi.fn(async (key:string)=>values.get(key)??null), write:vi.fn(async(key:string,value:string)=>{values.set(key,value);}), remove:vi.fn(async(key:string)=>{values.delete(key);}) },
    marker: {read:vi.fn(async(key:string)=>values.get(key)??null), write:vi.fn(async(key:string,value:string)=>{values.set(key,value);})} };
}
describe('origin storage ports',()=>{
  it('uses one digest and the same prefix for vault and marker; legacy bytes remain unread and unchanged',async()=>{
    const p=ports();const hash=vi.fn(digest);const scoped=createOriginScopedAuthStorage('https://dotolink.example',p.secure,p.marker,hash);
    const vault=new NativeAuthVault(scoped.secureStore,scoped.installMarker);
    expect(await vault.initialize()).toEqual({schemaVersion:'1',refresh:null,handoff:null});
    await vault.saveLoginHandoff('A'.repeat(43),'me','2026-08-15T07:30:00Z');
    await scoped.secureStore.remove(NATIVE_AUTH_VAULT_KEY);
    const prefix='pinpop.android-root-https.v1.'+createHash('sha256').update(new TextEncoder().encode('https://dotolink.example')).digest('hex')+'.';
    expect(p.secure.read).toHaveBeenCalledWith(prefix+NATIVE_AUTH_VAULT_KEY);
    expect(p.marker.write).toHaveBeenCalledWith(prefix+NATIVE_AUTH_INSTALL_MARKER_KEY,'1');
    for (const mock of [p.secure.read,p.secure.write,p.secure.remove,p.marker.read,p.marker.write]) for(const [key] of mock.mock.calls) expect(key.startsWith(prefix)).toBe(true);
    expect(p.values.get(NATIVE_AUTH_VAULT_KEY)).toBe('legacy bytes');expect(p.values.get(NATIVE_AUTH_INSTALL_MARKER_KEY)).toBe('1');expect(hash).toHaveBeenCalledOnce();
  });
  it('separates origin A and B and survives a new port instance',async()=>{
    const p=ports();const a=createOriginScopedAuthStorage('https://a.test',p.secure,p.marker,digest);
    await a.secureStore.write(NATIVE_AUTH_VAULT_KEY,'A');await a.installMarker.write(NATIVE_AUTH_INSTALL_MARKER_KEY,'1');
    const b=createOriginScopedAuthStorage('https://b.test',p.secure,p.marker,digest);
    expect(await b.secureStore.read(NATIVE_AUTH_VAULT_KEY)).toBeNull();expect(await b.installMarker.read(NATIVE_AUTH_INSTALL_MARKER_KEY)).toBeNull();
    expect(await createOriginScopedAuthStorage('https://a.test',p.secure,p.marker,digest).secureStore.read(NATIVE_AUTH_VAULT_KEY)).toBe('A');
  });
  it.each(['reject','short'])('digest failure is unavailable without touching legacy storage (%s)',async(mode)=>{
    const p=ports();const scoped=createOriginScopedAuthStorage('https://dotolink.example',p.secure,p.marker,async()=>{if(mode==='reject')throw new Error('private');return new Uint8Array(1);});
    await expect(new NativeAuthVault(scoped.secureStore,scoped.installMarker).initialize()).rejects.toMatchObject({kind:'unavailable'});
    await expect(scoped.secureStore.write(NATIVE_AUTH_VAULT_KEY,'x')).rejects.toMatchObject({kind:'unavailable'});
    for(const mock of [p.secure.read,p.secure.write,p.secure.remove,p.marker.read,p.marker.write])expect(mock).not.toHaveBeenCalled();
  });
});
