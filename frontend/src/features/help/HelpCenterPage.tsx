import { MobileAccountHeading } from '@/features/auth/MobileAccountHeading';
import { MobileSettingsBack, SettingsEntries } from '@/shared/ui/MobileSettingsMenu';
import { useTranslation } from 'react-i18next';
import { useLocale } from '@/shared/i18n/LocaleProvider';
import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { useAppearance } from '@/shared/theme/AppearanceProvider';
import { Fragment, useEffect, useRef, useState, type CSSProperties, type ComponentPropsWithoutRef } from 'react';
import { Button, Input, theme } from 'antd';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { Link, Navigate, useLocation, useNavigate, useSearchParams } from 'react-router-dom';
import ReactMarkdown, { type ExtraProps } from 'react-markdown';
import remarkGfm from 'remark-gfm';
import { copyTextToClipboard } from '@/shared/lib/clipboard';
import { assembleHelpChapters, helpGroupStarts, helpImageSrc, helpImageStyle, remarkChapterLayout, remarkSectionIds, type HelpChapter } from './helpContent';
import './HelpCenterPage.css';

declare const __HELP_IMAGE_SIZES__: Record<string, { width: number; height: number } | undefined>;

// The two former guides used chapter prefixes and separate headings for related steps.
const designSections: Record<string, string> = {
  '#prd-iteration': '#principles',
  '#prd-source': '#principles',
  '#prd-roles': '#principles',
  '#prd-feedback': '#share',
  '#prd-entry-points': '#choose',
  '#prd-collaboration': '#usage',
  '#prd-guide': '#start',
  '#prd-setup': '#frontend',
  '#prd-design': '#edit',
};

function CodeBlock({ children, node, ...props }: ComponentPropsWithoutRef<'pre'> & ExtraProps) {
  const { t } = useTranslation('help');
  const [status, setStatus] = useState<'idle' | 'copied' | 'failed'>('idle');
  const timer = useRef<ReturnType<typeof setTimeout>>();
  useEffect(() => () => clearTimeout(timer.current), []);
  const code = node?.children.find((child) => child.type === 'element' && child.tagName === 'code');
  const rawText = code?.type === 'element'
    ? code.children.map((child) => child.type === 'text' ? child.value : '').join('')
    : '';
  const language = code?.type === 'element'
    ? String(code.properties.className || '').replace(/^language-/, '')
    : '';

  async function copyCode() {
    const copied = await copyTextToClipboard(rawText);
    setStatus(copied ? 'copied' : 'failed');
    clearTimeout(timer.current);
    timer.current = setTimeout(() => setStatus('idle'), 2500);
  }

  return (
    <div className="help-code">
      <div className="help-code-toolbar">
        <span>{language || t('code.label')}</span>
        <Button size="small" type="text" aria-label={t('code.copyLabel')} onClick={() => void copyCode()}
          icon={status === 'copied' ? <AwStrokeIcon name="check" size={14} /> : <AwStrokeIcon name="copy" size={14} />}>
          {status === 'copied' ? t('code.copied') : t('code.copy')}
        </Button>
      </div>
      <pre {...props}>{children}</pre>
      <span className="help-sr-only" role="status">{status === 'copied' ? t('code.success') : status === 'failed' ? t('code.failure') : ''}</span>
    </div>
  );
}

