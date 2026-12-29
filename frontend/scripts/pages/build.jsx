import assert from 'node:assert/strict'
import { copyFileSync, cpSync, mkdirSync, readFileSync, readdirSync, readlinkSync, rmSync, statSync, writeFileSync } from 'node:fs'
import { basename, dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { renderToStaticMarkup } from 'react-dom/server'
import { assembleHelpChapters, helpGroupStarts } from '../../src/features/help/helpContent'
import { renderChapter } from './markdown'
import { Footer, Page, Preferences } from './layout'
import { checkPages } from './check.mjs'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../../..')
const website = join(root, 'website')
const source = join(root, 'frontend/public/help')
const site = join(root, 'target/pages-site')
const docs = join(site, 'docs')
const json = path => JSON.parse(readFileSync(path, 'utf8'))

// Keep the original public URLs for existing screenshots without copying them twice.
const aliases = new Map()
for (const entry of readdirSync(join(website, 'docs/assets'), { withFileTypes: true })) {
  if (entry.isSymbolicLink()) {
    const target = readlinkSync(join(website, 'docs/assets', entry.name))
    aliases.set(basename(target), entry.name)
  }
}
const assets = new Map()
function publishAsset(url) {
  assert.match(url, /^\/help\/assets\/[\w-]+\.(png|zip)$/)
  const file = basename(url)
  if (!assets.has(file)) {
    const path = join(source, 'assets', file)
    const name = aliases.get(file) ?? file
    const dest = join(docs, 'assets', name)
    copyFileSync(path, dest)
    const asset = { name, bytes: statSync(path).size }
    if (file.endsWith('.png')) {
      const png = readFileSync(path)
      assert.equal(png.toString('ascii', 1, 4), 'PNG', path)
      asset.width = png.readUInt32BE(16)
      asset.height = png.readUInt32BE(20)
    }
    assets.set(file, asset)
  }
  return assets.get(file)
}

function load(locale) {
  const en = locale === 'en-US'
  const help = json(join(root, 'frontend/src/shared/i18n/locales', locale, 'help.json'))
  const portal = json(join(root, 'frontend/src/shared/i18n/locales', locale, 'portal.json'))
  const content = json(join(source, en ? 'content.en-US.json' : 'content.json'))
  const chapters = assembleHelpChapters(content, help.runtimeHooks)
  return { locale, help, portal, chapters, prefix: en ? '../' : '', dir: en ? 'en' : '', home: en ? '../../en/' : '../' }
}

function loadRelease() {
  const version = readFileSync(join(root, 'VERSION'), 'utf8').trim()
  assert.match(version, /^\d+\.\d+\.\d+$/, 'Expected a Community version X.Y.Z in VERSION')
  // A release note's filename can predate publication. Use the matching changelog heading.
  const changelog = readFileSync(join(root, 'CHANGELOG.md'), 'utf8')
  const headings = changelog.matchAll(/^## \[([\d.]+)\]\(\S+\) \(([^)\r\n]+)\)[ \t]*$/gm)
  const matches = [...headings].filter(([, number]) => number === version)
  assert.equal(matches.length, 1, 'Expected exactly one CHANGELOG.md entry for ' + version)
  const recorded = matches[0][2]
  const published = new Date(recorded + ' UTC')
  assert.equal(published.toLocaleDateString('en-US', { dateStyle: 'long', timeZone: 'UTC' }), recorded,
    'Invalid CHANGELOG.md date for ' + version)
  const date = published.toISOString().slice(0, 10)
  return { version, date, displayDate: date.replaceAll('-', '.') }
}

const release = loadRelease()
const homeTemplate = readFileSync(join(website, 'index.html'), 'utf8')

function renderHome({ locale, prefix, dir, other, help, portal }) {
  const alternate = prefix + (other.dir ? other.dir + '/' : '')
  const fields = {
    ...portal, release, locale, alternate, otherLocale: other.locale, base: prefix || './',
    docs: dir ? '../docs/en/' : './docs/',
  }
  // Only the shared components provide markup. Escape every localized value, including attributes.
  return homeTemplate.replace(/\{\{([\w.]+)\}\}/g, (_, key) => {
    if (key === 'controls') {
      return renderToStaticMarkup(<Preferences t={help.portal} alternate={alternate} other={other} />)
    }
    if (key === 'siteFooter') {
      return renderToStaticMarkup(<Footer portal={portal} root={fields.base} docs={fields.docs} />)
    }
    const value = key.split('.').reduce((object, field) => object?.[field], fields)
    assert.ok(typeof value === 'string' && value.trim(), locale + ': missing portal field ' + key)
    return renderToStaticMarkup(<>{value}</>)
  })
}

const languages = [load('zh-CN'), load('en-US')]
const structure = ({ chapters }) => chapters.map(c => [c.id, c.sections.map(s => [s.id, s.level ?? 2])])
assert.deepEqual(...languages.map(structure), 'Help chapter and section IDs must match across languages')
assert.deepEqual(...languages.map(l => Object.keys(l.help.portal).sort()), 'Missing portal translation')

rmSync(site, { recursive: true, force: true })
mkdirSync(join(docs, 'assets'), { recursive: true })
for (const file of ['assets', 'docs/assets/manual.svg', 'docs/docs.css', 'docs/preferences.js', 'docs/navigation.js', 'docs/article.js', 'docs/search.js']) {
  cpSync(join(website, file), join(site, file), { recursive: true })
}

for (const language of languages) {
  const { dir, help, chapters } = language
  const other = languages.find(l => l !== language)
  const out = join(docs, dir)
  mkdirSync(out, { recursive: true })
  const downloads = new Map()
  const groups = helpGroupStarts(help.groups)
  const articles = chapters.map(chapter => {
    assert.match(chapter.id, /^[\w-]+$/)
    assert.ok(chapter.markdown.trim() && chapter.title, chapter.id)
    return {
      id: chapter.id, title: chapter.title, label: help.chapterLabels[chapter.id] ?? chapter.title,
      group: groups[chapter.id], file: chapter.id + '.html',
      ...renderChapter(chapter, { ...language, downloads, publishAsset }),
    }
  })
  const pages = { ...language, other, articles, downloads: [...downloads.values()] }
  mkdirSync(join(site, dir), { recursive: true })
  writeFileSync(join(site, dir, 'index.html'), renderHome(pages))
  for (const article of [null, ...articles]) {
    const html = renderToStaticMarkup(<Page {...pages} article={article} />)
    writeFileSync(join(out, article?.file ?? 'index.html'), '<!doctype html>\n' + html + '\n')
  }
  writeFileSync(join(out, 'product-design.html'), `<!doctype html>
<meta charset="utf-8">
<link rel="canonical" href="prototype-design.html">
<script>location.replace('prototype-design.html' + location.search + location.hash)</script>
<noscript><meta http-equiv="refresh" content="0;url=prototype-design.html"></noscript>
`)
  writeFileSync(join(out, 'search.json'), JSON.stringify(articles.flatMap(a => a.search)))
}
checkPages(site, aliases, release)
console.log('Generated bilingual portal in target/pages-site with', languages[0].chapters.length, 'chapters and', assets.size, 'shared help assets.')
