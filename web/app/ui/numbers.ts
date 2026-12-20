import { homeCountry } from "../words.ts";

/** A number as it is dialled where the browser is: `05 56 12 09 09` rather than `+33 5 56 12 09 09` in France. */
export function dialled(phone: string): string {
	const digits = phone.replace(/[^\d+]/g, "");
	const own = homeCountry() === "FR" ? (/^\+33(\d{9})$/.exec(digits)?.[1] ?? /^0(\d{9})$/.exec(digits)?.[1]) : undefined;
	return own ? `0${own}`.match(/../g)!.join(" ") : phone;
}

export const web = (site: string): string => (/^https?:\/\//.test(site) ? site : `https://${site}`);
