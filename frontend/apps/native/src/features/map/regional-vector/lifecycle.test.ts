import { afterEach, describe, expect, it, vi } from 'vitest';
import { createRegionalRegistration, createRegionalRetryBudget } from './lifecycle';
afterEach(() => vi.useRealTimers());
describe('optional registration epoch', () => {
  it('requires exact actual-bitmap acknowledgement and cancels timeout on ready', () => {
    vi.useFakeTimers();
    const ready = vi.fn(),
      fail = vi.fn();
    const gate = createRegionalRegistration({ id: 'epoch-2', count: 4, ready, fail });
    gate.receive({ registrationId: 'epoch-1', status: 'ready', requestedImageCount: 4 });
    expect(ready).not.toHaveBeenCalled();
    gate.receive({ registrationId: 'epoch-2', status: 'ready', requestedImageCount: 4 });
    vi.advanceTimersByTime(3001);
    expect(ready).toHaveBeenCalledTimes(1);
    expect(fail).not.toHaveBeenCalled();
  });
  it('times out once, rejects native failure/count mismatch, and drops disposed callbacks', () => {
    vi.useFakeTimers();
    const ready = vi.fn(),
      fail = vi.fn();
    const gate = createRegionalRegistration({ id: 'a', count: 4, ready, fail });
    vi.advanceTimersByTime(2999);
    expect(fail).not.toHaveBeenCalled();
    vi.advanceTimersByTime(1);
    expect(fail).toHaveBeenCalledWith('TIMEOUT');
    gate.receive({ registrationId: 'a', status: 'ready', requestedImageCount: 4 });
    expect(ready).not.toHaveBeenCalled();
    for (const event of [
      { status: 'failed', requestedImageCount: 4 },
      { status: 'ready', requestedImageCount: 3 },
    ]) {
      const next = createRegionalRegistration({ id: 'b', count: 4, ready, fail });
      next.receive({ registrationId: 'b', ...event });
      expect(fail).toHaveBeenLastCalledWith('IMAGE_REGISTRATION');
    }
    const retired = createRegionalRegistration({ id: 'c', count: 4, ready, fail });
    retired.dispose();
    retired.receive({ registrationId: 'c', status: 'ready', requestedImageCount: 4 });
    vi.runAllTimers();
    expect(fail).toHaveBeenCalledTimes(3);
    expect(ready).not.toHaveBeenCalled();
  });
  it('allows only one explicit retry per owning screen session', () => {
    const budget = createRegionalRetryBudget();
    expect([budget.consume(), budget.consume(), budget.consume()]).toEqual([true, false, false]);
  });
});
