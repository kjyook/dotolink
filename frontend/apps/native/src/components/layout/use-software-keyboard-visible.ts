import { useEffect, useState } from 'react';
import { Keyboard } from 'react-native';

/**
 * PP-108 R15, R17. platform Keyboard show/hide event를 관찰하고 listener를 정리합니다.
 * keyboard dismiss, programmatic focus/blur와 keyboard 강제 open/close는 호출하지 않고
 * visibility만 읽습니다.
 */
export function useSoftwareKeyboardVisible(): boolean {
  const [visible, setVisible] = useState(false);

  useEffect(() => {
    const showSubscription = Keyboard.addListener('keyboardDidShow', () => setVisible(true));
    const hideSubscription = Keyboard.addListener('keyboardDidHide', () => setVisible(false));

    return () => {
      showSubscription.remove();
      hideSubscription.remove();
    };
  }, []);

  return visible;
}
