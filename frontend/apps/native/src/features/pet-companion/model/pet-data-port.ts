import type { PetCategory } from '../intent/pet-intent-contract';

/**
 * Read-only data the pet handlers need. App composes it from the existing Auth requesters
 * (`requestSavedPlaceLibrary`, `requestSavedPlaceMapPreview`, `requestSavedPlaceRecentVisits`)
 * and the map public location adapter. Every method resolves to `null` on failure; handlers never
 * see transport details, tokens or owner identifiers.
 */
export type PetLibraryRow = Readonly<{
  cardId: string;
  displayName: string;
  address: string | null;
  categoryLabel: string;
  lastSavedAt: string;
  executionStatus: 'PENDING' | 'THIS_WEEK' | 'VISITED';
}>;

export type PetLibraryPage = Readonly<{
  rows: readonly PetLibraryRow[];
  nextCursor: string | null;
  activeTotal: number;
}>;

export type PetLibraryQuery = Readonly<{
  execution: 'ALL' | 'PENDING' | 'VISITED';
  category: PetCategory | null;
  q: string | null;
  cursor: string | null;
}>;

export type PetPin = Readonly<{
  cardId: string;
  displayName: string;
  address: string | null;
  categoryLabel: string;
  libraryCategory: string;
  latitude: number;
  longitude: number;
}>;

export type PetPinPage = Readonly<{ pins: readonly PetPin[]; nextCursor: string | null }>;

export type PetVisitRow = Readonly<{ cardId: string; displayName: string; visitedAt: string }>;
export type PetRecentVisits = Readonly<{ total: number; visits: readonly PetVisitRow[] }>;

export type PetCoordinate = Readonly<{ latitude: number; longitude: number }>;

export interface PetDataPort {
  readonly readLibrary: (query: PetLibraryQuery, signal: AbortSignal) => Promise<PetLibraryPage | null>;
  readonly readPins: (cursor: string | null, signal: AbortSignal) => Promise<PetPinPage | null>;
  readonly readRecentVisits: (signal: AbortSignal) => Promise<PetRecentVisits | null>;
  /** One sample, only when foreground location permission is already granted. Never prompts. */
  readonly sampleLocation: (signal: AbortSignal) => Promise<PetCoordinate | null>;
  readonly now: () => number;
}

export const PET_LIBRARY_PAGE_LIMIT = 50;
export const PET_MAX_PAGES = 5;
