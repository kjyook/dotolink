import { describe, expect, it, vi } from 'vitest';

vi.mock('react-native', () => ({ Platform: { OS: 'ios' } }));
vi.mock('expo-crypto', () => ({ randomUUID: () => '8e0a24d6-a0ef-444b-a682-6572d80d6108' }));

import {
  parseShareGrantMutationJournal,
  toNativeShareGrantPublication,
} from './use-native-share-grant-registration';

const INSTALLATION_ID = 'd4701a4c-fca1-4266-b0da-50334a1223b6';
const INSTALLATION_GENERATION = 'c05c5c8f-da95-4f9d-a848-07efad093046';
const REQUEST_ID = '8e0a24d6-a0ef-444b-a682-6572d80d6108';

describe('native share grant registration contract', () => {
  it('strips the HTTP schema discriminator before calling the strict Swift vault', () => {
    const publication = toNativeShareGrantPublication({
      schemaVersion: 'native-share-ingestion-grant.v1',
      grant: `ppig1_${'a'.repeat(43)}`,
      generation: 4,
      expiresAt: '2026-09-15T01:00:00Z',
    });

    expect(publication).toEqual({
      grant: `ppig1_${'a'.repeat(43)}`,
      generation: 4,
      expiresAt: '2026-09-15T01:00:00Z',
    });
    expect(Object.keys(publication).sort()).toEqual(['expiresAt', 'generation', 'grant']);
  });

  it('rejects extra keys and non-canonical installation identifiers in a mutation journal', () => {
    const journal = {
      schemaVersion: 'native-share-grant-mutation.v1',
      installationId: INSTALLATION_ID,
      installationGeneration: INSTALLATION_GENERATION,
      clientRequestId: REQUEST_ID,
      expectedGrantGeneration: 3,
      deviceRegistrationId: null,
    };

    expect(parseShareGrantMutationJournal(JSON.stringify(journal))).toEqual(journal);
    expect(
      parseShareGrantMutationJournal(JSON.stringify({ ...journal, grant: 'secret' })),
    ).toBeNull();
    expect(
      parseShareGrantMutationJournal(
        JSON.stringify({ ...journal, installationId: INSTALLATION_ID.toUpperCase() }),
      ),
    ).toBeNull();
  });
});
