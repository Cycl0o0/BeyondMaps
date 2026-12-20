import type { Site } from "../shared/site.ts";

export const site: Site;
export function faults(site: unknown): string[];
export function unset(site: Site): string[];
export function hasOwn(): boolean;
