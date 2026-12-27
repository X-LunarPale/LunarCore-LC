import test from 'node:test'
import assert from 'node:assert/strict'
import { parseDuration } from '../src/utils/format.js'

test('duration accepts the server English and Chinese units', () => {
  const cases = [
    ['30', 30000], ['30m', 1800000], ['1d12h', 129600000],
    ['2w', 1209600000], ['1mo', 2592000000], ['1y', 31536000000],
    ['2天3小时4分钟5秒', 183845000], ['1年1月1周', 34732800000],
    [' 1 天 2 小时 30 分 ', 95400000], ['2分', 120000], ['1H', 3600000],
  ]
  for (const [input, expected] of cases) assert.equal(parseDuration(input), expected, input)
})

test('duration preserves permanent values', () => {
  for (const input of ['perm', 'permanent', 'forever', '永久', '-1', ' PERM ']) {
    assert.equal(parseDuration(input), -1, input)
  }
})

test('duration rejects incomplete, zero, negative, and unsafe values', () => {
  for (const input of [null, undefined, '', '0', '0天', '1d garbage', 'x1h', '1小时半',
    '-2d', '1.5h', '1d2', 'Infinity', '9007199254740992s']) {
    assert.equal(parseDuration(input), null, String(input))
  }
})
