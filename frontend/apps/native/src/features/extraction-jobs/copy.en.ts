import { plural, type EnglishCopy } from '../../components/ui/localization';

/**
 * `extraction-jobs`의 영어 표시 사전. 형식과 사용법은 `components/ui/localization/runtime.ts`를 따른다.
 * Shared `extraction-job`이 만든 자동 저장 문구도 이 사전이 가진다.
 */
export const englishCopy: EnglishCopy = {
  owner: 'extraction-jobs',
  status: 'complete',
  entries: {
    // 완료 배너
    '장소를 직접 찾아 저장하세요': 'Find and save the place yourself',
    '장소 후보를 선택하고 저장하세요': 'Select place candidates and save',
    '공유한 링크의 장소를 직접 찾는 화면으로 이동합니다.':
      'Opens the screen where you search for the place from your shared link.',
    '공유한 링크의 장소 후보 선택 화면으로 이동합니다.':
      'Opens place candidate selection for your shared link.',
    '공유한 링크가 기다리고 있어요': 'Your shared link is waiting',
    '{0}. 장소 선택하기': '{0:t}. Select places',
    '누르면 장소 후보 선택 화면으로 이동합니다. 위로 쓸어 배너를 닫을 수 있어요.':
      'Tap to open place candidate selection. Swipe up to dismiss the banner.',
    '추출 완료 배너 닫기': 'Dismiss extraction complete banner',
    '추출 완료': 'Extraction complete',
    '지금 장소 선택하기 →': 'Select places now →',

    // 실패 복구
    '연령 제한으로 게시물 사진을 읽을 수 없어요.': "We can't read the photos in this age-restricted post.",
    '다른 공개 게시물 링크로 시도해 주세요.': 'Try sharing a different public post.',
    '정확한 장소를 찾지 못했어요. 직접 찾기로 장소를 찾아 저장해주세요.':
      "We couldn't find the exact place. Search for it manually and save it.",
    '정확한 장소를 찾지 못했어요.': "We couldn't find the exact place.",
    '직접 찾기로 장소를 찾아 저장해주세요.': 'Search for it manually and save it.',
    '현재 직접 찾기를 사용할 수 없어요. 진행 중인 저장을 확인한 뒤 다시 시도해 주세요.':
      "Manual search isn't available right now. Check the save in progress and try again.",

    // 홈의 추출 상태
    '추출 완료 {0:n}건': ([n = '']) => `${n} ${plural(n, 'extraction', 'extractions')} complete`,
    '추출 진행 중 {0:n}건': ([n = '']) => `${n} ${plural(n, 'extraction', 'extractions')} in progress`,
    '확인 필요 {0:n}건': ([n = '']) => `${n} ${plural(n, 'needs', 'need')} review`,
    '추출 상태 갱신 중': 'Updating extraction status',
    '결과 보기': 'View results',
    '알림 닫기': 'Close notifications',
    '추출 알림, 읽지 않은 알림 {0:n}개': 'Extraction notifications, {0} unread',

    // 작업 상태
    '추출 결과를 더 이상 이용할 수 없어요': 'The extraction results are no longer available',
    '자동 상태 확인이 끝났어요. 현재 상태를 다시 확인해 주세요':
      'Automatic status checks have ended. Check the current status again',
    '추출 진행 중이에요': 'Extraction in progress',
    '장소 후보 {0:n}개가 준비됐어요': ([n = '']) =>
      `${n} place ${plural(n, 'candidate is', 'candidates are')} ready`,
    '장소를 직접 찾아 저장할 수 있어요': 'You can find and save the place yourself',
    '장소 후보를 찾지 못했어요': "Couldn't find place candidates",
    '추출 결과의 보관 기간이 끝났어요': 'The retention period for these extraction results has ended',
    '장소 조회가 지연됐어요. 직접 찾아 저장할 수 있어요':
      'Place lookup is delayed. You can find and save the place yourself',
    '현재 추출 사용량이 가득 찼어요': 'Extraction is at capacity right now',
    '추출을 완료하지 못했어요': "Couldn't complete the extraction",
    '이 링크에서는 장소를 추출할 수 없어요': 'Places cannot be extracted from this link',
    '장소를 추출할 만큼 내용이 충분하지 않아요': 'There is too little content to extract places',
    '지금은 추출 기능을 이용할 수 없어요': 'Extraction is temporarily unavailable',
    '다른 링크를 공유해 주세요': 'Share a different link',

    // Shared가 만든 자동 저장 문구
    '이미 저장된 장소 {0:n}곳을 확인했어요.': ([n = '']) =>
      `Found ${n} ${plural(n, 'place', 'places')} you already saved.`,
    '장소가 {0:n}곳 저장되었어요.': ([n = '']) => `${n} ${plural(n, 'place', 'places')} saved.`,

    // 진행 화면
    '차례가 되면 바로 시작할게요': "We'll start as soon as it's your turn",
    '링크 속 단서를 모으고 있어요': 'Gathering clues from the link',
    '장소 정보를 정리하고 있어요': 'Organizing place details',
    '지도에서 위치를 맞추고 있어요': 'Matching locations on the map',
    '장소 후보가 준비됐어요': 'Place candidates are ready',
    '작업 상태를 확인해 주세요': 'Check the job status',
    '작업을 확인하고 있어요': 'Checking the job',
    '후보를 불러오는 중': 'Loading candidates',
    '이 결과는 표시할 수 없어요': "This result can't be shown",
    '잠시 확인을 멈췄어요': 'Checking is paused',
    '게시물에서 단서 모으기': 'Gather clues from the post',
    '장소 정보 정리하기': 'Organize place details',
    '지도에서 위치 확인하기': 'Check locations on the map',
    '장소 찾는 중': 'Finding places',
    '알림에서 다시 확인할 수 있어요.': 'You can check again from notifications.',
    '확인된 장소 후보를 가져오고 있어요.': 'Fetching the confirmed place candidates.',
    '게시물에서 장소를 찾을 단서를 살펴봐요.': 'Looking through the post for clues to places.',
    '찾은 단서를 장소 정보로 정리해요.': 'Turning the clues into place details.',
    '장소 후보와 위치를 확인해요.': 'Checking place candidates and locations.',
    '확인한 처리 상태를 알려드릴게요.': "We'll tell you the status we find.",
    '후보 다시 불러오기': 'Reload candidates',
    '완료되면 장소 후보 화면이 열려요.': 'The place candidates screen opens when this is done.',
    '나중에 알림에서 확인하기': 'Check later in notifications',

    // 알림 목록의 행
    '공유한 Instagram 링크': 'Shared Instagram link',
    '확인 불가': 'Unavailable',
    '링크를 다시 공유해 주세요': 'Share the link again',
    '상태 확인 필요': 'Status check needed',
    '작업 상태를 다시 확인해 주세요': 'Check the job status again',
    '자동 확인이 끝났어요. 새로고침으로 최신 상태를 확인할 수 있어요.':
      'Automatic checks have ended. Refresh to see the latest status.',
    '장소 후보 {0:n}개를 찾았어요': ([n = '']) => `Found ${n} place ${plural(n, 'candidate', 'candidates')}`,
    '장소 후보를 찾았어요': 'Found place candidates',
    '추출 중': 'Extracting',
    '공유한 링크에서 장소를 찾고 있어요': 'Finding places in your shared link',
    '앱을 나가도 작업은 계속 진행돼요': 'This keeps going even if you leave the app',
    '접수 완료': 'Received',
    '링크를 받았어요': 'We got your link',
    '순서가 되면 장소 추출을 시작할게요': "We'll start extracting places when it's your turn",
    '직접 찾아서 맞는 장소를 선택해 주세요': 'Search and select the right place yourself',
    '이전 추출 결과를 열 수 없어요. 링크를 다시 공유해 주세요':
      "Earlier extraction results can't be opened. Share the link again",
    '기간 만료': 'Expired',
    '결과 보관 기간이 끝났어요': 'The retention period for these results has ended',
    '다시 확인하려면 링크를 새로 공유해 주세요': 'Share the link again to check it',
    '게시글 정보는 남아 있어요. 장소를 직접 찾아 저장할 수 있어요':
      'The post details are still here. You can find and save the place yourself',
    '이 결과는 더 이상 확인할 수 없어요': 'This result is no longer available',
    '사용량이 초기화된 뒤 다시 시도해 주세요': 'Try again after the usage limit resets',
    방금: 'Just now',

    // 알림 화면
    이전: 'Earlier',
    알림: 'Notifications',
    '로그인하고 추출 소식을 확인하세요': 'Log in to see extraction updates',
    '읽음 처리 중': 'Marking as read',
    '읽음 완료': 'Marked as read',
    '목록 읽음': 'Mark list as read',
    '모두 읽음': 'Mark all as read',
    '읽음 처리에 실패했어요. 다시 시도해 주세요.': "Couldn't mark as read. Please try again.",
    '최신 알림을 불러오지 못했어요.': "Couldn't load the latest notifications.",
    '이 목록에는 소식이 없어요': 'Nothing in this list',
    '아직 알림이 없어요': 'No notifications yet',
    '링크를 공유하면 추출 과정과\n완료된 장소 후보를 여기에서 확인할 수 있어요.':
      'Share a link to follow extraction progress\nand see finished place candidates here.',
    '이전 알림을 더 확인할 수 있어요.': 'There are more earlier notifications.',
    '이전 알림 더 보기': 'More earlier notifications',
    '이전 추출 작업 더 보기': 'More earlier extractions',
    '알림을 모두 확인했어요': "You're all caught up",
    '알림 불러오는 중': 'Loading notifications',
    '읽지 않음,': 'Unread,',
    '직접 찾기로 저장할 수 있는지 현재 추출 상태를 확인합니다':
      'Checks the current extraction status to see whether you can save with manual search',
    '장소 후보 선택 화면으로 이동합니다': 'Opens place candidate selection',
    '추출을 다시 시도합니다': 'Retries the extraction',
    '장소 확인하기 →': 'Check places →',
    '장소 선택하기 →': 'Select places →',
    '다시 시도 →': 'Try again →',
    '상태 새로고침 →': 'Refresh status →',

    // 추출 알림 설정
    '추출 진행·완료 알림을 받고 있어요.': "You're getting extraction progress and completion notifications.",
    '알림 권한이 꺼져 있어요. iOS 설정에서 권한을 허용한 뒤 다시 시도해 주세요.':
      'Notification permission is off. Allow it in iOS Settings and try again.',
    '알림 설정을 완료하지 못했어요. 잠시 후 다시 시도해 주세요.':
      "Notification setup didn't finish. Please try again in a moment.",
    '앱을 닫아도 추출 진행과 완료 소식을 받을 수 있어요.':
      'Get extraction progress and completion updates even when the app is closed.',
    '추출 알림': 'Extraction notifications',
    '설정 중…': 'Setting up…',
    '추출 알림 끄기': 'Turn off extraction notifications',
    '추출 알림 받기': 'Turn on extraction notifications',

    // 공유 준비와 재시도
    '공유 기능을 준비하고 있어요': 'Getting sharing ready',
    '공유 준비를 마치지 못했어요': "Couldn't get sharing ready",
    '진단 코드 {0}': 'Diagnostic code {0}',
    '문의 시 진단 코드를 알려 주세요.': 'Please include the diagnostic code when you contact us.',
    '진단 코드 {0}. 문의 시 진단 코드를 알려 주세요.':
      'Diagnostic code {0}. Please include the diagnostic code when you contact us.',
    '다시 시도하지 못했어요. 잠시 후 다시 눌러 주세요.': "Couldn't retry. Tap again in a moment.",
    '다시 시도하지 못했어요. 네트워크를 확인해 주세요.': "Couldn't retry. Check your network.",
  },
};