export function HelpCenterPage() {
  const { isMobile } = useDisplayMode();
  const { t } = useTranslation('help');
  const { locale } = useLocale();
  const { resolved: appearance } = useAppearance();
  const { token } = theme.useToken();
  const [params] = useSearchParams();
  const location = useLocation();
  const navigate = useNavigate();
  const [search, setSearch] = useState('');
  const showIndex = isMobile && !params.get('chapter') && !location.hash;
  const [chapters, setChapters] = useState<HelpChapter[] | null>(null);
  const [retry, setRetry] = useState(0);
  const [loadFailed, setLoadFailed] = useState(false);
  const [activeSection, setActiveSection] = useState(0);
  const article = useRef<HTMLElement>(null);
  const outline = useRef<HTMLElement>(null);
  const currentChapter = useRef<HTMLAnchorElement>(null);
  const chapterIndex = Math.max(0, chapters?.findIndex((item) => item.id === params.get('chapter')) ?? 0);
  const chapter = chapters?.[chapterIndex];

  useEffect(() => {
    const controller = new AbortController();
    setLoadFailed(false);
    void fetch(locale === 'en-US' ? '/help/content.en-US.json' : '/help/content.json', { credentials: 'omit', signal: controller.signal })
      .then((response) => {
        if (!response.ok) throw new Error('HTTP ' + response.status);
        return response.json() as Promise<HelpChapter[]>;
      })
      .then((data) => {
        if (!controller.signal.aborted) {
          setChapters(assembleHelpChapters(data, t('runtimeHooks', { returnObjects: true })));
        }
      })
      .catch(() => { if (!controller.signal.aborted) setLoadFailed(true); });
    return () => controller.abort();
  }, [locale, retry, t]);

  useEffect(() => {
    const container = article.current;
    if (showIndex) {
      window.scrollTo?.(0, 0);
      return;
    }
    if (!container) return;
    const headings = Array.from(container.querySelectorAll<HTMLElement>('h2[id], h3[id], h4[id]'));
    const targetIndex = headings.findIndex((heading) => `#${heading.id}` === location.hash);
    const target = headings[targetIndex];
    // Mobile reads in the document flow; desktop keeps its independently scrolling article.
    const headingHeight = isMobile ? container.previousElementSibling?.clientHeight ?? 0 : 0;
    if (isMobile) {
      window.scrollTo?.(0, Math.max(0, (target ?? container).getBoundingClientRect().top + window.scrollY - headingHeight - 24));
    } else {
      container.scrollTo?.(0, target
        ? target.getBoundingClientRect().top - container.getBoundingClientRect().top + container.scrollTop - 24
        : 0);
    }
    const updateSection = () => {
      const top = isMobile ? headingHeight : container.getBoundingClientRect().top;
      // A short final section may never reach the usual activation line.
      if (!isMobile && container.scrollTop > 0 && container.scrollHeight - container.scrollTop <= container.clientHeight + 1) {
        setActiveSection(target && target.getBoundingClientRect().top >= top ? targetIndex : headings.length - 1);
        return;
      }
      let active = 0;
      headings.forEach((heading, index) => {
        if (heading.getBoundingClientRect().top <= top + 56) active = index;
      });
      setActiveSection(active);
    };
    const scrollHost = isMobile ? window : container;
    scrollHost.addEventListener('scroll', updateSection, { passive: true });
    updateSection();
    return () => scrollHost.removeEventListener('scroll', updateSection);
  }, [chapter, location.hash, location.key, isMobile, showIndex]);

  useEffect(() => {
    currentChapter.current?.scrollIntoView?.({ block: 'nearest', inline: 'nearest' });
  }, [chapter, isMobile]);

  useEffect(() => {
    const panel = outline.current;
    if (isMobile || !panel) return;
    const link = panel.querySelector('a[aria-current]')?.getBoundingClientRect();
    const box = panel.getBoundingClientRect();
    if (link && (link.top < box.top || link.bottom > box.bottom)) {
      panel.scrollTop += link.top - box.top - (box.height - link.height) / 2;
    }
    if (link && (link.left < box.left || link.right > box.right)) {
      panel.scrollLeft += link.left - box.left - (box.width - link.width) / 2;
    }
  }, [activeSection, chapter, isMobile]);

  const variables = {
    '--help-primary': token.colorPrimary,
    '--help-selected': 'rgba(var(--aw-accent-rgb),.13)',
    '--help-surface': token.colorBgContainer,
    '--help-text': token.colorText,
    '--help-muted': token.colorTextSecondary,
    '--help-border': token.colorBorderSecondary,
    '--help-fill': token.colorFillQuaternary,
    '--help-radius': `${token.borderRadius}px`,
  } as CSSProperties;

  const requestedChapter = params.get('chapter');
  if (requestedChapter === 'product-design' || requestedChapter === 'prd-design'
    || (requestedChapter === 'prototype-design' && location.hash.startsWith('#prototype-design-'))) {
    const search = new URLSearchParams(params);
    search.set('chapter', 'prototype-design');
    const hash = designSections[location.hash] ?? location.hash.replace(/^#(?:prototype-design|prd)-/, '#');
    return <Navigate replace to={{ search: search.toString(), hash }} />;
  }

  if (requestedChapter === 'project-onboarding') {
    const search = new URLSearchParams(params);
    search.set('chapter', 'user-guide');
    const anchors: Record<string, string> = {
      '#project-onboarding-step-1': '#user-guide-workspace',
      '#project-onboarding-step-2': '#user-guide-initialization',
      '#project-onboarding-tips': '#user-guide-default-template',
    };
    return <Navigate replace to={{ search: search.toString(), hash: anchors[location.hash] ?? '' }} />;
  }

  if (loadFailed || !chapter || !chapters) {
    return <main className="help-load-state" style={variables} role={loadFailed ? 'alert' : 'status'}>
      {loadFailed ? <>{t('load.failed')} <Button onClick={() => setRetry(value => value + 1)}>{t('load.retry')}</Button></> : t('load.loading')}
    </main>;
  }

  const labels: Record<string, string> = t('chapterLabels', { returnObjects: true });
  const chapterLabel = (item: HelpChapter) => labels[item.id] ?? item.title;
  if (showIndex) {
    const query = search.trim().toLocaleLowerCase();
    const items = chapters.flatMap(item => {
      const link = '/help?chapter=' + encodeURIComponent(item.id);
      const label = chapterLabel(item);
      if (!query || label.toLocaleLowerCase().includes(query) || item.title.toLocaleLowerCase().includes(query)) {
        return [{ key: link, label, icon: 'book' }];
      }
      return item.sections.filter(section => section.title.toLocaleLowerCase().includes(query))
        .map(section => ({ key: link + '#' + section.id, label: section.title, description: label, icon: 'doc' }));
    });
    return <main className="ms-menu help-mobile-index" style={variables}>
      <MobileAccountHeading title={t('title')} fallback={<h1>{t('title')}</h1>} />
      <Input allowClear value={search} prefix={<AwStrokeIcon name="search" size={16} />}
        onChange={event => setSearch(event.target.value)} aria-label={t('search')} placeholder={t('search')} />
      <nav aria-label={t('chapters')}>
        {items.length ? <SettingsEntries items={items} /> : <p role="status">{t('noMatches')}</p>}
      </nav>
    </main>;
  }

  const groupStarts = helpGroupStarts(t('groups', { returnObjects: true }));
  return (
    <main className={`help-center${chapter.sections.length === 0 ? ' help-center-no-outline' : ''}`} style={variables}>
      {isMobile ? (
        <MobileSettingsBack title={t('title')} onBack={() => navigate('/help')} />
      ) : (
        <nav className="help-chapters" aria-label={t('chapters')}>
          <div className="help-nav-title">{t('title')}</div>
          <div className="help-chapter-links">
            {chapters.map((item) => (
              <Fragment key={item.id}>
                {groupStarts[item.id] && <div className="help-chapter-group" title={groupStarts[item.id]}>{groupStarts[item.id]}</div>}
                <Link ref={item.id === chapter.id ? currentChapter : undefined}
                  to={`/help?chapter=${item.id}`} title={item.title} aria-current={item.id === chapter.id ? 'page' : undefined}>
                  {chapterLabel(item)}
                </Link>
              </Fragment>
            ))}
          </div>
        </nav>
      )}

      <article className="help-article" ref={article} key={chapter.id}>
        <div className="help-reading-width">
          <div className="help-breadcrumb">{t('title')} <span>/</span> {chapterLabel(chapter)}</div>
          <h1>{chapter.title}</h1>
          <div className="help-markdown">
            <ReactMarkdown remarkPlugins={[remarkGfm, [remarkSectionIds, chapter.sections], [remarkChapterLayout, chapter.id]]} components={{
              pre: CodeBlock,
              img: ({ node: _node, src, ...props }) => {
                if (!src?.startsWith('/help/assets/')) return <img {...props} src={src} />;
                const original = helpImageSrc(src, appearance);
                const size = __HELP_IMAGE_SIZES__[original];
                return <a className="help-image-link" href={original} style={helpImageStyle(src, size)}
                  title={t('portal.original')} target="_blank" rel="noopener noreferrer">
                  <img {...props} src={original} width={size?.width} height={size?.height} />
                </a>;
              },
              a: ({ node: _node, href, children, ...props }) => {
                const archive = href?.match(/^\/help\/assets\/([\w-]+\.zip)$/)?.[1];
                if (archive) {
                  return <Button className="help-download" href={href} download={archive} icon={<AwStrokeIcon name="dl" />}>{t('download')} {children}</Button>;
                }
                if (href?.startsWith('/help?chapter=')) return <Link {...props} to={href}>{children}</Link>;
                const external = /^(?:https?:)?\/\//i.test(href || '') || /^(?:mailto|tel):/i.test(href || '');
                return <a {...props} href={href} target={external ? '_blank' : undefined} rel={external ? 'noopener noreferrer' : undefined}>{children}</a>;
              },
            }}>{chapter.markdown}</ReactMarkdown>
          </div>
          <footer className="help-pagination">
            {chapterIndex > 0 ? <Link to={`/help?chapter=${chapters[chapterIndex - 1].id}`}><AwStrokeIcon name="chev-l" /><span><small>{t('previous')}</small>{chapterLabel(chapters[chapterIndex - 1])}</span></Link> : <span />}
            {chapterIndex < chapters.length - 1 && <Link to={`/help?chapter=${chapters[chapterIndex + 1].id}`}><span><small>{t('next')}</small>{chapterLabel(chapters[chapterIndex + 1])}</span><AwStrokeIcon name="chev-r" /></Link>}
          </footer>
        </div>
      </article>

      {chapter.sections.length > 0 && <nav ref={outline} className="help-outline" aria-label={t('outline')}>
        <div>{t('outline')}</div>
        {chapter.sections.map((section, index) => (
          <Link key={section.id} title={section.title} data-level={section.level ?? 2} replace to={`/help?chapter=${chapter.id}#${section.id}`} aria-current={activeSection === index ? 'location' : undefined}>
            {section.navTitle ?? section.title}</Link>
        ))}
      </nav>}
    </main>
  );
}
