/* global AFRAME, THREE */
// XR interaction pieces: tunable config, panel anchoring, hand/controller
// pointers with grab, and the floor grid.

// Look-and-feel values come from the server (-xr-config file) so they can be
// tuned on a headset without editing this file.
window.CP0XR = {
  cfg (key, fallback) {
    const xr = (window.CP0XR_CONFIG && window.CP0XR_CONFIG.xr) || {}
    return xr[key] ?? fallback
  }
}

/**
 * Places the entity in front of the user when an XR session starts. A fixed
 * world position would land inside or behind the user, whose real position
 * becomes the origin.
 */
AFRAME.registerComponent('ui-anchor', {
  init () {
    const scene = this.el.sceneEl
    this.home = this.el.object3D.position.clone()
    this.place = this.place.bind(this)
    // The XR camera needs a few hundred ms before it reports a real pose.
    scene.addEventListener('enter-vr', () => { this.timer = setTimeout(this.place, 500) })
    scene.addEventListener('exit-vr', () => {
      clearTimeout(this.timer)
      this.el.object3D.position.copy(this.home)
      this.el.object3D.rotation.set(0, 0, 0)
    })
  },

  place () {
    const cfg = window.CP0XR.cfg
    const cam = this.el.sceneEl.camera
    const pos = new THREE.Vector3()
    const fwd = new THREE.Vector3()
    cam.getWorldPosition(pos)
    cam.getWorldDirection(fwd)
    fwd.y = 0
    if (fwd.lengthSq() < 1e-6) { fwd.set(0, 0, -1) }
    fwd.normalize()
    const dist = +cfg('panelDistance', 1.5)
    const o = this.el.object3D
    o.position.set(
      pos.x + fwd.x * dist,
      Math.max(+cfg('panelMinHeight', 1.0), pos.y - 0.15),
      pos.z + fwd.z * dist
    )
    o.lookAt(pos.x, o.position.y, pos.z)
  }
})

/**
 * Ray pointers for XR controllers and hands. Uses the WebXR target-ray pose,
 * which fires selectstart/selectend for both trigger presses and pinches, so
 * hand-tracking-only glasses need no separate path.
 *
 * Register a target with:
 *   scene.systems['xr-pointers'].register(mesh, { grab: object3D, onHover: fn(bool) })
 */
