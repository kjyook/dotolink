import type { EnglishCopy } from './runtime';

/**
 * 고유 용어의 영어 표기. 모든 사전이 이 표기를 따른다. 한국어 용어가 들어간 문구의 영어에
 * 이 표기가 없으면 누락 검사가 실패한다.
 */
export const englishGlossary: Readonly<Record<string, string>> = {
  도토링크: 'Dotolink',
  도토리: 'acorn',
  다람쥐: 'squirrel',
  마이룸: 'My Room',
  보관함: 'Saved',
  일정: 'plan',
  코스: 'course',
  커뮤니티: 'Community',
  놀이터: 'Playground',
  마을: 'village',
};

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

/**
 * 공통 영어 사전. 둘 이상의 feature에 나오는 문구, 서버가 주는 정해진 값(카테고리 5종,
 * 광역 지역 17종, `운영팀`)과 언어 항목의 문구를 가진다. 문체는 sentence case의 짧은 평서문이다.
 */
export const commonEnglishCopy: EnglishCopy = {
  owner: 'common',
  status: 'complete',
  entries: {
    // 용어
    도토링크: 'Dotolink',
    놀이터: 'Playground',
    마을회관: 'Village hall',
    '명예의 전당': 'Hall of fame',
    상점: 'Shop',
    공지사항: 'Announcements',

    // 서버가 주는 정해진 값: 카테고리 5종
    카페: 'Cafe',
    맛집: 'Food',
    전시: 'Exhibition',
    팝업: 'Pop-up',
    기타: 'Other',

    // 서버가 주는 정해진 값: 광역 지역 17종
    서울: 'Seoul',
    부산: 'Busan',
    대구: 'Daegu',
    인천: 'Incheon',
    광주: 'Gwangju',
    대전: 'Daejeon',
    울산: 'Ulsan',
    세종: 'Sejong',
    경기: 'Gyeonggi',
    강원: 'Gangwon',
    충북: 'Chungbuk',
    충남: 'Chungnam',
    전북: 'Jeonbuk',
    전남: 'Jeonnam',
    경북: 'Gyeongbuk',
    경남: 'Gyeongnam',
    제주: 'Jeju',

    // 서버가 주는 정해진 값: 문의 답변 작성자
    운영팀: 'Support team',

    // 언어 항목
    '기기 설정 따름': 'Follow device settings',
    '앱을 다시 실행하면 적용돼요': 'Applies after you restart the app',

    // 공통 동작
    닫기: 'Close',
    취소: 'Cancel',
    삭제: 'Delete',
    수정: 'Edit',
    공유: 'Share',
    뒤로: 'Back',
    접기: 'Collapse',
    펼치기: 'Expand',
    더보기: 'More',
    전체: 'All',
    '전체 보기': 'View all',
    새로고침: 'Refresh',
    재시도: 'Retry',
    '다시 시도': 'Try again',
    '다시 확인': 'Check again',
    '다시 불러오기': 'Reload',
    '지도 다시 불러오기': 'Reload map',
    '검색 지우기': 'Clear search',
    문의하기: 'Contact us',
    '계속 작성': 'Keep writing',
    '직접 찾기': 'Search manually',
    '직접 등록': 'Add manually',
    '설정 열기': 'Open settings',
    '기기 설정 열기': 'Open device settings',
    '알림 및 권한 설정': 'Notifications and permissions',
    '권한 상태 다시 확인': 'Recheck permission status',
    '알림 연결 다시 시도': 'Retry notification setup',
    '마을로 돌아가기': 'Back to village',
    '게시글 보기': 'View post',
    'TikTok 원본 게시물 열기': 'Open original TikTok post',
    '약관 확인': 'Review terms',

    // 상태
    '불러오는 중': 'Loading',
    '불러오는 중…': 'Loading…',
    '확인 중': 'Checking',
    '확인 중…': 'Checking…',
    '확인 필요': 'Needs review',
    미확인: 'Unconfirmed',
    '저장 중': 'Saving',
    '저장 중…': 'Saving…',
    저장됨: 'Saved',
    '저장 완료': 'Saved',
    '저장 결과 확인': 'Check save result',
    '후보 없음': 'No candidates',
    '키워드 없음': 'No keywords',
    '주소 정보 없음': 'No address',
    '검색 결과가 없어요': 'No results found',
    '조건에 맞는 장소가 없어요': 'No places match these filters',
    '장소를 찾고 있어요': 'Finding places',
    '장소를 불러오지 못했어요': "Couldn't load places",
    '잠시만 기다려 주세요.': 'Just a moment.',
    '잠시 후 다시 시도해 주세요': 'Please try again in a moment',
    '잠시 후 다시 시도해 주세요.': 'Please try again in a moment.',
    '연결을 확인하고 다시 시도해 주세요.': 'Check your connection and try again.',
    '요청을 준비하지 못했어요. 다시 시도해 주세요.': "Couldn't prepare the request. Try again.",

    // 로그인과 계정
    로그인: 'Log in',
    로그인하기: 'Log in',
    '계정 관리': 'Account',
    '로그인 및 계정 관리': 'Login and account',
    '로그인 상태 확인': 'Check login status',
    '로그인 상태 확인 중': 'Checking login status',
    '로그인 상태를 확인하고 있어요.': 'Checking your login status.',
    '로그인 상태를 확인한 뒤 다시 시도해 주세요.': 'Check your login status and try again.',
    '로그인하면 추출 알림을 설정할 수 있어요.': 'Log in to set up extraction notifications.',
    '기기 알림 권한은 허용됐어요. 알림 연결을 완료하지 못했어요.':
      "Notifications are allowed on this device, but setup didn't finish.",

    // 장소와 저장
    장소: 'Place',
    가격: 'Price',
    메모: 'Note',
    오늘: 'Today',
    최신순: 'Newest',
    '장소 상세': 'Place details',
    '장소 상세 접기': 'Collapse place details',
    '장소 사진': 'Place photo',
    '게시글 썸네일': 'Post thumbnail',
    '추출 결과': 'Extraction results',
    '도보 길찾기': 'Walking directions',
    '보관함에서 보기': 'View in Saved',
    '내 보관함에서 고르기': 'Choose from Saved',
    '기존 장소에 연결': 'Link to existing place',
    '다른 장소로 새로 저장': 'Save as a new place',
    '어떤 장소로 저장할까요?': 'Which place should we save?',
    '장소를 선택해 주세요': 'Select a place',
    '장소를 다시 확인해 주세요.': 'Check the place again.',
    '저장 결과를 먼저 확인해 주세요.': 'Check the save result first.',
    '같은 장소라면 기존 카드에 연결하고, 다른 장소라면 새로 저장해 주세요.':
      "If it's the same place, link it to the existing card. If not, save it as a new place.",
    '같은 장소로 보이는 기존 카드가 여러 개 있어요. 보관함에서 기존 카드를 정리해 주세요.':
      'Several existing cards look like the same place. Tidy them up in Saved.',
    '올바른 HTTPS URL을 입력해 주세요.': 'Enter a valid HTTPS URL.',
    '공개 Instagram URL을 입력해 주세요.': 'Enter a public Instagram URL.',
    '공유한 URL을 사용할 수 없습니다': "The shared URL can't be used",

    // 연습용 예시 콘텐츠
    성수: 'Seongsu',
    베이커리: 'Bakery',
    '성수의 느린 오후': 'A slow afternoon in Seongsu',
    'instagram.com · 연습용 콘텐츠': 'instagram.com · Practice content',

    // 변수가 섞인 문구. 이름·주소 자리는 콘텐츠라서 원문을 유지한다.
    '{0:n}개': '{0}',
    '{0:n}곳 선택': '{0} selected',
    '외 {0:n}곳': 'and {0} more',
    '{0:n}분 전': '{0} min ago',
    '{0:n}시간 전': '{0} hr ago',
    '{0:n}월 {1:n}일': ([month, day]) => `${MONTHS[Number(month) - 1] ?? month} ${day}`,
    '{0} 빼기': 'Remove {0}',
    '{0} 닫기': 'Close {0:t}',
    '{0}, {1}, 기존 장소에 연결': '{0}, {1}, link to existing place',
    '{0}, {1}. {2} 버튼이 있어요': '{0:t}, {1:t}. Has a {2:t} button',
  },
};
