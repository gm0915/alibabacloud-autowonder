import type { ReactNode } from 'react';
import './stepPreview.css';

export interface PreviewCardProps {
  title: string;
  sum?: string;
  children: ReactNode;
}

export function PreviewCard({ title, sum, children }: PreviewCardProps) {
  return (
    <div className="aw-step-preview">
      <div className="aw-sp-head">
        <span className="aw-sp-title">{title}</span>
        {sum ? <span className="aw-sp-sum">{sum}</span> : null}
      </div>
      {children}
    </div>
  );
}
