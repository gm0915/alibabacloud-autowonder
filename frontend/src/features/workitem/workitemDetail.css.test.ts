import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

// vitest 桩掉 CSS 导入且 jsdom 不做层叠计算，按钮层级只能在磁盘文本上校验。
const here = dirname(fileURLToPath(import.meta.url));
const css = readFileSync(resolve(here, 'workitemDetail.css'), 'utf8');
const previewRule = css.match(/html \.aw-doc-op-preview\.ant-btn\s*\{([^}]*)\}/)?.[1] ?? '';
const dangerRule = css.match(/html \.aw-doc-op-danger\.ant-btn\s*\{([^}]*)\}/)?.[1] ?? '';
const dangerHoverRule = css.match(/html \.aw-doc-op-danger\.ant-btn:not\(:disabled\):hover[^{]*\{([^}]*)\}/)?.[1] ?? '';
const dropzoneRule = css.match(/\.aw-req-dropzone\s*\{([^}]*)\}/)?.[1] ?? '';
const attachmentScrollRule = css.match(/\.aw-attachment-scroll\s*\{([^}]*)\}/)?.[1] ?? '';
const cardSource = readFileSync(resolve(here, 'components/RequirementDocumentsCard.tsx'), 'utf8');
const commentSource = readFileSync(resolve(here, 'components/CommentInput.tsx'), 'utf8');

describe('workitemDetail.css 需求文档操作层级', () => {
  it('预览仍是可读文字按钮，不抢主操作权重', () => {
    expect(cardSource).toContain('aw-doc-op aw-doc-op-preview');
    expect(previewRule).toContain('color: var(--aw-text-2)');
    expect(previewRule).not.toContain('background: var(--aw-primary');
  });

  it('删除在静止态即呈现危险色，悬停叠加危险弱底', () => {
    expect(cardSource).toContain('aw-doc-op aw-doc-op-danger');
    expect(dangerRule).toContain('color: var(--aw-error-deep)');
    expect(dangerHoverRule).toContain('background: var(--aw-error-bg)');
  });

  it('需求与设计附件列表固定高度滚动，不随附件数量撑破页面', () => {
    expect(dropzoneRule).toContain('max-height: 320px');
    expect(dropzoneRule).toContain('overflow-y: auto');
  });

  it('评论附件面板复用统一的 160px 滚动样式', () => {
    expect(attachmentScrollRule).toContain('max-height: 160px');
    expect(attachmentScrollRule).toContain('overflow-y: auto');
    expect(commentSource).toContain('aw-attachment-scroll');
    expect(commentSource).not.toContain('maxHeight: 160');
  });
});