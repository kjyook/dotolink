import type { CommunityErrorCode, CommunityReportReason, CommunityTopic, CommunityUnshareableReason } from '@pinpop/shared/community-board';

export const COMMUNITY_BUILDING_SHEET = Object.freeze({
  buildingLabel: '마을회관',
  title: '동네 게시판',
  description: '내가 저장한 장소를 이웃과 나누고 구경해요.',
  ctaLabel: '게시판 들어가기',
});

export const TOPIC_LABELS: Readonly<Record<CommunityTopic, string>> = Object.freeze({
  FOOD: '맛집', CAFE: '카페', PLAY: '놀거리', FREE: '자유',
});

export const UNSHAREABLE_COPY: Readonly<Record<CommunityUnshareableReason, string>> = Object.freeze({
  USER_CONFIRMED: '직접 등록한 장소 등은 공유할 수 없어요',
  LEGACY_PROVIDER: '공유할 수 없는 장소예요',
  OWNER_PRIVATE: '지금은 공유할 수 없는 장소예요',
});

/** C11/D1 report reasons in the closed R14 order. */
export const REPORT_REASON_LABELS: Readonly<Record<CommunityReportReason, string>> = Object.freeze({
  SPAM: '스팸·광고', ABUSE: '욕설·비하', SEXUAL: '음란·선정적인 내용', PRIVACY: '개인정보 노출', FALSE_INFO: '사실과 다른 정보', OTHER: '기타',
});

export const NOTICE = Object.freeze({
  unavailable: '커뮤니티를 준비 중이에요',
  posted: '커뮤니티에 올렸어요',
  postedBoard: '장소 이야기를 올렸어요',
  rateLimited: '조금 뒤에 다시 올릴 수 있어요',
  rateLimitedDetail: '장소 이야기는 1분에 1개, 하루 20개까지 올릴 수 있어요.',
  updated: '글을 고쳤어요',
  deleted: '글을 지웠어요',
  saved: '내 보관함에 담았어요',
  alreadySaved: '이미 보관함에 있는 장소예요',
  retry: '잠시 후 다시 시도해 주세요',
  unknown: '결과를 확인하지 못했어요. 다시 눌러 주세요',
  conflict: '다른 곳에서 글이 바뀌었어요. 최신 내용으로 다시 불러왔어요',
  commentRateLimited: '조금 뒤에 다시 쓸 수 있어요',
  commentRateLimitedDetail: '댓글은 10초에 1개, 하루 200개까지 쓸 수 있어요.',
  commentUpdated: '댓글을 고쳤어요',
  commentDeleted: '댓글을 지웠어요',
  commentConflict: '다른 곳에서 댓글이 바뀌었어요. 최신 댓글을 다시 불러왔어요',
  reported: '신고했어요. 운영자가 확인할게요',
  reportRateLimited: '신고는 하루 30건까지 할 수 있어요',
  unblocked: '차단을 해제했어요',
});

export const blockedNotice = (displayName: string) => `${displayName}님을 차단했어요`;

const ERROR_COPY: Partial<Record<CommunityErrorCode | 'AUTH', string>> = {
  RATE_LIMITED: '조금 천천히 올려 주세요. 잠시 후 다시 시도해 주세요',
  PLACE_NOT_SHAREABLE: '공유할 수 없는 장소가 있어요. 장소를 다시 골라 주세요',
  PLACE_UNAVAILABLE: '지금은 볼 수 없는 장소예요',
  POST_UNDER_REVIEW: '검토 중인 글이라 지금은 할 수 없어요',
  POST_NOT_FOUND: '글을 찾을 수 없어요',
  PLACE_NOT_FOUND: '장소를 찾을 수 없어요',
  REVISION_CONFLICT: NOTICE.conflict,
  REQUEST_TOO_LARGE: '글이 너무 길어요',
  INVALID_REQUEST: '입력한 내용을 다시 확인해 주세요',
  COMMENT_NOT_FOUND: '댓글을 찾을 수 없어요',
  SELF_ACTION_NOT_ALLOWED: '내 글이나 댓글에는 할 수 없어요',
  BLOCK_LIMIT: '최대 500명까지 차단할 수 있어요',
  BLOCK_NOT_FOUND: '이미 차단을 해제한 이웃이에요',
};

export const errorCopy = (code: CommunityErrorCode | 'AUTH'): string => ERROR_COPY[code] ?? NOTICE.retry;
