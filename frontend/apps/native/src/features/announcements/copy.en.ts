import type { EnglishCopy } from '../../components/ui/localization';

/**
 * `announcements`의 영어 표시 사전. 형식과 사용법은 `components/ui/localization/runtime.ts`를 따른다.
 * 공지 제목과 본문은 운영 콘텐츠라서 번역하지 않는다.
 */
export const englishCopy: EnglishCopy = {
  owner: 'announcements',
  status: 'complete',
  entries: {
    // 공지 분류
    일반: 'General',
    업데이트: 'Update',
    '점검 안내': 'Maintenance',
    '장애 안내': 'Incident',

    // 자동 공지
    '도토링크 소식': 'Dotolink news',
    '새로운 소식을 만나보세요': "See what's new",
    '공지 닫기': 'Close announcement',
    '공지 캐러셀': 'Announcements carousel',
    '다음 공지': 'Next announcement',
    '이전 공지': 'Previous announcement',
    '공지 {0:n}, 총 {1:n}개': 'Announcement {0} of {1}',
    '발행일 {0}.': 'Published {0}.',
    '공지 내용을 불러오고 있어요.': 'Loading the announcement.',
    '공지 내용을 불러오지 못했어요. 다시 시도해 주세요.': "Couldn't load the announcement. Please try again.",
    '공지 내용 다시 불러오기': 'Reload announcement',
    확인했어요: 'Got it',
    '확인 기록 저장 중': 'Saving confirmation',
    '확인 기록을 저장하지 못했어요. 다시 눌러 주세요.': "Couldn't save your confirmation. Tap again.",

    // 공지사항 목록과 상세
    '공지사항 닫기': 'Close announcements',
    '공지 목록으로': 'Back to announcements',
    '공지사항 목록': 'Announcements list',
    '전체 공지': 'All announcements',
    '공지사항 새로고침': 'Refresh announcements',
    '아직 등록된 공지사항이 없어요.': 'No announcements yet.',
    중요: 'Important',
    '중요,': 'Important,',
    '공지 더 보기': 'More announcements',
    '궁금한 점이나 불편한 점이 있나요?': 'Have a question or a problem?',
    '공지사항을 찾을 수 없어요.': "Couldn't find this announcement.",
    '공지사항을 불러오지 못했어요.': "Couldn't load announcements.",
    '공지사항을 불러오지 못했어요. 잠시 후 다시 시도해 주세요.':
      "Couldn't load announcements. Please try again in a moment.",
  },
};
