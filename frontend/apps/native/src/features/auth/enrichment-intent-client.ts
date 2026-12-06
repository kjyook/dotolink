import { useEffect, useState, useSyncExternalStore } from 'react';
import type { enrichmentIntentContract } from '@pinpop/shared';
import type { NativeNaverImportResponse } from './naver-bookmark-import-request';

type Status = enrichmentIntentContract.ObservedEnrichmentIntentStatus;
const POLL_OFFSETS = [0, 5, 15, 30, 60, 90, 120, 180, 240, 300].map((seconds) => seconds * 1000);
const EMPTY: Readonly<Record<string, Status>> = Object.freeze({});
const noop = () => () => undefined;

interface IntentPort {
  owner(): number | null;
  now(): number;
  createKey(): Promise<string>;
  query(ids: readonly string[], signal: AbortSignal): Promise<NativeNaverImportResponse<Status[]>>;
  retry(id: string, generation: string, key: string, signal: AbortSignal): Promise<NativeNaverImportResponse<Status>>;
  invalidate(ids: readonly string[]): void;
}

export function enrichmentIntentLabel(item: Status | undefined): string | null {
  if (!item || item.state === 'NOT_REQUESTED') return null;
  if (item.jobState === 'UNKNOWN') return '정보 보강 결과를 확인하지 못했어요.';
  if (item.state === 'WAITING' && 'firstAcceptedAt' in item && item.firstAcceptedAt !== null &&
      Date.parse(item.evaluatedAt) - Date.parse(item.firstAcceptedAt) >= 600_000 &&
      ['BACKLOG_FULL', 'GLOBAL_ACTIVE_LIMIT', 'READINESS_UNAVAILABLE'].includes(item.reason ?? ''))
    return '요청이 많아 지연되고 있어요. 자동으로 처리할게요';
  if (item.state === 'ADMITTED' && item.jobState === 'PENDING') return '정보 보강 대기 중';
  if (item.state === 'ADMITTED' && item.jobState === 'RUNNING' && ['READY', 'PARTIAL'].includes(item.textStatus ?? '') &&
      ['PENDING', 'PROCESSING'].includes(item.imageStatus ?? '')) return '장소 정보는 준비됐고 사진을 가져오는 중';
  if (item.jobState === 'PARTIAL' || item.textStatus === 'PARTIAL' ||
      (item.textStatus === 'READY' && item.imageStatus === 'FAILED') ||
      (item.imageStatus === 'READY' && item.textStatus === 'FAILED')) return '일부 정보만 준비됐어요.';
  switch (item.state) {
    case 'WAITING': return '정보 보강 대기 중';
    case 'ADMITTED': return item.jobState === 'PENDING' ? '정보 보강 대기 중' : '정보 보강 중';
    case 'SATISFIED': return '정보 보강 완료';
    case 'NOT_QUEUED': return '정보 보강이 접수되지 않았어요.';
    case 'EXPIRED': return '정보 보강 대기가 끝났어요.';
    case 'FAILED': return '정보 보강을 완료하지 못했어요.';
    case 'BLOCKED': return item.reason === 'NEEDS_PLACE_RECONFIRMATION' ? '장소를 다시 확인해 주세요.' : '정보 보강을 진행할 수 없어요.';
    case 'CANCELLED': return '정보 보강이 종료됐어요.';
  }
}

export class NativeEnrichmentIntentClient {
  private owner: number | null = null;
  private statuses = EMPTY;
  private readonly listeners = new Set<() => void>();
  private readonly scopes = new Map<object, readonly string[]>();
  private readonly retryKeys = new Map<string, { generation: string; key: string; at: number }>();
  private readonly retries = new Map<string, AbortController>();
  private request: AbortController | null = null;
  private timer: ReturnType<typeof setTimeout> | null = null;
  private startedAt = 0;
  private step = 0;
  private foreground = false;

  constructor(private readonly port: IntentPort) {}

  getSnapshot = () => this.statuses;
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  private publish(statuses: Readonly<Record<string, Status>>) {
    this.statuses = statuses;
    for (const listener of this.listeners) listener();
  }

  private visibleIds() { return [...new Set([...this.scopes.values()].flat())].slice(0, 50); }

  private cancelWork() {
    if (this.timer !== null) clearTimeout(this.timer);
    this.timer = null;
    this.request?.abort();
    this.request = null;
    for (const retry of this.retries.values()) retry.abort();
    this.retries.clear();
  }

  syncOwner() {
    const owner = this.port.owner();
    if (owner === this.owner) return;
    this.cancelWork();
    this.owner = owner;
    this.scopes.clear();
    this.retryKeys.clear();
    this.publish(EMPTY);
  }

  setForeground(active: boolean) {
    const resumed = active && !this.foreground;
    this.foreground = active;
    this.syncOwner();
    if (!active) this.cancelWork();
    else {
      if (resumed) { this.startedAt = this.port.now(); this.step = 0; }
      this.schedule();
    }
  }

