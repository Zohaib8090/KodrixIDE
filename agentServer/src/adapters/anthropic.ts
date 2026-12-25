/**
 * Anthropic Messages API adapter.
 *
 * Wire format differs from the canonical OpenAI shape in three key ways:
 *   1. system messages are a top-level `system` field, not a message
 *   2. assistant tool calls are `content: [{ type: "tool_use", id, name, input }]`
 *   3. tool results are `role: "user", content: [{ type: "tool_result", tool_use_id, content }]`
 *
 * The translate* functions below are the ONLY place this conversion lives.
 * The OpenAI adapter is unchanged.
 */
import type {
  AdapterResult,
  CanonicalChatRequest,
  ProviderAdapter,
  ProviderConfig,
} from "../types.js";
import { ProviderError } from "../core/errors.js";
import { sseData, streamSse } from "../core/sse.js";

/** Room for a whole file in one tool call; at 4096 longer files were cut in the middle. */
const DEFAULT_MAX_TOKENS = 16_000;

interface AnthropicRequest {
  model: string;
  max_tokens: number;
  system?: Array<{ type: "text"; text: string; cache_control?: { type: "ephemeral" } }>;
  messages: Array<{
    role: "user" | "assistant";
    content: AnthropicContentBlock[];
  }>;
  tools?: Array<{
    name: string;
    description: string;
    input_schema: Record<string, unknown>;
  }>;
  tool_choice?: { type: "auto" | "any" | "tool"; name?: string };
  temperature?: number;
  top_p?: number;
  stop_sequences?: string[];
  stream?: boolean;
}

type AnthropicContentBlock = { cache_control?: { type: "ephemeral" } } & (
  | { type: "text"; text: string }
  | { type: "tool_use"; id: string; name: string; input: unknown }
  | { type: "tool_result"; tool_use_id: string; content: string | AnthropicContentBlock[]; is_error?: boolean }
);

export class AnthropicAdapter implements ProviderAdapter {
  readonly protocol = "anthropic" as const;

  async execute(
    provider: ProviderConfig,
    request: CanonicalChatRequest,
    options: { apiKey: string; signal: AbortSignal }
  ): Promise<AdapterResult> {
    const url = `${stripTrailingSlash(provider.baseUrl)}/v1/messages`;
    const headers: Record<string, string> = {
      "Content-Type": "application/json",
      "x-api-key": options.apiKey,
      "anthropic-version": "2023-06-01",
    };
    const body = JSON.stringify(translateRequest(request));

    const res = await fetch(url, {
      method: "POST",
      headers,
      body,
      signal: options.signal,
    });

    if (!res.ok) {
      const text = await res.text();
      throw new ProviderError(provider.label, res.status, text);
    }

    if (request.stream) {
      if (!res.body) throw new Error(`Provider ${provider.id}: no body on streaming response`);
      return { kind: "stream", stream: streamSse(res.body) };
    }

    const json = (await res.json()) as unknown;
    return { kind: "json", body: translateResponse(json) };
  }
}

// ---------- Request translation: canonical -> Anthropic ----------

export function translateRequest(req: CanonicalChatRequest): AnthropicRequest {
  const out: AnthropicRequest = {
    model: req.model,
    max_tokens: req.max_tokens ?? DEFAULT_MAX_TOKENS,
    messages: [],
  };

  // System message -> top-level field. Concatenate if there are several.
  const systemParts: string[] = [];
  for (const m of req.messages) {
    if (m.role === "system") {
      if (typeof m.content === "string") systemParts.push(m.content);
    }
  }
  if (systemParts.length > 0) out.system = [{ type: "text", text: systemParts.join("\n\n"), cache_control: { type: "ephemeral" } }];

  // Neighbouring messages of one role are joined: the results of parallel calls have to be in the
  // one user message that follows them. Empty text blocks are refused, so they are left out.
  const add = (role: "user" | "assistant", blocks: AnthropicContentBlock[]) => {
    if (blocks.length === 0) return;
    const last = out.messages[out.messages.length - 1];
    if (last?.role === role) last.content.push(...blocks);
    else out.messages.push({ role, content: blocks });
  };
  for (const m of req.messages) {
    const text: AnthropicContentBlock[] = m.content?.trim() ? [{ type: "text", text: m.content }] : [];
    if (m.role === "user") add("user", text);
    else if (m.role === "tool") {
      add("user", [{ type: "tool_result", tool_use_id: m.tool_call_id ?? "", content: m.content || "(no output)" }]);
    } else if (m.role === "assistant") {
      const calls = (m.tool_calls ?? []).map((tc): AnthropicContentBlock => {
        let input: unknown = {};
        try {
          input = JSON.parse(tc.function.arguments);
        } catch {
          // cut-off arguments: the tool result already says so
        }
        return { type: "tool_use", id: tc.id, name: tc.function.name, input };
      });
      add("assistant", [...text, ...calls]);
    }
  }
  // Marks the conversation so far as reusable: the next step of the agent then pays a fraction for it.
  const lastBlock = out.messages[out.messages.length - 1]?.content.at(-1);
  if (lastBlock) lastBlock.cache_control = { type: "ephemeral" };

  if (req.tools?.length) {
    out.tools = req.tools.map((t) => ({
      name: t.function.name,
      description: t.function.description,
      input_schema: t.function.parameters,
    }));
  }

  if (req.tool_choice) {
    if (req.tool_choice === "auto") out.tool_choice = { type: "auto" };
    else if (req.tool_choice === "required") out.tool_choice = { type: "any" };
    else if (req.tool_choice === "none") {
      // Anthropic has no explicit "none" — omit tools instead.
      out.tools = undefined;
    } else {
      out.tool_choice = { type: "tool", name: req.tool_choice.function.name };
    }
  }

  if (req.temperature !== undefined) out.temperature = req.temperature;
  if (req.top_p !== undefined) out.top_p = req.top_p;
  if (req.stop) {
    out.stop_sequences = Array.isArray(req.stop) ? req.stop : [req.stop];
  }
  out.stream = !!req.stream;

  return out;
}

