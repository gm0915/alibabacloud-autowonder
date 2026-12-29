const viewer = document.querySelector('dialog')
if (viewer) {
  const original = viewer.querySelector('a[target="_blank"]')
  const picture = viewer.querySelector('img')
  for (const link of document.querySelectorAll('.zoom')) {
    link.addEventListener('click', event => {
      if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey || !viewer.showModal) return
      event.preventDefault()
      original.href = picture.src = link.href
      picture.alt = link.querySelector('img').alt
      viewer.showModal()
      viewer.querySelector('button').focus()
    })
  }
  viewer.addEventListener('click', event => {
    if (event.target === viewer) viewer.close()
  })
}

for (const code of document.querySelectorAll('article pre code')) {
  const { copy, copied, selected, copyLabel } = code.closest('article').dataset
  const button = document.createElement('button')
  button.type = 'button'
  button.setAttribute('aria-live', 'polite')
  function label(text) {
    button.textContent = text
    button.setAttribute('aria-label', text === copy ? copyLabel : text)
  }
  label(copy)
  code.before(button)
  let timer
  button.addEventListener('click', async () => {
    try {
      await navigator.clipboard.writeText(code.textContent)
      label(copied)
    } catch {
      const range = document.createRange()
      range.selectNodeContents(code)
      getSelection().removeAllRanges()
      getSelection().addRange(range)
      label(selected)
    }
    clearTimeout(timer)
    timer = setTimeout(() => label(copy), 2000)
  })
}
