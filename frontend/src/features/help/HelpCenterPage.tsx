import { MobileAccountHeading } from '@/features/auth/MobileAccountHeading';
import { MobileSettingsBack, SettingsEntries } from '@/shared/ui/MobileSettingsMenu';
import { useTranslation } from 'react-i18next';
import { useLocale } from '@/shared/i18n/LocaleProvider';
import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { useAppearance } from '@/shared/theme/AppearanceProvider';
import { useEffect, useRef, useState, type CSSProperties, type ComponentPropsWithoutRef } from 'react';
import { Button, Input, theme } from 'antd';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { Link, useLocation, useNavigate, useSearchParams } from 'react-router-dom';
import ReactMarkdown, { type ExtraProps } from 'react-markdown';
import remarkGfm from 'remark-gfm';
import type { Root, Blockquote } from 'mdast';
import { copyTextToClipboard } from '@/shared/lib/clipboard';
import './HelpCenterPage.css';

interface HelpChapter {
  id: string;
  title: string;
  markdown: string;
  sections: { id: string; title: string; navTitle?: string; level?: 2 | 3 }[];
}

function remarkSectionIds(sections: HelpChapter['sections']) {
  return (tree: Root) => {
    let index = 0;
    for (const node of tree.children) {
      if (node.type === 'heading' && node.depth === (sections[index]?.level ?? 2)) {
        const section = sections[index++];
        if (section) node.data = { ...node.data, hProperties: { ...node.data?.hProperties, id: section.id } };
      }
    }
  };
}

