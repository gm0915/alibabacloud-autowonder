import assert from 'node:assert/strict'
import { JSDOM } from 'jsdom'
import { renderToStaticMarkup } from 'react-dom/server'
import ReactMarkdown from 'react-markdown'
import remarkGfm from 'remark-gfm'
import { helpImageSrc, helpImageStyle, remarkChapterLayout, remarkSectionIds } from '../../src/features/help/helpContent'

export function renderChapter(chapter, { locale, prefix, home, help, downloads, publishAsset }) {
  const { id, title, markdown, sections } = chapter
  const components = {
    img({ src, alt }) {
      assert.ok(src.endsWith('-' + locale + '.png'), 'Wrong help image locale: ' + src)
      const light = publishAsset(helpImageSrc(src, 'light'))
      const dark = publishAsset(helpImageSrc(src, 'dark'))
      assert.notEqual(light.name, dark.name, 'Missing image variant: ' + src)
      const path = prefix + 'assets/'
      return <a className="zoom" href={path + light.name} style={helpImageStyle(src, light)}>
        <img src={path + light.name} data-dark={path + dark.name} alt={alt}
          loading="lazy" width={light.width} height={light.height} />
      </a>
    },
    a({ href, children, title }) {
      if (href === 'https://aliyun.github.io/alibabacloud-autowonder/') {
        return <a href={home} title={title}>{children}</a>
      }
      if (href.startsWith('/help/assets/')) {
        const asset = publishAsset(href)
        const link = prefix + 'assets/' + asset.name
        downloads.set(asset.name, { ...asset, link })
        return <a download={asset.name} href={link}>{help.download} {children}</a>
      }
      const local = href.replace(/^\/help\?chapter=([\w-]+)(#.*)?$/, '$1.html$2')
      const external = /^(?:https?:)?\/\/|^(?:mailto|tel):/i.test(href)
      return <a href={local} title={title} target={external ? '_blank' : undefined}
        rel={external ? 'noopener noreferrer' : undefined}>{children}</a>
    },
    table({ children }) {
      return <div className="table-scroll"><table>{children}</table></div>
    },
  }
  const plugins = [remarkGfm, [remarkSectionIds, sections], [remarkChapterLayout, id]]
  const html = renderToStaticMarkup(<ReactMarkdown remarkPlugins={plugins} components={components}>{markdown}</ReactMarkdown>)
  const body = JSDOM.fragment('<article>' + html + '</article>').firstElementChild
  const outline = []
  const search = []
  function entry(heading, anchor = '') {
    return { manual: title, title: heading, href: id + '.html' + (anchor && '#' + anchor), text: '' }
  }
  let current = entry(title)
  current.label = help.chapterLabels[id]
  search.push(current)
  let section
  let question = 0
  for (const el of body.children) {
    if (el.matches('h2,h3,h4')) {
      section = sections[outline.length]
      assert.ok(section && section.id === el.id, id + ': missing section metadata for ' + el.textContent)
      // Older manuals used short fragments, while the original prototype guide also used prefixed IDs.
      if (id === 'prototype-design' || (['user-guide', 'qca'].includes(id) && el.id.startsWith(id + '-'))) {
        const alias = el.ownerDocument.createElement('span')
        alias.id = id === 'prototype-design' ? id + '-' + el.id : el.id.slice(id.length + 1)
        el.prepend(alias)
      }
      outline.push({ id: el.id, title: section.navTitle ?? el.textContent, level: section.level ?? 2 })
      current = entry(el.textContent, el.id)
      search.push(current)
    } else if (el.matches('.help-faq')) {
      el.id = id + '-' + ++question
      current = entry(el.firstElementChild.textContent, el.id)
      current.text = Array.from(el.children).slice(1).map(p => p.textContent).join(' ')
      search.push(current)
    } else {
      // Keep the former #software link on the bold introduction, outside the outline.
      if (section?.id === 'qca-public' && el.matches('p') && el.childNodes.length === 1 &&
          el.firstChild.nodeName === 'STRONG' && !body.querySelector('#software')) {
        el.id = 'software'
      }
      current.text += el.textContent + ' '
      for (const image of el.querySelectorAll('img')) current.text += image.alt + ' '
    }
  }
  assert.equal(outline.length, sections.length, id + ': section count')
  assert.ok(body.textContent.trim(), 'Empty page: ' + id)
  for (const item of search) item.text = item.text.replace(/\s+/g, ' ').trim()
  return { body: body.innerHTML, outline, search, images: body.querySelector('img') !== null }
}
