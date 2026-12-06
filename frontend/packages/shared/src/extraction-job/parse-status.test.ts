import { describe, expect, it } from "vitest";

import {
  parseExtractionJob,
  parseExtractionJobList,
  parseExtractionJobProblem,
  parseExtractionNotificationList,
} from ".";

const base = {
  schemaVersion: "extraction-job.v1",
  jobId: "8d959f5c-e07b-45ca-a549-0818e653639a",
  revision: 2,
  createdAt: "2026-09-15T00:00:00Z",
  processingDeadlineAt: "2026-09-15T00:15:00Z",
  expiresAt: "2026-09-16T00:00:00Z",
  dismissed: false,
};

describe("parseExtractionJob status revision", () => {
  it("keeps permanent projection corruption distinct from retryable transport failures", () => {
    expect(
      parseExtractionJobProblem(
        {
          type: "https://pinpop.example/problems/extraction-job",
          title: "Extraction job request failed",
          status: 409,
          code: "RESULT_PROJECTION_INVALID",
          retryable: false,
        },
        409,
      ),
    ).toMatchObject({ code: "RESULT_PROJECTION_INVALID", retryable: false });
    expect(() =>
      parseExtractionJobProblem(
        {
          type: "https://pinpop.example/problems/extraction-job",
          title: "Extraction job request failed",
          status: 409,
          code: "RESULT_PROJECTION_INVALID",
          retryable: true,
        },
        409,
      ),
    ).toThrow("retryable");
  });

  it("rejects notification revisions that do not belong to the effective state", () => {
    expect(() =>
      parseExtractionJob({
        ...base,
        status: "PROCESSING",
        notificationRevision: 2,
        completedAt: null,
        failureCode: null,
        retryable: false,
        candidateCount: null,
      }),
    ).toThrow("notificationRevision");
    expect(() =>
      parseExtractionJob({
        ...base,
        status: "READY",
        notificationRevision: 1,
        completedAt: "2026-09-15T00:01:00Z",
        failureCode: null,
        retryable: false,
        candidateCount: 1,
      }),
    ).toThrow("notificationRevision");
  });

  it("accepts both retention terminalization and the later READY overlay", () => {
    for (const notificationRevision of [2, 3] as const) {
      expect(
        parseExtractionJob({
          ...base,
          status: "FAILED",
          notificationRevision,
          completedAt: "2026-09-15T00:01:00Z",
          failureCode: "RETENTION_NOT_AUTHORIZED",
          retryable: false,
          candidateCount: null,
        }).notificationRevision,
      ).toBe(notificationRevision);
    }
  });

  it("binds notification revision 3 to the fresh FAILED projection", () => {
    const item = {
      jobId: base.jobId,
      notificationRevision: 3,
      kind: "FAILED",
      createdAt: base.createdAt,
      occurredAt: "2026-09-15T00:02:00Z",
      expiresAt: base.expiresAt,
      unread: true,
    };
    expect(
      parseExtractionNotificationList({
        schemaVersion: "native-extraction-notification-list.v1",
        items: [item],
        nextCursor: null,
      }).items[0]?.kind,
    ).toBe("FAILED");
    for (const mismatch of [
      { ...item, notificationRevision: 1 },
      { ...item, notificationRevision: 3, kind: "READY" },
      { ...item, notificationRevision: 2, kind: "PROCESSING" },
    ]) {
      expect(() =>
        parseExtractionNotificationList({
          schemaVersion: "native-extraction-notification-list.v1",
          items: [mismatch],
          nextCursor: null,
        }),
      ).toThrow("does not match notificationRevision");
    }
  });

  it("allows a read-only EXPIRED clock projection over every retained revision", () => {
    for (const notificationRevision of [1, 2, 3]) {
      expect(
        parseExtractionNotificationList({
          schemaVersion: "native-extraction-notification-list.v1",
          items: [
            {
              jobId: base.jobId,
              notificationRevision,
              kind: "EXPIRED",
              createdAt: base.createdAt,
              occurredAt: "2026-09-15T00:02:00Z",
              expiresAt: base.expiresAt,
              unread: false,
            },
          ],
          nextCursor: null,
        }).items[0]?.notificationRevision,
      ).toBe(notificationRevision);
    }
  });

  it("allows revision 3 on an expired retention-withdrawn job projection", () => {
    expect(
      parseExtractionJob({
        ...base,
        status: "EXPIRED",
        notificationRevision: 3,
        completedAt: null,
        failureCode: null,
        retryable: false,
        candidateCount: null,
      }).notificationRevision,
    ).toBe(3);
  });

  it("accepts the dotted authenticated cursor emitted by the server", () => {
    const cursor = `digest-v1.${"A".repeat(32)}.${"B".repeat(43)}`;
    expect(
      parseExtractionJobList({
        schemaVersion: "extraction-job-list.v1",
        items: [],
        nextCursor: cursor,
      }).nextCursor,
    ).toBe(cursor);
    expect(
      parseExtractionNotificationList({
        schemaVersion: "native-extraction-notification-list.v1",
        items: [],
        nextCursor: cursor,
      }).nextCursor,
    ).toBe(cursor);
  });
});
