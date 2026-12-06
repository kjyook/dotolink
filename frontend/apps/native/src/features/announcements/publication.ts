import type { AnnouncementSummary } from '@pinpop/shared/announcements';
import { exact, timestamp, uuid } from '@pinpop/shared/support';

export type AnnouncementPublication = Readonly<{ id: string; publishedAt: string }>;

export function parsePublication(value: unknown): AnnouncementPublication {
  const row = exact(value, ['id', 'publishedAt']);
  return { id: uuid(row.id), publishedAt: timestamp(row.publishedAt) };
}

export function publicationKey(publication: AnnouncementPublication): string {
  return JSON.stringify([publication.id, publication.publishedAt]);
}

export function samePublication(a: AnnouncementPublication, b: AnnouncementPublication): boolean {
  return a.id === b.id && a.publishedAt === b.publishedAt;
}

export function comparePublishedAnnouncements(a: AnnouncementSummary, b: AnnouncementSummary): number {
  const descending = (a: string, b: string) => a > b ? -1 : a < b ? 1 : 0;
  return Number(b.pinned) - Number(a.pinned)
    || descending(a.publishedAt, b.publishedAt) || descending(a.id, b.id);
}

/** The dots are a passive window; accessibility always exposes the full count. */
export function announcementPaginationWindow(index: number, count: number): readonly number[] {
  if (count <= 1) return [];
  const size = Math.min(7, count);
  const first = Math.max(0, Math.min(index - 3, count - size));
  return Array.from({ length: size }, (_, offset) => first + offset);
}
