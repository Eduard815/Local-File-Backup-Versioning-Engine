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
            401: "Autentificare necesară",
            403: "Acces refuzat",
            409: "Depozitul este blocat sau ocupat",
            422: "Verifică directorul și parola",
          } as Record<number, string>
        )[response.status] ||
        "Operația a eșuat",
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
    (n / 1024 ** unit).toLocaleString("ro-RO", { maximumFractionDigits: 1 }) +
    " " +
    ["B", "KiB", "MiB", "GiB", "TiB"][unit]
  );
}