function remarkChapterLayout(chapterId: string) {
  return (tree: Root) => {
    if (chapterId === 'faq') {
      const groups: Blockquote[] = [];
      for (const node of tree.children) {
        const isQuestion = node.type === 'paragraph'
          && node.children[0]?.type === 'text'
          && /^Q[:：]/.test(node.children[0].value);
        if (isQuestion) {
          node.children = [{ type: 'strong', children: node.children }];
          groups.push({ type: 'blockquote', children: [], data: { hName: 'section', hProperties: { className: ['help-faq'] } } });
        }
        if (node.type === 'paragraph' && node.children[0]?.type === 'text'
          && /^A[:：]/.test(node.children[0].value)) {
          const first = node.children[0];
          node.children = [
            { type: 'strong', children: [{ type: 'text', value: first.value.slice(0, 2) }] },
            { ...first, value: first.value.slice(2) },
            ...node.children.slice(1),
          ];
        }
        if (groups.length > 0) groups[groups.length - 1].children.push(node as Blockquote['children'][number]);
      }
      tree.children = groups;
    }
    if (chapterId === 'im-integration') {
      for (const node of tree.children) {
        if (node.type !== 'paragraph') continue;
        const first = node.children[0];
        if (first?.type !== 'text' || !/^[QA][:：]/.test(first.value)) continue;
        node.children = [
          { type: 'strong', children: [{ type: 'text', value: first.value.slice(0, 2) }] },
          { ...first, value: first.value.slice(2) },
          ...node.children.slice(1),
        ];
      }
    }
    if (chapterId === 'project-onboarding' || chapterId === 'im-integration') {
      for (let index = 0; index < tree.children.length - 1; index++) {
        const first = tree.children[index];
        const second = tree.children[index + 1];
        if (first.type !== 'paragraph' || second.type !== 'paragraph'
          || first.children.length !== 1 || second.children.length !== 1) continue;
        const image = first.children[0];
        const nextImage = second.children[0];
        if (image.type !== 'image' || nextImage.type !== 'image') continue;
        const group = image.url.startsWith('/help/assets/06-') && nextImage.url.startsWith('/help/assets/07-')
          ? 'clarification' : image.url.startsWith('/help/assets/08-') && nextImage.url.startsWith('/help/assets/09-')
            ? 'delivery' : image.url.startsWith('/help/assets/03-') && nextImage.url.startsWith('/help/assets/04-')
              ? 'mcp' : image.url.startsWith('/help/assets/11-') && nextImage.url.startsWith('/help/assets/12-')
                ? 'im' : image.url.startsWith('/help/assets/14-') && nextImage.url.startsWith('/help/assets/15-')
                  ? 'im-project' : null;
        if (!group) continue;
        first.children = group === 'clarification' ? [nextImage, image] : [image, nextImage];
        first.data = { ...first.data, hName: 'div', hProperties: { className: ['help-image-row', `help-image-row-${group}`] } };
        tree.children.splice(index + 1, 1);
      }
    }
    if (chapterId === 'getting-started') {
      const pair = tree.children.find(node => node.type === 'paragraph'
        && node.children.filter(child => child.type === 'image').length === 2);
      if (pair) pair.data = { ...pair.data, hName: 'div', hProperties: { className: ['help-image-pair'] } };
    }
  };
}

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
        if (data.length === 0) throw new Error('Empty help corpus');
        const faqIndex = data.findIndex(item => item.id === 'faq');
        const { title, markdown, sections } = t('runtimeHooks', { returnObjects: true });
        data.splice(faqIndex < 0 ? data.length : faqIndex, 0, {
          id: 'runtime-hooks',
          title,
          markdown,
          sections: Object.entries(sections).map(([key, title]) => ({ id: `runtime-hooks-${key}`, title })),
        });
        if (!controller.signal.aborted) setChapters(data);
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
    const headings = Array.from(container.querySelectorAll<HTMLElement>('h2[id], h3[id]'));
    const target = headings.find((heading) => `#${heading.id}` === location.hash);
    // Mobile reads in the document flow; desktop keeps its independently scrolling article.
    if (isMobile) {
      const headingHeight = container.previousElementSibling?.clientHeight ?? 0;
      window.scrollTo?.(0, Math.max(0, (target ?? container).getBoundingClientRect().top + window.scrollY - headingHeight - 24));
    } else {
      container.scrollTo?.(0, target
        ? target.getBoundingClientRect().top - container.getBoundingClientRect().top + container.scrollTop - 24
        : 0);
    }
    const updateSection = () => {
      const top = isMobile ? 100 : container.getBoundingClientRect().top + 100;
      let active = 0;
      headings.forEach((heading, index) => {
        if (heading.getBoundingClientRect().top <= top) active = index;
      });
      setActiveSection(active);
    };
    const scrollHost = isMobile ? window : container;
    scrollHost.addEventListener('scroll', updateSection, { passive: true });
    updateSection();
    return () => scrollHost.removeEventListener('scroll', updateSection);
  }, [chapter, location.hash, location.key, isMobile, showIndex]);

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

  if (loadFailed || !chapter || !chapters) {
    return <main className="help-load-state" style={variables} role={loadFailed ? 'alert' : 'status'}>
      {loadFailed ? <>{t('load.failed')} <Button onClick={() => setRetry(value => value + 1)}>{t('load.retry')}</Button></> : t('load.loading')}
    </main>;
  }

  if (showIndex) {
    const query = search.trim().toLocaleLowerCase();
    const items = chapters.flatMap(item => {
      const link = '/help?chapter=' + encodeURIComponent(item.id);
      if (!query || item.title.toLocaleLowerCase().includes(query)) {
        return [{ key: link, label: item.title, icon: 'book' }];
      }
      return item.sections.filter(section => section.title.toLocaleLowerCase().includes(query))
        .map(section => ({ key: link + '#' + section.id, label: section.title, description: item.title, icon: 'doc' }));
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

  return (
    <main className={`help-center${chapter.sections.length === 0 ? ' help-center-no-outline' : ''}`} style={variables}>
      {isMobile ? (
        <MobileSettingsBack title={t('title')} onBack={() => navigate('/help')} />
      ) : (
        <nav className="help-chapters" aria-label={t('chapters')}>
          <div className="help-nav-title">{t('title')}</div>
          <div className="help-chapter-links">
            {chapters.map((item) => (
              <Link key={item.id} to={`/help?chapter=${item.id}`} aria-current={item.id === chapter.id ? 'page' : undefined}>
                {item.title}
              </Link>
            ))}
          </div>
        </nav>
      )}

      <article className="help-article" ref={article} key={chapter.id}>
        <div className="help-reading-width">
          <div className="help-breadcrumb">{t('title')} <span>/</span> {chapter.title}</div>
          <h1>{chapter.title}</h1>
          <div className="help-markdown">
            <ReactMarkdown remarkPlugins={[remarkGfm, [remarkSectionIds, chapter.sections], [remarkChapterLayout, chapter.id]]} components={{
              pre: CodeBlock,
              img: ({ node: _node, src, ...props }) => <img {...props} src={src?.replace(/^(\/help\/assets\/\d{2}-(?:zh-CN|en-US))\.png$/, `$1-${appearance}.png`)} />,
              a: ({ node: _node, href, children, ...props }) => {
                if (href === '/help/assets/auto-wonder.zip') {
                  return <Button className="help-download" href={href} download="auto-wonder.zip" icon={<AwStrokeIcon name="dl" />}>{t('download')} {children}</Button>;
                }
                const external = /^(?:https?:)?\/\//i.test(href || '') || /^(?:mailto|tel):/i.test(href || '');
                return <a {...props} href={href} target={external ? '_blank' : undefined} rel={external ? 'noopener noreferrer' : undefined}>{children}</a>;
              },
            }}>{chapter.markdown}</ReactMarkdown>
          </div>
          <footer className="help-pagination">
            {chapterIndex > 0 ? <Link to={`/help?chapter=${chapters[chapterIndex - 1].id}`}><AwStrokeIcon name="chev-l" /><span><small>{t('previous')}</small>{chapters[chapterIndex - 1].title}</span></Link> : <span />}
            {chapterIndex < chapters.length - 1 && <Link to={`/help?chapter=${chapters[chapterIndex + 1].id}`}><span><small>{t('next')}</small>{chapters[chapterIndex + 1].title}</span><AwStrokeIcon name="chev-r" /></Link>}
          </footer>
        </div>
      </article>

      {chapter.sections.length > 0 && <nav className="help-outline" aria-label={t('outline')}>
        <div>{t('outline')}</div>
        {chapter.sections.map((section, index) => (
          <Link key={section.id} title={section.title} className={section.level === 3 ? 'help-outline-step' : undefined} replace to={`/help?chapter=${chapter.id}#${section.id}`} aria-current={activeSection === index ? 'location' : undefined}>
            {section.navTitle ?? section.title}</Link>
        ))}
      </nav>}
    </main>
  );
}
