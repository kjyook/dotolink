import {
  Platform,
  StyleSheet,
  Text as NativeText,
  type TextProps as NativeTextProps,
} from 'react-native';
import { resolveNativeKakaoOtfFamily } from '@pinpop/design-system/native';
import type { ColorTokenName, TextRole } from '@pinpop/design-system/tokens';

import { translateChildren } from './localization/translate-children';
import { createNativeTextStyle } from './styles';

export interface TextProps extends NativeTextProps {
  readonly color?: ColorTokenName;
  readonly textRole?: TextRole;
  /**
   * 기본값 `true`는 children을 UI 문구로 보고 표시 언어로 바꾼다. 장소 이름이나 사용자 입력 같은
   * 콘텐츠를 그릴 때는 `false`를 주어 원문 그대로 표시한다.
   */
  readonly translate?: boolean;
}

export function Text({
  children,
  color = 'contentPrimary',
  style,
  textRole = 'body',
  translate = true,
  ...props
}: TextProps) {
  const baseStyle = createNativeTextStyle(textRole, color);
  const requestedWeight = StyleSheet.flatten([baseStyle, style])?.fontWeight;
  const fontFamily = resolveNativeKakaoOtfFamily(
    Platform.OS === 'ios' ? 'ios' : 'android',
    requestedWeight,
  );

  return (
    <NativeText {...props} style={[baseStyle, style, { fontFamily }]}>
      {translate ? translateChildren(children) : children}
    </NativeText>
  );
}
