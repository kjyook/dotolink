import { COMMUNITY_LIMITS } from '@pinpop/shared/community-board';

/** "방금 전", "32분 전", "2일 전", then a short date; relative to the server clock of the response. */
export function relativeTime(at: string, serverTime: string): string {
  const seconds = Math.max(0, Math.floor((Date.parse(serverTime) - Date.parse(at)) / 1000));
  if (!Number.isFinite(seconds) || seconds < 60) return '방금 전';
  if (seconds < 3600) return `${Math.floor(seconds / 60)}분 전`;
  if (seconds < 86_400) return `${Math.floor(seconds / 3600)}시간 전`;
  if (seconds < 7 * 86_400) return `${Math.floor(seconds / 86_400)}일 전`;
  const date = new Date(Date.parse(at) + 9 * 3600_000); // KST calendar date
  return `${date.getUTCMonth() + 1}월 ${date.getUTCDate()}일`;
}

/** The first line shows bold on cards; the rest is the preview. */
export function splitTitle(body: string): Readonly<{ title: string; rest: string }> {
  const index = body.indexOf('\n');
  return index < 0 ? { title: body, rest: '' } : { title: body.slice(0, index), rest: body.slice(index + 1).trim() };
}

export const codePoints = (value: string): number => Array.from(value).length;

/** Client mirror of R4 for the composer: trimmed, 1–1000 code points, at most 30 line breaks. */
export function postBodyProblem(body: string): 'empty' | 'long' | 'lines' | null {
  const trimmed = body.normalize('NFC').trim();
  if (trimmed.length === 0) return 'empty';
  if (codePoints(trimmed) > COMMUNITY_LIMITS.postBodyCodePoints) return 'long';
  if ((trimmed.match(/\n/g)?.length ?? 0) > COMMUNITY_LIMITS.postLineBreaks) return 'lines';
  return null;
}

/** Client mirror of R13 for the comment bar: trimmed, 1–300 code points, at most 10 line breaks. */
export function commentBodyProblem(body: string): 'empty' | 'long' | 'lines' | null {
  const trimmed = body.normalize('NFC').trim();
  if (trimmed.length === 0) return 'empty';
  if (codePoints(trimmed) > COMMUNITY_LIMITS.commentBodyCodePoints) return 'long';
  if ((trimmed.match(/\n/g)?.length ?? 0) > COMMUNITY_LIMITS.commentLineBreaks) return 'lines';
  return null;
}

export const formatCount = (count: number): string => (count >= 10_000 ? `${Math.floor(count / 1000) / 10}만` : String(count));
