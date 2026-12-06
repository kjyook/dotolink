import { describe, expect, it, vi } from 'vitest';
import {
  createDefaultMyHomeSelection,
  transitionMyHomeDraft,
} from '@pinpop/shared/my-home-customization';
import { MyHomeSceneLoader, type PreparedHomeScene } from './scene-loader';
const base = createDefaultMyHomeSelection();
const change = (id: 'body.chestnut' | 'body.blueberry') =>
  transitionMyHomeDraft(base, { type: 'select', itemId: id }).selection;
async function flush() {
  await Promise.resolve();
  await Promise.resolve();
}
describe('single complete Native scene preparation', () => {
  it('keeps the old complete preview, ignores superseded completion and prepares only the final candidate', async () => {
    const pending: ((value: number) => void)[] = [];
    const prepare = vi.fn(() => new Promise<number>((resolve) => pending.push(resolve)));
    const release = vi.fn();
    const present = vi.fn<(scene: PreparedHomeScene<number> | null) => void>();
    const status = vi.fn();
    const loader = new MyHomeSceneLoader(prepare, release, present, status);
    loader.select(base);
    pending[0]!(1);
    await flush();
    loader.commit(present.mock.calls[0]![0]!.generation);
    loader.select(change('body.chestnut'));
    loader.select(change('body.blueberry'));
    expect(prepare).toHaveBeenCalledTimes(2);
    expect(present).toHaveBeenCalledTimes(1);
    pending[1]!(2);
    await flush();
    expect(release).toHaveBeenCalledWith(2);
    expect(prepare).toHaveBeenCalledTimes(3);
    pending[2]!(3);
    await flush();
    expect(release).not.toHaveBeenCalledWith(1);
    loader.select(base);
    expect(prepare).toHaveBeenCalledTimes(3); // Wait for React to replace its current reference.
    loader.commit(present.mock.calls.at(-1)![0]!.generation);
    expect(present.mock.calls.at(-1)![0]!.value).toBe(1);
    expect(release).not.toHaveBeenCalledWith(1);
    expect(release).not.toHaveBeenCalledWith(3);
    loader.commit(present.mock.calls.at(-1)![0]!.generation);
    expect(release).toHaveBeenCalledWith(3);
    expect(status).toHaveBeenLastCalledWith(true, false);
    loader.dispose();
    expect(release).toHaveBeenCalledWith(1);
  });
  it('stops background preparation and releases late results on disposal', async () => {
    let resolve!: (value: number) => void;
    const release = vi.fn();
    const present = vi.fn();
    const status = vi.fn();
    const prepare = vi.fn(
      () =>
        new Promise<number>((done) => {
          resolve = done;
        }),
    );
    const loader = new MyHomeSceneLoader(prepare, release, present, status);
    loader.select(base);
    loader.setActive(false);
    loader.select(change('body.chestnut'));
    resolve(1);
    await flush();
    expect(present).not.toHaveBeenCalled();
    expect(prepare).toHaveBeenCalledTimes(1);
    loader.setActive(true);
    expect(prepare).toHaveBeenCalledTimes(2);
    loader.dispose();
    resolve(2);
    await flush();
    expect(release.mock.calls).toEqual([[1], [2]]);
  });
  it('keeps a failed candidate unsaveable while retaining the complete current scene', async () => {
    const prepare = vi.fn(async () => 1);
    const present = vi.fn();
    const release = vi.fn();
    const status = vi.fn();
    const loader = new MyHomeSceneLoader(prepare, release, present, status);
    loader.select(base);
    await flush();
    loader.commit(present.mock.calls[0]![0]!.generation);
    prepare.mockRejectedValueOnce(new Error('decode'));
    loader.select(change('body.chestnut'));
    await flush();
    expect(status).toHaveBeenLastCalledWith(false, true);
    expect(present).toHaveBeenCalledTimes(1);
    expect(release).not.toHaveBeenCalled();
    loader.dispose();
    expect(release).toHaveBeenCalledWith(1);
  });
});

describe('scene commit overtaken by a newer selection', () => {
  it.each([true, false])('rolls back before releasing stale images with an existing scene: %s', async (hasCurrent) => {
    const pending: ((value: number) => void)[] = [];
    const prepare = vi.fn(() => new Promise<number>((resolve) => pending.push(resolve)));
    const release = vi.fn();
    const present = vi.fn<(scene: PreparedHomeScene<number> | null) => void>();
    const status = vi.fn();
    const loader = new MyHomeSceneLoader(prepare, release, present, status);
    if (hasCurrent) {
      loader.select(base);
      pending.at(-1)!(1);
      await flush();
      loader.commit(present.mock.calls.at(-1)![0]!.generation);
    }
    loader.select(change('body.chestnut'));
    pending.at(-1)!(2);
    await flush();
    const stale = present.mock.calls.at(-1)![0]!;
    loader.select(change('body.blueberry'));
    loader.commit(stale.generation);
    const rollback = present.mock.calls.at(-1)![0];
    expect(rollback?.value ?? null).toBe(hasCurrent ? 1 : null);
    expect(release).not.toHaveBeenCalledWith(2);
    expect(status).toHaveBeenLastCalledWith(false, false);
    loader.commit(rollback?.generation ?? null);
    expect(release).toHaveBeenCalledWith(2);
    expect(release).not.toHaveBeenCalledWith(1);
    pending.at(-1)!(3);
    await flush();
    const final = present.mock.calls.at(-1)![0]!;
    expect(final.selection).toEqual(change('body.blueberry'));
    loader.commit(final.generation);
    expect(status).toHaveBeenLastCalledWith(true, false);
    loader.dispose();
    expect(release.mock.calls.flat().sort()).toEqual(hasCurrent ? [1, 2, 3] : [2, 3]);
  });
});
