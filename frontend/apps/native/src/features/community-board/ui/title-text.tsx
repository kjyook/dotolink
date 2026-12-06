import { Text as NativeText, type TextProps } from 'react-native';
import { translateChildren } from '../../../components/ui/localization';
import { useTitleFont } from './theme';

/**
 * Jua board titles. The app Text always resolves a KakaoOTF face, so titles use the platform Text with the runtime Jua face
 * (bold app font while Jua loads).
 * 공통 `Text`와 같이 UI 문구를 표시 언어로 바꾼다. 글 제목 같은 콘텐츠를 그릴 때는 `translate={false}`를 준다.
 */
export function TitleText({ style, translate = true, children, ...props }: TextProps & { readonly translate?: boolean }) {
  const font = useTitleFont();
  return <NativeText {...props} style={[style, font]}>{translate ? translateChildren(children) : children}</NativeText>;
}
