/**
 * Google Gemini adapter.
 *
 * Wire format is the third major shape:
 *   - endpoint is `/v1beta/models/{model}:generateContent` (or :streamGenerateContent)
 *   - body is `{ contents: [{ role, parts: [...] }], systemInstruction?, tools?, generationConfig }`
 *   - tool calls are { functionCall: { name, args } } inside parts
 *   - tool results are { functionResponse: { name, response } } inside a user turn
 *   - auth via the x-goog-api-key header (a key in the address ends up in logs and error texts)
 */
import type {
  AdapterResult,
  CanonicalChatRequest,
  CanonicalToolCall,
  ProviderAdapter,
  ProviderConfig,
} from "../types.js";
import { ProviderError } from "../core/errors.js";
import { sseData, streamSse } from "../core/sse.js";

interface GeminiPart {
  text?: string;
  /** Set on the model's private reasoning, which is not part of the answer. */
  thought?: boolean;
  /** Has to come back with the same function call, or newer models refuse the request. */
  thoughtSignature?: string;
  functionCall?: { name: string; args: Record<string, unknown> };
  functionResponse?: { name: string; response: Record<string, unknown> };
}

interface GeminiContent {
  role: "user" | "model";
  parts: GeminiPart[];
}

export interface GeminiRequest {
  contents: GeminiContent[];
  systemInstruction?: { parts: GeminiPart[] };
  tools?: Array<{
    functionDeclarations: Array<{
      name: string;
      description: string;
      parameters: Record<string, unknown>;
    }>;
  }>;
  toolConfig?: { functionCallingConfig?: { mode: "AUTO" | "ANY" | "NONE" } };
  generationConfig?: {
    temperature?: number;
    topP?: number;
    maxOutputTokens?: number;
    stopSequences?: string[];
  };
}

export class GeminiAdapter implements ProviderAdapter {
  readonly protocol = "gemini" as const;

