// Test-only rendering adapter. Requests, parsers, controllers and responses are unchanged.
export * from 'react-native-web';
import {AccessibilityInfo as webAccessibilityInfo} from 'react-native-web';
export const TurboModuleRegistry = {get(name) {if (name === 'RNSkiaModule') return null; throw new Error('Unexpected native module in browser preview');}, getEnforcing() {throw new Error('Native module unavailable in browser preview');}};
export const findNodeHandle = target => target instanceof HTMLElement ? target : null;
export const AccessibilityInfo = {...webAccessibilityInfo, setAccessibilityFocus(target) {if (target instanceof HTMLElement) target.focus({preventScroll: true});}};

import React, {forwardRef, useEffect, useMemo, useRef} from 'react';
import {ScrollView as WebScrollView} from 'react-native-web';
import events from './gallery-events.cjs';
// RN-web does not produce Native momentum-end. Do not inject selection or coordinates.
export const ScrollView = forwardRef(function PreviewScrollView(props, ref) {
 const latest = useRef(props); latest.current = props;
 const bridge = useMemo(() => events.createScrollSettler(event => latest.current.onMomentumScrollEnd?.(event)), []);
 useEffect(() => () => bridge.dispose(), [bridge]);
 return React.createElement(WebScrollView, {...props, ref, onMomentumScrollEnd: undefined,
  onScroll: event => {props.onScroll?.(event); if(props.horizontal && props.onMomentumScrollEnd) bridge.observe(event);}, scrollEventThrottle: 16});
});
