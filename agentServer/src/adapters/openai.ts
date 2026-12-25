/**
 * OpenAI-shape adapter.
 *
 * Covers: OpenAI, DeepSeek, Ollama (with OpenAI-compat endpoint),
 * LM Studio, vLLM, Together, Groq, and any other OpenAI-compatible API.
 *
 * The wire format is the canonical format, so request translation is
 * mostly pass-through. Tool-calling, system messages, and the `tools`
 * array all use the same names — that is the entire point of OpenAI
 * compatibility across the industry.
 */
import type {
  AdapterResult,
  CanonicalChatRequest,
  ProviderAdapter,
  ProviderConfig,
} from "../types.js";
import { ProviderError } from "../core/errors.js";
import { sseData, streamSse } from "../core/sse.js";

export class OpenAIAdapter implements ProviderAdapter {
  readonly protocol = "openai" as const;

  async execute(
    provider: ProviderConfig,
    request: CanonicalChatRequest,
    options: { apiKey: string; signal: AbortSignal }
  ): Promise<AdapterResult> {
    const url = `${stripTrailingSlash(provider.baseUrl)}/v1/chat/completions`;
    const headers: Record<string, string> = {
      "Content-Type": "application/json",
      Authorization: `Bearer ${options.apiKey}`,
    };
    const body = JSON.stringify(toWire(request, provider));

    const res = await fetch(url, {
      method: "POST",
      headers,
      body,
      signal: options.signal,
    });

    if (!res.ok) {
      // Surface the provider's error body verbatim — it's the most
      // useful thing to show the user when the request fails.
      const text = await res.text();
      throw new ProviderError(provider.label, res.status, text);
    }

    if (request.stream) {
      if (!res.body) throw new Error(`Provider ${provider.id}: no body on streaming response`);
      return {
        kind: "stream",
        stream: streamSse(res.body),
      };
    }

    const json = (await res.json()) as unknown;
    return { kind: "json", body: json };
  }
}

/**
 * OpenAI-format streaming IS the canonical format, so the translator
 * is a 1:1 pass-through after parsing the SSE envelope. The server's
 * chat-completion route handler validates the resulting chunk against
 * the canonical schema before forwarding it to the client.
 */
export function translateOpenAIChunk(raw: string): unknown | null {
  const payload = sseData(raw);
  if (!payload || payload === "[DONE]") return null;
  try {
    return JSON.parse(payload);
  } catch {
    return null;
  }
}

// ---- helpers ----

/** Leaves out what only this server or another provider understands; strict APIs refuse unknown fields. */
function toWire(request: CanonicalChatRequest, provider: ProviderConfig): unknown {
  const { provider: _provider, ...rest } = request;
  const keepsExtra = provider.baseUrl.includes("googleapis.com");
  if (keepsExtra) return rest;
  return {
    ...rest,
    messages: rest.messages.map((m) =>
      m.tool_calls ? { ...m, tool_calls: m.tool_calls.map(({ extra_content: _extra, ...tc }) => tc) } : m
    ),
  };
}

function stripTrailingSlash(s: string): string {
  return s.endsWith("/") ? s.slice(0, -1) : s;
}
