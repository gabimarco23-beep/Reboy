// Vérifie les shaders du mode fluidité (MotionShaders.kt, GameRenderer.kt) dans Chromium (WebGL 2).
// Chaque scène sait se dessiner à n'importe quel instant : on compare l'image fabriquée par ReBoy
// à la vraie image intermédiaire, et à ce qu'on voit sans le mode (l'image précédente répétée).
//   node scripts/fluidity-test/test.mjs [dossier pour les images]
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'
import { cpus } from 'node:os'
import { scenes } from './scenes.mjs'
const { chromium } = createRequire(import.meta.url)('playwright')

const src = f => readFileSync(fileURLToPath(new URL('../../app/src/main/java/com/reboy/ui/game/' + f, import.meta.url)), 'utf8')
// Lit les « const val NOM = AUTRE + """…""" » du code Kotlin
function constants(code) {
  const raw = {}
  for (const m of code.matchAll(/const val (\w+) = ((?:\w+ \+ )*"""[\s\S]*?"""(?: \+ \w+)*)/g)) raw[m[1]] = m[2]
  const get = n => raw[n].split(/("""[\s\S]*?""")/).map(p => p.startsWith('"""') ? p.slice(3, -3)
    : p.split('+').map(x => x.trim()).filter(Boolean).map(get).join('')).join('')
  return get
}
const motion = constants(src('MotionShaders.kt'))
const render = constants(src('GameRenderer.kt'))
const filters = ['SHARP', 'SMOOTH', 'ANIME4K', 'HQ', 'LCD', 'CRT']
const shaders = {
  vertexMotion: motion('VERTEX'), search: motion('SEARCH'), agree: motion('AGREE'), pick: motion('PICK'), vertex: render('VERTEX'),
  direct: Object.fromEntries(filters.map(f => [f, render('HEADER') + render('DIRECT') + render(f) + render('MAIN_DIRECT')])),
  between: Object.fromEntries(filters.map(f => [f, render('HEADER') + render('BETWEEN') + render(f) + render('MAIN_BETWEEN')])),
}

