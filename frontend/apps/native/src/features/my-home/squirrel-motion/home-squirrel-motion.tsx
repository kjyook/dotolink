import type { ComponentType, ReactNode } from 'react';
import { Component, useEffect, useState, type ErrorInfo } from 'react';
import { AppState, TurboModuleRegistry, type TurboModule } from 'react-native';
import type { MyHomeSelection } from '@pinpop/shared/my-home-customization';
import type { TextureSource } from './texture-loader';

export interface HomeSquirrelMotionProps {
  readonly source: TextureSource;
  readonly outfitId: MyHomeSelection['outfitId'];
  readonly interactionEpoch: number;
  readonly tickleEpoch?: number;
  readonly fallback: ReactNode;
}
let renderer: ComponentType<HomeSquirrelMotionProps> | null | undefined;
function getRenderer() {
  if (renderer === undefined) {
    try {
      // Metro reports failed module factories before an outer require catch.
      // Check/install the optional capability before evaluating Skia's factory.
      const native = TurboModuleRegistry.get<TurboModule & { install(): boolean }>('RNSkiaModule');
      if (!native) return (renderer = null);
      const globals = globalThis as typeof globalThis & { SkiaApi?: unknown };
      if (!globals.SkiaApi && (!native.install() || !globals.SkiaApi)) return (renderer = null);
      renderer = require('./skia-squirrel').SkiaSquirrel as ComponentType<HomeSquirrelMotionProps>;
    } catch {
      renderer = null;
    }
  }
  return renderer;
}

class MotionBoundary extends Component<
  { children: ReactNode; fallback: ReactNode },
  { failed: boolean }
> {
  state = { failed: false };
  static getDerivedStateFromError() {
    return { failed: true };
  }
  componentDidCatch(_error: Error, _info: ErrorInfo) {
    /* Decoration falls back without private telemetry. */
  }
  render() {
    return this.state.failed ? this.props.fallback : this.props.children;
  }
}

/** The optional module is loaded only for a visible, prepared home hero. */
export function HomeSquirrelMotion(props: HomeSquirrelMotionProps & { enabled: boolean }) {
  const [foreground, setForeground] = useState(AppState.currentState === 'active');
  useEffect(() => {
    const sub = AppState.addEventListener('change', (state) => setForeground(state === 'active'));
    setForeground(AppState.currentState === 'active');
    return () => sub.remove();
  }, []);
  if (!props.enabled || !foreground) return props.fallback;
  const Renderer = getRenderer();
  return Renderer ? (
    <MotionBoundary fallback={props.fallback}>
      <Renderer {...props} />
    </MotionBoundary>
  ) : (
    props.fallback
  );
}
