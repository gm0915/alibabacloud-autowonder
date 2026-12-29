// Desktop sidebars share the same links as the compact navigation menus.
const menus = [...document.querySelectorAll('.rails details')]
const compact = matchMedia('(max-width: 960px)')

function adaptNavigation() {
  for (const menu of menus) menu.open = !compact.matches
}

// Scroll the menu itself without moving the reader away from the linked section.
function revealCurrent(menu) {
  if (!menu.open) return
  const current = menu.querySelector('a[aria-current]')
  if (!current) return
  const panel = compact.matches ? menu.querySelector('nav') : menu
  const box = panel.getBoundingClientRect()
  const link = current.getBoundingClientRect()
  if (link.top < box.top || link.bottom > box.bottom) {
    panel.scrollTop += link.top - box.top - (box.height - link.height) / 2
  }
}

function dismissMenus(event) {
  if (!compact.matches) return
  for (const menu of menus) {
    if (!menu.contains(event.target) || (event.type === 'click' && event.target.closest('a'))) {
      menu.open = false
    }
  }
}

adaptNavigation()
compact.addEventListener('change', adaptNavigation)
for (const menu of menus) {
  menu.addEventListener('toggle', () => revealCurrent(menu))
  revealCurrent(menu)
}
window.addEventListener('resize', () => menus.forEach(revealCurrent))
document.addEventListener('click', dismissMenus)
document.addEventListener('focusin', dismissMenus)
document.addEventListener('keydown', event => {
  if (!compact.matches || event.key !== 'Escape') return
  const menu = menus.find(item => item.open)
  if (menu) {
    menu.open = false
    menu.querySelector('summary').focus()
  }
})

if (document.querySelector('article')) {
  const outline = document.querySelector('.outline')
  const localeLink = document.querySelector('.locale')
  const headings = [...document.querySelectorAll('article :is(h2,h3,h4,.help-faq)[id]')]
  const links = new Map([...document.querySelectorAll('.outline nav a')].map(a => [a.hash.slice(1), a]))
  let selected
  function updateContents() {
    const top = document.querySelector('header').offsetHeight + document.querySelector('.rails').offsetHeight
    // Short closing sections cannot always scroll to the top of the viewport.
    const target = document.getElementById(location.hash.slice(1))?.closest('h2,h3,h4,.help-faq')
    const rect = target?.getBoundingClientRect()
    const heading = rect && rect.bottom > top && rect.top < innerHeight
      ? target
      : headings.findLast(el => el.getBoundingClientRect().top <= top + 56)
    const hash = heading ? '#' + heading.id : ''
    if (localeLink.hash !== hash) localeLink.hash = hash
    const active = links.get((heading ?? headings[0])?.id)
    if (selected === active) return
    selected?.removeAttribute('aria-current')
    selected = active
    if (!active) return
    active.setAttribute('aria-current', 'location')
    if (!outline.matches(':hover, :focus-within')) revealCurrent(outline)
  }
  window.addEventListener('scroll', updateContents, { passive: true })
  window.addEventListener('resize', updateContents)
  window.addEventListener('hashchange', updateContents)
  window.addEventListener('load', updateContents)
  updateContents()
}
