import type { AcornTenMove } from '@pinpop/shared/acorn-playground';

/** Single AsyncStorage slot for the in-progress Acorn Ten play (R9). */
export const TEN_SLOT_KEY = 'pinpop.acorn-playground.ten-slot.v1';

export type TenSlot = Readonly<{
  playId: string;
  finishRequestId: string;
  startedAt: string;
  finishDeadline: string;
  moves: readonly AcornTenMove[];
}>;

export interface SlotStorage {
  getItem(key: string): Promise<string | null>;
  setItem(key: string, value: string): Promise<void>;
  removeItem(key: string): Promise<void>;
}

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const isMove = (value: unknown): value is AcornTenMove =>
  Array.isArray(value) && value.length === 6 && value.every((n) => Number.isSafeInteger(n) && n >= 0);

export function readTenSlot(text: string | null): TenSlot | null {
  if (!text) return null;
  try {
    const value = JSON.parse(text) as Record<string, unknown>;
    if (
      typeof value.playId !== 'string' ||
      !UUID.test(value.playId) ||
      typeof value.finishRequestId !== 'string' ||
      !UUID.test(value.finishRequestId) ||
      typeof value.startedAt !== 'string' ||
      typeof value.finishDeadline !== 'string' ||
      !Array.isArray(value.moves) ||
      value.moves.length > 800 ||
      !value.moves.every(isMove)
    )
      return null;
    return {
      playId: value.playId,
      finishRequestId: value.finishRequestId,
      startedAt: value.startedAt,
      finishDeadline: value.finishDeadline,
      moves: value.moves as AcornTenMove[],
    };
  } catch {
    return null;
  }
}

const defaultStorage = (): Promise<SlotStorage> =>
  import('@react-native-async-storage/async-storage').then((module) => module.default);

/** Serialized slot writes so a late write never resurrects a cleared slot. */
export class TenSlotStore {
  private queue: Promise<unknown> = Promise.resolve();
  private generation = 0;
  constructor(private readonly storage: () => Promise<SlotStorage> = defaultStorage) {}

  private run<T>(task: (storage: SlotStorage) => Promise<T>): Promise<T> {
    const next = this.queue.then(() => this.storage().then(task));
    this.queue = next.catch(() => undefined);
    return next;
  }
  /** The stored slot, null when none is stored, or 'unreadable' when storage rejected the read. */
  load(): Promise<TenSlot | null | 'unreadable'> {
    return this.run((storage) => storage.getItem(TEN_SLOT_KEY)).then(readTenSlot, () => 'unreadable' as const);
  }
  /** True once the slot is durable (or a later clear superseded it); false when storage rejected the write. */
  save(slot: TenSlot): Promise<boolean> {
    const generation = this.generation;
    return this.run((storage) =>
      generation === this.generation ? storage.setItem(TEN_SLOT_KEY, JSON.stringify(slot)) : Promise.resolve(),
    ).then(
      () => true,
      () => false,
    );
  }
  clear(): Promise<void> {
    this.generation += 1;
    return this.run((storage) => storage.removeItem(TEN_SLOT_KEY)).catch(() => undefined);
  }
}

/**
 * R21: requestIds of an Acorn Ten start whose outcome is not yet known, stored before the start is sent
 * so a relaunch can replay it instead of closing the server's play with no moves.
 */
export const TEN_PENDING_START_KEY = 'pinpop.acorn-playground.ten-start.v1';
export type TenPendingStart = Readonly<{ requestId: string; finishRequestId: string; createdAt: number }>;

export function readTenPendingStart(text: string | null): TenPendingStart | null {
  if (!text) return null;
  try {
    const value = JSON.parse(text) as Record<string, unknown>;
    if (
      typeof value.requestId !== 'string' ||
      !UUID.test(value.requestId) ||
      typeof value.finishRequestId !== 'string' ||
      !UUID.test(value.finishRequestId) ||
      value.requestId === value.finishRequestId ||
      typeof value.createdAt !== 'number' ||
      !Number.isSafeInteger(value.createdAt)
    )
      return null;
    return { requestId: value.requestId, finishRequestId: value.finishRequestId, createdAt: value.createdAt };
  } catch {
    return null;
  }
}

/** Serialized like the slot; logout and owner change clear it through the reset registry. */
export class TenPendingStartStore {
  private queue: Promise<unknown> = Promise.resolve();
  constructor(private readonly storage: () => Promise<SlotStorage> = defaultStorage) {}

  private run<T>(task: (storage: SlotStorage) => Promise<T>): Promise<T> {
    const next = this.queue.then(() => this.storage().then(task));
    this.queue = next.catch(() => undefined);
    return next;
  }
  /** The stored start, null when none, or 'unreadable' when storage rejected the read. */
  load(): Promise<TenPendingStart | null | 'unreadable'> {
    return this.run((storage) => storage.getItem(TEN_PENDING_START_KEY)).then(readTenPendingStart, () => 'unreadable' as const);
  }
  save(start: TenPendingStart): Promise<boolean> {
    return this.run((storage) => storage.setItem(TEN_PENDING_START_KEY, JSON.stringify(start))).then(
      () => true,
      () => false,
    );
  }
  clear(): Promise<void> {
    return this.run((storage) => storage.removeItem(TEN_PENDING_START_KEY)).catch(() => undefined);
  }
}

let shared: TenSlotStore | null = null;
let sharedPending: TenPendingStartStore | null = null;
/** One app-wide store for the single pending-start key, like the slot. */
export function sharedTenPendingStartStore(): TenPendingStartStore {
  sharedPending ??= new TenPendingStartStore();
  return sharedPending;
}
/** The single slot key is app-wide, so every session shares one serialized store. */
export function sharedTenSlotStore(): TenSlotStore {
  shared ??= new TenSlotStore();
  return shared;
}
