/**
 * Self-contained QR Code model 2 encoder (ISO/IEC 18004).
 *
 * This is an original, dependency-free implementation of the standard QR Code
 * symbol layout: byte-mode data, Reed-Solomon error correction over GF(2^8),
 * block interleaving, function-pattern placement, the eight data-masking
 * patterns and their penalty scoring, and format/version information.
 *
 * The module layout and the standard tables below follow ISO/IEC 18004. The
 * symbol output has been verified cell-by-cell against the MIT-licensed
 * `qrcode` reference implementation (qrcode@1.5.4, Copyright (c) 2009 Kazuhiko
 * Arase and 2011 Ryan Day), which is the same specification rendered by
 * independent code. "QR Code" is a registered trademark of DENSO WAVE
 * INCORPORATED.
 *
 * Only `node:` builtins are used.
 * @module @local/dsh-miyoushe-checkin/qr
 */

import { deflateSync } from 'node:zlib'
import { Buffer } from 'node:buffer'

// ---------------------------------------------------------------------------
// Galois field GF(2^8), primitive polynomial 0x11D
// ---------------------------------------------------------------------------

const EXP = new Uint8Array(512)
const LOG = new Uint8Array(256)

;(function initGfTables () {
  let x = 1
  for (let i = 0; i < 255; i++) {
    EXP[i] = x
    LOG[x] = i
    x <<= 1
    if (x & 0x100) x ^= 0x11d
  }
  // Double the anti-log table so a product never needs a modulo 255 step.
  for (let i = 255; i < 512; i++) EXP[i] = EXP[i - 255]
})()

function gfMul (a, b) {
  if (a === 0 || b === 0) return 0
  return EXP[LOG[a] + LOG[b]]
}

/** Number of binary digits of a value, used for BCH shift alignment. */
function bchDigit (value) {
  let digits = 0
  while (value !== 0) {
    digits++
    value >>>= 1
  }
  return digits
}

// ---------------------------------------------------------------------------
// Standard tables
// ---------------------------------------------------------------------------

/** Error-correction level bits for the format information. */
const EC_LEVELS = { L: 1, M: 0, Q: 3, H: 2 }

/** Total codewords (data + error correction) for versions 1-40. */
const TOTAL_CODEWORDS = [
  0, 26, 44, 70, 100, 134, 172, 196, 242, 292, 346,
  404, 466, 532, 581, 655, 733, 815, 901, 991, 1085,
  1156, 1258, 1364, 1474, 1588, 1706, 1828, 1921, 2051, 2185,
  2323, 2465, 2611, 2761, 2876, 3034, 3196, 3362, 3532, 3706,
]

/** Number of error-correction blocks, indexed by (version - 1) * 4 + level. */
const EC_BLOCKS = [
  1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 2, 2, 1, 2, 2, 4, 1, 2, 4, 4, 2, 4, 4, 4,
  2, 4, 6, 5, 2, 4, 6, 6, 2, 5, 8, 8, 4, 5, 8, 8, 4, 5, 8, 11, 4, 8, 10, 11,
  4, 9, 12, 16, 4, 9, 16, 16, 6, 10, 12, 18, 6, 10, 17, 16, 6, 11, 16, 19,
  6, 13, 18, 21, 7, 14, 21, 25, 8, 16, 20, 25, 8, 17, 23, 25, 9, 17, 23, 34,
  9, 18, 25, 30, 10, 20, 27, 32, 12, 21, 29, 35, 12, 23, 34, 37, 12, 25, 34, 40,
  13, 26, 35, 42, 14, 28, 38, 45, 15, 29, 40, 48, 16, 31, 43, 51, 17, 33, 45, 54,
  18, 35, 48, 57, 19, 37, 51, 60, 19, 38, 53, 63, 20, 40, 56, 66, 21, 43, 59, 70,
  22, 45, 62, 74, 24, 47, 65, 77, 25, 49, 68, 81,
]

