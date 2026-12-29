import { Fragment } from 'react'
import { AwStrokeIcon } from '../../src/shared/ui/AwStrokeIcon'

const repo = 'https://github.com/aliyun/alibabacloud-autowonder'
const icons = {
  menu: 'M3 6h18M3 12h18M3 18h18',
  list: 'M4 6h.1M4 12h.1M4 18h.1M9 6h11M9 12h11M9 18h11',
  chevron: 'm6 9 6 6 6-6',
  moon: 'M20.6 14A9 9 0 0 1 10 3.4 9 9 0 1 0 20.6 14Z',
  sun: 'M17 12a5 5 0 1 1-10 0 5 5 0 0 1 10 0ZM12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19M5 19l1.5-1.5m11-11L19 5',
  search: 'M17 10a7 7 0 1 1-14 0 7 7 0 0 1 14 0Zm-2 5 6 6',
  arrow: 'M12 3v12m-5-5 5 5 5-5M4 15v5h16v-5',
  'getting-started': 'M12 6Q8 3 2 4v15q6-1 10 2 4-3 10-2V4q-6-1-10 2v15M6 9l2 1m-2 3 2 1m8-4 2-1m-2 5 2-1',
  'user-guide': 'M3 3h7v6H3zM14 15h7v6h-7zM7 9v6a3 3 0 0 0 3 3h4m0-12h6m-3-3 3 3-3 3',
  'prototype-design': 'M9 20H3V4h18v6M3 9h18M8 9v11m4 1 1-4 6-6 3 3-6 6-4 1Zm6-9 3 3',
  qca: 'M6 18a5 5 0 0 1-1-10 7 7 0 0 1 13 1 4.5 4.5 0 0 1 0 9M12 21V11m-4 4 4-4 4 4',
  'im-integration': 'M21 15a3 3 0 0 1-3 3H9l-6 4V6a3 3 0 0 1 3-3h12a3 3 0 0 1 3 3v9ZM7 9h10M7 13h6',
  'runtime-hooks': 'M2 4h20v16H2zM6 9l3 3-3 3m6 0h5',
  'best-practices': 'M9 17h6m-6 3h6m-4 2h2M9 17C9 14 5 14 5 9a7 7 0 0 1 14 0c0 5-4 5-4 8m-5-7 2 2 3-4',
  faq: 'M22 12A10 10 0 1 1 2 12a10 10 0 0 1 20 0ZM9 9a3 3 0 1 1 4 3c-1 .5-1 1-1 2m0 3h.01',
}

function Icon({ name }) {
  return <svg viewBox="0 0 24 24" className={name} aria-hidden="true">
    <path d={icons[name] ?? icons['getting-started']} />
  </svg>
}

function Navigation({ article, articles, help }) {
  const t = help.portal
  return <div className="rails">
    <details className="chapters" open>
      <summary><Icon name="menu" />{t.all}<Icon name="chevron" /></summary>
      <nav aria-label={t.all}>
        <a className="all" href="./" aria-current={article ? undefined : 'page'}>{t.all}</a>
        {articles.map(a => <Fragment key={a.id}>
          {a.group && <div className="group">{a.group}</div>}
          <a href={a.file} title={a.title} aria-current={article === a ? 'page' : undefined}>{a.label}</a>
        </Fragment>)}
      </nav>
    </details>
    {article?.outline.length > 0 && <details className="outline" open>
      <summary><Icon name="list" />{help.outline}<Icon name="chevron" /></summary>
      <nav aria-label={help.outline}>
        <div className="outline-title">{help.outline}</div>
        {article.outline.map(h =>
          <a key={h.id} className={'level-' + h.level} href={'#' + h.id} title={h.title}>{h.title}</a>)}
      </nav>
    </details>}
    {!article && <a className="mobile-files" href="#downloads"><Icon name="arrow" />{t.files}</a>}
  </div>
}

function Library({ articles, downloads, help: { portal: t } }) {
  const fileLabels = {
    'auto-wonder.zip': t.skill,
    'AutoWonder-E2E-customer-kit.zip': t.e2e,
    'initialize-autowonder-harness.zip': t.harness,
  }
  return <>
    <main id="main" className="library">
      <div className="intro">
        <h1>{t.title}</h1>
        <form role="search" hidden>
          <Icon name="search" />
          <input type="search" placeholder={t.placeholder} aria-label={t.placeholder} autoComplete="off" />
          <button>{t.search}</button>
        </form>
        <nav aria-label={t.quick}>
          <span>{t.quick}</span>
          {articles.filter(a => a.group).map(a => <a key={a.id} href={'#group-' + a.id}>{a.group}</a>)}
        </nav>
      </div>
      <section id="guides">
        {articles.map(a => <Fragment key={a.id}>
          {a.group && <h2 id={'group-' + a.id}>{a.group}</h2>}
          <div className="guide">
            <Icon name={a.id} />
            <div>
              <h3><a href={a.file}>{a.title}</a></h3>
              <nav aria-label={a.title}>
                {a.outline.filter(h => h.level === 2).map(h =>
                  <a key={h.id} href={a.file + '#' + h.id}>{h.title}</a>)}
                {!a.outline.length && a.search.slice(1, 3).map(s =>
                  <a key={s.href} href={s.href}>{s.title}</a>)}
              </nav>
            </div>
          </div>
        </Fragment>)}
      </section>
      <section id="matches" hidden>
        <h2 role="status" data-searching={t.searching} data-results={t.results} data-empty={t.noResults} data-error={t.error} />
        <button type="button">{t.all}</button>
        <div />
      </section>
    </main>
    <section id="downloads" className="files">
      <h2>{t.files}</h2>
      {downloads.map(file => <a key={file.name} className="download" download={file.name} href={file.link}>
        <span>{fileLabels[file.name] ?? file.name}
          <small>ZIP · {file.bytes < 1024 ? file.bytes + ' B' : Math.ceil(file.bytes / 1024) + ' KB'}</small>
        </span>
        <Icon name="arrow" />
      </a>)}
    </section>
  </>
}

