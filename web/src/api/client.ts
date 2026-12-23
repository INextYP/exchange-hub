import createClient from "openapi-fetch";
import type { paths } from "./generated/schema";

export class ApiError extends Error {
  readonly status: number;
  readonly code: string | undefined;
  readonly detail: string | undefined;
  readonly errors: { field?: string; message?: string }[];

  constructor(status: number, body: unknown) {
    const b = (body ?? {}) as {
      code?: string;
      detail?: string;
      title?: string;
      errors?: { field?: string; message?: string }[];
    };
    super(b.detail ?? b.title ?? `HTTP ${status}`);
    this.status = status;
    this.code = b.code;
    this.detail = b.detail;
    this.errors = b.errors ?? [];
  }
}

const SAFE = new Set(["GET", "HEAD", "OPTIONS"]);

export function readCookie(name: string): string | null {
  const m = document.cookie.split("; ").find((c) => c.startsWith(name + "="));
  return m ? decodeURIComponent(m.slice(name.length + 1)) : null;
}

async function fetchCsrf(raw: typeof fetch): Promise<void> {
  await raw("/api/auth/csrf", { credentials: "same-origin" });
}

/**
 * fetch with CSRF handling (ADR-0005): every mutating request carries X-XSRF-TOKEN from the
 * XSRF-TOKEN cookie; a 403 CSRF_TOKEN_INVALID triggers one re-read of the token and one retry.
 */
export function createCsrfFetch(raw: typeof fetch = (...a) => fetch(...a)): typeof fetch {
  return async (input, init) => {
    const req = new Request(input, init);
    if (SAFE.has(req.method)) return raw(req);

    const send = async (r: Request) => {
      if (!readCookie("XSRF-TOKEN")) await fetchCsrf(raw);
      const token = readCookie("XSRF-TOKEN");
      if (token) r.headers.set("X-XSRF-TOKEN", token);
      return raw(r);
    };
    const retry = req.clone();
    const res = await send(req);
    if (res.status === 403) {
      const body = await res
        .clone()
        .json()
        .catch(() => null);
      if (body?.code === "CSRF_TOKEN_INVALID") {
        await fetchCsrf(raw);
        const token = readCookie("XSRF-TOKEN");
        if (token) retry.headers.set("X-XSRF-TOKEN", token);
        return raw(retry);
      }
    }
    return res;
  };
}

export const client = createClient<paths>({
  baseUrl: "",
  credentials: "same-origin",
  fetch: createCsrfFetch(),
});

/** Unwraps an openapi-fetch result: returns data or throws ApiError. */
export async function unwrap<T>(
  p: Promise<{ data?: T; error?: unknown; response: Response }>,
): Promise<T> {
  const r = await p;
  if (r.error !== undefined || !r.response.ok) throw new ApiError(r.response.status, r.error);
  return r.data as T;
}

/** For responses without a body (204 etc.). */
export async function unwrapVoid(
  p: Promise<{ error?: unknown; response: Response }>,
): Promise<void> {
  const r = await p;
  if (r.error !== undefined || !r.response.ok) throw new ApiError(r.response.status, r.error);
}
