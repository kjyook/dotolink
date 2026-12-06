import { useRef } from 'react';
import { View } from 'react-native';
import { FloatingIconButton } from '../../components/ui/floating-icon-button';
import { translateText } from '../../components/ui/localization';

export function AnnouncementsButton({onOpen}: {readonly onOpen: (entry: View | null) => void}) {
  const entry = useRef<View | null>(null);
  return (
    <FloatingIconButton
      icon="megaphone"
      ref={entry}
      accessibilityLabel={translateText('공지사항')}
      onPress={() => onOpen(entry.current)}
    />
  );
}
