/** Splits a server-sent-event body into messages. Handles both \n and \r\n line ends. */
export async function* streamSse(body: ReadableStream<Uint8Array>): AsyncGenerator<string, void, undefined> {
  const reader = body.getReader();
  const decoder = new TextDecoder("utf-8");
  let buffer = "";
  try {
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });
      let m: RegExpExecArray | null;
      while ((m = /\r?\n\r?\n/.exec(buffer))) {
        const message = buffer.slice(0, m.index);
        buffer = buffer.slice(m.index + m[0].length);
        if (message.trim()) yield message;
      }
    }
    if (buffer.trim()) yield buffer;
  } finally {
    reader.releaseLock();
  }
}

/** The data of one message, without its `event:`, `id:` and comment lines. */
export function sseData(message: string): string {
  return message
    .split(/\r?\n/)
    .filter((l) => l.startsWith("data:"))
    .map((l) => l.slice(5).trimStart())
    .join("\n")
    .trim();
}
