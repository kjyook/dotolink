import { describe, expect, it, vi } from 'vitest';
import { SquirrelTextureLoader, type PreparedTexture } from './texture-loader';
const source = (key: string) => ({ key, module: key.charCodeAt(0) });
const flush = async () => {
  await Promise.resolve();
  await Promise.resolve();
};
function setup() {
  const pending: { resolve: (value: number) => void; reject: (reason: Error) => void }[] = [];
  const prepare = vi.fn(
    () => new Promise<number>((resolve, reject) => pending.push({ resolve, reject })),
  );
  const release = vi.fn(),
    failed = vi.fn();
  const present = vi.fn<(value: PreparedTexture<number> | null) => void>();
  const loader = new SquirrelTextureLoader(prepare, release, present, failed);
  const commit = () => loader.commit(present.mock.calls.at(-1)?.[0]?.generation ?? null);
  return { loader, pending, prepare, release, present, failed, commit };
}
describe('the production GPU current/next pool', () => {
  it('keeps one preparing candidate and only the last rapid selection, releasing after React commit', async () => {
    const f = setup();
    f.loader.select(source('A'));
    f.pending[0]!.resolve(1);
    await flush();
    f.commit();
    f.loader.select(source('B'));
    f.loader.select(source('C'));
    expect(f.prepare).toHaveBeenCalledTimes(2);
    f.pending[1]!.resolve(2);
    await flush();
    expect(f.release.mock.calls).toEqual([[2]]);
    expect(f.prepare).toHaveBeenCalledTimes(3);
    f.pending[2]!.resolve(3);
    await flush();
    expect(f.release).not.toHaveBeenCalledWith(1);
    f.commit();
    expect(f.release).toHaveBeenCalledWith(1);
    f.loader.dispose();
    f.loader.dispose();
    expect(f.release.mock.calls).toEqual([[2], [1], [3]]);
  });
  it.each([true, false])(
    'rolls back a superseded ready candidate before release (old texture %s)',
    async (hasCurrent) => {
      const f = setup();
      if (hasCurrent) {
        f.loader.select(source('A'));
        f.pending.at(-1)!.resolve(1);
        await flush();
        f.commit();
      }
      f.loader.select(source('B'));
      f.pending.at(-1)!.resolve(2);
      await flush();
      const stale = f.present.mock.calls.at(-1)![0]!;
      f.loader.select(source('C'));
      f.loader.commit(stale.generation);
      expect(f.present.mock.calls.at(-1)![0]?.value ?? null).toBe(hasCurrent ? 1 : null);
      expect(f.release).not.toHaveBeenCalledWith(2);
      f.commit();
      expect(f.release).toHaveBeenCalledWith(2);
      f.pending.at(-1)!.resolve(3);
      await flush();
      f.commit();
      f.loader.dispose();
      expect(f.release.mock.calls.flat().sort()).toEqual(hasCurrent ? [1, 2, 3] : [2, 3]);
    },
  );
  it('retains the current texture when A→B→A supersedes a pending result', async () => {
    const f = setup();
    f.loader.select(source('A'));
    f.pending[0]!.resolve(1);
    await flush();
    f.commit();
    f.loader.select(source('B'));
    f.loader.select(source('A'));
    f.pending[1]!.resolve(2);
    await flush();
    expect(f.prepare).toHaveBeenCalledTimes(2);
    expect(f.release.mock.calls).toEqual([[2]]);
    f.loader.dispose();
    expect(f.release.mock.calls).toEqual([[2], [1]]);
  });
  it('rejects stale failure and releases committed/candidate/late textures once on close', async () => {
    const f = setup();
    f.loader.select(source('A'));
    f.loader.select(source('B'));
    f.pending[0]!.reject(new Error('stale decode'));
    await flush();
    expect(f.failed).not.toHaveBeenCalled();
    f.pending[1]!.resolve(2);
    await flush();
    f.commit();
    f.loader.select(source('C'));
    f.loader.dispose();
    f.pending[2]!.resolve(3);
    await flush();
    expect(f.release.mock.calls).toEqual([[2], [3]]);
    expect(f.present).toHaveBeenCalledTimes(1);
    f.loader.select(source('D'));
    expect(f.prepare).toHaveBeenCalledTimes(3);
  });
  it('reports a current decode failure without releasing the committed artwork early', async () => {
    const f = setup();
    f.loader.select(source('A'));
    f.pending[0]!.resolve(1);
    await flush();
    f.commit();
    f.loader.select(source('B'));
    f.pending[1]!.reject(new Error('decode'));
    await flush();
    expect(f.failed).toHaveBeenCalledOnce();
    expect(f.release).not.toHaveBeenCalled();
    f.loader.dispose();
    expect(f.release).toHaveBeenCalledWith(1);
  });
});
