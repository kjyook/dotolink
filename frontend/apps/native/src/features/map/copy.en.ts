import { plural, type EnglishCopy } from '../../components/ui/localization';

const VALIDATION = '개발용 지도 검증 화면(`MapValidationScreen`)에만 표시된다. 개발 빌드에서 검증 화면을 고른 때만 열린다';
const V3_PREVIEW = '개발용 지도 검증 화면에서만 여는 V3 미리보기(`native-v3-cartography-preview.tsx`)의 문구다';
const UNUSED_SCENE = '`REGIONAL_SCENES`의 장면 이름이지만 화면에 그리는 곳이 없다. 버튼으로 그리는 장면은 서면과 동성로뿐이다';
const PREVIEW_STYLE = '개발용 fixture만 쓰는 미리보기 지도 스타일의 예시 이름이다';
const places = (count: string) => `${count} ${plural(count, 'place', 'places')}`;

/**
 * `map`의 영어 표시 사전. 형식과 사용법은 `components/ui/localization/runtime.ts`를 따른다.
 * Shared `map`의 지도 배경 안내와 Shared `place-resolution`의 후보 안내도 이 사전이 가진다.
 * 장소 이름·주소·키워드와 provider가 준 카테고리 원문은 콘텐츠라서 번역하지 않는다.
 * `map-validation-screen.tsx`는 제품 지도 홈과 개발용 검증 화면을 함께 담고 있어, 제품 지도 홈의
 * 문구는 번역하고 검증 화면의 문구는 제외 목록에 둔다.
 */
