// Rasterise the same rest silhouette and palette used by Mark, without touching AppIcon.
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs'
import { crc32, deflateSync } from 'node:zlib'
const look = readFileSync(new URL('../Shared/Look.swift', import.meta.url), 'utf8')
const xy = look.match(/"ghostish": "([0-9 ]+)"/)[1].split(' ').map(Number)
const points = []
for (let i = 0; i < xy.length; i += 2) points.push([xy[i], xy[i + 1]])
const word = n => { const b = Buffer.alloc(4); b.writeUInt32BE(n); return b }
function chunk(name, data) {
  const block = Buffer.concat([Buffer.from(name), data])
  return Buffer.concat([word(data.length), block, word(crc32(block))])
}
function render([body, eyes, background]) {
  const width = 1024
  const pixels = Buffer.alloc((1 + width * 3) * width)
  const transform = x => 512 + (x - 500) * 0.79
  for (let y = 0; y < width; ++y) {
    const row = new Float64Array(width * 3)
    // Four subpixel scanlines. Integrate the horizontal coverage of each span.
    for (let k = 0; k < 4; ++k) {
      const v = (y + (k + 0.5) / 4 - 512) / 0.79 + 500
      const edges = []
      points.forEach(([x0, y0], i) => {
        const [x1, y1] = points[(i + 1) % points.length]
        if ((y0 > v) !== (y1 > v)) edges.push(transform(x0 + (x1 - x0) * (v - y0) / (y1 - y0)))
      })
      edges.sort((a,b) => a - b)
      const span = (start, end, color, under) => {
        for (let x = Math.floor(start); x < end; x++) {
          const weight = (Math.min(x + 1, end) - Math.max(start, x)) / 4
          for (let c = 0; c < 3; c++) row[x * 3 + c] += weight * (color[c] - under[c])
        }
      }
      for (let i = 0; i < edges.length; i += 2) span(edges[i], edges[i + 1], body, background)
      if (Math.abs(v - 490) < 64) {
        const dx = 43 * Math.sqrt(1 - ((v - 490) / 64) ** 2)
        for (const x of [375,625]) span(transform(x - dx), transform(x + dx), eyes, body)
      }
    }
    const offset = y * (width * 3 + 1) + 1
    row.forEach((value,i) => { pixels[offset + i] = Math.round(background[i % 3] + value) })
  }
  return Buffer.concat([Buffer.from('89504e470d0a1a0a','hex'),
    chunk('IHDR',Buffer.concat([word(width),word(width),Buffer.from([8,2,0,0,0])])),
    chunk('IDAT',deflateSync(pixels)), chunk('IEND',Buffer.alloc(0))])
}
for (const [id, name] of [['forest','ForestGhost'],['violet','VioletGhost']]) {
  const palette = look.split('\n').find(line => line.includes('Accent("' + id + '"')).match(/0x[0-9A-F]{6}/g)
  const colors = palette.map(hex => Buffer.from(hex.slice(2),'hex'))
  const dir = new URL('../App/Assets.xcassets/' + name + '.appiconset/', import.meta.url)
  mkdirSync(dir, {recursive:true})
  const images = ['Light','Dark'].map((mode,i) => {
    const filename = mode + '.png'
    writeFileSync(new URL(filename,dir),render(colors.slice(i*4)))
    return { filename, idiom:'universal', platform:'ios', size:'1024x1024',
      ...(i ? { appearances:[{appearance:'luminosity',value:'dark'}] } : {}) }
  })
  writeFileSync(new URL('Contents.json',dir), JSON.stringify({images, info:{author:'xcode',version:1}}, null, 2))
}
