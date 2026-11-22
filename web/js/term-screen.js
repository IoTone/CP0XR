/* global AFRAME, THREE, Terminal, WebSocket, location */
/**
 * term-screen: a floating terminal panel that mirrors the device's PTY.
 *
 * The server sends raw PTY bytes; xterm.js (never attached to the DOM) parses
 * them into a cell grid, and this component paints that grid onto a canvas
 * used as the panel texture. Text is therefore rendered at the panel's own
 * resolution rather than upscaled from the device's 320x170 LCD.
 *
 * Emits `term-output` and `term-bell` on its entity for audio feedback.
 */
;(function () {
  const cfg = window.CP0XR.cfg

  const FAMILY = 'ui-monospace, "SF Mono", Menlo, Consolas, "DejaVu Sans Mono", "Liberation Mono", monospace'
  const MAX_FONT = 30
  const MAX_CANVAS_W = 2048
  const PAD = 16

  // Bright, saturated colours: on optical see-through glasses dark pixels are
  // simply transparent, so legibility comes from luminance.
  const FG = cfg('fg', '#5cffc8')
  const BG_SOLID = '#04101c'
  const ACCENT = cfg('accent', '#05d9e8')
  const ACCENT2 = cfg('accent2', '#ff2a6d')
  const BASE16 = [
    '#0a1220', '#ff2a6d', '#39ff88', '#fcee0a', '#2b8cff', '#ff4fd8', '#05d9e8', '#c8f4ff',
    '#4a5a78', '#ff6b9a', '#8dffb8', '#fff76b', '#7ab8ff', '#ff9be8', '#7df4ff', '#ffffff'
  ]
  const PALETTE = (() => {
    const p = BASE16.slice()
    const lv = [0, 95, 135, 175, 215, 255]
    for (let r = 0; r < 6; r++) {
      for (let g = 0; g < 6; g++) {
        for (let b = 0; b < 6; b++) { p.push(`rgb(${lv[r]},${lv[g]},${lv[b]})`) }
      }
    }
    for (let i = 0; i < 24; i++) { const v = 8 + i * 10; p.push(`rgb(${v},${v},${v})`) }
    return p
  })()

  const KEYS = {
    Enter: '\r', Backspace: '\x7f', Tab: '\t', Escape: '\x1b',
    ArrowUp: '\x1b[A', ArrowDown: '\x1b[B', ArrowRight: '\x1b[C', ArrowLeft: '\x1b[D',
    Home: '\x1b[H', End: '\x1b[F', Delete: '\x1b[3~', PageUp: '\x1b[5~', PageDown: '\x1b[6~'
  }

  AFRAME.registerComponent('term-screen', {
    init () {
      this.cols = 80
      this.rows = 24
      this.status = 'CONNECTING'
      this.dirty = true
      this.lastPaint = 0
      this.blinkOn = true
      this.hover = false
      this.retry = 1000

      this.term = new Terminal({ cols: this.cols, rows: this.rows, scrollback: 0, allowProposedApi: true })
      this.cell = this.term.buffer.active.getNullCell()
      this.term.onWriteParsed(() => { this.dirty = true })
      this.term.onBell(() => this.el.emit('term-bell'))

      this.canvas = document.createElement('canvas')
      this.ctx = this.canvas.getContext('2d')
      this.textCanvas = document.createElement('canvas') // glyphs only, blurred for the glow
      this.tctx = this.textCanvas.getContext('2d')

      const scan = document.createElement('canvas')
      scan.width = 1
      scan.height = 3
      const sctx = scan.getContext('2d')
      sctx.fillStyle = 'rgba(0,0,0,0.22)'
      sctx.fillRect(0, 2, 1, 1)
      this.scanlines = this.ctx.createPattern(scan, 'repeat')

      this.material = new THREE.MeshBasicMaterial({ transparent: true, toneMapped: false })
      this.mesh = new THREE.Mesh(new THREE.PlaneGeometry(1, 1), this.material)
      this.el.setObject3D('mesh', this.mesh)

      this.handle = new THREE.Mesh(
        new THREE.BoxGeometry(0.32, 0.03, 0.012),
        new THREE.MeshBasicMaterial({ color: ACCENT2, transparent: true, opacity: 0.7, toneMapped: false })
      )
      this.el.setObject3D('handle', this.handle)

      const anchorEl = this.el.closest('[ui-anchor]') || this.el
      const pointers = this.el.sceneEl.systems['xr-pointers']
      // Hover feedback has to be obvious through passthrough: full opacity,
      // white outline and a slight pop forward.
      const onHover = on => {
        this.hover = on
        this.dirty = true
        this.mesh.scale.setScalar(on ? 1.03 : 1)
        this.handle.scale.setScalar(on ? 1.2 : 1)
        this.handle.material.opacity = on ? 1 : 0.7
        this.handle.material.color.set(on ? '#ffffff' : ACCENT2)
      }
      pointers.register(this.mesh, { grab: anchorEl.object3D, onHover })
      pointers.register(this.handle, { grab: anchorEl.object3D, onHover })

      this.layout(this.cols, this.rows)

      this.token = new URLSearchParams(location.search).get('t')
      if (this.token) {
        this.connect()
      } else {
        this.status = 'NO TOKEN // SCAN THE QR ON THE DEVICE'
      }

      if (window.CP0XR_CONFIG && window.CP0XR_CONFIG.allowInput) {
        const cam = this.el.sceneEl.querySelector('[wasd-controls]')
        if (cam) { cam.removeAttribute('wasd-controls') }
        window.addEventListener('keydown', e => this.onKey(e))
      }
    },

    /** Resizes the terminal, canvas, texture and panel for a new grid size. */
    layout (cols, rows) {
      this.cols = cols
      this.rows = rows
      this.term.resize(cols, rows)

      const measure = px => {
        this.ctx.font = `${px}px ${FAMILY}`
        return Math.ceil(this.ctx.measureText('M').width)
      }
      let font = MAX_FONT
      const wide = cols * measure(font) + 2 * PAD
      if (wide > MAX_CANVAS_W) { font = Math.floor(font * (MAX_CANVAS_W - 2 * PAD) / (wide - 2 * PAD)) }
      this.font = font
      this.cw = measure(font)
      this.ch = Math.round(font * 1.3)
      this.header = Math.round(font * 1.7)

      const w = cols * this.cw + 2 * PAD
      const h = this.header + rows * this.ch + 2 * PAD
      this.canvas.width = this.textCanvas.width = w
      this.canvas.height = this.textCanvas.height = h

      // A canvas texture cannot change size in place.
      if (this.texture) { this.texture.dispose() }
      this.texture = new THREE.CanvasTexture(this.canvas)
      this.texture.colorSpace = THREE.SRGBColorSpace
      this.texture.anisotropy = this.el.sceneEl.renderer.capabilities.getMaxAnisotropy()
      this.material.map = this.texture
      this.material.needsUpdate = true

      // Roughly 1.45 cm per column reads well at 1.5 m; small grids are
      // enlarged so the panel never becomes a postage stamp.
      const width = Math.max(+cfg('panelMinWidth', 0.9), Math.min(+cfg('panelMaxWidth', 1.4), cols * 0.0145))
      const height = width * h / w
      this.mesh.geometry.dispose()
      this.mesh.geometry = new THREE.PlaneGeometry(width, height)
      this.handle.position.set(0, -height / 2 - 0.045, 0)
      this.dirty = true
    },

    connect () {
      const proto = location.protocol === 'https:' ? 'wss:' : 'ws:'
      const ws = new WebSocket(`${proto}//${location.host}/ws?t=${encodeURIComponent(this.token)}`)
      ws.binaryType = 'arraybuffer'
      this.ws = ws
      let replay = true // the first binary frame is history, not new output
      ws.onopen = () => {
        this.retry = 1000
        this.term.reset()
        this.setStatus('LINK UP')
      }
      ws.onmessage = e => {
        if (typeof e.data !== 'string') {
          this.term.write(new Uint8Array(e.data))
          if (!replay) { this.el.emit('term-output') }
          replay = false
          return
        }
        let m
        try { m = JSON.parse(e.data) } catch (err) { return }
        if (m.t === 'size') {
          this.layout(m.cols, m.rows)
        } else if (m.t === 'exit') {
          this.ended = true
          this.setStatus('SESSION ENDED')
        }
      }
      ws.onclose = () => {
        if (this.ended) { return }
        this.setStatus('LINK DOWN // RETRYING')
        setTimeout(() => this.connect(), this.retry)
        this.retry = Math.min(this.retry * 2, 5000)
      }
    },

    setStatus (s) {
      this.status = s
      this.dirty = true
    },

    onKey (e) {
      if (!this.ws || this.ws.readyState !== WebSocket.OPEN || e.metaKey) { return }
      let d = KEYS[e.key]
      if (!d && e.key.length === 1) {
        d = e.key
        if (e.ctrlKey) {
          const c = d.toUpperCase().charCodeAt(0)
          if (c < 64 || c > 95) { return }
          d = String.fromCharCode(c - 64)
        } else if (e.altKey) {
          d = '\x1b' + d
        }
      }
      if (!d) { return }
      e.preventDefault()
      this.ws.send(JSON.stringify({ t: 'in', d }))
    },

    tick (time) {
      const blink = Math.floor(time / 500) % 2 === 0
      if (blink !== this.blinkOn) {
        this.blinkOn = blink
        this.dirty = true
      }
      if (!this.dirty || time - this.lastPaint < 33) { return }
      this.lastPaint = time
      this.dirty = false
      this.paint()
      this.texture.needsUpdate = true
    },

    colorOf (cell, fg) {
      if (fg ? cell.isFgDefault() : cell.isBgDefault()) { return null }
      let v = fg ? cell.getFgColor() : cell.getBgColor()
      if (fg ? cell.isFgRGB() : cell.isBgRGB()) { return '#' + v.toString(16).padStart(6, '0') }
      if (fg && v < 8 && cell.isBold()) { v += 8 }
      return PALETTE[v] || null
    },

    paint () {
      const { ctx, tctx, cw, ch, cols, rows, font } = this
      const w = this.canvas.width
      const h = this.canvas.height
      const top = this.header + PAD
      const buf = this.term.buffer.active

      ctx.clearRect(0, 0, w, h)
      ctx.globalAlpha = this.hover ? 1 : +cfg('panelOpacity', 0.82)
      ctx.fillStyle = BG_SOLID
      ctx.fillRect(0, 0, w, h)
      ctx.globalAlpha = 1

      tctx.clearRect(0, 0, w, h)
      tctx.textBaseline = 'middle'
      let bold = null
      const cell = this.cell
      for (let y = 0; y < rows; y++) {
        const line = buf.getLine(buf.viewportY + y)
        if (!line) { continue }
        const py = top + y * ch
        for (let x = 0; x < cols; x++) {
          line.getCell(x, cell)
          const cellW = cell.getWidth()
          if (cellW === 0) { continue }
          let fg = this.colorOf(cell, true)
          let bg = this.colorOf(cell, false)
          if (cell.isInverse()) { [fg, bg] = [bg || BG_SOLID, fg || FG] }
          const px = PAD + x * cw
          if (bg) {
            ctx.fillStyle = bg
            ctx.fillRect(px, py, cw * cellW, ch)
          }
          const chars = cell.getChars()
          if (!chars || chars === ' ' || cell.isInvisible()) { continue }
          const b = !!cell.isBold()
          if (b !== bold) {
            bold = b
            tctx.font = `${b ? 'bold ' : ''}${font}px ${FAMILY}`
          }
          tctx.globalAlpha = cell.isDim() ? 0.6 : 1
          tctx.fillStyle = fg || FG
          tctx.fillText(chars, px, py + ch / 2)
          if (cell.isUnderline()) { tctx.fillRect(px, py + ch - 3, cw * cellW, 2) }
        }
      }
      tctx.globalAlpha = 1

      // Glow: a blurred additive copy of the glyph layer under the sharp one.
      ctx.save()
      ctx.globalCompositeOperation = 'lighter'
      ctx.globalAlpha = +cfg('glow', 0.7)
      ctx.filter = `blur(${Math.max(2, Math.round(font / 6))}px)`
      ctx.drawImage(this.textCanvas, 0, 0)
      ctx.restore()
      ctx.drawImage(this.textCanvas, 0, 0)

      const core = this.term._core
      const cursorHidden = !!(core && core.coreService && core.coreService.isCursorHidden)
      if (this.blinkOn && !cursorHidden && !this.ended) {
        ctx.globalAlpha = 0.85
        ctx.fillStyle = ACCENT2
        ctx.fillRect(PAD + buf.cursorX * cw, top + buf.cursorY * ch, cw, ch)
        ctx.globalAlpha = 1
      }

      ctx.fillStyle = this.scanlines
      ctx.fillRect(0, 0, w, h)

      // Header strip: link state and grid size, always visible with the panel.
      const mid = this.header / 2 + 2
      ctx.font = `bold ${Math.round(font * 0.8)}px ${FAMILY}`
      ctx.textBaseline = 'middle'
      ctx.shadowBlur = 10
      ctx.shadowColor = ctx.fillStyle = ACCENT2
      ctx.fillText('CP0XR //', PAD, mid)
      const x0 = PAD + ctx.measureText('CP0XR // ').width
      const up = this.status === 'LINK UP'
      ctx.shadowColor = ctx.fillStyle = up ? ACCENT : '#fcee0a'
      ctx.fillText(this.status, x0, mid)
      const size = `${cols}x${rows}`
      ctx.fillText(size, w - PAD - ctx.measureText(size).width, mid)
      ctx.fillRect(PAD, this.header, w - 2 * PAD, 2)

      const lw = this.hover ? 8 : 3
      ctx.lineWidth = lw
      ctx.strokeStyle = ctx.shadowColor = this.hover ? '#ffffff' : ACCENT
      ctx.strokeRect(lw / 2, lw / 2, w - lw, h - lw)
      ctx.shadowBlur = 0
    }
  })
})()