/** Total error-correction codewords, indexed by (version - 1) * 4 + level. */
const EC_CODEWORDS = [
  7, 10, 13, 17, 10, 16, 22, 28, 15, 26, 36, 44, 20, 36, 52, 64, 26, 48, 72, 88,
  36, 64, 96, 112, 40, 72, 108, 130, 48, 88, 132, 156, 60, 110, 160, 192,
  72, 130, 192, 224, 80, 150, 224, 264, 96, 176, 260, 308, 104, 198, 288, 352,
  120, 216, 320, 384, 132, 240, 360, 432, 144, 280, 408, 480, 168, 308, 448, 532,
  180, 338, 504, 588, 196, 364, 546, 650, 224, 416, 600, 700, 224, 442, 644, 750,
  252, 476, 690, 816, 270, 504, 750, 900, 300, 560, 810, 960, 312, 588, 870, 1050,
  336, 644, 952, 1110, 360, 700, 1020, 1200, 390, 728, 1050, 1260, 420, 784, 1140, 1350,
  450, 812, 1200, 1440, 480, 868, 1290, 1530, 510, 924, 1350, 1620, 540, 980, 1440, 1710,
  570, 1036, 1530, 1800, 570, 1064, 1590, 1890, 600, 1120, 1680, 1980, 630, 1204, 1770, 2100,
  660, 1260, 1860, 2220, 720, 1316, 1950, 2310, 750, 1372, 2040, 2430,
]

/** Generator polynomial for the 18-bit version information (BCH(18,6)). */
const G18 = (1 << 12) | (1 << 11) | (1 << 10) | (1 << 9) | (1 << 8) | (1 << 5) | (1 << 2) | (1 << 0)
const G18_BCH = bchDigit(G18)

/** Generator and mask for the 15-bit format information (BCH(15,5)). */
const G15 = (1 << 10) | (1 << 8) | (1 << 5) | (1 << 4) | (1 << 2) | (1 << 1) | (1 << 0)
const G15_MASK = (1 << 14) | (1 << 12) | (1 << 10) | (1 << 4) | (1 << 1)
const G15_BCH = bchDigit(G15)

// ---------------------------------------------------------------------------
// Bit matrix
// ---------------------------------------------------------------------------

/** Flat module matrix with a reservation mask; reserved modules are never masked. */
class BitMatrix {
  constructor (size) {
    this.size = size
    this.data = new Uint8Array(size * size)
    this.reserved = new Uint8Array(size * size)
  }

  set (row, col, value, isReserved) {
    const index = row * this.size + col
    this.data[index] = value ? 1 : 0
    if (isReserved) this.reserved[index] = 1
  }

  get (row, col) {
    return this.data[row * this.size + col]
  }

  isReserved (row, col) {
    return this.reserved[row * this.size + col] === 1
  }

  xor (row, col, value) {
    const index = row * this.size + col
    this.data[index] = this.data[index] ^ (value ? 1 : 0)
  }
}

// ---------------------------------------------------------------------------
// Function patterns
// ---------------------------------------------------------------------------

/** Finder pattern top-left corners: (row, col). */
function finderPositions (version) {
  const size = symbolSize(version)
  return [
    [0, 0],
    [size - 7, 0],
    [0, size - 7],
  ]
}

/** Alignment pattern center coordinates for a version, excluding finder corners. */
function alignmentPositions (version) {
  if (version === 1) return []
  const count = Math.floor(version / 7) + 2
  const size = symbolSize(version)
  const interval = size === 145 ? 26 : Math.ceil((size - 13) / (2 * count - 2)) * 2
  const coords = [size - 7]
  for (let i = 1; i < count - 1; i++) coords[i] = coords[i - 1] - interval
  coords.push(6)
  coords.reverse()

  const positions = []
  for (let i = 0; i < coords.length; i++) {
    for (let j = 0; j < coords.length; j++) {
      if ((i === 0 && j === 0) || (i === 0 && j === coords.length - 1) || (i === coords.length - 1 && j === 0)) continue
      positions.push([coords[i], coords[j]])
    }
  }
  return positions
}

function setupFinderPattern (matrix, version) {
  const size = matrix.size
  for (const [row0, col0] of finderPositions(version)) {
    for (let r = -1; r <= 7; r++) {
      if (row0 + r <= -1 || size <= row0 + r) continue
      for (let c = -1; c <= 7; c++) {
        if (col0 + c <= -1 || size <= col0 + c) continue
        const isBorder = (r >= 0 && r <= 6 && (c === 0 || c === 6))
          || (c >= 0 && c <= 6 && (r === 0 || r === 6))
          || (r >= 2 && r <= 4 && c >= 2 && c <= 4)
        matrix.set(row0 + r, col0 + c, isBorder, true)
      }
    }
  }
}

