import type { PlaygroundPort, PlaygroundWireRequest, PlaygroundWireResponse } from './client';
import type { SlotStorage } from './ten-slot';

export const TICKET = '11111111-1111-4111-8111-111111111111';
export const PLAY = '33333333-3333-4333-8333-333333333333';

export function stateBody(overrides: Record<string, unknown> = {}) {
  return {
    schemaVersion: 'acorn-playground.v2',
    serverTime: '2026-11-17T01:02:03.456Z',
    kstDate: '2026-11-17',
    rulesVersion: 'playground-v2',
    balance: 120,
    earnedToday: 4,
    tickets: { available: 2, unrevealed: [] },
    ten: { playsUsed: 1, limit: 3, bestToday: 42, activePlay: null },
    oddEven: { status: 'OPEN', closedReason: null, netToday: -5, lossLimit: 60, lossStreak: 1, openChain: null },
    league: { tier: 'LEAF', weekKey: '2026-11-16', points: 120, rank: 3, groupSize: 18, state: 'ACTIVE', celebration: null },
    profile: { displayName: '졸린 다람쥐 #0412', rankingVisible: true },
    ...overrides,
  };
}

export const json = (status: number, body: unknown): PlaygroundWireResponse => ({
  kind: 'response',
  status,
  bytes: new TextEncoder().encode(JSON.stringify(body)),
});

export const unavailable = () => json(503, { code: 'PLAYGROUND_UNAVAILABLE', retryable: true });

/** Scripted port: each request takes the next scripted reply for its path prefix. */
export function fakePort(script: Record<string, PlaygroundWireResponse[]>) {
  let epoch = 1;
  let ids = 0;
  const requests: PlaygroundWireRequest[] = [];
  const port: PlaygroundPort = {
    request: async (request) => {
      requests.push(request);
      const key = Object.keys(script)
        .sort((a, b) => b.length - a.length)
        .find((prefix) => request.path.startsWith(prefix));
      const reply = key ? script[key]!.shift() : undefined;
      return reply ?? { kind: 'transport' };
    },
    newId: async () => `00000000-0000-4000-8000-${String(++ids).padStart(12, '0')}`,
    currentEpoch: () => epoch,
  };
  return { port, requests, changeOwner: () => (epoch += 1) };
}

export function memoryStorage(initial: Record<string, string> = {}): SlotStorage & { data: Record<string, string> } {
  const data = { ...initial };
  return {
    data,
    getItem: async (key) => data[key] ?? null,
    setItem: async (key, value) => {
      data[key] = value;
    },
    removeItem: async (key) => {
      delete data[key];
    },
  };
}

export const flush = () => new Promise((resolve) => setTimeout(resolve, 0));
