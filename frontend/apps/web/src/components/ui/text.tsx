import type { ElementType, HTMLAttributes, ReactNode } from 'react';
import type { TextRole } from '@pinpop/design-system/tokens';

interface TextProps extends HTMLAttributes<HTMLElement> {
  readonly as?: ElementType;
  readonly children: ReactNode;
  readonly textRole?: TextRole;
}

export function Text({
  as: Component = 'p',
  children,
  className = '',
  textRole = 'body',
  ...props
}: TextProps) {
  return (
    <Component
      {...props}
      className={`pp-text pp-text--${textRole} ${className}`.trim()}
      data-pp-text-role={textRole}
    >
      {children}
    </Component>
  );
}