// Tout se passe dans la page (dessin, comparaison) : rien de lourd ne traverse Playwright
function gpu(shaders) {
  const canvas = document.createElement('canvas'); canvas.width = W * SCALE; canvas.height = H * SCALE
  const gl = canvas.getContext('webgl2', { preserveDrawingBuffer: true })
  const program = (v, f) => {
    const p = gl.createProgram()
    for (const [t, s] of [[gl.VERTEX_SHADER, v], [gl.FRAGMENT_SHADER, f]]) {
      const sh = gl.createShader(t); gl.shaderSource(sh, s); gl.compileShader(sh)
      if (!gl.getShaderParameter(sh, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(sh) + s)
      gl.attachShader(p, sh)
    }
    gl.linkProgram(p)
    if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(p))
    return p
  }
  const texture = (w, h, filter, data = null) => {
    const t = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, t)
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, w, h, 0, gl.RGBA, gl.UNSIGNED_BYTE, data)
    for (const k of [gl.TEXTURE_MIN_FILTER, gl.TEXTURE_MAG_FILTER]) gl.texParameteri(gl.TEXTURE_2D, k, filter)
    for (const k of [gl.TEXTURE_WRAP_S, gl.TEXTURE_WRAP_T]) gl.texParameteri(gl.TEXTURE_2D, k, gl.CLAMP_TO_EDGE)
    return t
  }
  const search = program(shaders.vertexMotion, shaders.search), agree = program(shaders.vertexMotion, shaders.agree), pick = program(shaders.vertexMotion, shaders.pick)
  const direct = {}, between = {}
  for (const f in shaders.direct) { direct[f] = program(shaders.vertex, shaders.direct[f]); between[f] = program(shaders.vertex, shaders.between[f]) }
  const buf = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, buf)
  gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, 1, 0, 0, 1, 1, 1, 0, -1, -1, 0, 1, 1, -1, 1, 1]), gl.STATIC_DRAW)
  const draw = (p, target, w, h, textures, set) => {
    gl.bindFramebuffer(gl.FRAMEBUFFER, target && gl.createFramebuffer())
    if (target) gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, target, 0)
    gl.viewport(0, 0, w, h); gl.useProgram(p)
    Object.entries(textures).forEach(([n, t], i) => { gl.activeTexture(gl.TEXTURE0 + i); gl.bindTexture(gl.TEXTURE_2D, t); gl.uniform1i(gl.getUniformLocation(p, n), i) })
    gl.activeTexture(gl.TEXTURE0)
    set(n => gl.getUniformLocation(p, n))
    for (const [n, off] of [['aPos', 0], ['aUv', 8]]) { const a = gl.getAttribLocation(p, n); if (a >= 0) { gl.enableVertexAttribArray(a); gl.vertexAttribPointer(a, 2, gl.FLOAT, false, 16, off) } }
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
  }
  const bw = Math.ceil(W / 8), bh = Math.ceil(H / 8)
  const upload = a => texture(W, H, gl.LINEAR, a)
  const common = u => { gl.uniform1i(u('uFactor'), 1); gl.uniform4iv(u('uScreens'), [0, 0, W, H, 0, 0, W, H]) }
  const show = u => { gl.uniform2f(u('uTexSize'), W, H); gl.uniform1f(u('uScale'), SCALE); gl.uniform4f(u('uBounds'), 0, 0, W, H) }
  const read = () => { const o = new Uint8Array(W * H * SCALE * SCALE * 4); gl.readPixels(0, 0, W * SCALE, H * SCALE, gl.RGBA, gl.UNSIGNED_BYTE, o); return o }
  const run = (frames, t, filter) => {
    const tex = frames.map(upload)
    let field = texture(bw, bh, gl.NEAREST, new Uint8Array(bw * bh * 4).fill(128))
    for (let i = 1; i < tex.length; i++) {
      const next = texture(bw, bh, gl.NEAREST)
      draw(search, next, bw, bh, { uPrev: tex[i - 1], uCur: tex[i], uPrior: field }, common)
      field = texture(bw, bh, gl.NEAREST)
      draw(agree, field, bw, bh, { uPrev: tex[i - 1], uCur: tex[i], uPrior: next }, common)
    }
    const [a, b] = tex.slice(-2), map = texture(W * 2, H * 2, gl.NEAREST)
    draw(pick, map, W * 2, H * 2, { uPrev: a, uCur: b, uField: field }, u => { common(u); gl.uniform1f(u('uTime'), t) })
    draw(between[filter], null, W * SCALE, H * SCALE, { uTex: b, uPrev: a, uMotion: map }, u => { show(u); gl.uniform1f(u('uTime'), t); gl.uniform1f(u('uFactor'), 1) })
    if (gl.getError()) throw new Error('erreur OpenGL')
    return read()
  }
  const plain = (frame, filter) => { draw(direct[filter], null, W * SCALE, H * SCALE, { uTex: upload(frame) }, show); return read() }
  const mse = (a, b) => { let s = 0; for (let i = 0; i < a.length; i++) if (i % 4 < 3) s += (a[i] - b[i]) ** 2; return s / (a.length * 0.75) }
  const db = m => m < 1e-4 ? 99 : 10 * Math.log10(65025 / m)
  // L'image de la console est lue en B, G, R ; l'écran sort en R, G, B, de bas en haut
  const swap = f => { const o = new Uint8Array(f); for (let i = 0; i < o.length; i += 4) { o[i] = f[i + 2]; o[i + 2] = f[i] } return o }
  const flip = f => { const row = W * SCALE * 4, o = new Uint8Array(f.length); for (let y = 0; y < H * SCALE; y++) o.set(f.subarray(y * row, (y + 1) * row), (H * SCALE - 1 - y) * row); return o }
  const png = d => { const c = document.createElement('canvas'); c.width = W * SCALE; c.height = H * SCALE; c.getContext('2d').putImageData(new ImageData(new Uint8ClampedArray(d), c.width), 0, 0); return c.toDataURL() }
  window.scene = i => {
    const s = scenes[i], frames = [0, 1, 2, 3].map(n => swap(s.draw(n, 1))), before = flip(plain(frames[2], 'SHARP'))
    return [0.25, 0.5, 0.75].map(t => {
      const truth = s.draw(2 + t, SCALE), made = flip(run(frames, t, 'SHARP'))
      return { t, without: db(mse(before, truth)), with: db(mse(made, truth)), images: t === 0.5 && { vrai: png(truth), reboy: png(made), avant: png(before) } }
    })
  }
  // Aux instants 0 et 1, chaque filtre doit redonner exactement l'image du jeu
  window.filter = f => {
    const [a, b] = [2, 3].map(n => swap(scenes[0].draw(n, 1)))
    return [[0, a], [1, b]].map(([t, ref]) => { const made = run([a, b], t, f); return { t, gap: mse(made, plain(ref, f)) } })
  }
}

const lib = readFileSync(new URL('./scenes.mjs', import.meta.url), 'utf8').replace(/^export /gm, '')
const browser = await chromium.launch({ args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader'] })
const out = process.argv[2]
if (out) mkdirSync(out, { recursive: true })
let failed = 0
const check = (name, ok, text) => { console.log((ok ? 'OK    ' : 'ÉCHEC ') + name + ' : ' + text); if (!ok) failed++ }
const jobs = [
  ...scenes.map((s, i) => async page => {
    for (const r of await page.evaluate(i => window.scene(i), i)) {
      check(`${s.name} t=${r.t}`, r.with >= (s.min ?? r.without + s.gain), `${r.without.toFixed(1)} dB sans, ${r.with.toFixed(1)} dB avec`)
      if (out) for (const n in r.images) writeFileSync(`${out}/${s.name}-${n}.png`, Buffer.from(r.images[n].split(',')[1], 'base64'))
    }
  }),
  ...filters.map(f => async page => {
    for (const r of await page.evaluate(f => window.filter(f), f)) check(`filtre ${f} t=${r.t}`, r.gap < 0.5, `écart ${r.gap.toFixed(3)}`)
  }),
]
await Promise.all(Array.from({ length: Math.min(4, cpus().length) }, async () => {
  const page = await browser.newPage()
  await page.addScriptTag({ content: lib + ';(' + gpu + ')(' + JSON.stringify(shaders) + ')' })
  for (let job; (job = jobs.shift());) await job(page)
}))
await browser.close()
process.exit(failed ? 1 : 0)