function setupTimingPattern (matrix) {
  const size = matrix.size
  for (let i = 8; i < size - 8; i++) {
    const value = i % 2 === 0
    matrix.set(i, 6, value, true)
    matrix.set(6, i, value, true)
  }
}

function setupAlignmentPattern (matrix, version) {
  for (const [row0, col0] of alignmentPositions(version)) {
    for (let r = -2; r <= 2; r++) {
      for (let c = -2; c <= 2; c++) {
        const isBorder = r === -2 || r === 2 || c === -2 || c === 2 || (r === 0 && c === 0)
        matrix.set(row0 + r, col0 + c, isBorder, true)
      }
    }
  }
}

function setupVersionInfo (matrix, version) {
  const size = matrix.size
  const bits = encodeVersionInfo(version)
  for (let i = 0; i < 18; i++) {
    const row = Math.floor(i / 3)
    const col = (i % 3) + size - 8 - 3
    const mod = ((bits >> i) & 1) === 1
    matrix.set(row, col, mod, true)
    matrix.set(col, row, mod, true)
  }
}

function setupFormatInfo (matrix, ecBit, maskPattern) {
  const size = matrix.size
  const bits = encodeFormatInfo(ecBit, maskPattern)
  for (let i = 0; i < 15; i++) {
    const mod = ((bits >> i) & 1) === 1

    if (i < 6) matrix.set(i, 8, mod, true)
    else if (i < 8) matrix.set(i + 1, 8, mod, true)
    else matrix.set(size - 15 + i, 8, mod, true)

    if (i < 8) matrix.set(8, size - i - 1, mod, true)
    else if (i < 9) matrix.set(8, 15 - i, mod, true)
    else matrix.set(8, 15 - i - 1, mod, true)
  }

  // The fixed dark module of the format information ring.
  matrix.set(size - 8, 8, true, true)
}

// ---------------------------------------------------------------------------
// BCH-encoded function information
// ---------------------------------------------------------------------------

function encodeFormatInfo (ecBit, maskPattern) {
  const data = (ecBit << 3) | maskPattern
  let remainder = data << 10
  while (bchDigit(remainder) - G15_BCH >= 0) {
    remainder ^= G15 << (bchDigit(remainder) - G15_BCH)
  }
  return ((data << 10) | remainder) ^ G15_MASK
}

function encodeVersionInfo (version) {
  let remainder = version << 12
  while (bchDigit(remainder) - G18_BCH >= 0) {
    remainder ^= G18 << (bchDigit(remainder) - G18_BCH)
  }
  return (version << 12) | remainder
}

// ---------------------------------------------------------------------------
// Data placement
// ---------------------------------------------------------------------------

function setupData (matrix, codewords) {
  const size = matrix.size
  let inc = -1
  let row = size - 1
  let bitIndex = 7
  let byteIndex = 0

  for (let col = size - 1; col > 0; col -= 2) {
    if (col === 6) col--

    while (true) {
      for (let c = 0; c < 2; c++) {
        if (!matrix.isReserved(row, col - c)) {
          const dark = byteIndex < codewords.length
            && (((codewords[byteIndex] >>> bitIndex) & 1) === 1)
          matrix.set(row, col - c, dark)
          bitIndex--
          if (bitIndex === -1) {
            byteIndex++
            bitIndex = 7
          }
        }
      }

      row += inc
      if (row < 0 || size <= row) {
        row -= inc
        inc = -inc
        break
      }
    }
  }
}

// ---------------------------------------------------------------------------
// Reed-Solomon
// ---------------------------------------------------------------------------

function polyMul (a, b) {
  const coeff = new Uint8Array(a.length + b.length - 1)
  for (let i = 0; i < a.length; i++) {
    for (let j = 0; j < b.length; j++) {
      coeff[i + j] ^= gfMul(a[i], b[j])
    }
  }
  return coeff
}

