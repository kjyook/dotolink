import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { legacyExtractionProgress, type ExtractionJob } from '@pinpop/shared/extraction-job';
import { SelectedExtractionFlow } from './extraction-loading-model';
import { notificationJob, readyExtractionSelection } from './extraction-job.test-fixtures';

const ready = notificationJob({ jobId: readyExtractionSelection.jobId });
const processing: ExtractionJob = {
  ...ready,
  status: 'PROCESSING',
  revision: 1,
  notificationRevision: 1,
  completedAt: null,
  candidateCount: null,
};
const server = Date.parse('2026-09-16T13:00:00Z');
beforeEach(() => vi.useFakeTimers());
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllEnvs();
});
describe('selected progress lifetime', () => {
  const setup = () => {
    const publish = vi.fn();
    const route = vi.fn();
    const eligible = vi.fn(() => true);
    const flow = new SelectedExtractionFlow(publish, () => Date.now());
    flow.select(ready.jobId);
    return { flow, publish, route, eligible, state: () => publish.mock.lastCall?.[0] };
  };
  it('keeps same-revision checkpoints monotonic, preserves UNKNOWN and gives terminals priority', () => {
    const s = setup();
    for (const [stage, position] of [
      ['COLLECTING_SOURCE', 0.25],
      ['CHECKING_LOCATIONS', 0.9],
      ['ORGANIZING_PLACES', 0.9],
      ['UNKNOWN', 0.9],
    ] as const) {
      s.flow.observe({ ...legacyExtractionProgress(processing), stage });
      expect(s.state().position).toBe(position);
    }
    s.flow.observe(legacyExtractionProgress({ ...ready, status: 'EXPIRED' }));
    s.flow.observe(legacyExtractionProgress(ready));
    expect(s.state()).toMatchObject({ phase: 'terminal', stage: 'TERMINAL', position: 0.9 });
    s.flow.select(ready.jobId);
    expect(s.state()).toMatchObject({ position: 0, phase: 'checking' });
  });
  it('routes initially READY immediately without success choreography', () => {
    const s = setup();
    s.flow.observe(legacyExtractionProgress(ready));
    s.flow.transfer();
    expect(s.state().position).toBe(0);
    s.flow.complete(readyExtractionSelection, server, ready, s.eligible, s.route);
    expect(s.route).toHaveBeenCalledOnce();
    expect(vi.getTimerCount()).toBe(0);
  });

  it('opens a READY job whose mutable revision differs from its immutable result revision', () => {
    const s = setup();
    s.flow.observe(legacyExtractionProgress({ ...ready, revision: 3 }));
    s.flow.transfer();
    const selection = { ...readyExtractionSelection, resultRevision: 1 };
    expect(s.flow.complete(selection, server, { ...ready, revision: 3 }, s.eligible, s.route)).toBe(true);
    expect(s.route).toHaveBeenCalledOnce();
    expect(vi.getTimerCount()).toBe(0);
  });

  it('holds a completed job revision independently and cancels if that revision changes', async () => {
    const s = setup();
    s.flow.observe(legacyExtractionProgress({ ...processing, revision: 2 }));
    s.flow.observe(legacyExtractionProgress({ ...ready, revision: 3 }));
    const selection = { ...readyExtractionSelection, resultRevision: 1 };
    expect(s.flow.complete(selection, server, { ...ready, revision: 3 }, s.eligible, s.route)).toBe(true);
    expect(s.state()).toMatchObject({ phase: 'complete', position: 1 });
    s.flow.observe(legacyExtractionProgress({ ...ready, revision: 4 }));
    await vi.advanceTimersByTimeAsync(1_100);
    expect(s.route).not.toHaveBeenCalled();
    expect(s.state().phase).toBe('error');
  });

  it('keeps a retention overlay ahead of a late READY read at the same job revision', () => {
    const s = setup();
    s.flow.observe(
      legacyExtractionProgress({
        ...ready,
        status: 'FAILED',
        notificationRevision: 3,
        failureCode: 'RETENTION_NOT_AUTHORIZED',
      }),
    );
    s.flow.observe(legacyExtractionProgress(ready));
    expect(s.state()).toMatchObject({
      phase: 'terminal',
      job: { status: 'FAILED', notificationRevision: 3 },
    });
  });
  it('waits for verified result, then holds exactly 1100ms without repeated delivery', async () => {
    const s = setup();
    s.flow.observe(legacyExtractionProgress(processing));
    s.flow.observe(legacyExtractionProgress(ready));
    s.flow.transfer();
    expect(s.state()).toMatchObject({ position: 0, phase: 'transferring' });
    expect(s.route).not.toHaveBeenCalled();
    s.flow.complete(readyExtractionSelection, server, ready, s.eligible, s.route);
    expect(s.state()).toMatchObject({ position: 1, stage: 'COMPLETE', phase: 'complete' });
    expect(s.flow.complete(readyExtractionSelection, server, ready, s.eligible, s.route)).toBe(false);
    await vi.advanceTimersByTimeAsync(1099);
    expect(s.route).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1);
    expect(s.route).toHaveBeenCalledOnce();
    await vi.advanceTimersByTimeAsync(5000);
    expect(s.route).toHaveBeenCalledOnce();
  });
  it.each([
    'close',
    'new-tap',
    'owner',
    'background',
    'FAILED',
    'EXPIRED',
    'NO_CANDIDATE',
    'expiry',
  ])('invalidates completion on %s', async (boundary) => {
    const s = setup();
    const expiring = { ...ready, expiresAt: new Date(server + 1000).toISOString() };
    s.flow.observe(legacyExtractionProgress(processing));
    s.flow.observe(legacyExtractionProgress(boundary === 'expiry' ? expiring : ready));
    s.flow.complete(readyExtractionSelection, server, ready, s.eligible, s.route);
    if (boundary === 'close') s.flow.close();
    if (boundary === 'new-tap') s.flow.select('another');
    if (['owner', 'background'].includes(boundary)) s.eligible.mockReturnValue(false);
    if (['FAILED', 'EXPIRED', 'NO_CANDIDATE'].includes(boundary))
      s.flow.observe(legacyExtractionProgress({ ...ready, status: boundary as 'FAILED' }));
    await vi.advanceTimersByTimeAsync(1100);
    expect(s.route).not.toHaveBeenCalled();
  });
  it('does not extend job expiry when an older READY observation arrives during the hold', async () => {
    const s = setup();
    const expiring = { ...ready, expiresAt: new Date(server + 1000).toISOString() };
    s.flow.observe(legacyExtractionProgress(processing), server);
    s.flow.observe(legacyExtractionProgress(expiring), server);
    s.flow.complete(readyExtractionSelection, server, ready, s.eligible, s.route);
    await vi.advanceTimersByTimeAsync(500);
    s.flow.observe(legacyExtractionProgress(expiring), server - 10_000);
    await vi.advanceTimersByTimeAsync(600);
    expect(s.route).not.toHaveBeenCalled();
    expect(s.state().phase).toBe('error');
  });
  it('does not extend result expiry when its server time predates the latest job observation', async () => {
    const s = setup();
    s.flow.observe(legacyExtractionProgress(processing), server);
    await vi.advanceTimersByTimeAsync(500);
    s.flow.observe(legacyExtractionProgress(ready), server + 500);
    const selection = {
      ...readyExtractionSelection,
      expiresAt: new Date(server + 1000).toISOString(),
    };
    s.flow.complete(selection, server - 10_000, ready, s.eligible, s.route);
    await vi.advanceTimersByTimeAsync(1100);
    expect(s.route).not.toHaveBeenCalled();
    expect(s.state().phase).toBe('error');
  });
  it('fails closed after a backwards local clock instead of resetting the expiry anchor', () => {
    const s = setup();
    const receipt = Date.now();
    s.flow.observe(legacyExtractionProgress(ready), server);
    vi.setSystemTime(receipt - 1);
    s.flow.observe(legacyExtractionProgress(ready), server);
    vi.setSystemTime(receipt + 100);
    expect(s.flow.complete(readyExtractionSelection, server + 100, ready, s.eligible, s.route)).toBe(false);
    expect(s.route).not.toHaveBeenCalled();
  });
  it.each(['NO_CANDIDATE', 'FAILED'] as const)(
    'preserves existing %s manual recovery with independent Result revision',
    (status) => {
      vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED', 'true');
      const s = setup();
      const requestedJob: ExtractionJob = {
        ...ready,
        status,
        revision: 3,
        failureCode: status === 'FAILED' ? 'PLACE_PROVIDER_UNAVAILABLE' : null,
      };
      s.flow.observe(legacyExtractionProgress(requestedJob), server);
      const selection = { ...readyExtractionSelection, resultRevision: 1 };
      expect(s.flow.complete(selection, server, requestedJob, s.eligible, s.route)).toBe(true);
      expect(s.route).toHaveBeenCalledOnce();
      expect(vi.getTimerCount()).toBe(0);
    },
  );
  it.each(['job', 'revision', 'expiry', 'clock'])(
    'rejects result mismatch %s before completion',
    (field) => {
      const s = setup();
      s.flow.observe(legacyExtractionProgress(processing));
      s.flow.observe(legacyExtractionProgress(ready));
      const selection = {
        ...readyExtractionSelection,
        ...(field === 'job'
          ? { jobId: 'wrong' }
          : field === 'revision'
            ? { resultRevision: 0 }
            : field === 'expiry'
              ? { expiresAt: new Date(server).toISOString() }
              : {}),
      };
      expect(
        s.flow.complete(selection, field === 'clock' ? NaN : server, ready, s.eligible, s.route),
      ).toBe(false);
      expect(s.state().phase).toBe('error');
      expect(s.state().position).toBeLessThan(1);
      expect(s.route).not.toHaveBeenCalled();
    },
  );
});