function Reader({ articles, article, help }) {
  const t = help.portal
  const idx = articles.indexOf(article)
  const prev = articles[idx - 1]
  const next = articles[idx + 1]
  return <main id="main" className="reader">
    <article data-copy={help.code.copy} data-copied={help.code.copied}
      data-selected={t.selected} data-copy-label={help.code.copyLabel}>
      <div className="breadcrumb"><a href="./">{t.name}</a><span aria-hidden="true">/</span>{article.label}</div>
      <h1>{article.title}</h1>
      <div className="markdown" dangerouslySetInnerHTML={{ __html: article.body }} />
      <nav className="related">
        {prev && <a href={prev.file} rel="prev"><small>← {help.previous}</small>{prev.label}</a>}
        {next && <a href={next.file} rel="next"><small>{help.next} →</small>{next.label}</a>}
      </nav>
    </article>
    {article.images && <dialog aria-label={t.original}>
      <form method="dialog">
        <a target="_blank" rel="noopener noreferrer">{t.original} ↗</a>
        <button>{t.close} ✕</button>
      </form>
      <img alt="" />
    </dialog>}
  </main>
}

export function Preferences({ t, alternate, other }) {
  const language = other.help.portal.language
  return <div className="preferences">
    <a className="locale" href={alternate} hrefLang={other.locale} lang={other.locale}
      title={language} aria-label={language}><AwStrokeIcon name="globe" size={16} /><span>{language}</span></a>
    <button className="theme" hidden data-light={t.toLight} data-dark={t.toDark}>
      <Icon name="sun" /><Icon name="moon" />
    </button>
  </div>
}

export function Footer({ portal: { nav, footer }, root, home = '', docs = './' }) {
  return <footer className="site-footer" id="footer">
    <div className="footer-main">
      <div className="footer-brand">
        <a href={home + '#top'} aria-label={nav.home}>
          <img src={root + 'assets/autowonder.svg'} width="630" height="198" alt="AlibabaCloud – AutoWonder" />
        </a>
        <p>{footer.tagline}<br />{footer.license}</p>
      </div>
      <div className="footer-column">
        <h4>{footer.product}</h4>
        <a href={home + '#understand'}>{footer.workflow}</a>
        <a href={home + '#features'}>{footer.features}</a>
        <a href={home + '#getting-started'}>{nav.getStarted}</a>
        <a href={home + '#resources'}>{nav.resources}</a>
      </div>
      <div className="footer-column">
        <h4>{footer.openSource}</h4>
        <a href={repo} target="_blank" rel="noopener noreferrer">{footer.github}</a>
        <a href={repo + '/releases'} target="_blank" rel="noopener noreferrer">{footer.releases}</a>
        <a href={repo + '/blob/main/LICENSE'} target="_blank" rel="noopener noreferrer">{footer.licenseLink}</a>
      </div>
      <div className="footer-column">
        <h4>{footer.docs}</h4>
        <a href={docs}>{nav.docs}</a>
        <a href={repo + '/tree/main/docs'} target="_blank" rel="noopener noreferrer">{footer.projectDocs}</a>
        <a href={home + '#community'}>{nav.community}</a>
        <a href="#top">{footer.backToTop}</a>
      </div>
    </div>
  </footer>
}

export function Page(props) {
  const { article, articles, help: { portal: t }, locale, other, prefix, home } = props
  const root = prefix + '../'
  const alternate = prefix + (other.dir ? other.dir + '/' : '') + (article?.file ?? '')
  const description = article
    ? article.outline.map(h => h.title).join(' · ') || article.search[1]?.title
    : articles.map(a => a.label).join(' · ')
  return <html lang={locale}>
    <head>
      <meta charSet="utf-8" />
      <meta name="viewport" content="width=device-width, initial-scale=1" />
      <title>{article ? article.title + ' · ' + t.title : t.title}</title>
      <meta name="description" content={description} />
      <link rel="alternate" hrefLang={other.locale} href={alternate} />
      <link rel="icon" href="data:," />
      <script src={prefix + 'preferences.js'} />
      <link rel="stylesheet" href={prefix + 'docs.css'} />
      <link rel="stylesheet" href={root + 'assets/shared.css'} />
      <script src={prefix + 'navigation.js'} defer />
      <script src={prefix + (article ? 'article.js' : 'search.js')} defer />
    </head>
    <body id="top">
      <a className="skip" href="#main">{t.skip}</a>
      <header>
        <div className="wrap bar">
          <a href={home} aria-label={'AutoWonder ' + t.home}><img src={root + 'assets/autowonder.svg'} alt="AutoWonder" width="126" height="40" /></a>
          <a className="home" href="./" aria-current={article ? undefined : 'page'}>{t.name}</a>
          <nav aria-label={t.navigation}>
            <a className="site" href={home}>{t.home}</a>
            <a className="github" href={repo}>GitHub ↗</a>
            <Preferences t={t} alternate={alternate} other={other} />
          </nav>
        </div>
      </header>
      <div className="docs-shell">
        <Navigation {...props} />
        {article ? <Reader {...props} /> : <Library {...props} />}
      </div>
      <Footer portal={props.portal} root={root} home={home} />
    </body>
  </html>
}
