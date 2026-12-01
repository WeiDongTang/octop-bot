import { request } from "../api/request";

interface DirectMediaUrlResponse {
  url?: string;
  direct?: boolean;
  expires_in?: number;
}

interface CacheEntry {
  url: string | null;
  expiresAt: number;
}

const DIRECT_CACHE_MAX = 256;
const NEGATIVE_TTL_MS = 30_000;
const REFRESH_MARGIN_MS = 60_000;

const directUrlCache = new Map<string, CacheEntry>();
const inflightRequests = new Map<string, Promise<string | null>>();

function toResolveApiPath(rawUrl: string): string | null {
  const trimmed = (rawUrl || "").trim();
  if (!trimmed) return null;
  let pathWithQuery = trimmed;
  if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
    try {
      const parsed = new URL(trimmed);
      pathWithQuery = parsed.pathname + parsed.search;
    } catch {
      return null;
    }
  }
  const stripped = pathWithQuery.replace(/^\/api/, "");
  const agentMatch = stripped.match(
    /^(\/agents\/[^/]+)\/media\/preview(\?.*)$/,
  );
  if (agentMatch) {
    return `${agentMatch[1]}/media/url${agentMatch[2]}`;
  }
  const groupMatch = stripped.match(
    /^(\/octop-bot\/groups\/[^/]+)\/file(\?.*)$/,
  );
  if (groupMatch) {
    return `${groupMatch[1]}/file-url${groupMatch[2]}`;
  }
  return null;
}

function writeCache(key: string, entry: CacheEntry): void {
  if (directUrlCache.size >= DIRECT_CACHE_MAX) {
    const oldestKey = directUrlCache.keys().next().value;
    if (oldestKey !== undefined) {
      directUrlCache.delete(oldestKey);
    }
  }
  directUrlCache.delete(key);
  directUrlCache.set(key, entry);
}

/**
 * Resolve a short-lived direct OSS signed URL for an authenticated media preview URL.
 *
 * Returns ``null`` on local deployments, legacy files, or any error so callers fall back
 * seamlessly to authenticated blob streaming.
 */
export async function resolveDirectMediaUrl(
  rawUrl: string,
): Promise<string | null> {
  const resolvePath = toResolveApiPath(rawUrl);
  if (!resolvePath) return null;

  const now = Date.now();
  const cached = directUrlCache.get(resolvePath);
  if (cached && cached.expiresAt > now) {
    return cached.url;
  }

  const existing = inflightRequests.get(resolvePath);
  if (existing) {
    return existing;
  }

  const pending = (async (): Promise<string | null> => {
    try {
      const data = await request<DirectMediaUrlResponse>(resolvePath);
      if (
        data?.direct === true &&
        typeof data.url === "string" &&
        data.url.length > 0
      ) {
        const ttlMs = Math.max(
          NEGATIVE_TTL_MS,
          (typeof data.expires_in === "number" ? data.expires_in : 300) * 1000 -
            REFRESH_MARGIN_MS,
        );
        writeCache(resolvePath, {
          url: data.url,
          expiresAt: Date.now() + ttlMs,
        });
        return data.url;
      }
      writeCache(resolvePath, {
        url: null,
        expiresAt: Date.now() + NEGATIVE_TTL_MS,
      });
      return null;
    } catch {
      writeCache(resolvePath, {
        url: null,
        expiresAt: Date.now() + NEGATIVE_TTL_MS,
      });
      return null;
    } finally {
      inflightRequests.delete(resolvePath);
    }
  })();

  inflightRequests.set(resolvePath, pending);
  return pending;
}

export function clearDirectMediaUrlCache(): void {
  directUrlCache.clear();
  inflightRequests.clear();
}
