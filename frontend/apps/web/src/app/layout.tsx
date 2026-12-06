import type { Metadata } from 'next';
import './globals.css';

import { AppShell } from '@/components/layout/app-shell';
import { Providers } from './providers';

/**
 * PP-108 R25. 한국어 document metadata와 skip link를 제공합니다.
 */
export const metadata: Metadata = {
  title: 'PinPop',
  description: '저장한 장소와 이벤트를 실제 방문으로 이어주는 PinPop',
};

export default function RootLayout({
  children,
}: Readonly<{
  children: React.ReactNode;
}>) {
  return (
    <html lang="ko" className="h-full antialiased">
      <body className="flex min-h-full flex-col bg-[var(--pp-color-canvas)]">
        <a
          href="#main-content"
          className="sr-only focus:not-sr-only focus:absolute focus:left-2 focus:top-2 focus:z-20 focus:rounded-[var(--pp-radius-sm)] focus:bg-[var(--pp-color-surface)] focus:px-3 focus:py-2 focus:outline-2 focus:outline-offset-2 focus:outline-[var(--pp-color-focus-ring)]"
        >
          본문으로 건너뛰기
        </a>
        <Providers>
          <AppShell>{children}</AppShell>
        </Providers>
      </body>
    </html>
  );
}
