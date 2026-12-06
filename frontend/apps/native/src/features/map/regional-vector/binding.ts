import type { MapVisualStyleDocument } from '@pinpop/shared';
import type { RegionalBinding, RegionalMode } from './recipe';
import { createRegionalRecipe } from './recipe';
import type { NativeUserApprovedThemeLayer } from '../native-user-approved-theme-style';
import { DETAIL_SOURCE_ID } from './model';

// Request-local authority: never persist source URLs, payloads or credentials.
const bindings = new WeakMap<MapVisualStyleDocument, RegionalBinding>();
export function rememberRegionalBinding(style: MapVisualStyleDocument, binding: RegionalBinding) {
  bindings.set(
    style,
    Object.freeze({ sourceId: binding.sourceId, sourceLayers: [...binding.sourceLayers] }),
  );
}
export function regionalBinding(style: MapVisualStyleDocument | null | undefined) {
  return style ? bindings.get(style) : undefined;
}
export function prepareRegionalStyle(style: MapVisualStyleDocument, mode: RegionalMode) {
  if (mode === 'baseline') return { style, failure: null } as const;
  const binding = regionalBinding(style);
  if (!binding) return { style, failure: 'CAPABILITY_MISSING' } as const;
  if (
    !style.sources ||
    typeof style.sources !== 'object' ||
    Object.hasOwn(style.sources, DETAIL_SOURCE_ID) ||
    style.layers.some((layer) =>
      JSON.stringify([layer.id, layer.paint, layer.layout]).includes('dotolink-regional-'),
    )
  )
    return { style, failure: 'NAMESPACE_COLLISION' } as const;
  try {
    const layers = createRegionalRecipe(
      style.layers as unknown as NativeUserApprovedThemeLayer[],
      binding,
      mode,
      false,
      false,
    );
    return { style: { ...style, layers } as MapVisualStyleDocument, failure: null } as const;
  } catch {
    return { style, failure: 'NAMESPACE_COLLISION' } as const;
  }
}
