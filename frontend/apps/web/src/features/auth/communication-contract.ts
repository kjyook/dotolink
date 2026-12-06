import type { AuthProblem } from '@pinpop/shared/auth';
import type { RetentionConfirmRequest, RetentionPreviewRequest } from '@pinpop/shared/retention-notification';

declare const ownerBrand: unique symbol;
export type CommunicationOwner = Readonly<{ [ownerBrand]: true }>;
export type CommunicationQuery = readonly (readonly [string, string])[];
type ListRequest<K extends string> = Readonly<{ kind: K; query: CommunicationQuery }>;
type DetailRequest<K extends string> = Readonly<{ kind: K; id: string }>;
type MutationRequest<K extends string> = Readonly<{ kind: K; body: string; key: string }>;
export type PublicCommunicationRequest =
  ListRequest<'announcements'> | DetailRequest<'announcement'>;
export type PrivateCommunicationRequest =
  | ListRequest<'tickets' | 'operator-tickets' | 'operator-announcements'>
  | DetailRequest<'ticket' | 'operator-ticket'>
  | Readonly<{ kind: 'capabilities' }>
  | Readonly<{ kind: 'operator-retention-batches' }>
  | Readonly<{ kind: 'operator-retention-preview'; message: RetentionPreviewRequest }>
  | Readonly<{ kind: 'operator-retention-confirm'; confirmation: RetentionConfirmRequest; key: string }>
  | Readonly<{ kind: 'operator-photo-repairs'; cursor: string | null }>
  | MutationRequest<'operator-photo-repair-submit'>
  | Readonly<{ kind: 'operator-community-reports'; cursor: string | null }>
  | MutationRequest<'operator-community-moderate'>
  | ListRequest<'operator-places'>
  | DetailRequest<'operator-place' | 'operator-enrichment-batch'>
  | MutationRequest<'operator-enrichment-submit'>
  | MutationRequest<'create-ticket' | 'create-announcement'>
  | (MutationRequest<'reply' | 'acknowledge' | 'retry-notification' | 'update-announcement'> &
      Readonly<{ id: string }>);
export type WebCommunicationRequest = PublicCommunicationRequest | PrivateCommunicationRequest;
export type WebCommunicationResult =
  | Readonly<{ kind: 'response'; status: number; body: unknown; retryAfterSeconds: number | null }>
  | Readonly<{ kind: 'auth'; problem: AuthProblem }>
  | Readonly<{
      kind: 'transport';
      reason: 'unavailable' | 'network' | 'timeout' | 'contract' | 'aborted';
      outcomeUnknown: boolean;
    }>;
export interface WebCommunicationPort {
  currentOwner(): CommunicationOwner | null;
  checkOwner(owner: CommunicationOwner): boolean;
  prepare(): Promise<CommunicationOwner | null>;
  registerCleanup(owner: object, cleanup: () => void): () => void;
  createKey(owner: CommunicationOwner): Promise<string>;
  request(
    request: PrivateCommunicationRequest,
    signal: AbortSignal,
    owner: CommunicationOwner,
  ): Promise<WebCommunicationResult>;
}
