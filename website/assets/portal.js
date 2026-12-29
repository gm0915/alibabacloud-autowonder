;(() => {
  'use strict'
  const menu = document.getElementById('menu-toggle')
  const nav = document.getElementById('site-nav')
  function setMenu(open) {
    nav.classList.toggle('open', open)
    menu.setAttribute('aria-expanded', String(open))
    menu.setAttribute('aria-label', open ? menu.dataset.close : menu.dataset.open)
  }
  const closeMenu = () => setMenu(false)
  menu.addEventListener('click', () => setMenu(menu.getAttribute('aria-expanded') !== 'true'))
  nav.querySelectorAll('a').forEach((a) => a.addEventListener('click', closeMenu))
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && nav.classList.contains('open')) {
      closeMenu()
      menu.focus()
    }
  })
  document.addEventListener('click', (e) => {
    if (!e.target.closest('.site-header')) closeMenu()
  })
  window.matchMedia('(min-width:1101px)').addEventListener('change', (e) => {
    if (e.matches) closeMenu()
  })

  const starCount = document.getElementById('star-count')
  const starKey = 'aliyun/alibabacloud-autowonder:stars'
  const validCount = (count) => Number.isSafeInteger(count) && count >= 0
  let updatedAt = Number(starCount.dataset.starUpdated)
  try {
    const cached = JSON.parse(localStorage.getItem(starKey))
    if (
      validCount(cached?.count) &&
      Number.isSafeInteger(cached.updatedAt) &&
      cached.updatedAt > updatedAt &&
      cached.updatedAt <= Date.now()
    ) {
      starCount.textContent = cached.count.toLocaleString('en-US')
      updatedAt = cached.updatedAt
    }
  } catch {
    /* Storage can be disabled. Keep the published count. */
  }
  async function refreshStars() {
    if (Date.now() - updatedAt < 10 * 60 * 1000) return
    try {
      const response = await fetch('https://api.github.com/repos/aliyun/alibabacloud-autowonder')
      if (!response.ok) return
      const { stargazers_count: count } = await response.json()
      if (!validCount(count)) return
      starCount.textContent = count.toLocaleString('en-US')
      updatedAt = Date.now()
      localStorage.setItem(starKey, JSON.stringify({ count, updatedAt }))
    } catch {
      /* A failed refresh must not clear the last known count. */
    }
  }
  refreshStars()
  window.addEventListener('online', refreshStars)

  const defaultVideoTitle = document.getElementById('video-title').textContent
  const videoDialog = document.getElementById('video-dialog')
  const video = document.getElementById('portal-video')
  const videoError = document.getElementById('video-error')
  let videoTrigger
  if (typeof videoDialog.showModal === 'function') {
    document.querySelectorAll('#video-open,#video-library .media-card[href]').forEach((trigger) => {
      trigger.setAttribute('aria-haspopup', 'dialog')
      trigger.setAttribute('aria-controls', 'video-dialog')
      trigger.addEventListener('click', (event) => {
        if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return
        event.preventDefault()
        videoTrigger = trigger
        document.getElementById('video-title').textContent =
          trigger.querySelector('h4')?.textContent || defaultVideoTitle
        document.getElementById('video-external').href = trigger.href
        videoError.hidden = true
        video.src = trigger.href
        videoDialog.showModal()
        video.play().catch(() => {})
      })
    })
    document.getElementById('video-close').addEventListener('click', () => videoDialog.close())
    videoDialog.addEventListener('close', () => {
      video.pause()
      video.removeAttribute('src')
      video.load()
      videoTrigger?.focus({ preventScroll: true })
    })
    videoDialog.addEventListener('click', (event) => {
      const bounds = videoDialog.getBoundingClientRect()
      if (
        event.target === videoDialog &&
        (event.clientX < bounds.left ||
          event.clientX > bounds.right ||
          event.clientY < bounds.top ||
          event.clientY > bounds.bottom)
      )
        videoDialog.close()
    })
    video.addEventListener('error', () => {
      if (videoDialog.open && video.error) videoError.hidden = false
    })
  }

  let toastTimer
  const toast = (message) => {
    const el = document.getElementById('toast')
    clearTimeout(toastTimer)
    el.textContent = message
    el.classList.add('visible')
    toastTimer = setTimeout(() => el.classList.remove('visible'), 3500)
  }
  const messages = document.getElementById('toast').dataset
  const copyText = async (text, success, fallback) => {
    try {
      if (!navigator.clipboard) throw new Error('Clipboard unavailable')
      await navigator.clipboard.writeText(text)
      toast(success)
    } catch (_) {
      toast(fallback)
    }
  }
  document.querySelectorAll('[data-copy-target]').forEach((button) =>
    button.addEventListener('click', () => {
      const target = document.getElementById(button.dataset.copyTarget)
      if (target) copyText(target.textContent, messages.copied, messages.failed)
    })
  )

  // Keep the hero navigation neutral until a content section reaches the header.
  const languageLink = document.querySelector('.locale')
  const sectionLinks = [...nav.querySelectorAll('a[href^="#"]')]
  let activeSection
  const navSections = [...document.querySelectorAll('main>section[id]:not(#top)')]
  function updateSectionNavigation() {
    const activationLine = document.querySelector('.site-header').getBoundingClientRect().bottom + 24
    let currentId = ''
    if (window.scrollY > 0) {
      navSections.forEach((section) => {
        if (section.getBoundingClientRect().top <= activationLine) currentId = section.id
      })
    }
    // On tall screens the final section may never reach the header.
    if (window.scrollY + innerHeight >= document.documentElement.scrollHeight - 1)
      currentId = navSections.at(-1).id
    // Keep the visible section when changing languages, including the two setup areas.
    const target = document.getElementById(location.hash.slice(1))
    const rect = target?.getBoundingClientRect()
    const anchor =
      rect && target.closest('section') && rect.top < innerHeight && rect.bottom > activationLine
        ? target.id
        : currentId
    if (languageLink.hash.slice(1) !== anchor) languageLink.hash = anchor
    if (activeSection === currentId) return
    activeSection = currentId
    sectionLinks.forEach((link) => {
      const active = link.getAttribute('href') === '#' + currentId
      link.classList.toggle('active', active)
      if (active) link.setAttribute('aria-current', 'location')
      else link.removeAttribute('aria-current')
    })
  }
  let navUpdatePending = false
  function scheduleNavigationUpdate() {
    if (navUpdatePending) return
    navUpdatePending = true
    requestAnimationFrame(() => {
      navUpdatePending = false
      updateSectionNavigation()
    })
  }
  window.addEventListener('scroll', scheduleNavigationUpdate, { passive: true })
  window.addEventListener('resize', scheduleNavigationUpdate)
  // Jump directly to the translated section before enabling smooth in-page navigation.
  window.addEventListener('pageshow', () => {
    requestAnimationFrame(() => {
      document.documentElement.classList.add('ready')
      updateSectionNavigation()
    })
  })
})()
;(() => {
  const reducedMotion = matchMedia('(prefers-reduced-motion: reduce)')
  const updateMotion = () =>
    document.querySelectorAll('[data-diagram]').forEach((diagram) => {
      diagram.classList.toggle('is-paused', reducedMotion.matches)
    })
  reducedMotion.addEventListener('change', updateMotion)
  updateMotion()

  const board = document.querySelector('.parallel-board')
  const spec = board.querySelector('.person-card:first-of-type')
  const acceptance = board.querySelector('.person-card:last-of-type')
  const toggles = [...board.querySelectorAll('.request-toggle')]
  const svg = board.querySelector('.parallel-wires')
  const branches = [...svg.querySelectorAll('[data-branch]')]

  function drawWorkflow() {
    const frame = board.getBoundingClientRect()
    const start = spec.getBoundingClientRect()
    const end = acceptance.getBoundingClientRect()
    const fromX = start.right - frame.left
    const fromY = start.top + start.height / 2 - frame.top
    const toX = end.left - frame.left
    const toY = end.top + end.height / 2 - frame.top
    const mergeX = toX - 15
    svg.setAttribute('viewBox', `0 0 ${frame.width} ${frame.height}`)
    const curves = toggles.flatMap((toggle, index) => {
      const lane = toggle.closest('.request-lane').getBoundingClientRect()
      const left = lane.left - frame.left
      const right = lane.right - frame.left
      const y = lane.top + lane.height / 2 - frame.top
      const origin = fromY + (index - 1) * 9
      return [
        `M ${fromX} ${origin} C ${fromX + 23} ${origin} ${left - 22} ${y} ${left - 2} ${y}`,
        `M ${right} ${y} C ${right + 15} ${y} ${mergeX - 12} ${toY} ${mergeX} ${toY}`,
      ]
    })
    curves.push(`M ${mergeX} ${toY} H ${toX - 2}`)
    branches.forEach((branch, index) => {
      branch.querySelectorAll('path').forEach((path) => path.setAttribute('d', curves[index]))
    })
  }

  const expandRequests = document.getElementById('expand-requests')
  function setExpanded(toggle, expanded) {
    toggle.setAttribute('aria-expanded', String(expanded))
    document.getElementById(toggle.getAttribute('aria-controls')).hidden = !expanded
    toggle.querySelector('.lane-action').textContent = expanded
      ? expandRequests.dataset.hide
      : expandRequests.dataset.show
  }
  function updateExpandControl() {
    const all = toggles.every((toggle) => toggle.getAttribute('aria-expanded') === 'true')
    expandRequests.setAttribute('aria-pressed', String(all))
    expandRequests.textContent = all ? expandRequests.dataset.collapse : expandRequests.dataset.expand
    drawWorkflow()
  }
  toggles.forEach((toggle, index) => setExpanded(toggle, index === 0))
  toggles.forEach((toggle) =>
    toggle.addEventListener('click', () => {
      setExpanded(toggle, toggle.getAttribute('aria-expanded') !== 'true')
      updateExpandControl()
    })
  )
  expandRequests.addEventListener('click', () => {
    const expanded = expandRequests.getAttribute('aria-pressed') !== 'true'
    toggles.forEach((toggle) => setExpanded(toggle, expanded))
    updateExpandControl()
  })
  new ResizeObserver(drawWorkflow).observe(board)

  const architecture = document.querySelector('.architecture')
  const routeButtons = [...architecture.querySelectorAll('[data-select-route]')]
  const routeGroups = [...architecture.querySelectorAll('[data-route]')]
  const routeStatus = architecture.querySelector('.arch-live')
  const routePrompt = routeStatus.textContent

  function selectRoute(route) {
    routeButtons.forEach((button) =>
      button.setAttribute('aria-pressed', String(button.dataset.selectRoute === route))
    )
    routeGroups.forEach((group) =>
      group.classList.toggle('is-dim', route !== 'all' && !group.dataset.route.split(' ').includes(route))
    )
    routeStatus.textContent =
      route === 'all' ? routePrompt : routeStatus.dataset[route] + routeStatus.dataset.path
  }
  routeButtons.forEach((button) =>
    button.addEventListener('click', () => {
      selectRoute(
        button.dataset.selectRoute !== 'all' && button.getAttribute('aria-pressed') === 'true'
          ? 'all'
          : button.dataset.selectRoute
      )
    })
  )
  // Staggered stage highlights express independent parallel work, never live telemetry.
  let workflowTick = 0
  let architectureTick = 0
  const delivery = board.closest('[data-diagram]')
  const laneStages = toggles.map((toggle) => [
    ...document.getElementById(toggle.getAttribute('aria-controls')).children,
  ])
  const laneDots = toggles.map((toggle) => [...toggle.querySelectorAll('.lane-track i')])
  const traceNodes = [
    architecture.querySelector('.arch-platform > .arch-unit'),
    architecture.querySelector('.arch-platform > .arch-unit:nth-of-type(2)'),
    architecture.querySelector('.arch-squad'),
    architecture.querySelector('.arch-exec'),
    architecture.querySelector('.arch-repo'),
    architecture.querySelector('.arch-build'),
  ].filter(Boolean)
  function renderStages() {
    laneStages.forEach((stages, lane) => {
      const phase = (workflowTick + lane * 2) % 9
      const current = Math.min(phase, 6)
      stages.forEach((stage, index) => {
        stage.classList.toggle('is-current', index === current)
        stage.classList.toggle('is-complete', index < current)
        laneDots[lane][index].classList.toggle('is-current', index === current)
        laneDots[lane][index].classList.toggle('is-complete', index < current)
      })
    })
    traceNodes.forEach((node, index) =>
      node.classList.toggle('is-tracing', index === architectureTick % traceNodes.length)
    )
  }
  renderStages()
  setInterval(() => {
    if (document.hidden || reducedMotion.matches) return
    if (!delivery.classList.contains('is-paused')) workflowTick++
    if (!architecture.classList.contains('is-paused')) architectureTick++
    renderStages()
  }, 1400)
  updateExpandControl()
})()

