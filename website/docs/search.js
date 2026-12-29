const form = document.querySelector('[role="search"]')
const input = form.querySelector('input')
const guides = document.querySelector('#guides')
const matches = document.querySelector('#matches')
const status = matches.querySelector('h2')
const results = matches.querySelector('div')
let index

// Index generated from the same rendered headings, paragraphs and image descriptions.
async function sections() {
  const response = await fetch('search.json')
  if (!response.ok) throw new Error(response.status)
  return response.json()
}

function render(entry, term) {
  const link = document.createElement('a')
  link.href = entry.href
  const manual = document.createElement('small')
  if (entry.title !== entry.manual) manual.textContent = entry.manual
  const excerpt = document.createElement('p')
  const start = Math.max(0, entry.text.toLowerCase().indexOf(term) - 22)
  excerpt.textContent = (start ? '…' : '') + entry.text.slice(start, start + 90)
    + (entry.text.length > start + 90 ? '…' : '')
  link.append(manual, entry.title, excerpt)
  return link
}

async function search() {
  const term = input.value.trim().toLowerCase()
  guides.hidden = Boolean(term)
  matches.hidden = !term
  results.replaceChildren()
  if (!term) return
  const labels = status.dataset
  status.textContent = labels.searching
  try {
    index ??= sections()
    const entries = await index
    if (term !== input.value.trim().toLowerCase()) return
    const titles = []
    const body = []
    for (const entry of entries) {
      if ([entry.title, entry.label].some(value => value?.toLowerCase().includes(term))) titles.push(entry)
      else if (entry.text.toLowerCase().includes(term)) body.push(entry)
    }
    const found = titles.concat(body)
    status.textContent = found.length ? labels.results + ' (' + found.length + ')' : labels.empty
    results.replaceChildren(...found.map(entry => render(entry, term)))
  } catch {
    index = null
    status.textContent = labels.error
  }
}

form.hidden = false
form.addEventListener('submit', event => {
  event.preventDefault()
  search()
})
input.addEventListener('input', search)
matches.querySelector('button').addEventListener('click', () => {
  input.value = ''
  search()
  input.focus()
})
window.addEventListener('pageshow', search)
document.querySelector('.intro nav').addEventListener('click', event => {
  if (event.target.closest('a') && input.value) {
    input.value = ''
    search()
  }
})
