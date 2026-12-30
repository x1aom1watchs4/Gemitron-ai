// Run with node --test test/chat.cjs. Exercise the page itself with a fake Xiaomi connection.
const test = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const vm = require('node:vm')
const src = fs.readFileSync(__dirname + '/../src/pages/index/index.ux', 'utf8')
  .split('<script>')[1].split('</script>')[0].replace(/^import .*$/gm, '').replace('export default', 'const page =')

function create() {
  const timers = new Map(), sent = [], saved = {}, reads = {}
  let sequence = 0
  const conn = {send({data}) { sent.push(data) }}
  const env = {
    interconnect: {instance: () => conn},
    storage: {get({key, success}) { reads[key] = success }, set({key, value}) { saved[key] = value }},
    vibrator: {vibrate() {}},
    setTimeout(fn, ms) { timers.set(++sequence, {fn, ms}); return sequence },
    clearTimeout(id) { timers.delete(id) }
  }
  const p = vm.runInNewContext(src + '\nObject.assign(page, page.private, {wrap, display, widths})', env)
  p.onInit()
  function run(ms) {
    for (const [id, timer] of timers) {
      if (timer.ms <= ms) { timers.delete(id); timer.fn() }
    }
  }
  function incoming(m) {
    conn.onmessage({data: JSON.stringify({data: JSON.stringify({id: String(p.reqId), ...m})})})
  }
  return {p, conn, sent, reads, saved, incoming, run}
}
test('Both Russian layouts, end of long draft, and immediate prompt', () => {
  const {p,run,sent} = create()
  p.compose(); run(110)
  p.tap(p.keys.find(k => k.c === 'а').c)
  assert.equal(p.shown, 'А|')
  p.shift(); p.tap(p.keys.find(k => k.c === 'ё').c)
  assert.equal(p.shown, 'Аё|')
  p.type('Щ'.repeat(160)+'а')
  assert.match(p.shown, /^…Щ+а\|$/)
  p.sendPress(); run(110)
  assert.equal(p.screen, 'chat')
  assert.ok(p.q1 && p.q2.endsWith('…'))
  assert.equal(p.line1, 'Думаю…')
  assert.equal(sent.at(-1).protocol, 2)
  p.toggleQuestion()
  assert.equal(p.lines.join(''), 'Щ'.repeat(160)+'а')
})
test('Late storage, malformed and stale packets cannot replace a live turn', () => {
  const {p,conn,reads,incoming} = create()
  p.ask('Привет')
  reads.chat('[{"role":"user","text":"old"}]')
  conn.onmessage({data: '{broken'})
  incoming({id: p.reqId - 1,t:'part', i:0, s:'wrong', last:true})
  assert.equal(p.q1, 'Привет')
  assert.equal(p.line1, 'Думаю…')
  assert.ok(p.busy)
})
test('Ordered parts, lost ACK, replay and late generating. Text survives reopening.', () => {
  const {p, sent, incoming, saved, run} = create()
  p.ask('Как дела?')
  const first = {t:'part', i:0, s:'Всё в '}
  const last = {t:'part', i:1, s:'порядке!', last:true}
  incoming(last); incoming(first); incoming(first)
  incoming({t:'generating'}); incoming(last); incoming(last)
  run(500)
  assert.equal(p.line1, 'Всё в порядке!')
  assert.equal(p.busy, false)
  assert.deepEqual(sent.filter(m => m.t === 'ack').map(m=>m.i), [0,0,1,1])
  const reopened = create()
  reopened.reads.chat(saved.chat); reopened.p.latest()
  assert.equal(reopened.p.q1,'Как дела?')
  assert.equal(reopened.p.line1,'Всё в порядке!')
})
test('Long text, page turns, word boundaries and history', () => {
  const {p, incoming, run} = create()
  p.ask('Почему небо голубое?')
  const answer = ('Солнечный свет рассеивается.\n'+'Щ'.repeat(53)+' ').repeat(7)
  incoming({t:'part',i:0,s:answer,last:true})
  run(1000)
  assert.ok(p.canNext && p.line5)
  let result = ''
  do {
    result += [p.line1,p.line2,p.line3,p.line4,p.line5].join('')
    if (!p.canNext) break
    p.swipe({direction:'up'})
  } while (p.page < 100)
  assert.equal(result.replace(/\s/g,''),answer.replace(/\s/g,''))
  p.ask('А ночью?')
  p.prev()
  assert.equal(p.q1+' '+p.q2,'Почему небо голубое?')
  p.latest()
  assert.equal(p.q1,'А ночью?')
})
test('Timeout, network failures, empty legacy replies and error retry', () => {
  const {p, incoming, run, conn, sent} = create()
  p.ask('Один'); run(95000)
  assert.equal(p.action, 'Повтор')
  p.ask('Два'); conn.onclose()
  assert.equal(p.busy,false)
  p.ask('Три'); incoming({t:'done'})
  assert.match(p.line1,/Нет доступного/)
  p.ask('А'); incoming({t:'part',i:0,error:true,s:'Ошибка Groq',last:true})
  assert.equal(p.line1, 'Ошибка Groq')
  assert.equal(sent.filter(m=>m.t==='ask').at(-1).messages.length,1)
  p.reply(); run(110)
  assert.equal(p.draft,'А')
  conn.send = ({fail}) => fail()
  p.ask('Тест')
  assert.match(p.line1, /Не удалось/)
})
test('Legacy delta, model choice, navigation and new conversation', () => {
  const {p, sent, incoming, run} = create()
  p.cycleModel(); run(110); p.ask('Вопрос')
  assert.equal(sent.at(-1).provider,'groq')
  incoming({t:'delta',s:'Ответ'}); incoming({t:'done'})
  assert.equal(p.line1, 'Ответ')
  p.newChat(); run(110); p.type('Ещё'); p.sendPress(); run(110)
  assert.equal(sent.at(-1).messages.length,1)
  assert.equal(p.turns.length,1)
})
test('Can leave while waiting, then read the finished reply', () => {
  const {p, incoming, run} = create()
  p.ask('Вопрос')
  assert.equal(p.action, 'Домой')
  p.reply(); run(110)
  assert.equal(p.screen, 'home')
  incoming({t:'part', i:0, s:'Привет!', last:true})
  p.recent(); run(110); run(100)
  assert.equal(p.line1, 'Привет!')
  assert.equal(p.action, 'Написать')
})