export const englishCopy: EnglishCopy = {
  owner: 'map',
  status: 'complete',
  entries: {
    '저장한 장소': 'Places saved',
    '추출 기록': 'Extraction history',
    '저장한 장소를 불러오지 못했어요.': 'Could not load saved places.',
    // 지도 홈
    '저장한 장소 지도': 'Map of saved places',
    '지도 준비 중': 'Preparing map',
    '지도를 불러오는 중': 'Loading map',
    '지도를 불러오지 못했습니다': "Couldn't load the map",
    '표시할 장소가 없습니다': 'No places to show',
    '장소가 추가되면 지도에서 확인할 수 있습니다.': "You'll see places on the map once you add them.",
    '저장한 장소를 불러오는 중': 'Loading saved places',
    '잠시 후 다시 불러와 주세요.': 'Please reload in a moment.',
    '저장한 장소 불러오기': 'Load saved places',
    '장소 불러오기': 'Load places',
    '로그인하면 저장한 장소를 지도에서 볼 수 있어요.': 'Log in to see your saved places on the map.',
    '이 장소는 지도에 표시할 수 없어요': "This place can't be shown on the map",
    '현재 위치를 확인할 수 없어요. 내 위치 버튼으로 다시 시도해 주세요.':
      "Can't check your current location. Try again with the My location button.",

    // 지도 상태. 화면 낭독기가 읽는 상태 안내로 쓰인다.
    '로컬 지도 준비 완료': 'Local map ready',
    'Synthetic POI 건물 3개를 inline GeoJSON으로 표시 중입니다.': 'Showing 3 synthetic POI buildings from inline GeoJSON.',
    '건물 영역 fallback': 'Building footprint fallback',
    '건물 영역 정보 없음': 'No building footprint',
    '표시 가능한 좌표 없음': 'No displayable coordinates',
    'POI anchor가 없어 지도에 표시하지 않았습니다.': "The POI has no anchor, so it isn't shown on the map.",
    '표시할 수 있는 POI가 없습니다.': 'There are no POIs to show.',
    '로컬 지도 준비 중': 'Preparing local map',
    'Repository-owned style과 fixture를 불러오고 있습니다.': 'Loading the repository-owned style and fixture.',
    '로컬 렌더러 오류': 'Local renderer error',
    '렌더러를 초기화한 뒤 다시 시도할 수 있습니다.': 'You can try again after the renderer resets.',
    '표시할 POI 없음': 'No POIs to show',
    '현재 local validation scenario에는 표시할 POI가 없습니다.': 'The current local validation scenario has no POIs to show.',
    '{0} 오류 세부 정보: {1}': '{0:t} Error details: {1:t}',
    '저장 장소 표시를 준비하지 못했습니다.': "Couldn't prepare the saved place markers.",
    '로컬 MapLibre 지도를 불러오지 못했습니다.': "Couldn't load the local MapLibre map.",
    'Local validation only · 실제 basemap이 아닌 repository-owned canvas와 synthetic fixture입니다.':
      'Local validation only · This is a repository-owned canvas with synthetic fixtures, not a real basemap.',

    // 지도 배경(Shared `map`)
    'MapTiler 설정이 없어 로컬 지도를 표시합니다.': 'MapTiler is not set up, so the local map is shown.',
    'Basemap 설정을 확인해 주세요. 로컬 지도를 표시합니다.': 'Check the basemap settings. Showing the local map.',
    'Native 실제 지도는 승인된 비디버그 Preview에서만 확인할 수 있습니다.':
      'The real Native map is available only in an approved non-debug preview.',
    '지도 배경을 불러오지 못해 로컬 지도로 전환했습니다.': "Couldn't load the map background, so we switched to the local map.",
    '지도 렌더러를 다시 시작하거나 로컬 지도를 사용할 수 있습니다.': 'You can restart the map renderer or use the local map.',
    'MapTiler 지도 배경을 불러오는 중입니다.': 'Loading the MapTiler map background.',
    'MapTiler 지도 배경을 표시하고 있습니다. 도입 검토용 임시 preview입니다.':
      'Showing the MapTiler map background. This is a temporary preview for evaluation.',
    '로컬 지도로 전환했습니다. 지도 배경을 다시 시도할 수 있습니다.': 'Switched to the local map. You can retry the map background.',
    '로컬 지도로 전환했습니다. 이번 세션에서는 지도 배경을 다시 시도할 수 없습니다.':
      "Switched to the local map. The map background can't be retried in this session.",
    '지도 배경 다시 시도': 'Retry map background',
    '로컬 지도 사용': 'Use local map',
    '서울 POI 건물 미리보기': 'Seoul POI building preview',
    'MapTiler basemap 위에 PinPop overlay를 표시합니다. 도입 검토용 임시 preview입니다.':
      'Showing the PinPop overlay on the MapTiler basemap. This is a temporary preview for evaluation.',
    '현재 scenario에는 표시할 POI가 없습니다.': 'The current scenario has no POIs to show.',
    '실패 상태 시뮬레이션과 재시도를 확인합니다.': 'Checks the simulated failure state and retry.',

    // 도토리 지도
    '도토리 지도': 'Acorn map',
    '제작된 지역에서 손그림 지도를 표시합니다. 다른 지역과 멀리 축소한 화면은 기본 지도로 표시합니다.':
      'Shows a hand-drawn map in the areas we have made. Other areas and far zoom levels use the standard map.',
    '도토리 지도 다시 준비': 'Prepare acorn map again',
    '검토 도시': 'Review cities',
    '검토 도시 이동': 'Go to a review city',
    서면: 'Seomyeon',
    동성로: 'Dongseong-ro',
    '서면 검토': 'Review Seomyeon',
    '동성로 검토': 'Review Dongseong-ro',

    // 내 위치
    '지도에서 내 위치 보기': 'See your location on the map',
    '지도를 보는 동안 내 위치를 다람쥐로 표시해요.\n위치는 저장하거나 전송하지 않아요.':
      "While you look at the map, a squirrel marks your location.\nYour location isn't saved or sent.",
    '위치 사용하기': 'Use location',
    '지도 계속 보기': 'Keep viewing map',
    '위치 권한이 꺼져 있어요': 'Location permission is off',
    '내 위치를 보고 싶다면 설정에서 허용해 주세요.\n저장한 장소와 지도는 계속 볼 수 있어요.':
      'To see your location, allow it in settings.\nYou can still see your saved places and the map.',
    '위치를 표시하지 않았어요': "Your location isn't shown",
    '저장한 장소와 지도는 계속 볼 수 있어요.\n내 위치 버튼으로 다시 선택할 수 있어요.':
      'You can still see your saved places and the map.\nYou can choose again with the My location button.',
    '안내 확인을 저장하지 못했어요. 위치 사용하기를 다시 눌러 주세요.':
      "Couldn't save your confirmation. Tap Use location again.",
    '현재 위치를 확인했어요.': 'Your current location was found.',
    '현재 위치를 확인할 수 없지만 지도와 찜한 장소는 계속 사용할 수 있어요.':
      "Your current location can't be found, but you can keep using the map and your favorite places.",
    '내 위치로 이동': 'Go to my location',
    '앱에서 위치 사용이 꺼져 있어요': 'Location access is off in the app',
    '내 위치와 도보 길찾기를 사용하려면 알림 및 권한에서 위치 사용을 켜 주세요.\n저장한 장소와 지도는 계속 볼 수 있어요.':
      'To use My location and walking directions, turn on location access in Notifications and permissions.\nYou can still see your saved places and the map.',
    '내 위치와 도보 길찾기를 사용하려면 알림 및 권한에서 위치 사용을 켜 주세요.\n{0}저장한 장소와 지도는 계속 볼 수 있어요.':
      'To use My location and walking directions, turn on location access in Notifications and permissions.\n{0:t}You can still see your saved places and the map.',
    '기기의 위치 사용도 허용되지 않아 기기 설정을 함께 확인해야 해요.':
      "Location isn't allowed on your device either, so check your device settings too.",
    '알림 및 권한 열기': 'Open Notifications and permissions',
    '내 위치를 보고 싶다면 기기 설정에서 위치 권한을 허용해 주세요.\n저장한 장소와 지도는 계속 볼 수 있어요.':
      'To see your location, allow location permission in your device settings.\nYou can still see your saved places and the map.',
    '위치 사용이 제한돼 있어요': 'Location access is restricted',
    '스크린 타임이나 기기 관리 설정에서 제한될 수 있어요. 앱 설정에서 변경할 수 없다면 해당 제한을 확인해 주세요.\n지도와 저장한 장소는 계속 볼 수 있어요.':
      "Screen Time or device management settings may restrict it. If you can't change it in app settings, check those restrictions.\nYou can still see the map and your saved places.",
    '기기 설정 확인': 'Check device settings',
    '기기의 위치 서비스가 꺼져 있어요': 'Location Services are off on your device',
    '설정 → 개인정보 보호 및 보안 → 위치 서비스에서 전체 위치 서비스를 켜 주세요.\n앱 설정만으로는 켤 수 없어요. 지도와 저장한 장소는 계속 볼 수 있어요.':
      "Turn on Location Services under Settings → Privacy & Security → Location Services.\nApp settings alone can't turn it on. You can still see the map and your saved places.",
    '앱 설정 확인': 'Check app settings',
    '위치 권한 상태를 확인하지 못했어요.': "Couldn't check the location permission status.",
    '기기 설정을 열지 못했어요. 다시 시도해 주세요.': "Couldn't open device settings. Please try again.",
    '설정을 열지 못했어요. 아래 버튼으로 다시 시도해 주세요.': "Couldn't open settings. Try again with the button below.",

    // 장소 검색
    '장소명이나 주소 검색': 'Search by place name or address',
    '장소명이나 주소로 찾아보세요': 'Search by place name or address',
    '장소 검색 열기': 'Open place search',
    '장소 검색 취소': 'Cancel place search',
    '장소 검색 결과': 'Place search results',
    '이전 검색 결과': 'Earlier search results',
    '검색 결과 닫기': 'Close search results',
    '다시 검색': 'Search again',
    '다시 검색하고 장소 선택': 'Search again and select a place',
    '다시 시도 가능': 'You can try again',
    ', 저장됨': ', saved',
    '장소 미리보기 닫기': 'Close place preview',
    저장하기: 'Save',
    '저장 확인': 'Check save',
    '이전 저장 결과 확인': 'Check earlier save result',
    '이전 저장 확인하기': 'Check earlier save',
    '저장 안내 닫기': 'Close save notice',
    '저장 결과를 확인하고 있어요.': 'Checking the save result.',
    '검색 요청이 많아요. 잠시 후 다시 시도해 주세요.': 'Too many search requests. Please try again in a moment.',
    '로그인 후 장소를 검색해 주세요.': 'Log in to search for places.',
    '검색을 불러오지 못했어요. 다시 검색해 주세요.': "Couldn't load the search. Please search again.",
    '검색 결과가 만료되었어요. 다시 검색해 주세요.': 'The search results expired. Please search again.',
    '저장 결과를 확인하지 못했어요. 같은 요청으로 확인해 주세요.':
      "Couldn't confirm the save result. Check with the same request.",
    '검색 결과에서 장소를 다시 선택해 주세요.': 'Select the place again from the search results.',
    '저장 요청을 준비하지 못했어요.': "Couldn't prepare the save request.",
    '보관함에 저장했어요.': 'Added to Saved.',
    '장소를 저장하지 못했어요. 다시 시도해 주세요.': "Couldn't save the place. Please try again.",
    '지역 확인 필요': 'Check the area',
    '층/호 확인 필요': 'Check the floor or unit',
    '원문과 층/호 다름': 'Floor or unit differs from the post',

    // 장소 요약과 최근 저장한 장소
    '장소 요약': 'Place summary',
    '상세 펼치기': 'Expand details',
    '장소 시트 닫기': 'Close place sheet',
    '내가 저장한 장소': 'Saved by me',
    '현재 위치에서 이 저장 장소까지의 도보 경로를 찾습니다.':
      'Finds a walking route from your current location to this saved place.',
    '장소 사진 {0:n}': 'Place photo {0}',
    '최근 저장한 장소': 'Recently saved places',
    '최근 저장한 장소 목록 높이': 'Recently saved places list height',
    펼침: 'Expanded',
    접힘: 'Collapsed',
    '저장한 장소 검색': 'Search saved places',
    '저장한 장소 검색어': 'Saved places search text',
    '검색한 장소가 없어요.': 'No places match your search.',
    '아직 저장한 장소가 없어요.': 'No saved places yet.',
    ', 목록에서만 표시': ', shown in the list only',
    // 시연용 지도 핀. 장소 이름 뒤에 붙는다.
    '찜한 장소': 'Picked place',
    '장소 후보를 확인합니다.': 'Shows the place candidate.',

    // 도보 길찾기
    '현재 위치로 도보 길찾기': 'Walking directions from your location',
    '현재 위치와 선택한 장소 위치는 경로 계산을 위해 도토링크 서버와 카카오맵에 전달됩니다.':
      'Your current location and the selected place are sent to the Dotolink server and KakaoMap to calculate the route.',
    '원격 지도를 사용 중이면 경로에 맞춰 바뀐 화면 영역의 지도 타일 등 리소스 요청을 지도 제공자가 받을 수 있습니다. 도토링크는 이 기능으로 현재 위치나 경로를 새로 저장하지 않으며, 외부 제공자의 보관 정책은 해당 제공자 정책을 따릅니다.':
      "If a remote map is in use, the map provider may receive requests for resources such as map tiles for the area shown along the route. Dotolink doesn't store your current location or route with this feature, and outside providers keep data under their own policies.",
    '안내 확인을 저장하지 못해 위치 권한을 요청하지 않았어요. 앱 저장 공간을 사용할 수 있는지 확인한 뒤 다시 시도해 주세요.':
      "Your confirmation couldn't be saved, so location permission wasn't requested. Check that the app can use storage and try again.",
    '확인하고 계속': 'Confirm and continue',
    '도보 경로': 'Walking route',
    '도보 길찾기 안내': 'Walking directions notice',
    '도보 길찾기 안내. {0}': 'Walking directions notice. {0:t}',
    '길찾기 종료': 'End directions',
    '현재 위치 확인 중': 'Checking current location',
    '도보 경로를 시작할 위치를 한 번 확인하고 있어요.': 'Checking once where the walking route starts.',
    '현재 위치 확인 중. 도보 경로를 시작할 위치를 한 번 확인하고 있어요.':
      'Checking current location. Checking once where the walking route starts.',
    '도보 경로 계산 중': 'Calculating walking route',
    '현재 위치에서 선택한 장소까지의 길을 찾고 있어요.': 'Finding the way from your current location to the selected place.',
    '도보 경로 계산 중. 현재 위치에서 선택한 장소까지의 길을 찾고 있어요.':
      'Calculating walking route. Finding the way from your current location to the selected place.',
    '약 0분': 'about 0 min',
    '약 {0:n}분': 'about {0} min',
    '약 {0:n}시간': 'about {0} hr',
    '약 {0:n}시간 {1:n}분': 'about {0} hr {1} min',
    '현재 도보 길찾기를 사용할 수 없어요. 기존 지도와 저장 장소는 그대로 볼 수 있습니다.':
      "Walking directions aren't available right now. You can still see the map and your saved places.",
    '현재 위치 권한이 필요해요. 기기 설정을 확인한 뒤 다시 시도해 주세요.':
      'Location permission is needed. Check your device settings and try again.',
    '현재 위치를 확인하지 못했어요. 위치 서비스를 확인한 뒤 다시 시도해 주세요.':
      "Couldn't check your current location. Check Location Services and try again.",
    '현재 위치 확인이 오래 걸리고 있어요. 준비되면 다시 시도해 주세요.':
      "Checking your current location is taking a while. Try again when it's ready.",
    '경로 계산이 오래 걸리고 있어요. 잠시 후 다시 시도해 주세요.': 'Calculating the route is taking a while. Please try again in a moment.',
    '네트워크 문제로 경로를 불러오지 못했어요.': "Couldn't load the route because of a network problem.",
    '경로 정보를 안전하게 확인하지 못했어요.': "Couldn't safely verify the route information.",
    '현재 위치에서 이 장소까지 안내할 도보 경로를 찾지 못했어요.':
      "Couldn't find a walking route from your current location to this place.",
    '선택한 저장 장소를 찾지 못해 경로를 만들 수 없어요.': "The selected saved place wasn't found, so a route can't be made.",
    '길찾기 요청이 많아요. 잠시 후 다시 시도해 주세요.': 'Too many directions requests. Please try again in a moment.',
    '현재 카카오맵 도보 길찾기를 사용할 수 없어요. 기존 지도와 저장 장소는 그대로 볼 수 있습니다.':
      "KakaoMap walking directions aren't available right now. You can still see the map and your saved places.",
    '경로 제공자가 잠시 응답하지 않아요. 잠시 후 다시 시도해 주세요.':
      "The route provider isn't responding right now. Please try again in a moment.",
    '도보 경로를 만들지 못했어요.': "Couldn't make a walking route.",
    '경로를 지도에 표시하지 못했어요. 기존 지도와 저장 장소는 계속 볼 수 있습니다.':
      "Couldn't show the route on the map. You can still see the map and your saved places.",
    '인증을 다시 확인하고 있어요.': 'Checking your sign-in again.',

    // 동선 지도
    '동선 지도, {0:n}곳': ([count = '']) => `Route map, ${places(count)}`,
    '동선 지도, {0}곳{1}': ([count = '', rest = '']) => `Route map, ${places(count)}${rest}`,
    ', 위치 없는 장소 {0:n}곳 제외': ', {0} without a location left out',
    '동선 지도, {0:n}곳, 위치 없는 장소 {1:n}곳 제외': ([count = '', skipped = '']) =>
      `Route map, ${places(count)}, ${skipped} without a location left out`,
    '위치 없는 장소 {0:n}곳은 지도에서 빠졌어요': ([count = '']) =>
      `${places(count)} without a location ${plural(count, 'was', 'were')} left off the map`,
  },
  excluded: {
    // 검증 화면의 선택지와 상태 표시
    '렌더러 다시 시작': VALIDATION,
    'Footprint {0}개 · Fallback marker {1}개': VALIDATION,
    '기존 상태 검증과 zero-network V3 actual renderer 중 확인할 화면을 선택하세요.': VALIDATION,
    'V3 지도 미리보기': VALIDATION,
    '현재 위치 다람쥐 미리보기': VALIDATION,
    '저장 장소 시트 미리보기': VALIDATION,
    '기존 Map Lab': VALIDATION,
    'zero-network session을 열 수 없어 V3 preview를 시작하지 않았습니다.': VALIDATION,
    // 검증 화면의 scenario 버튼
    '준비 완료': VALIDATION,
    '세 개의 건물 영역을 표시합니다.': VALIDATION,
    로딩: VALIDATION,
    '로컬 렌더러 준비 상태를 재현합니다.': VALIDATION,
    '빈 상태': VALIDATION,
    '표시할 POI가 없는 상태입니다.': VALIDATION,
    오류: VALIDATION,
    '로컬 렌더러 오류와 재시도를 확인합니다.': VALIDATION,
    '렌더러를 초기화하고 준비 상태로 복귀합니다.': VALIDATION,
    '건물 영역 없음': VALIDATION,
    '좌표 마커와 fallback 안내를 표시합니다.': VALIDATION,
    '좌표 없음': VALIDATION,
    '표시 가능한 좌표가 없는 상태입니다.': VALIDATION,
    // 검토 도시 목록에 이름만 있고 화면에는 그리지 않는 장면(버튼은 서면과 동성로 둘뿐이다)
    서울숲: UNUSED_SCENE,
    시청: UNUSED_SCENE,
    // 자리 값이 정해진 두 가지뿐인 조합식
    '{0} 검토': '자리 값이 `서면`과 `동성로` 둘뿐이라 완성 문구를 entries에 적었다',
    // V3 미리보기
    'PinPop 명소': V3_PREVIEW,
    'PinPop 역': V3_PREVIEW,
    '{0} · {1} · {2} · pan / zoom 가능': V3_PREVIEW,
    '사용자 승인 지도 renderer 준비 중': V3_PREVIEW,
    '사용자 승인 지도 미리보기': V3_PREVIEW,
    '로컬 fixture와 bundled asset만 사용합니다. Provider 요청과 실제 위치 요청은 만들지 않습니다.': V3_PREVIEW,
    'Map Lab으로 돌아가기': V3_PREVIEW,
    '기본 fixture': V3_PREVIEW,
    '선택 fixture': V3_PREVIEW,
    '진입 안내 fixture': V3_PREVIEW,
    '허용 · fix fixture': V3_PREVIEW,
    '허용 · no-fix fixture': V3_PREVIEW,
    '설정 필요 fixture': V3_PREVIEW,
    '위치 서비스 없음 fixture': V3_PREVIEW,
    '다람쥐 asset 실패 fixture': V3_PREVIEW,
    '다람쥐 장식만 OFF · 지도와 찜한 장소 유지': V3_PREVIEW,
    '이미지 실패 fallback 확인': V3_PREVIEW,
    '사용자 승인 이미지 또는 renderer를 확인하지 못해 기존 local 지도로 닫았습니다.': V3_PREVIEW,
    // 미리보기 지도 스타일의 예시 이름
    '민트 식당': PREVIEW_STYLE,
    '작은 가게': PREVIEW_STYLE,
    '주민 센터': PREVIEW_STYLE,
    '안심 병원': PREVIEW_STYLE,
    '초록 학교': PREVIEW_STYLE,
    산책길: PREVIEW_STYLE,
    동네: PREVIEW_STYLE,
    호수: PREVIEW_STYLE,
  },
};
