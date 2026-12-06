import { describe, expect, it } from 'vitest';
import { emptyShareGrantBindingHint, parseShareGrantBindingHint } from './native-share-grant-binding-hint';

const installation = {
  installationId: 'd4701a4c-fca1-4266-b0da-50334a1223b6',
  installationGeneration: 'c05c5c8f-da95-4f9d-a848-07efad093046',
};
const hint = {
  ...emptyShareGrantBindingHint(installation),
  intent: { clientRequestId: '8e0a24d6-a0ef-444b-a682-6572d80d6108', expectedGrantGeneration: 12,
    deviceRegistrationId: 'd10d8127-f3c4-47aa-a2af-027a61a83e2d', deviceClientGeneration: 9 },
  committed: { grantGeneration: 12, deviceRegistrationId: null, deviceClientGeneration: null },
};

describe('durable nonsecret share binding hint', () => {
  it('round-trips a bounded exact schema containing only installation/request IDs and generations', () => {
    const encoded = JSON.stringify(hint);
    expect(new TextEncoder().encode(encoded).length).toBeLessThanOrEqual(2048);
    expect(parseShareGrantBindingHint(encoded)).toEqual(hint);
  });

  it.each([
    null, '', '{bad', ' '.repeat(2049),
    JSON.stringify({ ...hint, grant: 'secret' }),
    JSON.stringify({ ...hint, intent: { ...hint.intent, token: 'secret' } }),
    JSON.stringify({ ...hint, installationId: 'foreign-invalid' }),
    JSON.stringify({ ...hint, intent: { ...hint.intent, expectedGrantGeneration: Number.MAX_SAFE_INTEGER + 1 } }),
    JSON.stringify({ ...hint, intent: { ...hint.intent, deviceClientGeneration: null } }),
    JSON.stringify({ ...hint, committed: { ...hint.committed, deviceClientGeneration: 9 } }),
    JSON.stringify({ ...hint, committed: { ...hint.committed, grantGeneration: 0 } }),
    JSON.stringify(hint).replace('"intent":', '"intent":null,"intent":'),
  ])('rejects malformed, oversized or ambiguous storage content %#', text => {
    expect(parseShareGrantBindingHint(text)).toBeNull();
  });
});
