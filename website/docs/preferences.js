// Run before the stylesheet so the first paint uses the reader's theme.
(() => {
  const root = document.documentElement
  const system = matchMedia('(prefers-color-scheme: dark)')
  function preference(key, value) {
    try {
      if (value) localStorage.setItem('autowonder.docs.' + key, value)
      return localStorage.getItem('autowonder.docs.' + key)
    } catch {
      // Storage can be unavailable in private browsing.
      return null
    }
  }

  // Carry explicit choices in the link so opening a new tab also overrides a saved locale.
  const alternate = document.querySelector('link[rel="alternate"]')
  const url = new URL(location.href)
  if (url.searchParams.get('docsLang') === root.lang) {
    preference('locale', root.lang)
    url.searchParams.delete('docsLang')
    history.replaceState(history.state, '', url)
  } else if (root.lang === 'zh-CN' && preference('locale') === 'en-US') {
    location.replace(alternate.href + location.search + location.hash)
    return
  }

  let theme = preference('theme')
  function applyTheme() {
    const mode = theme === 'light' || theme === 'dark' ? theme : (system.matches ? 'dark' : 'light')
    root.dataset.theme = mode
    document.querySelector('meta[name="theme-color"]')?.setAttribute('content', mode === 'dark' ? '#101826' : '#ffffff')
    const button = document.querySelector('.theme')
    if (!button) return
    const target = mode === 'dark' ? 'light' : 'dark'
    button.title = button.dataset[target]
    button.setAttribute('aria-label', button.title)
    button.hidden = false
    for (const img of document.querySelectorAll('.zoom img')) {
      img.dataset.light ??= img.getAttribute('src')
      if (img.getAttribute('src') !== img.dataset[mode]) {
        img.closest('a').href = img.src = img.dataset[mode]
      }
    }
  }
  applyTheme()
  system.addEventListener('change', applyTheme)
  document.addEventListener('DOMContentLoaded', () => {
    applyTheme()
    document.querySelector('.theme').addEventListener('click', () => {
      theme = root.dataset.theme === 'dark' ? 'light' : 'dark'
      preference('theme', theme)
      applyTheme()
    })
    const toggle = document.querySelector('.locale')
    const target = new URL(alternate.href)
    target.search = location.search
    target.searchParams.set('docsLang', toggle.hreflang)
    target.hash = toggle.hash || location.hash
    toggle.href = target.href
    if (!document.querySelector('article')) {
      window.addEventListener('hashchange', () => { toggle.hash = location.hash })
    }
  })
  window.addEventListener('pageshow', event => {
    if (!event.persisted) return
    theme = preference('theme')
    applyTheme()
  })
})()
