/* global AFRAME, THREE */
/**
 * Spatial audio feedback for the terminal: a soft tick on output and a chime
 * on BEL, played through the Resonance room so they come from the panel.
 * Listens for `term-output` and `term-bell` on its entity.
 */
AFRAME.registerComponent('term-audio', {
  schema: {
    room: { type: 'selector' },
    gain: { default: 0.5 },
    minInterval: { default: 70 } // ms between output ticks
  },

  init () {
    this.last = 0
    this.matrix = new THREE.Matrix4()
    if (window.CP0XR.cfg('mute', false)) { return }
    this.el.addEventListener('term-output', () => this.tick_())
    this.el.addEventListener('term-bell', () => this.bell())
    this.el.sceneEl.addEventListener('xr-grab', e => this.tone(e.detail.on ? 660 : 440, 0.08))
  },

  /** Lazily builds the Resonance source; returns false until audio can play. */
  ready () {
    const room = this.data.room && this.data.room.components['resonance-audio-room']
    if (!room || room.audioContext.state !== 'running') { return false }
    if (!this.source) {
      this.room = room
      this.ctx = room.audioContext
      this.source = room.resonanceAudioScene.createSource()
      const n = Math.floor(this.ctx.sampleRate * 0.02)
      this.click = this.ctx.createBuffer(1, n, this.ctx.sampleRate)
      const d = this.click.getChannelData(0)
      for (let i = 0; i < n; i++) { d[i] = (Math.random() * 2 - 1) * Math.pow(1 - i / n, 3) }
    }
    // The panel can be moved, so place the source relative to the room each time.
    this.el.sceneEl.object3D.updateMatrixWorld()
    this.matrix.copy(this.room.el.object3D.matrixWorld).invert().multiply(this.el.object3D.matrixWorld)
    this.source.setFromMatrix(this.matrix)
    return true
  },

  out (node, level) {
    const g = this.ctx.createGain()
    g.gain.value = level * this.data.gain
    node.connect(g)
    g.connect(this.source.input)
    return g
  },

  tick_ () {
    const now = performance.now()
    if (now - this.last < this.data.minInterval || !this.ready()) { return }
    this.last = now
    const src = this.ctx.createBufferSource()
    src.buffer = this.click
    src.playbackRate.value = 0.8 + Math.random() * 0.6
    const hp = this.ctx.createBiquadFilter()
    hp.type = 'highpass'
    hp.frequency.value = 1800
    src.connect(hp)
    this.out(hp, 0.6)
    src.start()
  },

  tone (freq, dur) {
    if (!this.ready()) { return }
    const t = this.ctx.currentTime
    const osc = this.ctx.createOscillator()
    osc.type = 'square'
    osc.frequency.value = freq
    const g = this.out(osc, 0.25)
    g.gain.setValueAtTime(g.gain.value, t)
    g.gain.exponentialRampToValueAtTime(0.0001, t + dur)
    osc.start(t)
    osc.stop(t + dur)
  },

  bell () {
    this.tone(880, 0.12)
    setTimeout(() => this.tone(1320, 0.18), 90)
  }
})
