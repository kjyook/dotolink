import { useRef, useState, type ReactNode } from 'react';
import { Modal, Platform, StyleSheet, View, type ModalProps } from 'react-native';
import { getOnboardingSheetConfigurationView } from './education-sheet-configuration';

interface EducationModalProps extends ModalProps {
  readonly stage: 'share' | 'notification';
  readonly sheetHeight: number;
  readonly reducedMotion: boolean;
  readonly children: ReactNode;
}

/** UIKit presentation styles cannot change in place. Finish dismissing the share
 * modal before presenting the notification page-sheet, retaining outgoing content. */
export function EducationModal({
  stage,
  sheetHeight,
  reducedMotion,
  children,
  visible,
  onDismiss,
  onShow,
  ...props
}: EducationModalProps) {
  const [presentedStage, setPresentedStage] = useState<EducationModalProps['stage'] | null>(null);
  // An idle snapshot is not a native presentation. Only latch a stage when we
  // actually request it, otherwise first entry waits for a dismissal that cannot fire.
  const modalStage = presentedStage ?? stage;
  if (visible && presentedStage === null) setPresentedStage(stage);
  const ios = Platform.OS === 'ios';
  const sameStage = !ios || stage === modalStage;
  const shown = useRef(false);
  const [dismissing, setDismissing] = useState(false);
  const requested = visible && sameStage;
  if (ios && shown.current && !requested && !dismissing) setDismissing(true);
  const show = requested && !dismissing;
  const retainedContent = useRef(children);
  if (sameStage) retainedContent.current = children;
  const latest = useRef({ stage, visible, onDismiss, onShow });
  latest.current = { stage, visible, onDismiss, onShow };
  const nativeSheet = ios && modalStage === 'notification';
  const Configuration = nativeSheet ? getOnboardingSheetConfigurationView() : null;

  return (
    <Modal
      {...props}
      key={ios ? modalStage : 'education'}
      visible={show}
      transparent={!nativeSheet}
      presentationStyle={nativeSheet ? 'pageSheet' : 'overFullScreen'}
      animationType={reducedMotion ? 'none' : nativeSheet ? 'slide' : 'fade'}
      allowSwipeDismissal={false}
      onShow={(event) => {
        shown.current = true;
        const current = latest.current;
        if (show && current.visible && (!ios || current.stage === modalStage)) current.onShow?.(event);
      }}
      onDismiss={() => {
        const current = latest.current;
        shown.current = false;
        setDismissing(false);
        setPresentedStage(null);
        // A step handoff is not completion and must not restore map focus.
        if (!current.visible || current.stage === modalStage) current.onDismiss?.();
      }}
    >
      <View style={styles.fill} pointerEvents={show ? 'auto' : 'none'}>
        {Configuration ? (
          <Configuration
            sheetHeight={sheetHeight}
            style={styles.configuration}
            pointerEvents="none"
            accessibilityElementsHidden
          />
        ) : null}
        {retainedContent.current}
      </View>
    </Modal>
  );
}

const styles = StyleSheet.create({
  fill: { flex: 1 },
  configuration: { position: 'absolute', width: 1, height: 1 },
});
