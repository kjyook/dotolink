import type { ElementType, HTMLAttributes, ReactNode } from 'react';
import type { SurfaceVariant } from '@pinpop/design-system/tokens';

interface SurfaceProps extends HTMLAttributes<HTMLElement> {
  readonly as?: ElementType;
  readonly children: ReactNode;
  readonly variant?: SurfaceVariant;
}

export function Surface({
  as: Component = 'div',
  children,
  className = '',
  variant = 'panel',
  ...props
}: SurfaceProps) {
  return (
    <Component
      {...props}
      className={`pp-surface pp-surface--${variant} ${className}`.trim()}
      data-pp-surface-variant={variant}
    >
      {children}
    </Component>
  );
}
