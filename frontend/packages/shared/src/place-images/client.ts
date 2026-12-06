import {
  SAVED_PLACE_CARD_DETAIL_MAX_LOGICAL_DISPATCHES,
  SAVED_PLACE_CARD_DETAIL_POLL_CEILING_MS,
  SAVED_PLACE_CARD_DETAIL_POLL_INTERVAL_MS,
  SAVED_PLACE_CARD_DETAIL_REQUEST_DEADLINE_MS,
} from "../saved-place-card-detail-client/policy";
import { validatePlaceImagesCardIds, validatePlaceImagesOrigin } from "./parse";
import {
  PLACE_IMAGES_MAX_CARDS,
  type PlaceImagesItem,
  type PlaceImagesResponse,
} from "./types";

export type PlaceImagesReadResult =
  | Readonly<{ kind: "success"; response: PlaceImagesResponse }>
  | Readonly<{ kind: "unavailable" }>;
export type PlaceImagesProjection = Readonly<Record<string, PlaceImagesItem>>;
export const PLACE_IMAGES_REQUEST_DEADLINE_MS =
  SAVED_PLACE_CARD_DETAIL_REQUEST_DEADLINE_MS;

/** Invalid configuration keeps the enabled photo surface on its local fallback. */
export function placeImagesDisplayConfig(
  flag: string | undefined,
  origin: string | undefined,
) {
  if (flag !== "1") return { enabled: false, origin: null } as const;
  try {
    return {
      enabled: true,
      origin: validatePlaceImagesOrigin(origin ?? ""),
    } as const;
  } catch {
    return { enabled: true, origin: null } as const;
  }
}

export interface PlaceImagesDispatch {
  readonly cardIds: readonly string[];
  readonly deadlineMs: number;
}
interface Batch {
  cardIds: readonly string[];
  startedAt: number | null;
  attempts: number;
  nextAt: number;
  finished: boolean;
}

/** Pure scheduling state. Apps own requests, clocks, cancellation and publication fences. */
export class PlaceImagesBatchPlan {
  private readonly seen = new Set<string>();
  private readonly batches: Batch[] = [];
  private readonly images = new Map<string, PlaceImagesItem>();
  private active: { batch: Batch; dispatch: PlaceImagesDispatch } | null = null;

  add(cardIds: readonly string[]): void {
    const fresh = [...new Set(cardIds)].filter((id) => !this.seen.has(id));
    const groups: (readonly string[])[] = [];
    for (
      let offset = 0;
      offset < fresh.length;
      offset += PLACE_IMAGES_MAX_CARDS
    )
      groups.push(
        validatePlaceImagesCardIds(
          fresh.slice(offset, offset + PLACE_IMAGES_MAX_CARDS),
        ),
      );
    for (const ids of groups) {
      for (const id of ids) this.seen.add(id);
      this.batches.push({
        cardIds: ids,
        startedAt: null,
        attempts: 0,
        nextAt: 0,
        finished: false,
      });
    }
  }

  private remaining(batch: Batch, now: number): number {
    return batch.startedAt === null
      ? SAVED_PLACE_CARD_DETAIL_POLL_CEILING_MS
      : batch.startedAt + SAVED_PLACE_CARD_DETAIL_POLL_CEILING_MS - now;
  }

  take(now: number): PlaceImagesDispatch | null {
    if (this.active !== null) return null;
    for (const batch of this.batches) {
      if (batch.finished) continue;
      if (
        this.remaining(batch, now) <= 0 ||
        batch.attempts >= SAVED_PLACE_CARD_DETAIL_MAX_LOGICAL_DISPATCHES
      ) {
        batch.finished = true;
        continue;
      }
      if (batch.nextAt > now) continue;
      batch.startedAt ??= now;
      batch.attempts += 1;
      const dispatch = Object.freeze({
        cardIds: batch.cardIds,
        deadlineMs: Math.min(
          PLACE_IMAGES_REQUEST_DEADLINE_MS,
          this.remaining(batch, now),
        ),
      });
      this.active = { batch, dispatch };
      return dispatch;
    }
    return null;
  }

  settle(
    dispatch: PlaceImagesDispatch,
    result: PlaceImagesReadResult,
    now: number,
  ): boolean {
    if (this.active?.dispatch !== dispatch) return false;
    const { batch } = this.active;
    this.active = null;
    if (result.kind !== "success" || this.remaining(batch, now) <= 0) {
      batch.finished = true;
      return false;
    }
    for (const item of result.response.items)
      this.images.set(item.cardId, item);
    batch.cardIds = result.response.items
      .filter((item) => item.status === "PENDING")
      .map((item) => item.cardId);
    batch.nextAt = now + SAVED_PLACE_CARD_DETAIL_POLL_INTERVAL_MS;
    batch.finished =
      batch.cardIds.length === 0 ||
      batch.attempts >= SAVED_PLACE_CARD_DETAIL_MAX_LOGICAL_DISPATCHES;
    return true;
  }

  /** A suspended route keeps its original elapsed/dispatch budget. */
  cancel(dispatch: PlaceImagesDispatch, now: number): void {
    if (this.active?.dispatch !== dispatch) return;
    this.active.batch.nextAt = now + SAVED_PLACE_CARD_DETAIL_POLL_INTERVAL_MS;
    this.active = null;
  }

  delay(now: number): number | null {
    if (this.active !== null) return null;
    const due = this.batches.filter(
      (batch) =>
        !batch.finished &&
        this.remaining(batch, now) > 0 &&
        batch.attempts < SAVED_PLACE_CARD_DETAIL_MAX_LOGICAL_DISPATCHES,
    );
    return due.length === 0
      ? null
      : Math.max(0, Math.min(...due.map((batch) => batch.nextAt)) - now);
  }

  snapshot(): PlaceImagesProjection {
    return Object.fromEntries(this.images);
  }
}
