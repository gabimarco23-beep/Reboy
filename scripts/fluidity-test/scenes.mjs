// Petites scènes de jeu dessinées à la main : à chaque image entière, tout tombe sur un pixel entier
// de la console, comme dans un vrai jeu ; entre deux, les objets sont à mi-chemin.
export const W = 240, H = 160, SCALE = 4

const hash = (x, y, s) => { let h = (x * 374761393 + y * 668265263 + s * 2147483647) | 0; h = Math.imul(h ^ (h >>> 13), 1274126177); return ((h ^ (h >>> 16)) >>> 0) / 4294967296 }
const mod = (a, n) => ((a % n) + n) % n
// Position entière aux images entières, interpolée entre les deux
const pos = (f, n) => { const i = Math.floor(n), t = n - i; return Math.round(f(i)) * (1 - t) + (t ? Math.round(f(i + 1)) * t : 0) }
function paint(scale, color) {
  const o = new Uint8ClampedArray(W * H * scale * scale * 4)
  for (let y = 0, i = 0; y < H * scale; y++) for (let x = 0; x < W * scale; x++, i += 4) {
    const c = color((x + 0.5) / scale, (y + 0.5) / scale)
    o[i] = c[0]; o[i + 1] = c[1]; o[i + 2] = c[2]; o[i + 3] = 255
  }
  return o
}
// Décor en tuiles : herbe, buissons, briques
function tiles(x, y, seed) {
  x = Math.floor(x); y = Math.floor(y)
  const k = Math.floor(hash(x >> 4, y >> 4, seed) * 4), px = mod(x, 16), py = mod(y, 16)
  if (k === 0) return [90, 170 + (hash(px, py, 1) > 0.8 ? 30 : 0), 80]
  if (k === 1) return py % 8 === 0 || (px + (py >> 3) * 8) % 16 === 0 ? [110, 60, 50] : [190, 100, 70]
  if (k === 2) return (px - 8) ** 2 + (py - 8) ** 2 < 45 ? [30, 110 + px * 4, 50] : [90, 170, 80]
  return hash(px, py, 7) > 0.6 ? [200, 190, 120] : [215, 205, 140]
}
function sprite(x, y, hue) {
  x = Math.floor(x); y = Math.floor(y)
  if (x < 0 || y < 0 || x >= 16 || y >= 24) return null
  if ((x < 3 || x > 12) && y > 8 && y < 18) return [240, 200, 160]
  if (x < 3 || x > 12) return null
  if (y < 9) return y > 3 && y < 7 && (x === 6 || x === 9) ? [20, 20, 30] : y < 3 ? hue : [240, 200, 160]
  return y < 18 ? hue : x === 7 || x === 8 ? null : [50, 60, 140]
}
const hud = (x, y) => y < 12 ? (y > 3 && y < 9 && hash(x >> 1, y >> 1, 3) > 0.5 && x < 90 ? [255, 255, 255] : [20, 20, 40]) : null

export const scenes = [
  {
    name: 'defilement-lent', gain: 8,
    draw: (n, s) => { const cam = pos(i => i, n); return paint(s, (x, y) => hud(x | 0, y | 0) ?? sprite(x - 112, y - 70, [200, 40, 40]) ?? tiles(x + cam, y, 5)) },
  },
  {
    name: 'defilement-rapide', gain: 5,
    draw: (n, s) => {
      const cam = pos(i => i * 7, n), camY = pos(i => i * 2, n), e1 = pos(i => 180 - i * 5, n), e2 = pos(i => 30 + i * 4, n)
      return paint(s, (x, y) => hud(x | 0, y | 0) ?? sprite(x - 112, y - 70, [200, 40, 40]) ?? sprite(x - e1, y - 110, [200, 200, 40]) ?? sprite(x - e2, y - 30, [150, 40, 200]) ?? tiles(x + cam, y + camY, 5))
    },
  },
  {
    name: 'parallaxe', gain: 5,
    draw: (n, s) => {
      const near = pos(i => i * 4, n), far = pos(i => i, n)
      return paint(s, (x, y) => sprite(x - 100, y - 96, [200, 40, 40]) ?? (y >= 120 ? tiles(x + near, y, 9)
        : Math.floor(y) > 100 - hash(Math.floor((x + far) / 12), 0, 4) * 60 ? (Math.floor(x + far) % 6 < 2 && Math.floor(y) % 8 < 3 ? [250, 230, 120] : [60, 70, 110]) : [120, 180, 240]))
    },
  },
  {
    name: 'briques', gain: 5,
    draw: (n, s) => { const cam = pos(i => i * 3, n); return paint(s, (x, y) => { x = Math.floor(x + cam); y = Math.floor(y); return y % 8 === 0 || (x + (y >> 3) * 8) % 16 === 0 ? [110, 60, 50] : [190, 100, 70] }) },
  },
  {
    name: 'sol-3d', gain: 1,
    draw: (n, s) => paint(s, (x, y) => {
      if (y < 50) return [120, 180, 240]
      const d = 1400 / (y - 44), a = n * 0.02, sx = (x - 120) * d / 120
      return tiles(400 + sx * Math.cos(a) - d * Math.sin(a), 400 + sx * Math.sin(a) + d * Math.cos(a) + n * 2, 5)
    }),
  },
  {
    // Changement d'écran d'un coup : ni fantôme ni bouillie, on garde l'une des deux images
    name: 'changement-de-scene', min: 19,
    draw: (n, s) => paint(s, (x, y) => n < 2.5 ? tiles(x, y, 5) : [y, 40, x]),
  },
  {
    name: 'fondu-au-noir', gain: 2,
    draw: (n, s) => { const k = 1 - n * 0.12; return paint(s, (x, y) => tiles(x, y, 5).map(c => Math.round(c * k))) },
  },
]
