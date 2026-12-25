import assert from "node:assert/strict";
import { createServer, type Server } from "node:http";
import type { AddressInfo } from "node:net";
import { after, before, test } from "node:test";
import { adapterFor, streamChunkTranslator } from "../src/adapters/registry.js";
import type { CanonicalChatRequest, ProviderConfig, ProviderProtocol } from "../src/types.js";

let server: Server;
let base = "";
let seen: { url: string; headers: Record<string, unknown>; body: any };
let answer: { status: number; body: string } = { status: 200, body: "" };

before(async () => {
  server = createServer((req, res) => {
    let raw = "";
    req.on("data", (d) => (raw += d));
    req.on("end", () => {
      seen = { url: req.url ?? "", headers: req.headers, body: JSON.parse(raw) };
      res.writeHead(answer.status, { "Content-Type": "text/event-stream" });
      // In small pieces, as a network delivers it.
      for (let i = 0; i < answer.body.length; i += 37) res.write(answer.body.slice(i, i + 37));
      res.end();
    });
  });
  await new Promise<void>((r) => server.listen(0, "127.0.0.1", r));
  base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
});
after(() => void server.close());

const tools = [
  { type: "function" as const, function: { name: "read_file", description: "Read", parameters: { type: "object", properties: { path: { type: "string" } } } } },
];

/** A conversation with two parallel calls behind it: the shape every agent step after the first has. */
function agentStep(extra?: Record<string, unknown>): CanonicalChatRequest {
  return {
    provider: "p",
    model: "m",
    stream: true,
    tools,
    tool_choice: "auto",
    messages: [
      { role: "system", content: "SYS" },
      { role: "user", content: "read both" },
      {
        role: "assistant",
        content: null,
        tool_calls: [
          { id: "a", type: "function", function: { name: "read_file", arguments: '{"path":"1"}' }, ...(extra ? { extra_content: extra } : {}) },
          { id: "b", type: "function", function: { name: "read_file", arguments: '{"path":"2"}' } },
        ],
      },
      { role: "tool", tool_call_id: "a", content: "one" },
      { role: "tool", tool_call_id: "b", content: "" },
    ],
  };
}

async function ask(protocol: ProviderProtocol, request: CanonicalChatRequest) {
  const provider = { id: "p", label: "P", protocol, baseUrl: base, apiKeyRef: "literal:k", models: ["m"], supportsReasoning: false, streaming: true, enabled: true } satisfies ProviderConfig;
  const r = await adapterFor(protocol).execute(provider, request, { apiKey: "KEY", signal: AbortSignal.timeout(5000) });
  assert.equal(r.kind, "stream");
  const translate = streamChunkTranslator(provider);
  let text = "";
  let finish: string | null = null;
  const calls: Array<{ id: string; name: string; args: string; extra?: unknown }> = [];
  if (r.kind === "stream") {
    for await (const raw of r.stream) {
      for (const c of translate(raw) as any[]) {
        const ch = c.choices[0];
        text += ch.delta.content ?? "";
        finish = ch.finish_reason ?? finish;
        for (const tc of ch.delta.tool_calls ?? []) {
          const e = (calls[tc.index] ??= { id: "", name: "", args: "" });
          e.id ||= tc.id ?? "";
          e.name ||= tc.function?.name ?? "";
          e.args += tc.function?.arguments ?? "";
          e.extra ??= tc.extra_content;
        }
      }
    }
  }
  return { text, calls, finish };
}

const events = (nl: string, ...list: Array<[string, unknown]>) => list.map(([e, d]) => `event: ${e}${nl}data: ${JSON.stringify(d)}${nl}${nl}`).join("");

