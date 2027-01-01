// Refresh the offline seed explicitly. Never run as part of an ordinary Android build.
import { readFile, writeFile, rename } from 'node:fs/promises'
import { strict as assert } from 'node:assert'
import { fileURLToPath } from 'node:url'
import { join } from 'node:path'

const path = fileURLToPath(new URL('../app/src/main/assets/', import.meta.url))
async function read(name) {
  const res = await fetch('https://wcr.canadaverse.org/live/' + name + '.json', {
    redirect: 'error',
    signal: AbortSignal.timeout(20000),
    headers: { 'User-Agent': 'RCRDrive/0.2' },
  })
  assert.equal(res.status, 200)
  const text = await res.text()
  assert(text.length < 4000000)
  return JSON.parse(text)
}

const board = await read('territory')
const history = await read('history')
assert.equal(history.version, 1)
assert.equal(history.clubs[0][0], 'Royal City Recon')
assert.equal(history.frames.at(-1).at, board.checked, 'Snapshot changed during refresh. Run again.')
assert(Number.isSafeInteger(board.checked) && board.checked < Date.now()/1000 + 600)
assert(board.gridThrough > 0 && board.gridThrough <= board.checked + 60)
for (const part of [board, board.north]) {
  assert(Array.isArray(part.cells) && Array.isArray(part.others))
  for (const team of [part, ...part.others]) {
    for (const cell of team.cells) {
      assert.equal(cell.length, 2)
      assert(cell.every(x => Number.isFinite(x) && Math.abs(x*50 - Math.round(x*50)) < 1e-6))
    }
  }
}
const old = await readFile(join(path,'team.json'), 'utf8').catch(e => {
  if (e.code != 'ENOENT') throw e
  return '{}'
})
assert((JSON.parse(old).checked ?? 0) <= board.checked, 'Refusing to regress the saved grid')
for (const [name,object] of [['history',history],['team',board]]) {
  const target = join(path,name + '.json')
  const tmp = target + '.new'
  await writeFile(tmp, JSON.stringify(object))
  await rename(tmp, target)
}
console.log('Public grid', new Date(board.checked*1000).toISOString(), history.frames.length, 'history frames')
