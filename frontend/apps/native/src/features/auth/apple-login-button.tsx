import { Pressable, StyleSheet, View } from 'react-native';
import { Text } from '../../components/ui';
import { appleLoginLogoSvg } from './apple-login-logo';
import { loginButtonStyles } from './login-button-styles';
import { translateText } from '../../components/ui/localization';

function AppleLogo() {
  const { SvgXml } = require('react-native-svg') as typeof import('react-native-svg');
  return <SvgXml xml={appleLoginLogoSvg} width={(24 / 44) * 56} height={56} />;
}

export default function NativeAppleLoginButton({
  disabled = false,
  onPress,
}: {
  readonly disabled?: boolean;
  readonly onPress: () => void;
}) {
  return (
    <Pressable
      cssInterop={false}
      accessibilityRole="button"
      accessibilityLabel={translateText('Apple로 계속하기')}
      accessibilityHint={translateText('Apple 인증 후 도토링크 가입 또는 로그인을 진행합니다.')}
      accessibilityState={{ disabled, busy: disabled }}
      disabled={disabled}
      style={({ pressed }) => [
        loginButtonStyles.button,
        styles.button,
        pressed && loginButtonStyles.pressed,
      ]}
      onPress={() => {
        if (!disabled) onPress();
      }}
    >
      <View
        accessible={false}
        accessibilityElementsHidden
        importantForAccessibility="no-hide-descendants"
        style={styles.logo}
      >
        <AppleLogo />
      </View>
      <Text style={[loginButtonStyles.label, styles.label]}>Apple로 계속하기</Text>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  button: { backgroundColor: '#000000' },
  label: { color: '#FFFFFF' },
  logo: { width: 20, height: 20, alignItems: 'center', justifyContent: 'center' },
});
