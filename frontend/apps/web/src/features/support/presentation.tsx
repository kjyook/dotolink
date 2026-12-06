import type { ReactNode } from 'react';

export const communicationButton =
  'min-h-11 min-w-11 rounded-xl px-4 py-3 text-sm font-semibold outline-offset-4 focus-visible:outline-2 focus-visible:outline-[var(--pp-color-focus-ring)] disabled:cursor-not-allowed disabled:opacity-50';
export const communicationPrimary = communicationButton + ' bg-[#38a897] text-white';
export const communicationSecondary =
  communicationButton + ' border border-[#dfd7cd] bg-white text-[#3f3932]';
export const communicationField =
  'min-h-11 w-full min-w-0 rounded-xl border border-[#cfc4b7] bg-white px-3 py-3 text-base leading-relaxed outline-offset-2 focus-visible:outline-2 focus-visible:outline-[var(--pp-color-focus-ring)] disabled:bg-[#eee9e1]';
export const supportCategoryLabel = {
  BUG: '오류 신고',
  USABILITY: '이용 불편',
  SUGGESTION: '개선 제안',
  OTHER: '기타 문의',
} as const;
export function communicationTime(value: string) {
  return new Date(value).toLocaleString('ko-KR', { timeZone: 'Asia/Seoul' });
}
export function CommunicationEmpty({ children }: { readonly children: ReactNode }) {
  return <p className="rounded-2xl bg-white p-5 text-sm leading-7 text-[#6a635a]">{children}</p>;
}
export function CommunicationError({ children }: { readonly children: ReactNode }) {
  return (
    <p className="rounded-xl bg-[#fff0ec] p-3 text-sm leading-6 text-[#9a3429]" role="alert">
      {children}
    </p>
  );
}
export function SupportPrivacyNotice() {
  return (
    <div className="grid gap-2 text-xs leading-6 text-[#6a635a]">
      <p>
        민감한 개인정보는 입력하지 마세요. 앱 내 문의 내용과 답변은 접수 후 90일 보관하며, 답변은 내
        문의에서 확인할 수 있어요.
      </p>
      <p>
        Discord에는 문의 제목과 내용을 전달해요. 긴 내용은 일부만 표시돼요. 운영팀이 별도로 수동
        관리하며, 앱 내 보관 기간이 지나거나 탈퇴해도 발송된 알림은 자동 삭제되지 않아요.
      </p>
    </div>
  );
}
