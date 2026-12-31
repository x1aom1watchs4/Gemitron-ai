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
test('Complete Russian layout, end of long draft, and immediate prompt', () => {
  const {p,run,sent} = create()
  p.compose(); run(110)
  p.tap(p.keys.find(k => k.c === 'а').c)
  assert.equal(p.shown, 'А|')
  p.tap(p.keys.find(k => k.c === 'ё').c)
  assert.equal(p.shown, 'Аё|')
  p.type('Щ'.repeat(160)+'а')
  assert.match(p.shown, /^Щ*а\|$/)
  assert.ok(p.draftTop.startsWith('…'))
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
    result += [p.line1,p.line2,p.line3,p.line4,p.line5,p.line6,p.line7,p.line8].join('')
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
  p.ask('Один'); run(135000)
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

test('Complete alphabet, independent symbol/language switches, multiplication and clearing', () => {
  const {p,run,sent} = create()
  p.compose(); run(110)
  assert.equal(p.keys.length,33)
  assert.equal(new Set(p.keys.map(k => k.c)).size,33)
  for(const ch of 'абвгдеёжзийклмнопрстуфхцчшщъыьэюя') assert.ok(p.keys.some(k => k.c === ch),ch)
  p.tap('а'); p.tap('ё'); p.shift(); p.tap('ъ'); p.shift()
  p.symbols(); assert.ok(p.keys.some(k => k.c === '×'))
  p.tap('×'); p.tap('2'); p.symbols()
  assert.equal(p.draft,'АёЪ×2')
  p.language(); assert.equal(p.layer,'en')
  p.language(); assert.equal(p.layer,'ru')
  p.erase(); assert.equal(p.draft,'АёЪ×')
  p.clearDraft(); assert.equal(p.ready,false)
  p.symbols(); p.tap('2'); p.tap('×'); p.tap('3')
  p.sendPress(); run(110)
  assert.equal(sent.at(-1).messages.at(-1).text,'2×3')
  assert.equal(p.q1,'2×3')
})
test('Large responses retain every character across eight-line pages and ACKs', () => {
  const {p, incoming, run, sent} = create()
  p.ask('Длинный ответ')
  const answer = ('Проверка длинного ответа: 2 × 3 = 6. Ясный текст. ').repeat(130).trim()
  let j=0
  for(let offset=0;offset<answer.length;offset+=160) {
    incoming({t:'part', i:j++, s:answer.slice(offset,offset+160), last:offset+160>=answer.length})
  }
  run(1000)
  assert.ok(p.line8 && p.multiPage && p.pages>1)
  assert.equal(sent.filter(m=>m.t==='ack').length,j)
  let result=''
  do {
    result += [p.line1,p.line2,p.line3,p.line4,p.line5,p.line6,p.line7,p.line8].join('')
    if (!p.canNext) break
    p.next()
  } while(p.page<200)
  assert.equal(result.replace(/\s/g,''),answer.replace(/\s/g,''))
  assert.equal(p.scrollTop,290)
})

test('Bigger keyboard has all letters within the circular display and selects DeepSeek', () => {
  const {p,run,sent} = create()
  assert.equal(p.keys.length,33)
  assert.equal(new Set(p.keys.map(k => k.c)).size,33)
  assert.ok(p.keys.every(k => k.w >= 42))
  assert.equal(new Set(p.keys.map(k => k.y)).size,4)
  for(const k of p.keys) for(const x of [k.x,k.x+k.w]) for(const y of [k.y,k.y+44]) {
    assert.ok((x-233)**2+(y-233)**2 <= 233**2, 'key outside display: '+k.c)
  }
  p.cycleModel(); run(110)
  p.cycleModel(); run(110)
  assert.equal(p.shortModel,'DeepSeek')
  p.ask('Привет')
  assert.equal(sent.at(-1).provider,'deepseek')
  assert.equal(sent.at(-1).model,'deepseek-flash')
})

test('T9 one press per letter, Cyrillic word candidates and space/send', () => {
  const {p,run,sent}=create()
  p.compose(); run(110)
  assert.equal(p.inputMode,'predict')
  // привет: п=5 р=6 и=4 в=2 е=3 т=6
  for (const digit of '564236') p.t9Tap(digit)
  assert.equal(p.candidate(),'Привет')
  assert.equal(p.shown,'Привет|')
  p.t9Tap('0')
  for (const digit of '424') p.t9Tap(digit)
  assert.equal(p.candidate(),'как')
  p.t9Tap('0')
  for (const digit of '3342') p.t9Tap(digit)
  assert.equal(p.candidate(),'дела')
  p.sendPress(); run(110)
  assert.equal(sent.at(-1).messages.at(-1).text,'Привет как дела')
})
test('T9 ambiguity, unknown word is never sent as digits, multi-tap and full keyboard', () => {
  const {p,run,sent}=create()
  p.t9Tap('3'); p.t9Tap('2')
  assert.ok(p.options.length > 1)
  const first=p.candidate(); p.nextPrediction()
  assert.notEqual(p.candidate(),first)
  p.clearDraft()
  for (const digit of '99999999') p.t9Tap(digit)
  assert.equal(p.ready,false)
  p.sendPress(); run(110)
  assert.equal(sent.filter(m=>m.t==='ask').length,0)
  p.keyboardMode()
  assert.equal(p.inputMode,'multi')
  // ё is third character of key 3. After the timeout, another letter may use same key.
  p.t9Tap('3'); p.t9Tap('3'); p.t9Tap('3'); run(850)
  assert.equal(p.draft,'Ё')
  p.t9Tap('3'); run(850)
  assert.equal(p.draft,'Ёд')
  p.t9Tap('delete')
  assert.equal(p.draft,'Ё')
  p.keyboardMode()
  assert.equal(p.inputMode,'full')
  p.tap('ъ')
  assert.equal(p.draft,'Ёъ')
  p.keyboardMode()
  assert.equal(p.inputMode,'predict')
  p.clearDraft(); p.language()
  for (const digit of '43556') p.t9Tap(digit)
  assert.equal(p.candidate(),'Hello')
  p.symbols()
  assert.equal(p.draft,'Hello')
  assert.equal(p.layer,'ex')
  assert.ok(p.keys.some(k=>k.c==='×'))
})
test('All twelve T9 buttons and main navigation rectangles fit circular screen', () => {
  const {p}=create()
  assert.equal(p.t9Keys.length,12)
  const boxes=p.t9Keys.concat([{x:83,y:337,w:300,h:64},{x:87,y:344,w:96,h:50},{x:185,y:344,w:96,h:50},{x:283,y:344,w:96,h:50},{x:47,y:264,w:372,h:62},{x:105,y:366,w:58,h:49},{x:167,y:366,w:58,h:49},{x:229,y:366,w:132,h:49}])
  for(const k of boxes) for(const x of [k.x,k.x+k.w]) for(const y of [k.y,k.y+k.h])
    assert.ok((x-233)**2+(y-233)**2 <= 233**2, 'outside circle: '+JSON.stringify(k))
  assert.ok(p.t9Keys.every(k=>k.w>=100 && k.h>=44))
})
test('Three tabs navigate to actual history and AI ideas without making a request on selection', () => {
  const {p,incoming,sent}=create()
  p.ask('Первый'); incoming({t:'part',i:0,s:'Ответ',last:true})
  p.ask('Второй'); incoming({t:'part',i:0,s:'Ответ 2',last:true})
  p.switchTab('dialogs')
  assert.equal(p.screen,'home'); assert.equal(p.tab,'dialogs')
  assert.equal(p.historyItems[0].label,'Второй')
  p.openHistory(p.historyItems[1].i)
  assert.equal(p.q1,'Первый'); assert.equal(p.screen,'chat')
  p.switchTab('ideas')
  assert.equal(p.ideaItems.length,4)
  assert.equal(sent.filter(m=>m.t==='ask').length,2)
  p.askIdea(3)
  assert.equal(sent.at(-1).messages.at(-1).text,'Придумай загадку.')
  assert.equal(p.tab,'chat')
})