  setVisible(scope: object, ids: readonly string[]) {
    this.syncOwner();
    const empty = this.scopes.size === 0;
    if (ids.length === 0) this.scopes.delete(scope);
    else if (this.owner !== null) this.scopes.set(scope, [...new Set(ids)].slice(0, 50));
    if (this.scopes.size === 0) {
      this.cancelWork();
      if (this.statuses !== EMPTY) this.publish(EMPTY);
      return;
    }
    if (empty) {
      this.startedAt = this.port.now();
      this.step = 0;
    }
    const visible = new Set(this.visibleIds());
    const retained = Object.fromEntries(Object.entries(this.statuses).filter(([id]) => visible.has(id)));
    if (Object.keys(retained).length !== Object.keys(this.statuses).length) this.publish(retained);
    this.schedule();
  }

  private schedule() {
    if (!this.foreground || this.owner === null || this.timer !== null || this.request !== null || this.scopes.size === 0) return;
    const elapsed = this.port.now() - this.startedAt;
    if (elapsed > 300_000 || this.step >= POLL_OFFSETS.length) return;
    // On foreground return, skip missed time slots rather than dispatching catch-up reads.
    while (this.step + 1 < POLL_OFFSETS.length && POLL_OFFSETS[this.step + 1]! <= elapsed) this.step++;
    const delay = Math.max(0, POLL_OFFSETS[this.step]! - elapsed);
    this.timer = setTimeout(() => {
      this.timer = null;
      this.step++;
      void this.read();
    }, delay);
  }

  private apply(values: readonly Status[]) {
    const visible = new Set(this.visibleIds());
    const statuses = { ...this.statuses };
    const changed: string[] = [];
    for (const value of values) {
      if (!visible.has(value.cardId)) continue;
      const previous = statuses[value.cardId];
      if (previous && (BigInt(previous.generation) > BigInt(value.generation) ||
          (previous.generation === value.generation &&
            Date.parse(previous.evaluatedAt) > Date.parse(value.evaluatedAt)))) continue;
      statuses[value.cardId] = value;
      const hasResult = value.state === 'SATISFIED' || value.textStatus === 'READY' ||
        value.textStatus === 'PARTIAL' || value.imageStatus === 'READY';
      if ((value.state === 'ADMITTED' || hasResult) && (
        previous?.state !== value.state || previous.jobState !== value.jobState ||
        previous.textStatus !== value.textStatus || previous.imageStatus !== value.imageStatus
      )) changed.push(value.cardId);
    }
    if (changed.length > 0) this.port.invalidate(changed);
    this.publish(statuses);
  }

  async read() {
    if (!this.foreground || this.owner === null || this.request !== null) return;
    const ids = this.visibleIds();
    if (ids.length === 0) return;
    const owner = this.owner;
    const request = new AbortController();
    this.request = request;
    try {
      const result = await this.port.query(ids, request.signal);
      if (this.request === request && this.foreground && this.port.owner() === owner && result.kind === 'success') {
        this.apply(result.value);
      }
    } catch { /* Keep the last confirmed status. */ }
    finally {
      if (this.request === request) { this.request = null; this.schedule(); }
    }
  }

  async retry(cardId: string): Promise<boolean> {
    const owner = this.owner;
    const current = this.statuses[cardId];
    if (!this.foreground || owner === null || owner !== this.port.owner() || !current?.canRetry ||
        current.jobState === 'UNKNOWN' || this.retries.has(cardId) ||
        (current.retryAfter !== null && Date.parse(current.retryAfter) > this.port.now())) return false;
    const request = new AbortController();
    this.retries.set(cardId, request);
    const owns = () => this.foreground && this.port.owner() === owner && this.retries.get(cardId) === request;
    try {
      const previous = this.retryKeys.get(cardId);
      const key = previous?.generation === current.generation && this.port.now() >= previous.at &&
        this.port.now() - previous.at < 86_400_000 ? previous.key : await this.port.createKey();
      if (!owns() || this.statuses[cardId]?.generation !== current.generation) return false;
      this.retryKeys.set(cardId, { generation: current.generation, key, at: previous?.key === key ? previous.at : this.port.now() });
      const result = await this.port.retry(cardId, current.generation, key, request.signal);
      if (!owns() || result.kind !== 'success') return false;
      this.retryKeys.delete(cardId);
      this.apply([result.value]);
      return true;
    } catch { return false; }
    finally { if (this.retries.get(cardId) === request) this.retries.delete(cardId); }
  }
}

export function useEnrichmentIntentObservation(client: NativeEnrichmentIntentClient | undefined,
  ids: readonly string[], active: boolean, ownerEpoch: number) {
  const [scope] = useState(() => ({}));
  const key = active ? ids.join(',') : '';
  useEffect(() => {
    client?.setVisible(scope, key === '' ? [] : key.split(','));
  }, [client, key, ownerEpoch, scope]);
  useEffect(() => () => client?.setVisible(scope, []), [client, scope]);
  const statuses = useSyncExternalStore(client?.subscribe ?? noop, client?.getSnapshot ?? (() => EMPTY), client?.getSnapshot ?? (() => EMPTY));
  return active ? statuses : EMPTY;
}
