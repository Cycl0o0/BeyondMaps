/** Text from a service, safe to show: no control characters, no space around; null when nothing is left. */
export function clean(text: unknown): string | null {
	if (typeof text !== "string") return null;
	// biome-ignore lint: control characters are what is taken out
	const out = text.replace(/[\u0000-\u001f\u007f-\u009f]/g, "").trim();
	return out === "" ? null : out;
}

/**
 * Whose phone it is: the name it gives itself, in its share or with its position, when its owner typed one; without any,
 * the owner of the site, whose phone it is here.
 */
export const phoneName = (owner: string, ...given: unknown[]): string => given.map(clean).find((name) => name !== null) ?? owner;

/** `Café de l'Hôtel` → `cafe de l hotel`: for comparing names written by different hands. */
export function folded(text: string): string {
	return text
		.normalize("NFD")
		.replace(/\p{M}+/gu, "")
		.toLowerCase()
		.replaceAll("œ", "oe")
		.replaceAll("æ", "ae")
		.replaceAll("ß", "ss")
		.replace(/[^\p{L}\p{N}]+/gu, " ")
		.trim();
}

const SMALL = new Set(["DE", "DU", "DES", "LA", "LE", "LES", "ET", "SUR", "AU", "AUX", "EN"]);
const INITIALS = new Set(["SNCF", "RATP", "IKEA", "FNAC", "CROUS", "CPAM", "EHPAD", "INSEE", "URSSAF", "CHRU", "ESSEC", "HLM", "UGC"]);
const SAINTS = new Set(["ST", "STE"]);
const isLower = /\p{Ll}/u;

/** `LYON PART-DIEU` → `Lyon Part-Dieu`: some networks write their signs in capitals. Short words (`CHU`, `ZI`) stay. */
export function calm(text: string): string {
	const letters = text.match(/\p{L}/gu) ?? [];
	if (letters.length < 5) return text;
	const whole = !letters.some((l) => isLower.test(l));
	return text.replace(/[\p{L}'’]+/gu, (w, offset: number) => {
		if (INITIALS.has(w)) return w;
		if (whole && offset > 0 && SMALL.has(w)) return w.toLowerCase();
		if ((whole && SAINTS.has(w)) || (w.length >= (whole ? 4 : 5) && !isLower.test(w))) {
			const lower = w.toLowerCase();
			return lower.charAt(0).toUpperCase() + lower.slice(1);
		}
		return w;
	});
}

/** The countries a code of three letters stands for, among those the services answer with one. */
const ALPHA3: Record<string, string> = JSON.parse(
	'{"AFG":"AF","ALB":"AL","DZA":"DZ","AND":"AD","AGO":"AO","ARG":"AR","ARM":"AM","AUS":"AU","AUT":"AT","AZE":"AZ","BHR":"BH","BGD":"BD","BLR":"BY","BEL":"BE","BEN":"BJ","BOL":"BO","BIH":"BA","BWA":"BW","BRA":"BR","BRN":"BN","BGR":"BG","BFA":"BF","BDI":"BI","KHM":"KH","CMR":"CM","CAN":"CA","TCD":"TD","CHL":"CL","CHN":"CN","COL":"CO","COG":"CG","COD":"CD","CRI":"CR","CIV":"CI","HRV":"HR","CUB":"CU","CYP":"CY","CZE":"CZ","DNK":"DK","DJI":"DJ","DOM":"DO","ECU":"EC","EGY":"EG","SLV":"SV","EST":"EE","ETH":"ET","FIN":"FI","FRA":"FR","GUF":"GF","PYF":"PF","GAB":"GA","GMB":"GM","GEO":"GE","DEU":"DE","GHA":"GH","GIB":"GI","GRC":"GR","GRL":"GL","GLP":"GP","GTM":"GT","GIN":"GN","HTI":"HT","HND":"HN","HKG":"HK","HUN":"HU","ISL":"IS","IND":"IN","IDN":"ID","IRN":"IR","IRQ":"IQ","IRL":"IE","ISR":"IL","ITA":"IT","JAM":"JM","JPN":"JP","JOR":"JO","KAZ":"KZ","KEN":"KE","KOR":"KR","KWT":"KW","KGZ":"KG","LAO":"LA","LVA":"LV","LBN":"LB","LBY":"LY","LIE":"LI","LTU":"LT","LUX":"LU","MAC":"MO","MKD":"MK","MDG":"MG","MYS":"MY","MDV":"MV","MLI":"ML","MLT":"MT","MTQ":"MQ","MRT":"MR","MUS":"MU","MYT":"YT","MEX":"MX","MDA":"MD","MCO":"MC","MNG":"MN","MNE":"ME","MAR":"MA","MOZ":"MZ","MMR":"MM","NAM":"NA","NPL":"NP","NLD":"NL","NCL":"NC","NZL":"NZ","NIC":"NI","NER":"NE","NGA":"NG","NOR":"NO","OMN":"OM","PAK":"PK","PAN":"PA","PRY":"PY","PER":"PE","PHL":"PH","POL":"PL","PRT":"PT","PRI":"PR","QAT":"QA","REU":"RE","ROU":"RO","RUS":"RU","RWA":"RW","SMR":"SM","SAU":"SA","SEN":"SN","SRB":"RS","SGP":"SG","SVK":"SK","SVN":"SI","ZAF":"ZA","ESP":"ES","LKA":"LK","SDN":"SD","SWE":"SE","CHE":"CH","SYR":"SY","TWN":"TW","TZA":"TZ","THA":"TH","TGO":"TG","TUN":"TN","TUR":"TR","UGA":"UG","UKR":"UA","ARE":"AE","GBR":"GB","USA":"US","URY":"UY","UZB":"UZ","VAT":"VA","VEN":"VE","VNM":"VN","YEM":"YE","ZMB":"ZM","ZWE":"ZW"}',
);

/** Two letters for a country code of two or three (`FRA` → `FR`). */
export function countryCode(code: unknown): string | null {
	const c = clean(code)?.toUpperCase();
	return c ? (c.length === 3 ? (ALPHA3[c] ?? c) : c) : null;
}