function polyMod (dividend, divisor) {
  let result = new Uint8Array(dividend)
  while (result.length - divisor.length >= 0) {
    const coeff = result[0]
    for (let i = 0; i < divisor.length; i++) {
      result[i] ^= gfMul(divisor[i], coeff)
    }
    let offset = 0
    while (offset < result.length && result[offset] === 0) offset++
    result = result.slice(offset)
  }
  return result
}

function generateEcPolynomial (degree) {
  let poly = new Uint8Array([1])
  for (let i = 0; i < degree; i++) {
    poly = polyMul(poly, new Uint8Array([1, EXP[i]]))
  }
  return poly
}

/** Split, Reed-Solomon-encode and interleave data codewords for a version/EC level. */
function createCodewords (data, version, ecIndex) {
  const totalCodewords = TOTAL_CODEWORDS[version]
  const ecTotalCodewords = EC_CODEWORDS[(version - 1) * 4 + ecIndex]
  const dataTotalCodewords = totalCodewords - ecTotalCodewords
  const totalBlocks = EC_BLOCKS[(version - 1) * 4 + ecIndex]

  const blocksInGroup2 = totalCodewords % totalBlocks
  const blocksInGroup1 = totalBlocks - blocksInGroup2

  const totalInGroup1 = Math.floor(totalCodewords / totalBlocks)
  const dataInGroup1 = Math.floor(dataTotalCodewords / totalBlocks)
  const dataInGroup2 = dataInGroup1 + 1
  const ecCount = totalInGroup1 - dataInGroup1

  const generator = generateEcPolynomial(ecCount)

  const dataBlocks = []
  const ecBlocks = []
  let offset = 0
  let maxDataSize = 0
  for (let b = 0; b < totalBlocks; b++) {
    const size = b < blocksInGroup1 ? dataInGroup1 : dataInGroup2
    const block = data.subarray(offset, offset + size)
    dataBlocks[b] = block
    const remainder = polyMod(
      (() => {
        const padded = new Uint8Array(block.length + ecCount)
        padded.set(block)
        return padded
      })(),
      generator,
    )
    let ec = remainder
    if (ec.length < ecCount) {
      ec = new Uint8Array(ecCount)
      ec.set(remainder, ecCount - remainder.length)
    }
    ecBlocks[b] = ec
    offset += size
    if (size > maxDataSize) maxDataSize = size
  }

  const interleaved = new Uint8Array(totalCodewords)
  let index = 0
  for (let i = 0; i < maxDataSize; i++) {
    for (let r = 0; r < totalBlocks; r++) {
      if (i < dataBlocks[r].length) interleaved[index++] = dataBlocks[r][i]
    }
  }
  for (let i = 0; i < ecCount; i++) {
    for (let r = 0; r < totalBlocks; r++) {
      interleaved[index++] = ecBlocks[r][i]
    }
  }
  return interleaved
}

// ---------------------------------------------------------------------------
// Bit buffer
// ---------------------------------------------------------------------------

function encodeData (utf8Bytes, version, ecIndex) {
  const totalCodewords = TOTAL_CODEWORDS[version]
  const ecTotalCodewords = EC_CODEWORDS[(version - 1) * 4 + ecIndex]
  const dataCodewordsBits = (totalCodewords - ecTotalCodewords) * 8

  // Byte mode: mode indicator 0100, character count indicator, then the bytes.
  const bits = []
  const pushBit = (value) => bits.push(value ? 1 : 0)
  const pushValue = (value, length) => {
    for (let i = length - 1; i >= 0; i--) pushBit((value >>> i) & 1)
  }

  pushValue(0b0100, 4)
  pushValue(utf8Bytes.length, version < 10 ? 8 : 16)
  for (const byte of utf8Bytes) pushValue(byte, 8)

  if (bits.length + 4 <= dataCodewordsBits) {
    for (let i = 0; i < 4; i++) pushBit(0)
  }
  while (bits.length % 8 !== 0) pushBit(0)

  const padCodewords = (dataCodewordsBits - bits.length) / 8
  const codewords = new Uint8Array(bits.length / 8 + padCodewords)
  for (let i = 0; i < bits.length; i++) {
    if (bits[i]) codewords[Math.floor(i / 8)] |= 0x80 >>> (i % 8)
  }
  for (let i = 0; i < padCodewords; i++) {
    codewords[bits.length / 8 + i] = i % 2 === 0 ? 0xec : 0x11
  }

  return createCodewords(codewords, version, ecIndex)
}

