import { useState } from 'react';
import { Pressable } from 'react-native';
import { Text, type ButtonProps } from '../../components/ui';
import { createNativeButtonStyle } from '../../components/ui/styles';
import { translateText } from '../../components/ui/localization';

/**
 * Schedule / v5 button: shared semantic states with the flow's flat 52pt shape, or a 36pt pill when compact.
 * `label`은 UI 문구로 보고 번역한다. 장소 이름 같은 콘텐츠가 섞인 label은 부르는 쪽이 UI 조각만 번역해
 * 조립하고 `contentLabel`을 준다.
 */
export function CourseButton({ buttonRef, disabled = false, label, variant = 'primary',
  size = 'lg', accessibilityState, onPressIn, onPressOut, compact = false, contentLabel = false, ...props }: ButtonProps & {
  readonly compact?: boolean; readonly contentLabel?: boolean;
}) {
  const [pressed, setPressed] = useState(false);
  const style = createNativeButtonStyle(variant, size, disabled ? 'disabled' : pressed ? 'pressed' : 'default');
  return <Pressable {...props} ref={buttonRef} accessibilityRole="button"
    accessibilityLabel={props.accessibilityLabel ?? (contentLabel ? label : translateText(label))}
    accessibilityState={{ ...accessibilityState, disabled }} disabled={disabled}
    onPressIn={event => { setPressed(true); onPressIn?.(event); }}
    onPressOut={event => { setPressed(false); onPressOut?.(event); }}
    style={[style.container, compact
      ? { minHeight: 36, paddingVertical: 8, paddingHorizontal: 14, borderRadius: 999, borderWidth: 0 }
      : { minHeight: 52, paddingVertical: 12, borderRadius: 16, borderWidth: variant === 'secondary' ? 1 : 0 }]}>
    <Text style={[style.label, compact ? { fontSize: 13, lineHeight: 20 } : { fontSize: 16, lineHeight: 24 }, { textAlign: 'center' }]} translate={!contentLabel}>{label}</Text>
  </Pressable>;
}
