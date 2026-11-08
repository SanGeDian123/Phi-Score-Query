/** Compatible with browsers which provide AbortController but not AbortSignal.timeout. */
export function requestTimeout(milliseconds: number) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), milliseconds);
  return { signal: controller.signal, dispose: () => clearTimeout(timer) };
}