;(() => {
  const grid = document.querySelector('.setup-grid')
  const cards = [...grid.querySelectorAll('.setup-item')]
  const wires = grid.querySelector('.setup-wires')
  let active = 0
  function choose(index) {
    active = index
    cards.forEach((card, i) => {
      card.classList.toggle('is-selected', i === index)
      card.setAttribute('aria-pressed', String(i === index))
    })
  }
  cards.forEach((card, i) => {
    card.setAttribute('role', 'button')
    card.tabIndex = 0
    card.addEventListener('click', () => choose(i))
    card.addEventListener('keydown', (e) => {
      if (e.key === 'Enter' || e.key === ' ') {
        e.preventDefault()
        choose(i)
      }
    })
  })
  const motion = matchMedia('(prefers-reduced-motion: reduce)')
  let inView = false
  const view = new IntersectionObserver(
    (entries) => {
      inView = entries[0].isIntersecting
    },
    { threshold: 0.2 }
  )
  view.observe(grid)
  setInterval(() => {
    if (inView && !document.hidden && !motion.matches) choose((active + 1) % cards.length)
  }, 3000)
  function draw() {
    const frame = grid.getBoundingClientRect()
    wires.setAttribute('viewBox', '0 0 ' + frame.width + ' ' + frame.height)
    wires.querySelector('g').replaceChildren()
    for (let i = 0; i < cards.length - 1; i++) {
      const a = cards[i].getBoundingClientRect(),
        b = cards[i + 1].getBoundingClientRect()
      let d
      if (Math.abs(a.top - b.top) < 5) {
        const forward = b.left > a.left
        d =
          'M ' +
          ((forward ? a.right : a.left) - frame.left) +
          ' ' +
          (a.top + a.height / 2 - frame.top) +
          ' H ' +
          ((forward ? b.left - 3 : b.right + 3) - frame.left)
      } else if (Math.abs(a.left - b.left) < 5) {
        d =
          'M ' +
          (a.left + a.width / 2 - frame.left) +
          ' ' +
          (a.bottom - frame.top) +
          ' V ' +
          (b.top - frame.top - 3)
      } else {
        const x = frame.width - 12
        d =
          'M ' +
          (a.right - frame.left) +
          ' ' +
          (a.top + a.height / 2 - frame.top) +
          ' H ' +
          x +
          ' V ' +
          (b.top + b.height / 2 - frame.top) +
          ' H ' +
          (b.right - frame.left + 3)
      }
      const path = document.createElementNS('http://www.w3.org/2000/svg', 'path')
      path.setAttribute('class', 'connector')
      path.setAttribute('d', d)
      wires.querySelector('g').append(path)
    }
  }
  new ResizeObserver(draw).observe(grid)
  choose(0)
  draw()
})()
