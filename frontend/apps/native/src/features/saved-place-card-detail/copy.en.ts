import { plural, type EnglishCopy } from '../../components/ui/localization';

const DEV_PREVIEW = '개발용 상세 미리보기 번들(`live-enrichment-preview`)의 문구라 제품 화면에 표시되지 않는다';
const times = (count: string) => `${count} ${plural(count, 'time', 'times')}`;

/**
 * `saved-place-card-detail`의 영어 표시 사전. 형식과 사용법은
 * `components/ui/localization/runtime.ts`를 따른다. Shared `saved-place-card-detail-client`와
 * `shared-place-enrichment`가 만든 문구도 이 사전이 가진다. 장소 이름·주소·메뉴·설명·게시글 요약·
 * 메모·키워드와 서버가 문장으로 준 영업·편의 정보는 콘텐츠라서 번역하지 않는다
 * (`display-content.ts`).
 */
export const englishCopy: EnglishCopy = {
  owner: 'saved-place-card-detail',
  status: 'complete',
  entries: {
    'YouTube 원본 영상 열기': 'Open original YouTube video',
    'YouTube 영상 썸네일': 'YouTube video thumbnail',
    // 화면 머리와 대표 정보
    '장소 상세 접기': 'Collapse place details',
    '카드 정보를 불러오고 있어요': 'Loading card details',
    '카드 정보를 불러오지 못했어요': "Couldn't load card details",
    '카드를 불러오지 못했어요': "Couldn't load the card",
    '네트워크 상태를 확인한 뒤 다시 시도해 주세요. 저장된 카드 데이터는 변경되지 않아요.':
      "Check your network and try again. Your saved card data isn't changed.",
    키워드: 'Keywords',
    '대표 이미지 없음': 'No image',
    'TikTok 게시글 썸네일': 'TikTok post thumbnail',
    '저장일 {0}': 'Saved {0}',
    '장소 요약 닫기': 'Close place summary',
    '내가 저장한 장소': 'Saved by me',
    '상세 보기': 'View details',
    '전체 상세 보기': 'View full details',
    '같은 장소 요약 창을 위로 펼칩니다.': 'Expands this place summary upward.',

    // 찜
    찜하기: 'Add to favorites',
    '찜 해제': 'Remove favorite',
    '찜 변경 중': 'Changing favorite',
    '찜 상태 다시 불러오기': 'Reload favorite status',
    '찜 변경 결과 다시 확인하기': 'Check favorite change again',
    '찜 변경 결과 다시 확인': 'Check favorite change again',
    '하트를 눌러 찜 상태를 다시 확인해 주세요.': 'Tap the heart to check the favorite status again.',
    '하트를 눌러 변경 결과를 확인해 주세요.': 'Tap the heart to check the result of the change.',
    '변경 결과 확인이 필요해요.': 'The result of the change needs checking.',
    '다시 눌러 찜 상태를 확인해 주세요.': 'Tap again to check the favorite status.',

    // 주소
    '주소 복사': 'Copy address',
    '주소를 복사했어요': 'Address copied',
    '주소를 복사하지 못했어요': "Couldn't copy the address",

    // 방문 전 정보
    '장소 상세 정보': 'Place details',
    '방문 전에 확인해요': 'Check before you visit',
    운영시간: 'Opening hours',
    '운영 시간': 'Opening hours',
    메뉴: 'Menu',
    '대표 메뉴': 'Featured menu',
    가격대: 'Price range',
    주차: 'Parking',
    주차장: 'Parking',
    '방문 횟수': 'Visits',
    '영업시간 정보 없음': 'No opening hours',
    '가격 정보 없음': 'No price information',
    '주차 정보 없음': 'No parking information',
    '메뉴 정보 없음': 'No menu information',
    '확인된 정보 없음': 'Nothing confirmed',
    '해당 없음': 'Not applicable',
    '정보 없음': 'No information',
    '확인하지 못함': "Couldn't check",
    '확인 지연': 'Delayed',
    확인중: 'Checking',
    '영업시간 확인 중': 'Checking opening hours',
    '{0:n}초': '{0}s',
    '{0:n}초 경과': '{0}s elapsed',
    '주차 가능': 'Parking available',
    '주차 불가': 'No parking',
    '{0:n}원': '₩{0}',
    '{0:n} ~ {1:n}원': '₩{0} – ₩{1}',
    '{0:n}원 이상': '₩{0} or more',
    '{0:n}원 이하': 'Up to ₩{0}',
    '일부만 확인됐어요': 'Only partly confirmed',
    '출처마다 정보가 달라요': 'Sources disagree',
    '오래된 정보일 수 있어요': 'This may be out of date',
    '미해결 후보:': 'Unresolved candidate:',
    '미해결 후보: {0}': 'Unresolved candidate: {0}',
    '가격·주차·운영 정보는 달라질 수 있으니 방문 전에 확인해 주세요.':
      'Prices, parking and hours can change, so check before you visit.',
    '주차·운영 정보는 달라질 수 있으니 방문 전에 확인해 주세요.':
      'Parking and hours can change, so check before you visit.',
    '확인된 정보부터 보여드려요. 일부 정보는 아직 부족해요.': "Here's what we've confirmed so far. Some details are still missing.",
    '추가 정보를 가져오지 못했어요. 저장한 장소 정보는 그대로 볼 수 있어요.':
      "Couldn't get more details. You can still see the saved place details.",
    '장소 정보를 확인하고 있어요.': 'Checking place details.',
    '상세 접기': 'Collapse details',
    '장소 소개': 'About this place',
    '장소 키워드': 'Place keywords',
    '방문 전 정보 수집하는 중': 'Gathering details for your visit',
    '웹 정보 수집하는 중': 'Gathering details from the web',
    '정보 수집하는 중': 'Gathering details',

    // 영업시간
    월: 'Mon',
    화: 'Tue',
    수: 'Wed',
    목: 'Thu',
    금: 'Fri',
    토: 'Sat',
    일: 'Sun',
    요일: 'Day',
    휴무: 'Closed',
    '24시간': 'Open 24 hours',
    휴게: 'Break',
    '(+1일)': '(+1 day)',
    // 오늘 영업시간 앞에 붙는 요일. 영어는 괄호 앞을 띄운다
    '오늘(월)': 'Today (Mon)',
    '오늘(화)': 'Today (Tue)',
    '오늘(수)': 'Today (Wed)',
    '오늘(목)': 'Today (Thu)',
    '오늘(금)': 'Today (Fri)',
    '오늘(토)': 'Today (Sat)',
    '오늘(일)': 'Today (Sun)',
    '예외 일정 있음': 'Special hours planned',
    '웹 출처의 영업시간 · 게시일 {0} (조사 자료 중 최신)':
      'Opening hours from a web source · Published {0} (the latest among the sources)',
    '웹 출처의 영업시간 · 게시일 확인 안 됨': 'Opening hours from a web source · Publication date unknown',
    '카카오맵에서 수집한 영업시간': 'Opening hours collected from KakaoMap',
    '저장된 조사 결과이며 현재 영업시간과 다를 수 있어요.':
      'This is a saved research result and may differ from the current opening hours.',
    '게시글에서 언급한 영업시간': 'Opening hours mentioned in the post',
    '게시글에 언급된 영업시간이에요. 최신 정보가 아닐 수 있으니 방문 전에 매장에 직접 확인해 주세요.':
      'These are the opening hours mentioned in the post. They may be out of date, so check with the place before you visit.',
    '영업시간 접기': 'Collapse opening hours',
    '영업시간 전체 보기': 'View all opening hours',
    '운영시간 상세': 'Opening hours details',
    '운영시간 닫기': 'Close opening hours',

    // 메뉴·가격·주차 시트
    '메뉴 정보 접기': 'Collapse menu',
    '메뉴 정보 펼치기': 'Expand menu',
    '가격 정보 접기': 'Collapse prices',
    '가격 정보 펼치기': 'Expand prices',
    '주차 정보 접기': 'Collapse parking',
    '주차 정보 펼치기': 'Expand parking',
    '대표 메뉴 상세': 'Featured menu details',
    '대표 메뉴 닫기': 'Close featured menu',
    '메뉴·가격': 'Menu and prices',
    '주차 안내': 'Parking information',
    메뉴명: 'Menu item',
    '가격은 달라질 수 있으니 방문 전에 확인해 주세요.': 'Prices can change, so check before you visit.',
    '주차 안내는 방문 전에 확인해 주세요.': 'Check the parking information before you visit.',
    '게시글과 웹 출처에서 확인한 메뉴예요.': 'These menu items were found in the post and web sources.',

    // 게시글 속 정보
    '장소 메모': 'Place note',
    '게시글 속 이곳': 'This place in the post',
    '게시글 요약': 'Post summary',
    '게시글에서 찾은 장소 정보': 'Place details found in the post',
    '이 게시글에서 확인된 장소별 설명이 없어요.': "This post has no description for this place.",

    // 웹에서 찾은 정보
    '웹에서 찾은 정보': 'Found on the web',
    '웹 출처에서 찾은 정보': 'Found in web sources',
    '장소 설명': 'Place description',
    'AI 검색 중': 'AI is searching',
    'AI가 장소 정보를 확인하고 있어요': 'AI is checking the place details',
    '웹 조사 실패': 'Web research failed',
    '출처 요약': 'Source summary',
    '웹 정보 확인 중': 'Checking web details',
    '영업시간과 웹 근거를 확인하는 중이에요.': 'Checking opening hours and web sources.',
    '카카오맵 영업시간과 웹 정보를 찾는 중이에요.': 'Looking for KakaoMap opening hours and web details.',
    '정보 확인이 평소보다 오래 걸리고 있어요': 'Checking is taking longer than usual',
    '자동 확인은 멈췄어요. 잠시 후 다시 열어 주세요.': 'Automatic checking has stopped. Open this again in a moment.',
    '일부 웹 정보만 확인했어요': 'Only some web details were confirmed',
    '확인된 정보와 저장된 게시글 정보만 표시하고 있어요.': 'Showing only the confirmed details and the saved post details.',
    '웹 정보를 가져오지 못했어요': "Couldn't get web details",
    '저장된 카드와 게시글 정보는 그대로 볼 수 있어요.': 'You can still see the saved card and post details.',
    '웹 근거 확인에 실패했어요.': 'Checking web sources failed.',
    '확인된 카드와 게시글 정보만 표시하고 있어요.': 'Showing only the confirmed card and post details.',
    '저장된 카드 정보를 보여드려요': 'Showing the saved card details',
    '웹에서 확인한 정보는 아직 없어요.': 'Nothing has been confirmed on the web yet.',
    '웹 출처에서 표시할 정보를 찾지 못했어요.': "Couldn't find anything to show from web sources.",
    '웹 출처의 소개·후기를 모았어요.\n운영 정보는 방문 전에 확인해 주세요.':
      'These are descriptions and reviews from web sources.\nCheck opening details before you visit.',
    '웹 출처의 소개·후기를 모았어요. 가격·주차·운영 정보는 달라질 수 있으니 방문 전에 확인해 주세요.':
      'These are descriptions and reviews from web sources. Prices, parking and hours can change, so check before you visit.',
    '출처 간 차이가 있어요. 방문 전에 확인해 주세요.': 'Sources differ. Check before you visit.',
    '일부 자료를 확인하지 못했어요.': "Some sources couldn't be checked.",

    // 정보 출처
    '정보 출처': 'Sources',
    '정보 출처 접기': 'Collapse sources',
    '정보 출처 펼치기': 'Expand sources',
    '참고 항목:': 'Used for:',
    '최근 확인일: {0}': 'Last checked: {0}',
    '네이버 장소 정보': 'Naver place information',
    '네이버 블로그': 'Naver Blog',
    티스토리: 'Tistory',
    '웹 자료': 'Web page',
    '웹 출처': 'Web source',
    '웹 출처 {0:n}': 'Web source {0}',
    '카카오맵 출처': 'KakaoMap source',
    '카카오맵 출처 {0:n}': 'KakaoMap source {0}',

    // 사진
    '사진 갤러리': 'Photo gallery',
    '다음 장소 사진': 'Next place photo',
    '이전 장소 사진': 'Previous place photo',
    '장소 사진 {0:n}': 'Place photo {0}',
    '장소 사진 {0:n}, 총 {1:n}장': 'Place photo {0} of {1}',
    '{0}, 총 {1:n}장 중 {2:n}번째': '{0:t}, {2} of {1}',

    // 정보 보강
    '추가로 가져온 정보나 사진이 없어요': 'No more details or photos were found',
    '정보 보강을 접수하지 못했어요. 잠시 후 다시 시도해 주세요.':
      "Couldn't accept the request to add details. Please try again in a moment.",
    '장소 다시 확인하기': 'Check place again',
    '접수 중': 'Sending',
    '정보 보강 다시 시도': 'Retry adding details',
    '장소를 다시 확인한 뒤 저장해 주세요.': 'Check the place again, then save.',
    '지금은 추가 정보를 수집할 수 없어요.': "More details can't be gathered right now.",
    '최근 수집한 정보와 사진이에요.': 'These details and photos were gathered recently.',
    '정보와 사진을 확인하고 있어요.': 'Checking details and photos.',
    '새로고침을 완료하지 못했어요. 잠시 후 다시 시도해 주세요.': "Couldn't finish refreshing. Please try again in a moment.",
    '새로고침을 완료하지 못했어요.': "Couldn't finish refreshing.",
    '수집한 지 오래된 정보예요.': 'These details were gathered a while ago.',
    '새로고침 중': 'Refreshing',
    '정보 다시 불러오기': 'Reload details',

    // 내 방문
    '내 방문과 저장일': 'My visits and saved date',
    '내 발자국': 'My footprints',
    '내 발자국 {0:n}회': ([count = '']) => `My footprints: ${times(count)}`,
    '{0:n}회': ([count = '']) => times(count),
    '최근 방문': 'Last visit',
    '아직 발자국이 없어요': 'No footprints yet',
    '방문 기록을 불러오지 못했어요': "Couldn't load visit records",
    '방문 기록 확인 중': 'Checking visit records',
    '방문 횟수 다시 시도': 'Retry visit count',
    '방문 횟수 다시 불러오기': 'Reload visit count',
    '내 방문 횟수 미확인 · 다시 시도': 'My visit count unknown · Try again',
    '내 방문 횟수 확인 중': 'Checking my visit count',
    '내 방문 {0:n}회': ([count = '']) => `My visits: ${times(count)}`,
    '내 방문 {0}': 'My visits: {0:t}',

    // 방문 도장
    방문도장: 'Visit stamp',
    '방문 도장 찍기': 'Stamp a visit',
    '방문 도장 찍기, 오늘 방문 완료': 'Stamp a visit, visited today',
    '방문 기록 확인': 'Check visit record',
    '기록 중': 'Recording',
    '기록 확인': 'Check record',
    '✓ 오늘 방문 완료': '✓ Visited today',
    '하루 한 번, 장소에서 200m 이내에서 기록할 수 있어요.': 'You can record once a day, within 200 m of the place.',
    '이 장소에 방문 도장을 찍을까요?': 'Stamp a visit to this place?',
    '하루 한 번 · 장소에서 200m 이내': 'Once a day · Within 200 m of the place',
    '도장 찍기': 'Stamp',
    '방문 기록을 불러오지 못했어요 · 다시 확인': "Couldn't load visit records · Check again",
    '설정으로 가기': 'Go to settings',
    '방문 도장을 찍으려면 앱에서 위치 사용을 켜 주세요.': 'Turn on location access in the app to stamp a visit.',
    '방문 도장을 찍으려면 위치 권한이 필요해요.': 'Location permission is needed to stamp a visit.',
    '현재 위치를 다시 확인해 주세요.': 'Check your current location again.',
    '위치가 정확하지 않아요. 정확한 위치를 켜고 다시 시도해 주세요.':
      "Your location isn't precise. Turn on precise location and try again.",
    '오늘은 이미 방문 도장을 찍었어요.': "You've already stamped a visit today.",
    '장소에서 200m 이내에서 방문 도장을 찍을 수 있어요.': 'You can stamp a visit within 200 m of the place.',
    '위치 확인이 가능한 최신 앱에서 방문 도장을 찍어 주세요.':
      'Stamp a visit with the latest app, which can check your location.',
    '이 장소의 위치를 확인할 수 없어 도장을 찍을 수 없어요.': "This place's location can't be checked, so it can't be stamped.",
    '권한 확인을 마친 뒤 도장을 다시 눌러 주세요.': 'Finish the permission check, then tap the stamp again.',
    '방문 기록 결과를 확인하지 못했어요.': "Couldn't check the result of the visit record.",
    '설정을 열지 못했어요. 다시 시도해 주세요.': "Couldn't open settings. Please try again.",
    '방문 기록을 불러오지 못했어요. 다시 확인해 주세요.': "Couldn't load visit records. Please check again.",
    '지금은 방문 도장을 찍을 수 없어요. 잠시 후 다시 확인해 주세요.':
      "Visits can't be stamped right now. Please check again in a moment.",
    '위치 확인 중': 'Checking location',
    '현재 위치를 확인하지 못했어요. 다시 시도해 주세요.': "Couldn't check your current location. Please try again.",
    '방문 기록 중': 'Recording visit',
    '방문 기록을 확인했어요': 'Visit record checked',
    '방문을 기록했어요': 'Visit recorded',
    '방문을 기록하지 못했어요. 다시 확인해 주세요.': "Couldn't record the visit. Please check again.",

    // 직접 기록하는 방문
    '방문 완료': 'Visited',
    '방문 완료 기록하기': 'Record a visit',
    '같은 요청으로 방문 기록 확인': 'Check visit record with the same request',
    '방문을 완료했나요?': 'Did you visit?',
    '직접 기록한 방문이며 GPS 인증은 아니에요. 직접 입력한 장소도 기록할 수 있고, 보상은 카카오 장소만 대상이에요.':
      "This is a visit you record yourself, not a GPS check. You can also record places you added manually, but only Kakao places earn rewards.",
    '방문 기록 결과가 미확인이에요. 같은 요청으로 다시 확인해 주세요.':
      "The result of the visit record is unknown. Check again with the same request.",
    '방문 기록 요청을 준비하지 못했어요.': "Couldn't prepare the visit record request.",
    '직접 기록한 방문이에요. GPS 인증은 아니에요. 카카오 장소의 첫 방문 보상은 탐험에서 확인해 주세요.':
      "This is a visit you recorded yourself, not a GPS check. See the first-visit reward for Kakao places in Explore.",
    '이미 사용된 요청이에요. 방문 여부를 확인한 뒤 새로 기록해 주세요.':
      'This request was already used. Check whether you visited, then record again.',
    '방문을 기록하지 못했어요. 장소와 방문 횟수를 다시 확인해 주세요.':
      "Couldn't record the visit. Check the place and the visit count again.",

    // 하단 동작
    '원본 보기': 'View original',
    길찾기: 'Directions',
    '네이버 지도 보기': 'View Naver Map',
    '카카오맵 검색': 'Search KakaoMap',
    '캘린더 추가': 'Add to calendar',
    '링크를 열지 못했어요.': "Couldn't open the link.",
    '직접 저장한 카드라 원본이 없어요.': 'You saved this card yourself, so it has no original post.',
    '개발 예정입니다.': 'Coming soon.',
  },
  excluded: {
    // 자리 값이 요일 일곱 개뿐인 조합식
    '오늘({0})': '자리 값이 요일 일곱 개뿐이라 완성 문구를 entries에 적었다',
    '검증 데이터 연결 실패': DEV_PREVIEW,
    '검증 데이터 로딩': DEV_PREVIEW,
    '전체 상세': DEV_PREVIEW,
    '지도 상세': DEV_PREVIEW,
    '연결 중': DEV_PREVIEW,
    '지도 상세 열기/닫기': DEV_PREVIEW,
    '이미지 owner API 조회 실패': DEV_PREVIEW,
  },
};