// ---------------------------------------------------------------------------
// Masking
// ---------------------------------------------------------------------------

function maskAt (pattern, row, col) {
  switch (pattern) {
    case 0: return (row + col) % 2 === 0
    case 1: return row % 2 === 0
    case 2: return col % 3 === 0
    case 3: return (row + col) % 3 === 0
    case 4: return (Math.floor(row / 2) + Math.floor(col / 3)) % 2 === 0
    case 5: return ((row * col) % 2 + (row * col) % 3) === 0
    case 6: return (((row * col) % 2 + (row * col) % 3) % 2) === 0
    case 7: return (((row * col) % 3 + (row + col) % 2) % 2) === 0
    default: throw new Error(`invalid mask pattern: ${pattern}`)
  }
}

function applyMask (pattern, matrix) {
  const size = matrix.size
  for (let row = 0; row < size; row++) {
    for (let col = 0; col < size; col++) {
      if (matrix.isReserved(row, col)) continue
      if (maskAt(pattern, row, col)) matrix.xor(row, col, true)
    }
  }
}

function penaltyN1 (matrix) {
  const size = matrix.size
  let points = 0
  for (let row = 0; row < size; row++) {
    let rowRun = 0
    let colRun = 0
    let lastRow = null
    let lastCol = null
    for (let col = 0; col < size; col++) {
      const vertical = matrix.get(row, col)
      if (vertical === lastCol) rowRun++
      else {
        if (rowRun >= 5) points += 3 + (rowRun - 5)
        lastCol = vertical
        rowRun = 1
      }

      const horizontal = matrix.get(col, row)
      if (horizontal === lastRow) colRun++
      else {
        if (colRun >= 5) points += 3 + (colRun - 5)
        lastRow = horizontal
        colRun = 1
      }
    }
    if (rowRun >= 5) points += 3 + (rowRun - 5)
    if (colRun >= 5) points += 3 + (colRun - 5)
  }
  return points
}

function penaltyN2 (matrix) {
  const size = matrix.size
  let points = 0
  for (let row = 0; row < size - 1; row++) {
    for (let col = 0; col < size - 1; col++) {
      const sum = matrix.get(row, col)
        + matrix.get(row, col + 1)
        + matrix.get(row + 1, col)
        + matrix.get(row + 1, col + 1)
      if (sum === 4 || sum === 0) points++
    }
  }
  return points * 3
}

function penaltyN3 (matrix) {
  const size = matrix.size
  let points = 0
  for (let row = 0; row < size; row++) {
    let rowBits = 0
    let colBits = 0
    for (let col = 0; col < size; col++) {
      rowBits = ((rowBits << 1) & 0x7ff) | matrix.get(row, col)
      if (col >= 10 && (rowBits === 0x5d0 || rowBits === 0x05d)) points++
      colBits = ((colBits << 1) & 0x7ff) | matrix.get(col, row)
      if (col >= 10 && (colBits === 0x5d0 || colBits === 0x05d)) points++
    }
  }
  return points * 40
}

function penaltyN4 (matrix) {
  let dark = 0
  for (let i = 0; i < matrix.data.length; i++) dark += matrix.data[i]
  const k = Math.abs(Math.ceil((dark * 100 / matrix.data.length) / 5) - 10)
  return k * 10
}

function totalPenalty (matrix) {
  return penaltyN1(matrix) + penaltyN2(matrix) + penaltyN3(matrix) + penaltyN4(matrix)
}

// ---------------------------------------------------------------------------
// Symbol assembly
// ---------------------------------------------------------------------------

function symbolSize (version) {
  return version * 4 + 17
}

function levelIndex (ecLevel) {
  switch (ecLevel) {
    case 'L': return 0
    case 'Q': return 2
    case 'H': return 3
    case 'M':
    default: return 1
  }
}

