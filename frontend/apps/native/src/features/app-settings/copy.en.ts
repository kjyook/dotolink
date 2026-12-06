import type { EnglishCopy } from '../../components/ui/localization';

/** `app-settings`의 영어 표시 사전. 형식과 사용법은 `components/ui/localization/runtime.ts`를 따른다. */
export const englishCopy: EnglishCopy = {
  owner: 'app-settings',
  status: 'complete',
  entries: {
    // 화면 머리말
    '이전 화면으로': 'Back to previous screen',
    '내게 맞게, 편안하게': 'Set it up your way',
    '알림과 위치 사용을 한곳에서 관리해요.': 'Manage notifications and location access in one place.',

    // 권한 상태
    허용됨: 'Allowed',
    '임시 허용': 'Allowed provisionally',
    '허용 안 됨': 'Not allowed',
    '아직 선택하지 않음': 'Not chosen yet',
    '아직 허용하지 않음': 'Not allowed yet',
    '이 기기에서 지원하지 않음': 'Not supported on this device',
    '사용 제한됨': 'Restricted',
    '기기의 위치 서비스 꺼짐': 'Location Services are off on this device',
    '확인할 수 없음': "Can't check",
    '확인 실패': 'Check failed',

    // 추출 알림
    '추출 진행·완료 알림': 'Extraction progress and completion notifications',
    '이 기기 또는 현재 앱에서 추출 알림을 지원하지 않아요.':
      "Extraction notifications aren't supported on this device or in this app.",
    '기기 설정에서 알림을 허용해 주세요.': 'Allow notifications in your device settings.',
    '알림 연결을 확인하고 있어요.': 'Checking notification setup.',
    '알림 연결을 완료하지 못했어요. 연결 상태를 확인하고 다시 시도해 주세요.':
      "Notification setup didn't finish. Check your connection and try again.",
    '알림은 허용돼 있어요. 기기 연결을 다시 확인하고 있어요.':
      'Notifications are allowed. Rechecking the device connection.',
    '앱을 닫아도 진행과 완료 소식을 받아요.': "You'll get progress and completion updates even when the app is closed.",
    '알림을 연결하면 앱을 닫아도 진행과 완료 소식을 받을 수 있어요.':
      'Set up notifications to get progress and completion updates even when the app is closed.',
    '{0}\n푸시 알림 없이도 추출 결과는 앱에서 확인할 수 있어요.':
      '{0:t}\nYou can still check extraction results in the app without push notifications.',
    '알림 연결 확인 중': 'Checking notification setup',
    '알림 연결하기': 'Set up notifications',
    '푸시 알림 권한': 'Push notification permission',
    '기기 설정에서 변경': 'Change in device settings',

    // 위치 권한
    '알림 및 권한, 위치 권한': 'Notifications and permissions, location permission',
    '위치 권한': 'Location permission',
    '내 위치 보기, 도보 길찾기와 방문 도장에 사용해요.\n위치 권한은 기기 설정에서 변경할 수 있어요.':
      'Used to show your location, give walking directions and stamp visits.\nYou can change location permission in your device settings.',
    '기기 위치 권한': 'Device location permission',
    '기기 설정의 개인정보 보호 및 보안 → 위치 서비스에서 전체 위치 서비스를 켜 주세요. 앱 설정만으로는 전체 위치 서비스를 켤 수 없어요.':
      "Turn on Location Services under Privacy & Security → Location Services in your device settings. App settings alone can't turn it on.",
    '스크린 타임이나 기기 관리 설정에서 위치 사용이 제한될 수 있어요. 앱 설정에서 변경할 수 없다면 해당 제한을 확인해 주세요.':
      "Screen Time or device management settings may restrict location access. If you can't change it in app settings, check those restrictions.",
    '위치 권한 허용하기': 'Allow location permission',
    '위치 권한 다시 확인': 'Recheck location permission',
    '위치 권한 · 기기 설정에서 변경': 'Location permission · Change in device settings',
    '위치 권한 · 기기 설정에서 확인': 'Location permission · Check in device settings',
    '위치 권한을 확인하거나 요청하지 못했어요. 위치 권한 버튼으로 다시 시도해 주세요.':
      "Couldn't check or request location permission. Try again with the location permission button.",
    '기기 설정을 열지 못했어요. 설정 열기 버튼으로 다시 시도해 주세요.':
      "Couldn't open device settings. Try again with the Open settings button.",
    '기기에서 허용한 위치 권한을 따라요.\n이 화면에서는 현재 위치를 가져오지 않아요.':
      "This follows the location permission allowed on your device.\nThis screen doesn't read your current location.",
  },
};
