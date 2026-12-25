/** A provider refused a request. Keeps its HTTP status, so the client can tell "try later" from "wrong key". */
export class ProviderError extends Error {
  constructor(
    provider: string,
    readonly status: number,
    body: string
  ) {
    super(`${provider}: ${readableError(body) || `error ${status}`}`);
  }
}

/** The message inside an error body; providers wrap it as {error:{message}}, {message} or [{error}]. */
export function readableError(body: string): string {
  try {
    const parsed = JSON.parse(body) as unknown;
    const v = (Array.isArray(parsed) ? parsed[0] : parsed) as { error?: unknown; message?: unknown } | null;
    const e = v?.error ?? v;
    if (typeof e === "string") return e;
    const m = (e as { message?: unknown } | null)?.message;
    if (typeof m === "string") return m;
  } catch {
    // not JSON
  }
  return body.trim().slice(0, 500);
}