/** Data codewords a version can hold for a byte-mode segment. */
function capacity (version, ecIndex) {
  const totalCodewords = TOTAL_CODEWORDS[version]
  const ecTotalCodewords = EC_CODEWORDS[(version - 1) * 4 + ecIndex]
  const dataBits = (totalCodewords - ecTotalCodewords) * 8
  const reserved = (version < 10 ? 8 : 16) + 4
  return Math.floor((dataBits - reserved) / 8)
}

function bestVersion (byteLength, ecIndex, minVersion, maxVersion) {
  for (let version = minVersion; version <= maxVersion; version++) {
    if (byteLength <= capacity(version, ecIndex)) return version
  }
  return undefined
}

/**
 * Encode a UTF-8 string as a QR Code symbol.
 *
 * @param {string} text - Input text.
 * @param {object} [options]
 * @param {string} [options.ecLevel='M'] - Error correction level, one of L/M/Q/H.
 * @param {number} [options.minVersion=1] - Lowest version to consider.
 * @param {number} [options.maxVersion=40] - Highest version to consider.
 * @returns {{size: number, modules: boolean[][], version: number, errorCorrection: string}}
 *          `size` is the module count per side and `modules` excludes any quiet zone.
 */
export function encodeQr (text, options = {}) {
  if (typeof text !== 'string' || text.length === 0) {
    throw new Error('encodeQr requires a non-empty string')
  }

  const ecLevel = options.ecLevel ?? 'M'
  if (!Object.prototype.hasOwnProperty.call(EC_LEVELS, ecLevel)) {
    throw new Error(`unsupported error correction level: ${ecLevel}`)
  }
  const ecIndex = levelIndex(ecLevel)
  const minVersion = options.minVersion ?? 1
  const maxVersion = options.maxVersion ?? 40

  const bytes = new TextEncoder().encode(text)
  const version = bestVersion(bytes.length, ecIndex, minVersion, maxVersion)
  if (version === undefined) {
    throw new Error('data is too large for the requested QR Code version range')
  }

  const codewords = encodeData(bytes, version, ecIndex)
  const size = symbolSize(version)
  const matrix = new BitMatrix(size)

  setupFinderPattern(matrix, version)
  setupTimingPattern(matrix)
  setupAlignmentPattern(matrix, version)
  // Reserve the format-information ring before masking so masking skips it.
  setupFormatInfo(matrix, EC_LEVELS[ecLevel], 0)
  if (version >= 7) setupVersionInfo(matrix, version)
  setupData(matrix, codewords)

  let bestPattern = 0
  let bestPenalty = Infinity
  for (let pattern = 0; pattern < 8; pattern++) {
    setupFormatInfo(matrix, EC_LEVELS[ecLevel], pattern)
    applyMask(pattern, matrix)
    const penalty = totalPenalty(matrix)
    applyMask(pattern, matrix)
    if (penalty < bestPenalty) {
      bestPenalty = penalty
      bestPattern = pattern
    }
  }

  applyMask(bestPattern, matrix)
  setupFormatInfo(matrix, EC_LEVELS[ecLevel], bestPattern)

  const modules = []
  for (let row = 0; row < size; row++) {
    const line = []
    for (let col = 0; col < size; col++) line.push(matrix.get(row, col) === 1)
    modules.push(line)
  }

  return { size, modules, version, errorCorrection: ecLevel }
}

/**
 * Render a module matrix as a self-contained SVG string.
 *
 * @param {boolean[][]} matrix - Module matrix from {@link encodeQr}.
 * @param {object} [options]
 * @param {number} [options.margin=4] - Quiet zone in modules.
 * @param {number} [options.moduleSize=8] - Pixel size of one module.
 * @param {string} [options.dark='#000000'] - Dark module color.
 * @param {string} [options.light='#ffffff'] - Quiet zone and background color.
 * @returns {string} SVG markup with explicit width, height and viewBox.
 */
