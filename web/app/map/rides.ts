// The icons of shared vehicles (ui/Icons.kt, `of(ride)`).
import * as icons from "../../shared/generated/icons.ts";
import type { Ride } from "../core/rentals.ts";

export const ofRide: Record<Ride, string> = { Bike: icons.Bike, CargoBike: icons.Bike, Scooter: icons.Scooter, Moped: icons.Moped, Car: icons.Car, Other: icons.Bike };