test("anthropic: tool calls stream with id, name and arguments", async () => {
  answer = {
    status: 200,
    body: events(
      "\n",
      ["message_start", { type: "message_start", message: { id: "msg", model: "claude" } }],
      ["content_block_start", { type: "content_block_start", index: 0, content_block: { type: "text", text: "" } }],
      ["ping", { type: "ping" }],
      ["content_block_delta", { type: "content_block_delta", index: 0, delta: { type: "text_delta", text: "Let me look" } }],
      ["content_block_start", { type: "content_block_start", index: 1, content_block: { type: "tool_use", id: "t1", name: "read_file", input: {} } }],
      ["content_block_delta", { type: "content_block_delta", index: 1, delta: { type: "input_json_delta", partial_json: '{"path": "a' } }],
      ["content_block_delta", { type: "content_block_delta", index: 1, delta: { type: "input_json_delta", partial_json: '.kt"}' } }],
      ["content_block_start", { type: "content_block_start", index: 2, content_block: { type: "tool_use", id: "t2", name: "list_files", input: {} } }],
      ["message_delta", { type: "message_delta", delta: { stop_reason: "tool_use" } }],
      ["message_stop", { type: "message_stop" }]
    ),
  };
  const r = await ask("anthropic", agentStep());
  assert.equal(r.text, "Let me look");
  assert.deepEqual(r.calls.map((c) => [c.id, c.name, c.args]), [["t1", "read_file", '{"path": "a.kt"}'], ["t2", "list_files", ""]]);
  assert.equal(r.finish, "tool_calls");
  assert.deepEqual(seen.body.messages.map((m: any) => m.role), ["user", "assistant", "user"]);
  assert.deepEqual(seen.body.messages[2].content.map((b: any) => b.tool_use_id), ["a", "b"]);
  assert.equal(seen.body.system[0].text, "SYS");
  assert.ok(seen.body.max_tokens >= 16000);
});

test("anthropic: an error in the middle of a stream is an error", async () => {
  answer = { status: 200, body: events("\n", ["error", { type: "error", error: { type: "overloaded_error", message: "Overloaded" } }]) };
  await assert.rejects(ask("anthropic", agentStep()), (e: any) => e.status === 529 && /Overloaded/.test(e.message));
});

test("gemini: function calls stream, and their signature goes back", async () => {
  const part = { functionCall: { name: "read_file", args: { path: "a" } }, thoughtSignature: "SIG" };
  answer = {
    status: 200,
    body: [
      { candidates: [{ content: { parts: [{ text: "private", thought: true }, { text: "Looking" }] } }] },
      { candidates: [{ content: { parts: [part, { functionCall: { name: "list_files", args: {} } }] }, finishReason: "STOP" }] },
    ].map((d) => `data: ${JSON.stringify(d)}\r\n\r\n`).join(""),
  };
  const r = await ask("gemini", agentStep({ google: { thought_signature: "OLD" } }));
  assert.equal(r.text, "Looking");
  assert.deepEqual(r.calls.map((c) => [c.name, c.args]), [["read_file", '{"path":"a"}'], ["list_files", "{}"]]);
  assert.deepEqual(r.calls[0]!.extra, { google: { thought_signature: "SIG" } });
  assert.equal(r.finish, "tool_calls");
  assert.match(seen.url, /:streamGenerateContent\?alt=sse$/);
  assert.equal(seen.headers["x-goog-api-key"], "KEY");
  const [, model, results] = seen.body.contents;
  assert.equal(model.parts[0].thoughtSignature, "OLD");
  assert.deepEqual(results.parts.map((p: any) => p.functionResponse.name), ["read_file", "read_file"]);
});

test("openai: passes chunks through and leaves out our own fields", async () => {
  answer = {
    status: 200,
    body: `data: ${JSON.stringify({ choices: [{ index: 0, delta: { tool_calls: [{ index: 0, id: "x", type: "function", function: { name: "read_file", arguments: "{}" } }] }, finish_reason: "tool_calls" }] })}\n\ndata: [DONE]\n\n`,
  };
  const r = await ask("openai", agentStep({ google: {} }));
  assert.equal(r.calls[0]!.name, "read_file");
  assert.equal(seen.body.provider, undefined);
  assert.equal(seen.body.messages[2].tool_calls[0].extra_content, undefined);
  assert.equal(seen.body.messages[2].tool_calls[0].function.arguments, '{"path":"1"}');
});

test("a refused request keeps its status and its readable message", async () => {
  answer = { status: 429, body: JSON.stringify({ error: { message: "Slow down", type: "rate_limit" } }) };
  for (const p of ["openai", "anthropic", "gemini"] as const) {
    await assert.rejects(ask(p, agentStep()), (e: any) => e.status === 429 && e.message === "P: Slow down");
  }
});
