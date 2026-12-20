// App icons that follow the mascot and accent chosen in Settings, like Android's Icon_<mascot>_<accent> aliases.
// AppIcon (the default) is the ghost in iris; every other pair is an alternate icon named Icon_<mascot>_<accent>.
// Rasterises the same rest silhouettes and palette Mark uses (Shared/Look.swift), with no dependencies.
import { readFileSync, writeFileSync, mkdirSync, rmSync, readdirSync } from 'node:fs'
import { crc32, deflateSync } from 'node:zlib'
const look = readFileSync(new URL('../Shared/Look.swift', import.meta.url), 'utf8')
const outline = name => {
  const xy = look.match(new RegExp('"' + name + '": "([0-9 ]+)"'))[1].split(' ').map(Number)
  const points = []
  for (let i = 0; i < xy.length; i += 2) points.push([xy[i], xy[i + 1]])
  return points
}
const mascots = [...look.matchAll(/Mascot\(id: "(\w+)", rest: "(\w+)"/g)].map(m => [m[1], m[2]])
const accents = [...look.matchAll(/Accent\("(\w+)", \[([^\]]+)\]\)/g)].map(m => [m[1], m[2].match(/0x[0-9A-F]{6}/g).map(h => Buffer.from(h.slice(2), 'hex'))])
const word = n => { const b = Buffer.alloc(4); b.writeUInt32BE(n); return b }
function chunk(name, data) {
  const block = Buffer.concat([Buffer.from(name), data])
  return Buffer.concat([word(data.length), block, word(crc32(block))])
}
// Opaque render (Light, and Tinted on black): colours are [body, eyes, background].
// Transparent render (Dark): mascot only on a clear background with a soft glow, iOS supplies the dark backdrop.
function coverage(points) {
  const width = 1024
  const body = new Float32Array(width * width)
  const eyes = new Float32Array(width * width)
  const transform = x => 512 + (x - 500) * 0.79
  for (let y = 0; y < width; ++y) {
    for (let k = 0; k < 4; ++k) {
      const v = (y + (k + 0.5) / 4 - 512) / 0.79 + 500
      const edges = []
      points.forEach(([x0, y0], i) => {
        const [x1, y1] = points[(i + 1) % points.length]
        if ((y0 > v) !== (y1 > v)) edges.push(transform(x0 + (x1 - x0) * (v - y0) / (y1 - y0)))
      })
      edges.sort((a, b) => a - b)
      const span = (start, end, target) => {
        for (let x = Math.max(0, Math.floor(start)); x < Math.min(width, end); x++)
          target[y * width + x] += (Math.min(x + 1, end) - Math.max(start, x)) / 4
      }
      for (let i = 0; i + 1 < edges.length; i += 2) span(edges[i], edges[i + 1], body)
      if (Math.abs(v - 490) < 64) {
        const dx = 43 * Math.sqrt(1 - ((v - 490) / 64) ** 2)
        for (const x of [375, 625]) span(transform(x - dx), transform(x + dx), eyes)
      }
    }
  }
  for (let i = 0; i < body.length; i++) { body[i] = Math.min(1, body[i]); eyes[i] = Math.min(body[i], eyes[i]) }
  return { body, eyes }
}
function blur(src, radius) {
  const width = 1024
  let a = Float32Array.from(src), b = new Float32Array(src.length)
  for (let pass = 0; pass < 3; pass++) {
    for (let y = 0; y < width; y++) {
      let sum = 0
      for (let x = -radius; x <= radius; x++) sum += a[y * width + Math.max(0, Math.min(width - 1, x))]
      for (let x = 0; x < width; x++) {
        b[y * width + x] = sum / (2 * radius + 1)
        sum += a[y * width + Math.min(width - 1, x + radius + 1)] - a[y * width + Math.max(0, x - radius)]
      }
    }
    for (let x = 0; x < width; x++) {
      let sum = 0
      for (let y = -radius; y <= radius; y++) sum += b[Math.max(0, Math.min(width - 1, y)) * width + x]
      for (let y = 0; y < width; y++) {
        a[y * width + x] = sum / (2 * radius + 1)
        sum += b[Math.min(width - 1, y + radius + 1) * width + x] - b[Math.max(0, y - radius) * width + x]
      }
    }
  }
  return a
}
function png(pixels, channels) {
  const width = 1024
  return Buffer.concat([Buffer.from('89504e470d0a1a0a', 'hex'),
    chunk('IHDR', Buffer.concat([word(width), word(width), Buffer.from([8, channels === 4 ? 6 : 2, 0, 0, 0])])),
    chunk('IDAT', deflateSync(pixels, { level: 9 })), chunk('IEND', Buffer.alloc(0))])
}
function render(cover, [body, eyes, background]) {
  const width = 1024
  const pixels = Buffer.alloc((1 + width * 3) * width)
  for (let y = 0; y < width; y++) for (let x = 0; x < width; x++) {
    const i = y * width + x
    const c = cover.body[i], e = cover.eyes[i]
    for (let k = 0; k < 3; k++) {
      pixels[y * (width * 3 + 1) + 1 + x * 3 + k] = Math.round(background[k] * (1 - c) + body[k] * (c - e) + eyes[k] * e)
    }
  }
  return png(pixels, 3)
}
function renderClear(cover, [body, eyes]) {
  const width = 1024
  const glow = blur(cover.body, 30)
  const pixels = Buffer.alloc((1 + width * 4) * width)
  for (let y = 0; y < width; y++) for (let x = 0; x < width; x++) {
    const i = y * width + x
    const c = cover.body[i], e = cover.eyes[i]
    const g = Math.min(1, glow[i] * 0.55) * (1 - c)
    const alpha = c + g
    const o = y * (width * 4 + 1) + 1 + x * 4
    for (let k = 0; k < 3; k++) {
      const mascot = c > 0 ? (body[k] * (c - e) + eyes[k] * e) / c : 0
      pixels[o + k] = alpha > 0 ? Math.round((mascot * c + body[k] * g) / alpha) : 0
    }
    pixels[o + 3] = Math.round(Math.min(1, alpha) * 255)
  }
  return png(pixels, 4)
}
const assets = new URL('../App/Assets.xcassets/', import.meta.url)
for (const entry of readdirSync(assets)) {
  if (entry.endsWith('.appiconset') && entry !== 'AppIcon.appiconset') rmSync(new URL(entry, assets), { recursive: true })
}
const names = []
const dark = bg => bg.map(v => Math.round(v * 0.35))
const grey = [Buffer.from([236, 236, 236]), Buffer.from([0, 0, 0]), Buffer.from([0, 0, 0])]
function iconSet(name, points, colors) {
  const cover = coverage(points)
  const dir = new URL(name + '.appiconset/', assets)
  mkdirSync(dir, { recursive: true })
  const images = []
  const write = (filename, palette, appearance) => {
    writeFileSync(new URL(filename, dir), appearance === 'dark' ? renderClear(cover, palette) : render(cover, palette))
    images.push({ filename, idiom: 'universal', platform: 'ios', size: '1024x1024',
      ...(appearance ? { appearances: [{ appearance: 'luminosity', value: appearance }] } : {}) })
  }
  write('Light.png', [colors[0], colors[1], colors[2]])
  write('Dark.png', [colors[4], dark(colors[6]), colors[6]], 'dark')
  write('Tinted.png', grey, 'tinted')
  writeFileSync(new URL('Contents.json', dir), JSON.stringify({ images, info: { author: 'xcode', version: 1 } }, null, 2) + '\n')
}
const only = process.argv[2]
for (const [mascot, rest] of mascots) {
  const points = outline(rest)
  for (const [accent, colors] of accents) {
    if (mascot === 'ghost' && accent === 'iris') { iconSet('AppIcon', points, colors); continue }
    const name = `Icon_${mascot}_${accent}`
    names.push(name)
    if (!only || only === name) iconSet(name, points, colors)
  }
}
writeFileSync(new URL('../App/AlternateIcons.txt', import.meta.url), names.join(' ') + '\n')
console.log(`AppIcon + ${names.length} alternate icons`)