// ---------- Response translation: Anthropic -> canonical ----------

function translateResponse(anthropic: unknown): unknown {
  const r = anthropic as {
    id: string;
    model: string;
    content: AnthropicContentBlock[];
    stop_reason: string | null;
    usage?: { input_tokens: number; output_tokens: number };
  };
  const textParts: string[] = [];
  const toolCalls: Array<{
    id: string;
    type: "function";
    function: { name: string; arguments: string };
  }> = [];

  for (const block of r.content ?? []) {
    if (block.type === "text") textParts.push(block.text);
    else if (block.type === "tool_use") {
      toolCalls.push({
        id: block.id,
        type: "function",
        function: { name: block.name, arguments: JSON.stringify(block.input) },
      });
    }
  }

  return {
    id: r.id,
    object: "chat.completion",
    created: Math.floor(Date.now() / 1000),
    model: r.model,
    choices: [
      {
        index: 0,
        message: {
          role: "assistant",
          content: textParts.join("") || null,
          ...(toolCalls.length > 0 ? { tool_calls: toolCalls } : {}),
        },
        finish_reason: mapStopReason(r.stop_reason),
      },
    ],
    usage: r.usage
      ? {
          prompt_tokens: r.usage.input_tokens,
          completion_tokens: r.usage.output_tokens,
          total_tokens: r.usage.input_tokens + r.usage.output_tokens,
        }
      : undefined,
  };
}

function mapStopReason(
  r: string | null
): "stop" | "tool_calls" | "length" | "content_filter" | null {
  if (r === "end_turn" || r === "stop_sequence") return "stop";
  if (r === "tool_use") return "tool_calls";
  if (r === "max_tokens") return "length";
  return null;
}

// ---------- Streaming chunk translation: Anthropic SSE -> canonical ----------

/**
 * Makes a translator for one answer. It keeps state, because a tool call's id and name come in
 * content_block_start and its arguments in later input_json_delta events, tied by the block index.
 */
export function anthropicStreamTranslator(): (raw: string) => unknown[] {
  let id = "anthropic-" + Date.now();
  let model = "unknown";
  let calls = 0;
  const callOfBlock = new Map<number, number>();
  const created = Math.floor(Date.now() / 1000);
  const chunk = (delta: unknown, finish_reason: string | null = null) => ({
    id,
    object: "chat.completion.chunk",
    created,
    model,
    choices: [{ index: 0, delta, finish_reason }],
  });

  return (raw) => {
    const payload = sseData(raw);
    if (!payload) return [];
    let event: {
      type: string;
      index?: number;
      message?: { id?: string; model?: string };
      content_block?: { type: string; id?: string; name?: string; text?: string };
      delta?: { type?: string; text?: string; partial_json?: string; stop_reason?: string };
      error?: { type?: string; message?: string };
    };
    try {
      event = JSON.parse(payload);
    } catch {
      return [];
    }
    switch (event.type) {
      case "message_start":
        id = event.message?.id ?? id;
        model = event.message?.model ?? model;
        return [chunk({ role: "assistant", content: "" })];
      case "content_block_start": {
        const b = event.content_block;
        if (b?.type !== "tool_use") return b?.text ? [chunk({ content: b.text })] : [];
        const index = calls++;
        callOfBlock.set(event.index ?? 0, index);
        return [chunk({ tool_calls: [{ index, id: b.id, type: "function", function: { name: b.name, arguments: "" } }] })];
      }
      case "content_block_delta": {
        const d = event.delta;
        if (d?.type === "text_delta" && d.text) return [chunk({ content: d.text })];
        const index = callOfBlock.get(event.index ?? 0);
        if (d?.type === "input_json_delta" && d.partial_json && index !== undefined) {
          return [chunk({ tool_calls: [{ index, function: { arguments: d.partial_json } }] })];
        }
        return [];
      }
      case "message_delta":
        return [chunk({}, mapStopReason(event.delta?.stop_reason ?? null))];
      case "error":
        throw new ProviderError("Anthropic", event.error?.type === "overloaded_error" ? 529 : 500, payload);
      default:
        return [];
    }
  };
}

// ---------- helpers ----------

function stripTrailingSlash(s: string): string {
  return s.endsWith("/") ? s.slice(0, -1) : s;
}
