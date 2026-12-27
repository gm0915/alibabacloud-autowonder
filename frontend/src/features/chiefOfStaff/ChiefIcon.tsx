import { useId } from 'react';

export function ChiefIcon({ size = 24 }: { size?: number }) {
  const gradientId = useId();
  return <svg className="aw-chief-icon" width={size} height={size} viewBox="0 0 24 24" aria-hidden="true" focusable="false">
    <defs>
      <linearGradient id={gradientId} x1="4" y1="2" x2="20" y2="22" gradientUnits="userSpaceOnUse">
        <stop stopColor="#00d8df" />
        <stop offset=".28" stopColor="#2988ff" />
        <stop offset=".5" stopColor="#8145ef" />
        <stop offset=".73" stopColor="#ec309f" />
        <stop offset="1" stopColor="#ff9719" />
      </linearGradient>
    </defs>
    <path d="M8 3h8a6 6 0 0 1 6 6v3a6 6 0 0 1-4 5.66L19 21l-5-3H8a6 6 0 0 1-6-6V9a6 6 0 0 1 6-6Z"
      fill="white" stroke={`url(#${gradientId})`} strokeWidth="2.6" strokeLinejoin="round" />
    <path d="M8.5 9v3m7-3v3" fill="none" stroke="#142141" strokeWidth="2.5" strokeLinecap="round" />
  </svg>;
}
