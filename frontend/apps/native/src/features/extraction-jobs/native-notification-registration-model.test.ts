import { describe, expect, it } from 'vitest';

import {
  canonicalDeviceMutationJournal,
  normalizeApnsToken,
  parseDeviceMutationJournal,
  type DeviceMutationJournal,
} from './native-notification-registration-model';

const journal: DeviceMutationJournal = {
  schemaVersion: 'native-notification-device-mutation.v2',
  operation: 'PUT',
  installationId: 'd4701a4c-fca1-4266-b0da-50334a1223b6',
  installationGeneration: 'c05c5c8f-da95-4f9d-a848-07efad093046',
  clientGeneration: 3,
  bodyVerifier: 'a'.repeat(64),
  body: {
    platform: 'IOS',
    token: 'abcd01',
    environment: 'SANDBOX',
    bundleId: 'com.pinpop.verification',
    permission: 'AUTHORIZED',
  },
};

describe('native notification registration model', () => {
  it('normalizes APNs token descriptions without accepting non-hex values', () => {
    expect(normalizeApnsToken('<AB cd 01>')).toBe('abcd01');
    expect(normalizeApnsToken('abc')).toBeNull();
    expect(normalizeApnsToken('zz')).toBeNull();
  });

  it('round-trips the exact mutation journal schema', () => {
    expect(parseDeviceMutationJournal(canonicalDeviceMutationJournal(journal))).toEqual(journal);
  });

  it('rejects unknown keys and non-canonical identifiers', () => {
    expect(parseDeviceMutationJournal(JSON.stringify({ ...journal, token: 'secret' }))).toBeNull();
    expect(
      parseDeviceMutationJournal(
        JSON.stringify({
          ...journal,
          installationId: journal.installationId.toUpperCase(),
        }),
      ),
    ).toBeNull();
    expect(
      parseDeviceMutationJournal(
        canonicalDeviceMutationJournal({ ...journal, operation: 'DELETE' }),
      ),
    ).toBeNull();
    expect(
      parseDeviceMutationJournal(
        canonicalDeviceMutationJournal({ ...journal, operation: 'DELETE', body: null }),
      ),
    ).toEqual({ ...journal, operation: 'DELETE', body: null });
  });
});

it('retains an absent legacy capability and validates exact v3 capability',()=>{
  expect(canonicalDeviceMutationJournal(journal)).not.toContain('completionPolicy');
  const hybrid={...journal,schemaVersion:'native-notification-device-mutation.v3' as const,completionPolicy:'hybrid-v1' as const};
  expect(parseDeviceMutationJournal(canonicalDeviceMutationJournal(hybrid))).toEqual(hybrid);
  for(const value of [{...hybrid,completionPolicy:'unknown'},{...hybrid,completionPolicy:undefined},{...journal,completionPolicy:'hybrid-v1'},{...hybrid,operation:'DELETE',body:null}]) expect(parseDeviceMutationJournal(JSON.stringify(value))).toBeNull();
});
