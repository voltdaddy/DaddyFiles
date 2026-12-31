// How the files go, and what that means for the internet. The phone has the same (Method.kt).

/** `Direct` is a network that the phone makes, in whichever of its two ways is the faster one. */
export type Method = "Auto" | "Direct" | "Router";
export const METHODS: Method[] = ["Auto", "Direct", "Router"];
/** Which way it will really be. `Either`: it begins over the router and changes to the direct link when that is faster. */
export type Route = "Direct" | "Router" | "Either";

/** Below this the change costs more time than it saves. */
export const WORTH = 30e6;

type To = { name: string; phone: boolean; near: boolean; door?: unknown };
const names = (all: To[]) => all.map((d) => d.name).join(" and ");

/** The same that `send` will do, so that it can be said before. */
export function routeOf(method: Method, to: To[], bytes: number): Route | null {
  if (!to.length) return null;
  if (method === "Router") return "Router";
  if (method === "Direct" || to.some((d) => !d.near)) return "Direct";
  if (bytes < WORTH || to.every((d) => !d.phone)) return "Router";
  return to.length === 1 && to[0].door ? "Direct" : "Either";
}

/** Phones can be in two networks at once, this PC cannot. With a network cable it does not matter. */
export function internetOf(route: Route, wired: boolean): string {
  if (route === "Router") return "Everybody keeps the internet.";
  if (wired) return "This PC keeps its internet through its network cable.";
  return route === "Direct" ? "This PC has no internet until the files are done." : "This PC may change to the direct link. Then it has no internet until the files are done.";
}

/** Why this way is not possible now, or nothing. */
export function obstacle(method: Method, to: To[]): string | undefined {
  const far = to.filter((d) => !d.near);
  if (method === "Router" && far.length) return `${names(far)} ${far.length > 1 ? "are" : "is"} not on the same Wi-Fi.`;
  if (method === "Direct" && to.some((d) => !d.phone)) return "Two PCs cannot connect directly. They need the same Wi-Fi.";
  if (method === "Direct" && to.length > 1) return "This works with one phone at a time.";
}

export const ABOUT: Record<Method, string> = {
  Auto: "Always takes the fastest way.",
  Direct: "Straight to the phone, without a router. Usually the fastest.",
  Router: "Over the Wi-Fi that both are in. Usually slower.",
};
