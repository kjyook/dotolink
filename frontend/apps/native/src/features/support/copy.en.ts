import type { EnglishCopy } from '../../components/ui/localization';

/**
 * `support`의 영어 표시 사전. 형식과 사용법은 `components/ui/localization/runtime.ts`를 따른다.
 * 문의 제목·내용과 운영팀 답변 본문은 콘텐츠라서 번역하지 않는다.
 */
export const englishCopy: EnglishCopy = {
  owner: 'support',
  status: 'complete',
  entries: {
    // 문의 유형
    '오류 신고': 'Bug report',
    '이용 불편': 'Usability issue',
    '개선 제안': 'Suggestion',
    '기타 문의': 'Other',

    // 탭과 닫기
    '문의 작성': 'New inquiry',
    '내 문의': 'My inquiries',
    '문의 닫기': 'Close inquiry',
    '작성 중인 문의를 닫을까요?': 'Close this draft?',
    '작성 내용을 비울까요?': 'Clear this draft?',
    '현재 계정에서 다시 열면 이어서 작성할 수 있어요. 앱을 종료하거나 로그아웃하면 입력 내용은 사라져요.':
      'You can pick up where you left off when you reopen it with this account. Your draft is lost if you quit the app or log out.',
    '입력한 내용과 접수 확인 정보를 지워요. 접수 결과가 불분명하면 내 문의에서 접수 여부를 먼저 확인해 주세요.':
      "This clears what you wrote and the submission check. If you're not sure it was received, check My inquiries first.",
    '내용 유지하고 닫기': 'Keep draft and close',
    '내용 비우기': 'Clear draft',

    // 작성
    '앱을 종료하기 전에 보낸 문의는 이미 접수됐을 수 있어요. 다시 보내기 전에 내 문의에서 확인해 주세요.':
      'An inquiry sent before the app closed may already be received. Check My inquiries before sending again.',
    '문의 유형': 'Inquiry type',
    제목: 'Title',
    '문의 제목': 'Inquiry title',
    '1자부터 80자까지 입력할 수 있어요.': 'Enter 1 to 80 characters.',
    '어떤 점이 궁금하거나 불편한가요?': 'What do you need help with?',
    '{0:n}/80자': '{0}/80 characters',
    내용: 'Details',
    '문의 내용': 'Inquiry details',
    '1자부터 5,000자까지 입력할 수 있어요.': 'Enter 1 to 5,000 characters.',
    '불편했던 상황을 자세히 알려 주세요.': 'Tell us what happened in detail.',
    '{0:n}/5,000자': '{0}/5,000 characters',
    '앱 진단 정보 함께 보내기': 'Send app diagnostics',
    '앱 진단 정보 함께 보내기 (선택)': 'Send app diagnostics (optional)',
    '동의하면 플랫폼, 앱·빌드 버전, OS 주요 버전과 진입 화면 정보를 보내요.':
      'If you agree, we send your platform, app and build version, major OS version and the screen you came from.',
    '민감한 개인정보는 입력하지 마세요. 문의 내용과 답변은 접수 후 90일 동안 앱에 보관해요. 답변은 내 문의에서 확인할 수 있어요.':
      "Don't enter sensitive personal information. Inquiries and replies are kept in the app for 90 days after submission. You can read replies in My inquiries.",
    'Discord에는 문의 제목과 내용을 전달해요. 긴 내용은 일부만 표시돼요. 발송본은 운영팀이 별도로 수동 관리하며 앱 내 보관 기간이 지나거나 탈퇴해도 자동으로 삭제되지 않아요.':
      "We forward the inquiry title and details to Discord. Long text is shown only in part. The support team manages the forwarded copy separately by hand, and it isn't deleted automatically when the in-app retention period ends or you delete your account.",
    '접수 확인 중…': 'Checking submission…',
    '같은 내용으로 접수 확인': 'Check submission with the same content',
    '문의 보내기': 'Send inquiry',
    '작성 내용 비우기': 'Clear draft',

    // 접수 완료
    '문의가 접수됐어요': 'Inquiry received',
    '문의가 접수됐어요. 운영팀 답변은 내 문의에서 확인해 주세요.':
      'Inquiry received. Check My inquiries for the reply from the support team.',
    '접수 번호 {0}': 'Ticket number {0}',
    '접수 시각 {0}': 'Received {0}',
    '운영팀 답변은 내 문의에서 확인해 주세요.': 'Check My inquiries for the reply from the support team.',
    '내 문의 확인': 'View my inquiries',
    '새 문의 작성': 'Write a new inquiry',

    // 내 문의
    '아직 접수한 문의가 없어요.': 'No inquiries yet.',
    '답변 완료': 'Replied',
    '답변 대기': 'Awaiting reply',
    '문의 더 보기': 'More inquiries',
    '내 문의 목록으로': 'Back to my inquiries',
    '운영팀 답변': 'Support team reply',
    '답변을 기다리고 있어요': 'Waiting for a reply',
    '답변이 등록되면 이 화면에서 확인할 수 있어요.': "You'll see the reply here once it's posted.",

    // 오류
    '불러오지 못했어요. 잠시 후 다시 시도해 주세요.': "Couldn't load. Please try again in a moment.",
    '접수 결과를 확인하지 못했어요. 같은 내용으로 접수 확인을 다시 해 주세요.':
      "Couldn't confirm the submission. Check it again with the same content.",
    '문의가 없거나 보관 기간이 지났어요.': "This inquiry doesn't exist or its retention period has ended.",
    '지금은 문의 기능을 이용할 수 없어요.': "Inquiries aren't available right now.",
    '잠시 기다린 후 다시 시도해 주세요.': 'Wait a moment and try again.',
    '제목은 1~80자, 내용은 1~5,000자로 입력해 주세요.':
      'Enter a title of 1–80 characters and details of 1–5,000 characters.',
    '접수 확인 기한이 지났어요. 내 문의에서 접수 여부를 확인해 주세요.':
      'The time to check this submission has passed. Check My inquiries to see whether it was received.',
    '접수 횟수 제한에 도달했어요. 잠시 후 다시 시도해 주세요.':
      "You've reached the submission limit. Please try again in a moment.",
    '입력 내용을 확인하고 다시 보내 주세요.': 'Check what you entered and send it again.',
    '지금은 새 문의를 접수할 수 없어요. 입력 내용은 유지되며 수정하거나 비울 수 있어요.':
      "New inquiries can't be received right now. Your draft is kept, and you can edit or clear it.",
    '로그인 상태를 확인한 후 다시 시도해 주세요.': 'Check your login status and try again.',
  },
};
