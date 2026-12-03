import { useEffect, useRef, useState } from "react";
import type { UsageBucket } from "../../../api/modules/botUsage";

const locale = (language: string) =>
  language.startsWith("zh") ? "zh-CN" : "en";

/** 2284.6万 / 22.8M */
export function compact(value: number, language: string): string {
  return new Intl.NumberFormat(locale(language), {
    notation: "compact",
    maximumFractionDigits: 1,
  }).format(value);
}

/** 22,846,120 */
export function exact(value: number, language: string): string {
  return new Intl.NumberFormat(locale(language)).format(value);
}

/** A round axis maximum at or above ``value`` (1, 1.5, 2, 2.5, 3, 4, 5, 6, 8 × 10ⁿ). */
export function niceCeil(value: number): number {
  if (value <= 0) return 1;
  const power = 10 ** Math.floor(Math.log10(value));
  const step = [1, 1.5, 2, 2.5, 3, 4, 5, 6, 8, 10].find(
    (s) => value / power <= s + 1e-9,
  );
  return (step ?? 10) * power;
}

/** Bucket keys come from the server already in its timezone; read them as UTC. */
function keyDate(key: string): Date {
  const [y, m = 1, d = 1] = key.slice(0, 10).split("-").map(Number);
  return new Date(Date.UTC(y, m - 1, d));
}

function format(
  date: Date,
  language: string,
  options: Intl.DateTimeFormatOptions,
) {
  return new Intl.DateTimeFormat(locale(language), {
    timeZone: "UTC",
    ...options,
  }).format(date);
}

/** Short axis label for a bucket key. */
export function bucketTick(
  key: string,
  bucket: UsageBucket,
  language: string,
): string {
  if (bucket === "hour") return key.slice(11, 16);
  const date = keyDate(key);
  if (bucket === "month") return format(date, language, { month: "short" });
  return format(date, language, { month: "numeric", day: "numeric" });
}

/** Full label for a tooltip: "12月2日 周三", "12月2日 08:00", "2026年12月". */
export function bucketTitle(
  key: string,
  bucket: UsageBucket,
  language: string,
  weekOf: (date: string) => string,
): string {
  const date = keyDate(key);
  if (bucket === "hour")
    return (
      format(date, language, { month: "short", day: "numeric" }) +
      " " +
      key.slice(11, 16)
    );
  if (bucket === "month")
    return format(date, language, { year: "numeric", month: "long" });
  const day = format(date, language, { month: "short", day: "numeric" });
  if (bucket === "week") return weekOf(day);
  return day + " " + format(date, language, { weekday: "short" });
}

export function prefersReducedMotion(): boolean {
  return (
    typeof window !== "undefined" &&
    typeof window.matchMedia === "function" &&
    window.matchMedia("(prefers-reduced-motion: reduce)").matches
  );
}

/** Eases a number from its last value to ``target`` (instant with reduced motion). */
export function useCountUp(
  target: number | null,
  duration = 520,
): number | null {
  const [shown, setShown] = useState(target);
  const from = useRef(target ?? 0);
  useEffect(() => {
    if (target === null) {
      setShown(null);
      return;
    }
    const start = from.current;
    if (start === target || prefersReducedMotion()) {
      from.current = target;
      setShown(target);
      return;
    }
    let frame = 0;
    const began = performance.now();
    const step = (now: number) => {
      const p = Math.min(1, (now - began) / duration);
      const eased = 1 - (1 - p) ** 3;
      const value = start + (target - start) * eased;
      from.current = value;
      setShown(value);
      if (p < 1) frame = requestAnimationFrame(step);
    };
    frame = requestAnimationFrame(step);
    return () => cancelAnimationFrame(frame);
  }, [target, duration]);
  return shown;
}
