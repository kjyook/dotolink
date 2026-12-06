import type { EnglishCopy } from '../../components/ui/localization';

const ANDROID_ONLY = 'Android 전용 안내라 영어 모드(iOS)에서 표시되지 않는다';

/** `notification-education`의 영어 표시 사전. 형식과 사용법은 `components/ui/localization/runtime.ts`를 따른다. */
export const englishCopy: EnglishCopy = {
  owner: 'notification-education',
  status: 'complete',
  entries: {
    // 버튼
    설정하기: 'Set up',
    '알림 설정 확인 중': 'Checking notification settings',
    '알림을 사용할 수 없어요': "Notifications aren't available",
    '알림 켜기': 'Turn on notifications',
    '나중에 할게요': 'Maybe later',
    '안내 다시 보기': 'Show guide again',
    '공유 설정 안내 건너뛰기': 'Skip share setup guide',
    '알림 안내 닫기': 'Close notification guide',
    '공유 설정 닫기': 'Close share setup',

    // 공유 설정 안내
    '더 빠르게 저장해보세요': 'Save even faster',
    '공유 메뉴에 추가해 두면 더 빠르게 저장할 수 있어요.': 'Add Dotolink to your share menu to save faster.',
    '공유 메뉴를 왼쪽으로 밀어 더보기, 편집, 도토링크의 추가 버튼, 완료를 차례로 눌러 주세요.':
      'Swipe the share menu left, then tap More, Edit, the add button next to Dotolink, and Done.',
    '공유 메뉴를 열지 못했어요. 다시 시도해 주세요.': "Couldn't open the share menu. Please try again.",

    // 알림 안내
    '장소를 찾으면\n바로 알려드릴게요': "We'll let you know\nas soon as we find the places",
    '링크만 보내고 다른 일을 해도 괜찮아요.\n추출이 끝나면 푸시로 알려드려요.':
      "Send the link and carry on with your day.\nWe'll send a push notification when extraction is done.",
    '실제 알림이 아닌 미리보기 예시. {0}': 'Preview example, not a real notification. {0:t}',
    '장소를 추출하고 있어요.': 'Extracting places.',
    '추출이 완료됐어요. 장소 후보를 찾았어요.': 'Extraction is done. We found place candidates.',
    '이렇게 알려드려요': "Here's how we'll notify you",
    '공유한 링크의 추출 진행과 완료를 알림으로 확인할 수 있어요.':
      'Get notified about extraction progress and completion for links you share.',
    '알림은 설정에서 언제든 바꿀 수 있어요.': 'You can change notifications anytime in settings.',

    // 오류
    '현재 이 기기에서는 알림을 사용할 수 없어요.': "Notifications aren't available on this device right now.",
    '기기 설정에서 알림을 허용한 뒤 돌아와 주세요.': 'Allow notifications in your device settings, then come back.',
    '기기 알림 권한을 확인하지 못했어요. 다시 확인해 주세요.':
      "Couldn't check notification permission on this device. Please check again.",
    '설정을 완료하지 못했어요. 다시 시도해 주세요.': "Setup didn't finish. Please try again.",
  },
  excluded: {
    '갤럭시 공유 메뉴에서 즐겨찾기': ANDROID_ONLY,
    '1. 링크를 공유할 수 있는 앱에서 ‘공유’를 눌러요.': ANDROID_ONLY,
    '2. 아래 앱 줄을 왼쪽으로 끝까지 밀고 ‘더보기’를 눌러요.': ANDROID_ONLY,
    '3. 오른쪽 위 연필 아이콘을 눌러요.': ANDROID_ONLY,
    '4. 도토링크를 선택하고 ‘완료’를 눌러요. 이제 공유 메뉴에서 도토링크를 바로 찾을 수 있어요.': ANDROID_ONLY,
    '다른 Android 기기에서는 도토링크를 길게 눌러 ‘고정’ 메뉴가 보이면 선택해요. 고정 메뉴가 없으면 공유 목록에서 도토링크를 선택해 주세요.':
      ANDROID_ONLY,
  },
};
