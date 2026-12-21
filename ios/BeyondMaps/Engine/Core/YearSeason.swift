/// The year one looks back on: the one that ends, and in January the one that just did.
func yearToTell(_ today: LocalDate = .now()) -> Int { today.monthValue == 1 ? today.year - 1 : today.year }

/// When years are told: from the sixth of November to the sixth of January, both days included. Outside those dates the
/// year's story is nowhere in the app, neither offered nor opened.
func yearInSeason(_ today: LocalDate = .now()) -> Bool {
    switch today.monthValue {
    case 11: today.dayOfMonth >= 6
    case 12: true
    case 1: today.dayOfMonth <= 6
    default: false
    }
}
