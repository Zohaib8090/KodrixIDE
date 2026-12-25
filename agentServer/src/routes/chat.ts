/**
 * Unified chat completions route. Accepts the canonical (OpenAI-shape)
 * request body and routes it to the right provider adapter.
 *
 * The IDE can also call this through /v1/chat/completions — the
 * canonical surface — to keep client code identical to direct OpenAI.
 */
import type { FastifyInstance, FastifyReply, FastifyRequest } from "fastify";
import type { CanonicalChatRequest } from "../types.js";
import { resolveApiKey, type ProviderRegistry } from "../core/providers.js";
import { adapterFor, streamChunkTranslator } from "../adapters/registry.js";
import { ProviderError } from "../core/errors.js";

export function registerChatRoutes(app: FastifyInstance, registry: ProviderRegistry): void {
  // The canonical OpenAI-compatible surface.
  app.post("/v1/chat/completions", async (req, reply) => {
    return handleChat(req, reply, registry);
  });

  // Same handler under a friendlier path for clients that prefer it.
  app.post("/chat", async (req, reply) => {
    return handleChat(req, reply, registry);
  });

  // GET /v1/models — OpenAI-compatible model listing.
  app.get("/v1/models", async () => {
    const models: Array<{ id: string; object: "model"; owned_by: string }> = [];
    for (const p of registry.listEnabled()) {
      for (const m of p.models) {
        models.push({ id: m, object: "model", owned_by: p.id });
      }
    }
    return { object: "list", data: models };
  });
}

async function handleChat(
  req: FastifyRequest,
  reply: FastifyReply,
  registry: ProviderRegistry
): Promise<unknown> {
  const body = req.body as Partial<CanonicalChatRequest> | undefined;
  if (!body || typeof body !== "object" || !body.model || !Array.isArray(body.messages)) {
    return reply.code(400).send({ error: "Invalid request: model and messages required" });
  }
  const request = body as CanonicalChatRequest;

  // 1. Resolve the provider. Explicit `provider` field wins, else by model id.
  const provider =
    (request.provider ? registry.get(request.provider) : undefined) ??
    registry.resolveForModel(request.model);
  if (!provider) {
    return reply
      .code(404)
      .send({ error: `No enabled provider found for model ${request.model}` });
  }
  if (!provider.enabled) {
    return reply.code(403).send({ error: `Provider ${provider.id} is disabled` });
  }

  // 2. Resolve API key.
  let apiKey: string;
  try {
    apiKey = resolveApiKey(provider.apiKeyRef);
  } catch {
    return reply.code(500).send({ error: `${provider.label} has no API key yet`, status: 401 });
  }

  // 3. Dispatch to the provider adapter. The app keeps its conversation within the model's window
  // itself (see AgentContext.kt); shortening it here too could separate a tool call from its result.
  const adapter = adapterFor(provider.protocol);
  const aborter = new AbortController();
  // The response, not the request: a request's "close" already fires when its body has been read.
  reply.raw.on("close", () => {
    if (!reply.raw.writableFinished) aborter.abort();
  });

  let result: Awaited<ReturnType<typeof adapter.execute>>;
  try {
    result = await adapter.execute(provider, request, { apiKey, signal: aborter.signal });
  } catch (err) {
    return reply.code(502).send(errorBody(err));
  }

  // 4. Return either JSON or a translated SSE stream.
  if (!request.stream) {
    if (result.kind !== "json") {
      return reply.code(500).send({ error: "Provider returned a stream; expected non-streaming" });
    }
    return result.body;
  }

  if (result.kind !== "stream") {
    return reply.code(500).send({ error: "Provider returned JSON; expected streaming" });
  }
  const translator = streamChunkTranslator(provider);
  reply.hijack();
  reply.raw.setHeader("Content-Type", "text/event-stream; charset=utf-8");
  reply.raw.setHeader("Cache-Control", "no-cache, no-transform");
  reply.raw.setHeader("Connection", "keep-alive");
  reply.raw.setHeader("X-Accel-Buffering", "no");
  reply.raw.flushHeaders();
  try {
    for await (const raw of result.stream) {
      const chunks = translator(raw);
      for (const c of chunks) {
        if (typeof c === "string") {
          reply.raw.write(c);
        } else {
          reply.raw.write(`data: ${JSON.stringify(c)}\n\n`);
        }
      }
    }
    reply.raw.write("data: [DONE]\n\n");
  } catch (err) {
    reply.raw.write(`data: ${JSON.stringify(errorBody(err))}\n\n`);
  } finally {
    reply.raw.end();
  }
  // Returning reply from Fastify is a no-op once we've written to raw.
  return reply;
}

/** `status` is the provider's own, so the app knows whether trying again makes sense. */
function errorBody(err: unknown): { error: string; status?: number } {
  const error = err instanceof Error ? err.message : String(err);
  return err instanceof ProviderError ? { error, status: err.status } : { error };
}
