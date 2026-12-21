import React from 'react';
import ReactDOM from 'react-dom/client';
import { App } from './app/App';
import { ContentErrorBoundary } from './shared/components/ContentErrorBoundary';
import { LocaleProvider } from './shared/i18n/LocaleProvider';
import { useAuthStore } from './shared/auth/store';
import { restoreMissingUserProfile } from './shared/api/client';
import { shouldThinScrollbars } from './shared/theme/appearance';

// Windows 非 Edge 的滚动条为非浮层常驻宽条；首屏渲染前打标记，由 crystal.css 收细，避免首屏宽条跳动。
if (shouldThinScrollbars(navigator.userAgent)) {
  document.documentElement.dataset.scrollbar = 'thin';
}

const previewLocale = import.meta.env.DEV && ['/office-preview', '/office-demo'].includes(window.location.pathname) ? 'zh-CN' : undefined;

// 持久化会话可能停在「有令牌、缺 user」的半登录状态（刷新也不自愈），启动后补拉身份。
const repairMissingProfile = () => { void restoreMissingUserProfile(); };
if (useAuthStore.persist.hasHydrated()) repairMissingProfile();
else useAuthStore.persist.onFinishHydration(repairMissingProfile);

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <LocaleProvider guestLocale={previewLocale}>
      <ContentErrorBoundary>
        <App />
      </ContentErrorBoundary>
    </LocaleProvider>
  </React.StrictMode>,
);
