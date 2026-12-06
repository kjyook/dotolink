import { describe, expect, it } from 'vitest';
import { createAnnouncementEntryCoordinator } from './announcement-entry-coordinator';
function fixture() {
  const entries = createAnnouncementEntryCoordinator();
  let input = { owner: 7 as number | null, ready: true, acceptedLogin: 0 };
  return (patch: Partial<typeof input> = {}) => {
    input = { ...input, ...patch };
    const entry = entries.preview(input); entries.commit(input); return entry;
  };
}
describe('announcement real entry authority', () => {
  it('coalesces cold readiness and first accepted login, then accepts subsequent new logins', () => {
    const enter = fixture();
    const boot = enter();
    expect(enter({ acceptedLogin: 1 })).toBe(boot);
    expect(enter()).toBe(boot);
    const second = enter({ acceptedLogin: 2 });
    expect(second).not.toBe(boot);
    expect(enter()).toBe(second);
  });
  it('coalesces accepted login before readiness and keeps refresh/ordinary foreground/settings/manual route returns', () => {
    const enter = fixture();
    expect(enter({ ready: false, acceptedLogin: 1 })).toBeNull();
    const first = enter({ ready: true });
    expect(enter({ ready: false })).toBe(first);
    expect(enter({ ready: true })).toBe(first);
    expect(enter()).toBe(first);
  });
  it('invalidates logout and creates a new owner entry without treating the old login as new', () => {
    const enter = fixture();
    const first = enter({ acceptedLogin: 1 });
    expect(enter({ owner: null, ready: false })).toBeNull();
    const replacement = enter({ owner: 9, ready: true, acceptedLogin: 2 });
    expect(replacement).not.toBe(first);
    expect(enter()).toBe(replacement);
    expect(enter({ acceptedLogin: 3 })).not.toBe(replacement);
  });
  it('creates a new entry for the first later accepted login after cold admission was already used', () => {
    const entries = createAnnouncementEntryCoordinator();
    const boot = { owner: 7, ready: true, acceptedLogin: 0 };
    const first = entries.preview(boot)!; entries.commit(boot); entries.seal(first);
    expect(entries.preview({ ...boot, acceptedLogin: 1 })).not.toBe(first);
  });
  it('keeps abandoned render projections pure', () => {
    const entries = createAnnouncementEntryCoordinator();
    const original = { owner: 1, ready: true, acceptedLogin: 1 };
    const first = entries.preview(original);
    entries.preview({ owner: 2, ready: true, acceptedLogin: 2 });
    entries.commit(original);
    expect(entries.preview(original)).toBe(first);
  });
});