export function renderQrSvg (matrix, options = {}) {
  const margin = options.margin ?? 4
  const moduleSize = options.moduleSize ?? 8
  const dark = options.dark ?? '#000000'
  const light = options.light ?? '#ffffff'

  const size = matrix.length
  const total = size + margin * 2
  const span = total * moduleSize

  const rects = []
  for (let row = 0; row < size; row++) {
    for (let col = 0; col < size; col++) {
      if (!matrix[row][col]) continue
      rects.push(
        `<rect x="${(col + margin) * moduleSize}" y="${(row + margin) * moduleSize}" `
        + `width="${moduleSize}" height="${moduleSize}"/>`,
      )
    }
  }

  return (
    `<svg xmlns="http://www.w3.org/2000/svg" width="${span}" height="${span}" `
    + `viewBox="0 0 ${span} ${span}" role="img" aria-label="QR code">`
    + `<rect width="${span}" height="${span}" fill="${light}"/>`
    + `<g fill="${dark}">${rects.join('')}</g>`
    + `</svg>`
  )
}

// ---------------------------------------------------------------------------
// PNG rendering (truecolor RGB, no alpha)
// ---------------------------------------------------------------------------

const CRC_TABLE = (() => {
  const table = new Uint32Array(256)
  for (let n = 0; n < 256; n++) {
    let c = n
    for (let k = 0; k < 8; k++) c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1)
    table[n] = c >>> 0
  }
  return table
})()

function crc32 (buf) {
  let crc = 0xffffffff
  for (let i = 0; i < buf.length; i++) crc = CRC_TABLE[(crc ^ buf[i]) & 0xff] ^ (crc >>> 8)
  return (crc ^ 0xffffffff) >>> 0
}

function pngChunk (type, data) {
  const typeBuf = Buffer.from(type, 'ascii')
  const len = Buffer.alloc(4)
  len.writeUInt32BE(data.length, 0)
  const crc = Buffer.alloc(4)
  crc.writeUInt32BE(crc32(Buffer.concat([typeBuf, data])), 0)
  return Buffer.concat([len, typeBuf, data, crc])
}

function hexToRgb (hex) {
  let h = String(hex).replace(/^#/, '')
  if (h.length === 3) h = h[0] + h[0] + h[1] + h[1] + h[2] + h[2]
  const value = parseInt(h, 16)
  return [(value >> 16) & 0xff, (value >> 8) & 0xff, value & 0xff]
}

/**
 * Render a module matrix as a PNG image (truecolor RGB).
 *
 * @param {boolean[][]} matrix - Module matrix from {@link encodeQr}.
 * @param {object} [options]
 * @param {number} [options.margin=4] - Quiet zone in modules.
 * @param {number} [options.moduleSize=8] - Pixel size of one module.
 * @param {string} [options.dark='#000000'] - Dark module color.
 * @param {string} [options.light='#ffffff'] - Quiet zone and background color.
 * @returns {Buffer} PNG bytes.
 */
export function renderQrPng (matrix, options = {}) {
  const margin = options.margin ?? 4
  const moduleSize = options.moduleSize ?? 8
  const darkColor = hexToRgb(options.dark ?? '#000000')
  const lightColor = hexToRgb(options.light ?? '#ffffff')

  const size = matrix.length
  const total = size + margin * 2
  const width = total * moduleSize
  const height = total * moduleSize
  const rowBytes = width * 3

  // Raw image: each scanline is a leading 0 filter byte followed by RGB triples.
  const raw = Buffer.alloc(height * (1 + rowBytes))
  let out = 0
  for (let r = 0; r < total; r++) {
    const mRow = r - margin
    for (let y = 0; y < moduleSize; y++) {
      raw[out++] = 0 // filter type: None
      for (let c = 0; c < total; c++) {
        const mCol = c - margin
        const isDark = mRow >= 0 && mRow < size && mCol >= 0 && mCol < size && matrix[mRow][mCol]
        const [rr, gg, bb] = isDark ? darkColor : lightColor
        for (let x = 0; x < moduleSize; x++) {
          raw[out++] = rr
          raw[out++] = gg
          raw[out++] = bb
        }
      }
    }
  }

  const ihdr = Buffer.alloc(13)
  ihdr.writeUInt32BE(width, 0)
  ihdr.writeUInt32BE(height, 4)
  ihdr[8] = 8 // bit depth
  ihdr[9] = 2 // color type: truecolor RGB
  ihdr[10] = 0
  ihdr[11] = 0
  ihdr[12] = 0

  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    pngChunk('IHDR', ihdr),
    pngChunk('IDAT', deflateSync(raw)),
    pngChunk('IEND', Buffer.alloc(0)),
  ])
}

