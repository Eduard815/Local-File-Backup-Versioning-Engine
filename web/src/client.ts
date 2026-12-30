let csrf = "";
export async function api<T = any>(
  path: string,
  method = "GET",
  body?: unknown,
  headers: Record<string, string> = {},
): Promise<T> {
  const response = await fetch("/api/v1/" + path, {
    method,
    credentials: "same-origin",
    headers: {
      "Content-Type": "application/json",
      "X-CSRF-TOKEN": csrf,
      ...headers,
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const result = await response.text();
  let value;
  try {
    value = result ? JSON.parse(result) : null;
  } catch {
    value = null;
  }
  if (!response.ok)
    throw new Error(
      value?.error ||
        (
          {
            401: "Sign in to continue",
            403: "Access denied",
            409: "The vault is locked or busy",
            422: "Check the directory and password",
          } as Record<number, string>
        )[response.status] ||
        "The operation failed",
    );
  return value;
}
export async function session() {
  const s = await api("session");
  csrf = s.csrf;
  return s.authenticated as boolean;
}
export function bytes(n: number) {
  if (n < 1024) return n + " B";
  const unit = Math.min(4, Math.floor(Math.log(n) / Math.log(1024)));
  return (
    (n / 1024 ** unit).toLocaleString("en-US", { maximumFractionDigits: 1 }) +
    " " +
    ["B", "KiB", "MiB", "GiB", "TiB"][unit]
  );
}
