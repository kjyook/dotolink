import { describe, expect, it, vi } from 'vitest';
import { NativeVisitRecordSession, type VisitRecordPort } from './visit-record-controller';
const CARD = 'abcdef00-0000-4000-8000-000000000001';
const KEY = 'abcdef00-0000-4000-8000-000000000002';
const success = {
  kind: 'success',
  value: {
    schemaVersion: 'pinpop-saved-place-visit-record.v1',
    visit: {
      visitId: KEY,
      visitCount: 1,
      lastVisitedAt: '2026-10-03T01:00:00.000000Z',
      executionStatus: 'VISITED',
      completedPlanRevision: null,
    },
  },
} as const;
function setup() {
  let epoch = 7;
  const port: VisitRecordPort = {
    onVisitRecorded: vi.fn(),
    request: vi.fn(async () => success),
    newKey: vi.fn(async () => KEY),
    currentEpoch: () => epoch,
  };
  const session = new NativeVisitRecordSession(epoch, port);
  const recorder = session.forCard(CARD);
  const changed = vi.fn();
  recorder.activate(true, changed);
  return { session, recorder, port, changed, changeOwner: () => epoch++ };
}
describe('Native user-confirmed visit reconciliation', () => {
  it('preserves the same key across unknown response, leaving detail and re-entry', async () => {
    const { session, recorder, port, changed } = setup();
    vi.mocked(port.request).mockResolvedValueOnce({ kind: 'transport' });
    await recorder.record();
    expect(recorder.snapshot().phase).toBe('retry');
    expect(changed).not.toHaveBeenCalled();
    expect(port.onVisitRecorded).not.toHaveBeenCalled();
    recorder.activate(false);
    const reopened = session.forCard(CARD);
    expect(reopened).toBe(recorder);
    reopened.activate(true, changed);
    await reopened.record();
    expect(port.newKey).toHaveBeenCalledTimes(1);
    expect(vi.mocked(port.request).mock.calls.map((call) => call.slice(0, 2))).toEqual([
      [CARD, KEY],
      [CARD, KEY],
    ]);
    expect(changed).toHaveBeenCalledOnce();
    expect(port.onVisitRecorded).toHaveBeenCalledExactlyOnceWith();
    expect(recorder.snapshot().message).toContain('GPS 인증');
    session.dispose();
  });
  it('does not automatically retry pending writes or deliver stale owner callbacks', async () => {
    const { recorder, port, changed, changeOwner, session } = setup();
    let resolve!: (value: typeof success) => void;
    vi.mocked(port.request).mockImplementationOnce(
      () =>
        new Promise((done) => {
          resolve = done;
        }),
    );
    const writing = recorder.record();
    await Promise.resolve();
    await recorder.record();
    expect(port.request).toHaveBeenCalledOnce();
    changeOwner();
    resolve(success);
    await writing;
    expect(changed).not.toHaveBeenCalled();
    expect(port.onVisitRecorded).not.toHaveBeenCalled();
    session.dispose();
  });
  it('clears the old ID after terminal rejection and uses an explicitly confirmed fresh attempt', async () => {
    const { recorder, port, session } = setup();
    vi.mocked(port.request).mockResolvedValueOnce({
      kind: 'problem',
      problem: { status: 409, code: 'VISIT_IDEMPOTENCY_CONFLICT', retryable: false } as never,
    });
    await recorder.record();
    expect(recorder.snapshot().phase).toBe('error');
    await recorder.record();
    expect(port.newKey).toHaveBeenCalledTimes(2);
    session.dispose();
  });
  it('releases owner retry records when the session is disposed', async () => {
    const { session, recorder, port } = setup();
    vi.mocked(port.request).mockResolvedValueOnce({ kind: 'transport' });
    await recorder.record();
    session.dispose();
    await recorder.record();
    expect(port.request).toHaveBeenCalledOnce();
    expect(() => session.forCard(CARD)).toThrow('Disposed');
  });
});

it.each(['success', 'error'] as const)('clears completed %s feedback when reentering a cached detail', async (phase) => {
  const { session, recorder, port } = setup();
  if (phase === 'error') vi.mocked(port.request).mockResolvedValueOnce({
    kind: 'problem',
    problem: { status: 409, code: 'VISIT_IDEMPOTENCY_CONFLICT', retryable: false } as never,
  });
  await recorder.record();
  expect(recorder.snapshot().phase).toBe(phase);
  recorder.activate(false);
  const reopened = session.forCard(CARD);
  reopened.activate(true);
  expect(reopened.snapshot()).toEqual({ phase: 'idle', message: null });
  expect(port.request).toHaveBeenCalledTimes(1);
  await reopened.record();
  expect(port.newKey).toHaveBeenCalledTimes(2);
  session.dispose();
});
