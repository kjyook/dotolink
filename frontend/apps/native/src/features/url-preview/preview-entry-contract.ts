/**
 * PP-108 R3a. URL Preview 화면의 진입 계약은 이 feature가 소유합니다. share-intent는
 * 이 타입을 소비해 payload를 투영하고, url-preview는 share-intent를 참조하지 않습니다.
 */
export type PreviewEntryRejectionReason =
  | 'EMPTY_PAYLOAD'
  | 'UNSUPPORTED_PAYLOAD'
  | 'NO_URL_FOUND'
  | 'MULTIPLE_URLS'
  | 'PAYLOAD_TOO_LARGE'
  | 'INVALID_URL'
  | 'READ_FAILED'
  | 'CLEAR_FAILED';

export type PreviewEntrySnapshot =
  | { readonly kind: 'MANUAL_EMPTY' }
  | { readonly kind: 'ACCEPTED_URL'; readonly url: string }
  | { readonly kind: 'REJECTED'; readonly reason: PreviewEntryRejectionReason };
