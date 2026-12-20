// Made by scripts/generate.mjs from the Android app. Do not change it here.
import * as icons from "../../shared/generated/icons.ts";

export const ofKind = {
	Food: icons.Food,
	Cafe: icons.Cafe,
	Bar: icons.Bar,
	Bakery: icons.Bakery,
	Grocery: icons.Grocery,
	Shop: icons.Shop,
	Pharmacy: icons.Pharmacy,
	Health: icons.Health,
	Fuel: icons.Fuel,
	Charging: icons.Charging,
	Parking: icons.Parking,
	Money: icons.Money,
	Hotel: icons.Hotel,
	Culture: icons.Culture,
	Cinema: icons.Cinema,
	Park: icons.Park,
	Sport: icons.Sport,
	School: icons.School,
	Worship: icons.Worship,
	Post: icons.Post,
	Services: icons.Services,
	Rail: icons.Rail,
	Tram: icons.Tram,
	Metro: icons.Metro,
	Bus: icons.Bus,
	Ferry: icons.Ferry,
	Airport: icons.Airport,
	Place: icons.Pin,
	Address: icons.Pin,
	Street: icons.Street,
	Area: icons.Area,
} as const;

export const ofMode = {
	Drive: icons.Car,
	Transit: icons.Tram,
	Walk: icons.Walk,
	Cycle: icons.Bike,
} as const;
