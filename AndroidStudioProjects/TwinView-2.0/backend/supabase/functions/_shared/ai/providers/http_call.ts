import { errorCodeForStatus, ProviderError, type ProviderId } from "../types.ts";

/** POSTs JSON to a provider and returns the parsed body, mapping failures to ProviderError.
 *  Error bodies are NOT echoed back (they can contain request details); only status codes. */
export async function postJson(
  provider: ProviderId,
  fetchImpl: typeof fetch,
  url: string,
  headers: Record<string, string>,
  body: unknown,
  signal: AbortSignal,
): Promise<Record<string, unknown>> {
  let res: Response;
  try {
    res = await fetchImpl(url, {
      method: "POST",
      headers: { "Content-Type": "application/json", ...headers },
      body: JSON.stringify(body),
      signal,
    });
  } catch (e) {
    if (signal.aborted) throw new ProviderError(provider, "timeout", `${provider} timed out`, undefined, true);
    throw new ProviderError(provider, "network_error", `${provider} unreachable: ${(e as Error).message}`, undefined, true);
  }
  if (!res.ok) {
    await res.body?.cancel();
    const code = errorCodeForStatus(res.status);
    throw new ProviderError(provider, code, `${provider} returned HTTP ${res.status}`, res.status, true);
  }
  try {
    return await res.json();
  } catch {
    throw new ProviderError(provider, "invalid_response", `${provider} returned invalid JSON`, res.status, true);
  }
}

export function num(v: unknown): number {
  return typeof v === "number" && Number.isFinite(v) ? v : 0;
}