AFRAME.registerSystem('xr-pointers', {
  init () {
    this.targets = new Map()
    this.pointers = []
    this.raycaster = new THREE.Raycaster()
    this.origin = new THREE.Vector3()
    this.dir = new THREE.Vector3()
    this.el.addEventListener('enter-vr', () => this.setup())
    this.el.addEventListener('exit-vr', () => this.pointers.forEach(p => this.release(p)))
  },

  register (mesh, opts) { this.targets.set(mesh, opts || {}) },

  setup () {
    if (this.pointers.length) { return }
    const cfg = window.CP0XR.cfg
    const scene = this.el.object3D
    const xr = this.el.renderer.xr
    for (let i = 0; i < 2; i++) {
      const ctrl = xr.getController(i)
      scene.add(ctrl)
      const p = { ctrl, connected: false, hover: null, grabbed: null, beam: new THREE.Group(), layers: [] }

      // Real geometry: 1px GL lines vanish in bright passthrough.
      const radii = [+cfg('beamCore', 0.004), +cfg('beamMid', 0.012), +cfg('beamHalo', 0.03)]
      const opacities = [0.95, 0.35, 0.12]
      radii.forEach((r, n) => {
        const geo = new THREE.CylinderGeometry(r, r, 1, 12, 1, true)
        geo.rotateX(Math.PI / 2)
        geo.translate(0, 0, -0.5) // spans z = 0 … -1, so scale.z is the length
        const mat = new THREE.MeshBasicMaterial({
          transparent: true, opacity: opacities[n], blending: THREE.AdditiveBlending,
          depthWrite: false, toneMapped: false
        })
        p.layers.push(mat)
        p.beam.add(new THREE.Mesh(geo, mat))
      })
      p.beam.visible = false // an unbound slot would otherwise draw at the origin
      ctrl.add(p.beam)

      p.reticle = new THREE.Mesh(
        new THREE.SphereGeometry(+cfg('reticleRadius', 0.012), 16, 12),
        new THREE.MeshBasicMaterial({ depthTest: false, transparent: true, toneMapped: false })
      )
      p.reticle.renderOrder = 999
      p.reticle.visible = false
      scene.add(p.reticle)

      ctrl.addEventListener('connected', e => {
        p.connected = true
        // Colour-code the hands so it is obvious which ray is which.
        const left = e.data && e.data.handedness === 'left'
        p.color = new THREE.Color(left ? cfg('leftColor', '#ff8a00') : cfg('rightColor', '#00e5ff'))
        p.layers.forEach(m => m.color.copy(p.color))
      })
      ctrl.addEventListener('disconnected', () => {
        p.connected = false
        this.release(p)
        this.setHover(p, null)
        p.beam.visible = false
        p.reticle.visible = false
      })
      ctrl.addEventListener('selectstart', () => this.grab(p))
      ctrl.addEventListener('selectend', () => this.release(p))
      this.pointers.push(p)
    }
  },

  setHover (p, mesh) {
    if (p.hover === mesh) { return }
    const others = this.pointers.filter(q => q !== p)
    const call = (m, on) => {
      const t = this.targets.get(m)
      if (t && t.onHover && !others.some(q => q.hover === m)) { t.onHover(on) }
    }
    if (p.hover) { call(p.hover, false) }
    if (mesh) { call(mesh, true) }
    p.hover = mesh
  },

  grab (p) {
    const t = p.hover && this.targets.get(p.hover)
    if (!t || !t.grab || this.pointers.some(q => q.grabbed === t.grab)) { return }
    p.grabbed = t.grab
    p.ctrl.attach(t.grab) // keeps the world transform, then follows the hand
    this.el.emit('xr-grab', { on: true })
  },

  release (p) {
    if (!p.grabbed) { return }
    const o = p.grabbed
    p.grabbed = null
    this.el.object3D.attach(o)
    // Leave it upright and facing the user rather than at the hand's tilt.
    const cam = new THREE.Vector3()
    this.el.camera.getWorldPosition(cam)
    o.lookAt(cam.x, o.position.y, cam.z)
    this.el.emit('xr-grab', { on: false })
  },

  tick () {
    if (!this.pointers.length || !this.el.is('vr-mode')) { return }
    const meshes = [...this.targets.keys()]
    const maxLen = +window.CP0XR.cfg('beamLength', 3)
    for (const p of this.pointers) {
      if (!p.connected) { continue }
      this.origin.setFromMatrixPosition(p.ctrl.matrixWorld)
      this.dir.set(0, 0, -1).transformDirection(p.ctrl.matrixWorld)
      // Hand tracking can report an identity pose for a few frames.
      const valid = this.origin.lengthSq() > 1e-6
      let hit = null
      if (valid) {
        this.raycaster.set(this.origin, this.dir)
        hit = this.raycaster.intersectObjects(meshes, false)[0] || null
      }
      if (!p.grabbed) { this.setHover(p, hit ? hit.object : null) }
      p.beam.visible = valid
      p.beam.scale.z = hit ? hit.distance : maxLen
      p.reticle.visible = !!hit
      if (hit) {
        p.reticle.position.copy(hit.point)
        p.reticle.scale.setScalar(p.grabbed ? 1.8 : 1)
        p.reticle.material.color.set(p.grabbed ? '#ffffff' : p.color)
      }
    }
  }
})

/** Neon floor grid: a spatial reference at floor level in AR and on desktop. */
AFRAME.registerComponent('neon-grid', {
  init () {
    const cfg = window.CP0XR.cfg
    const grid = new THREE.GridHelper(20, 40, cfg('gridMajor', '#ff2a6d'), cfg('gridMinor', '#05d9e8'))
    grid.material.transparent = true
    grid.material.opacity = +cfg('gridOpacity', 0.35)
    grid.material.depthWrite = false
    grid.material.toneMapped = false
    this.el.setObject3D('grid', grid)
  }
})
