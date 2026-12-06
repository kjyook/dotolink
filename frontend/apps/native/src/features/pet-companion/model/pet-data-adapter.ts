import {
  PET_LIBRARY_PAGE_LIMIT,
  type PetCoordinate,
  type PetDataPort,
  type PetLibraryPage,
  type PetLibraryQuery,
  type PetPinPage,
  type PetRecentVisits,
} from './pet-data-port';

/** Structural views of the existing Auth results; the pet never sees tokens or problem details. */
type Success<T> = Readonly<{ kind: 'success'; value: T }>;
type Failure = Readonly<{ kind: Exclude<string, 'success'> }>;

type LibraryItemView = Readonly<{
  cardId: string;
  displayName: string;
  address: Readonly<{ displayLabel: string | null }>;
  displayCategoryLabel: string;
  lastSavedAt: string;
  executionStatus: 'PENDING' | 'THIS_WEEK' | 'VISITED';
}>;
type LibraryView = Readonly<{
  items: readonly LibraryItemView[];
  page: Readonly<{ nextCursor: string | null }>;
  library: Readonly<{ activeTotal: number }>;
}>;
export type PetLibraryRequestQuery = Readonly<{
  includeUserConfirmed: true;
  execution: PetLibraryQuery['execution'];
  category: PetLibraryQuery['category'] | 'ALL';
  q: string | null;
  sort: 'RECENT';
  limit: number;
  cursor: string | null;
}>;

type PinItemView = Readonly<{
  cardId: string;
  displayName: string;
  longitude: string;
  latitude: string;
  libraryCategory: string;
  displayCategoryLabel: string;
  displayAddress?: string | null;
}>;
type PinsView = Readonly<{ items: readonly PinItemView[]; page: Readonly<{ nextCursor: string | null }> }>;

type VisitsView = Readonly<{
  totalVisitCount: number;
  visits: readonly Readonly<{ cardId: string; displayName: string; visitedAt: string }>[];
}>;

export type PetDataAdapterDependencies = Readonly<{
  requestLibrary: (query: PetLibraryRequestQuery, signal: AbortSignal) => Promise<Success<LibraryView> | Failure>;
  requestPins: (cursor: string | null, signal: AbortSignal) => Promise<Readonly<{ kind: 'success'; response: PinsView }> | Failure>;
  requestRecentVisits: (signal: AbortSignal) => Promise<Success<VisitsView> | Failure>;
  /** Must resolve null unless foreground permission is already granted; never prompts. */
  sampleLocation: (signal: AbortSignal) => Promise<PetCoordinate | null>;
  now?: () => number;
}>;

const safe = async <T>(run: () => Promise<T | null>): Promise<T | null> => {
  try {
    return await run();
  } catch {
    return null;
  }
};

export function createPetDataPort(dependencies: PetDataAdapterDependencies): PetDataPort {
  return {
    now: dependencies.now ?? Date.now,
    readLibrary: (query, signal) =>
      safe(async (): Promise<PetLibraryPage | null> => {
        const result = await dependencies.requestLibrary(
          {
            includeUserConfirmed: true,
            execution: query.execution,
            category: query.category ?? 'ALL',
            q: query.q,
            sort: 'RECENT',
            limit: PET_LIBRARY_PAGE_LIMIT,
            cursor: query.cursor,
          },
          signal,
        );
        if (result.kind !== 'success' || !('value' in result)) return null;
        const value = result.value;
        return {
          rows: value.items.map((item) => ({
            cardId: item.cardId,
            displayName: item.displayName,
            address: item.address.displayLabel,
            categoryLabel: item.displayCategoryLabel,
            lastSavedAt: item.lastSavedAt,
            executionStatus: item.executionStatus,
          })),
          nextCursor: value.page.nextCursor,
          activeTotal: value.library.activeTotal,
        };
      }),
    readPins: (cursor, signal) =>
      safe(async (): Promise<PetPinPage | null> => {
        const result = await dependencies.requestPins(cursor, signal);
        if (result.kind !== 'success' || !('response' in result)) return null;
        const pins = result.response.items.flatMap((item) => {
          const latitude = Number(item.latitude);
          const longitude = Number(item.longitude);
          if (!Number.isFinite(latitude) || !Number.isFinite(longitude)) return [];
          return [{
            cardId: item.cardId,
            displayName: item.displayName,
            address: item.displayAddress ?? null,
            categoryLabel: item.displayCategoryLabel,
            libraryCategory: item.libraryCategory,
            latitude,
            longitude,
          }];
        });
        return { pins, nextCursor: result.response.page.nextCursor };
      }),
    readRecentVisits: (signal) =>
      safe(async (): Promise<PetRecentVisits | null> => {
        const result = await dependencies.requestRecentVisits(signal);
        if (result.kind !== 'success' || !('value' in result)) return null;
        return {
          total: result.value.totalVisitCount,
          visits: result.value.visits.map((visit) => ({ cardId: visit.cardId, displayName: visit.displayName, visitedAt: visit.visitedAt })),
        };
      }),
    sampleLocation: (signal) => safe(() => dependencies.sampleLocation(signal)),
  };
}
