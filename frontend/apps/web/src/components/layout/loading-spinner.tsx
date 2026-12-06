export function LoadingSpinner({ size = 'large' }: { readonly size?: 'small' | 'large' }) {
  return (
    <span
      aria-hidden="true"
      className={`${size === 'large' ? 'h-10 w-10 border-4' : 'size-6 border-2'} animate-spin rounded-full border-[var(--pp-color-border-subtle)] border-t-[var(--pp-color-primary)]`}
    />
  );
}
