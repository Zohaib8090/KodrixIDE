// A stand-in AI service in the OpenAI format: a fixed little coding job, and plain answers to plain questions.
const http = require('http')
http.createServer((q, r) => {
  let b = ''; q.on('data', d => b += d); q.on('end', () => {
    console.log(q.method, q.url, 'key', q.headers.authorization === 'Bearer test-key-1234' ? 'right' : 'WRONG')
    if (q.url.endsWith('/models')) return r.end(JSON.stringify({ data: [{ id: 'stand-in-large', context_length: 200000 }, { id: 'stand-in-small' }] }))
    const m = JSON.parse(b).messages, last = m.map(x => x.role).lastIndexOf('user'), done = m.slice(last).filter(x => x.role === 'tool')
    const ask = String(m[last].content)
    done.slice(-1).forEach(x => console.log('  result:', JSON.stringify(x.content).slice(0, 400)))
    const steps = /build/.test(ask) ? [
      ['write_file', { path: 'app.js', content: 'function add(a, b) { return a - b }\nif (add(2, 2) !== 4) { console.error("add is wrong: " + add(2, 2)); process.exit(1) }\nconsole.log("all good")\n' }],
      ['run_command', { command: 'node app.js' }],
      ['read_file', { path: 'app.js' }],
      ['edit_file', { path: 'app.js', old_string: 'a - b', new_string: 'a + b' }],
      ['run_command', { command: 'node app.js' }],
    ] : []
    r.writeHead(200, { 'Content-Type': 'text/event-stream' })
    const send = d => r.write('data: ' + JSON.stringify({ choices: [d] }) + '\n\n')
    const s = steps[done.length]
    if (s) send({ delta: { tool_calls: [{ index: 0, id: 'c' + m.length, function: { name: s[0], arguments: JSON.stringify(s[1]) } }] }, finish_reason: 'tool_calls' })
    else send({ delta: { content: steps.length ? 'I wrote **app.js**. Its check failed because `add` subtracted, so I fixed that, and the check passes now.' : 'A **closure** is a function that keeps the variables around it.' }, finish_reason: 'stop' })
    r.end('data: [DONE]\n\n')
  })
}).listen(9911)
