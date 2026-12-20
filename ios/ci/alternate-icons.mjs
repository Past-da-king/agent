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
function render(points, [body, eyes, background]) {
  const width = 1024
  const pixels = Buffer.alloc((1 + width * 3) * width)
  const transform = x => 512 + (x - 500) * 0.79
  for (let y = 0; y < width; ++y) {
    const row = new Float64Array(width * 3)
    for (let k = 0; k < 4; ++k) {
      const v = (y + (k + 0.5) / 4 - 512) / 0.79 + 500
      const edges = []
      points.forEach(([x0, y0], i) => {
        const [x1, y1] = points[(i + 1) % points.length]
        if ((y0 > v) !== (y1 > v)) edges.push(transform(x0 + (x1 - x0) * (v - y0) / (y1 - y0)))
      })
      edges.sort((a, b) => a - b)
      const span = (start, end, color, under) => {
        for (let x = Math.floor(start); x < end; x++) {
          const weight = (Math.min(x + 1, end) - Math.max(start, x)) / 4
          for (let c = 0; c < 3; c++) row[x * 3 + c] += weight * (color[c] - under[c])
        }
      }
      for (let i = 0; i + 1 < edges.length; i += 2) span(edges[i], edges[i + 1], body, background)
      if (Math.abs(v - 490) < 64) {
        const dx = 43 * Math.sqrt(1 - ((v - 490) / 64) ** 2)
        for (const x of [375, 625]) span(transform(x - dx), transform(x + dx), eyes, body)
      }
    }
    const offset = y * (width * 3 + 1) + 1
    row.forEach((value, i) => { pixels[offset + i] = Math.max(0, Math.min(255, Math.round(background[i % 3] + value))) })
  }
  return Buffer.concat([Buffer.from('89504e470d0a1a0a', 'hex'),
    chunk('IHDR', Buffer.concat([word(width), word(width), Buffer.from([8, 2, 0, 0, 0])])),
    chunk('IDAT', deflateSync(pixels, { level: 9 })), chunk('IEND', Buffer.alloc(0))])
}
const assets = new URL('../App/Assets.xcassets/', import.meta.url)
for (const entry of readdirSync(assets)) {
  if (entry.endsWith('.appiconset') && entry !== 'AppIcon.appiconset') rmSync(new URL(entry, assets), { recursive: true })
}
const names = []
const grey = [Buffer.from([236, 236, 236]), Buffer.from([0, 0, 0]), Buffer.from([0, 0, 0])]
function iconSet(name, points, colors, tinted) {
  const dir = new URL(name + '.appiconset/', assets)
  mkdirSync(dir, { recursive: true })
  const images = []
  const write = (filename, palette, appearance) => {
    writeFileSync(new URL(filename, dir), render(points, palette))
    images.push({ filename, idiom: 'universal', platform: 'ios', size: '1024x1024',
      ...(appearance ? { appearances: [{ appearance: 'luminosity', value: appearance }] } : {}) })
  }
  write('Light.png', [colors[0], colors[1], colors[2]])
  write('Dark.png', [colors[4], colors[5], colors[6]], 'dark')
  if (tinted) write('Tinted.png', grey, 'tinted')
  writeFileSync(new URL('Contents.json', dir), JSON.stringify({ images, info: { author: 'xcode', version: 1 } }, null, 2) + '\n')
}
const only = process.argv[2]
for (const [mascot, rest] of mascots) {
  const points = outline(rest)
  for (const [accent, colors] of accents) {
    if (mascot === 'ghost' && accent === 'iris') { iconSet('AppIcon', points, colors, true); continue }
    const name = `Icon_${mascot}_${accent}`
    names.push(name)
    if (!only || only === name) iconSet(name, points, colors, false)
  }
}
writeFileSync(new URL('../App/AlternateIcons.txt', import.meta.url), names.join(' ') + '\n')
console.log(`AppIcon + ${names.length} alternate icons`)