  async execute(
    provider: ProviderConfig,
    request: CanonicalChatRequest,
    options: { apiKey: string; signal: AbortSignal }
  ): Promise<AdapterResult> {
    const base = stripTrailingSlash(provider.baseUrl);
    // Without alt=sse the stream is one big JSON array, not events.
    const action = request.stream ? "streamGenerateContent?alt=sse" : "generateContent";
    const url = `${base}/v1beta/models/${encodeURIComponent(request.model)}:${action}`;

    const geminiReq = translateRequest(request);
    const res = await fetch(url, {
      method: "POST",
      headers: { "Content-Type": "application/json", "x-goog-api-key": options.apiKey },
      body: JSON.stringify(geminiReq),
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

// ---------- Request translation ----------

export function translateRequest(req: CanonicalChatRequest): GeminiRequest {
  const out: GeminiRequest = { contents: [] };

  const nameOfCall = new Map<string, string>();
  const system: string[] = [];
  const add = (role: "user" | "model", parts: GeminiPart[]) => {
    if (parts.length === 0) return;
    const last = out.contents[out.contents.length - 1];
    if (last?.role === role) last.parts.push(...parts);
    else out.contents.push({ role, parts });
  };
  for (const m of req.messages) {
    const text: GeminiPart[] = m.content ? [{ text: m.content }] : [];
    if (m.role === "system") {
      if (m.content) system.push(m.content);
    } else if (m.role === "user") add("user", text);
    else if (m.role === "assistant") {
      const calls = (m.tool_calls ?? []).map((tc): GeminiPart => {
        nameOfCall.set(tc.id, tc.function.name);
        let args: Record<string, unknown> = {};
        try {
          args = JSON.parse(tc.function.arguments);
        } catch {
          // cut-off arguments: the tool result already says so
        }
        const google = tc.extra_content?.["google"] as { thought_signature?: string } | undefined;
        return {
          functionCall: { name: tc.function.name, args },
          ...(google?.thought_signature ? { thoughtSignature: google.thought_signature } : {}),
        };
      });
      add("model", [...text, ...calls]);
    } else if (m.role === "tool") {
      const name = m.name ?? nameOfCall.get(m.tool_call_id ?? "") ?? "tool";
      add("user", [{ functionResponse: { name, response: { result: m.content ?? "" } } }]);
    }
  }
  if (system.length > 0) out.systemInstruction = { parts: [{ text: system.join("\n\n") }] };

  if (req.tools?.length) {
    out.tools = [
      {
        functionDeclarations: req.tools.map((t) => ({
          name: t.function.name,
          description: t.function.description,
          parameters: t.function.parameters,
        })),
      },
    ];
  }

  if (req.tool_choice) {
    if (req.tool_choice === "auto") out.toolConfig = { functionCallingConfig: { mode: "AUTO" } };
    else if (req.tool_choice === "required") out.toolConfig = { functionCallingConfig: { mode: "ANY" } };
    else if (req.tool_choice === "none") out.toolConfig = { functionCallingConfig: { mode: "NONE" } };
  }

  const cfg: NonNullable<GeminiRequest["generationConfig"]> = {};
  if (req.temperature !== undefined) cfg.temperature = req.temperature;
  if (req.top_p !== undefined) cfg.topP = req.top_p;
  if (req.max_tokens !== undefined) cfg.maxOutputTokens = req.max_tokens;
  if (req.stop) cfg.stopSequences = Array.isArray(req.stop) ? req.stop : [req.stop];
  if (Object.keys(cfg).length > 0) out.generationConfig = cfg;

  return out;
}

// ---------- Response translation ----------

export function translateResponse(gemini: unknown): unknown {
  const r = gemini as {
    candidates?: Array<{
      content: { parts: GeminiPart[]; role: string };
      finishReason?: string;
    }>;
    modelVersion?: string;
    usageMetadata?: {
      promptTokenCount?: number;
      candidatesTokenCount?: number;
      totalTokenCount?: number;
    };
  };

  const cand = r.candidates?.[0];
  const textParts: string[] = [];
  const toolCalls: CanonicalToolCall[] = [];
  if (cand) {
    for (const p of cand.content?.parts ?? []) {
      if (p.text && !p.thought) textParts.push(p.text);
      if (p.functionCall) toolCalls.push(toToolCall(p));
    }
  }

  return {
    id: "gemini-" + Date.now(),
    object: "chat.completion",
    created: Math.floor(Date.now() / 1000),
    model: r.modelVersion ?? "gemini",
    choices: [
      {
        index: 0,
        message: {
          role: "assistant",
          content: textParts.join("") || null,
          ...(toolCalls.length > 0 ? { tool_calls: toolCalls } : {}),
        },
        finish_reason: mapFinishReason(cand?.finishReason),
      },
    ],
    usage: r.usageMetadata
      ? {
          prompt_tokens: r.usageMetadata.promptTokenCount ?? 0,
          completion_tokens: r.usageMetadata.candidatesTokenCount ?? 0,
          total_tokens: r.usageMetadata.totalTokenCount ?? 0,
        }
      : undefined,
  };
}

function mapFinishReason(r: string | undefined): "stop" | "tool_calls" | "length" | null {
  if (!r) return null;
  if (r === "STOP") return "stop";
  if (r === "MAX_TOKENS") return "length";
  return null;
}

function toToolCall(p: GeminiPart): CanonicalToolCall {
  return {
    id: "gemini-" + Math.random().toString(36).slice(2, 12),
    type: "function",
    function: { name: p.functionCall!.name, arguments: JSON.stringify(p.functionCall!.args ?? {}) },
    ...(p.thoughtSignature ? { extra_content: { google: { thought_signature: p.thoughtSignature } } } : {}),
  };
}

// ---------- Streaming chunk translation ----------

/** Makes a translator for one answer; it counts the tool calls, which Gemini doesn't number. */
export function geminiStreamTranslator(): (raw: string) => unknown[] {
  let calls = 0;
  const id = "gemini-" + Date.now();
  const created = Math.floor(Date.now() / 1000);
  return (raw) => {
    const payload = sseData(raw);
    if (!payload) return [];
    let event: {
      candidates?: Array<{ content?: { parts?: GeminiPart[] }; finishReason?: string }>;
      promptFeedback?: { blockReason?: string };
      modelVersion?: string;
      error?: { code?: number; message?: string };
    };
    try {
      event = JSON.parse(payload);
    } catch {
      return [];
    }
    if (event.error) throw new ProviderError("Google Gemini", event.error.code ?? 500, payload);
    if (event.promptFeedback?.blockReason) {
      throw new ProviderError("Google Gemini", 400, `The request was blocked: ${event.promptFeedback.blockReason}`);
    }
    const chunk = (delta: unknown, finish_reason: string | null = null) => ({
      id,
      object: "chat.completion.chunk",
      created,
      model: event.modelVersion ?? "gemini",
      choices: [{ index: 0, delta, finish_reason }],
    });
    const cand = event.candidates?.[0];
    const out: unknown[] = [];
    for (const p of cand?.content?.parts ?? []) {
      if (p.text && !p.thought) out.push(chunk({ content: p.text }));
      if (p.functionCall) out.push(chunk({ tool_calls: [{ index: calls++, ...toToolCall(p) }] }));
    }
    if (cand?.finishReason) {
      if (cand.finishReason === "MALFORMED_FUNCTION_CALL") throw new ProviderError("Google Gemini", 500, "The model wrote a broken tool call");
      out.push(chunk({}, calls > 0 && cand.finishReason === "STOP" ? "tool_calls" : (mapFinishReason(cand.finishReason) ?? "content_filter")));
    }
    return out;
  };
}

// ---------- helpers ----------

function stripTrailingSlash(s: string): string {
  return s.endsWith("/") ? s.slice(0, -1) : s;
}
