import SwiftUI

#if DEBUG
/// Every theme on the parts the screens are made of, by day and by night: what to look at after adding or changing one.
/// It is the sheet the Android app keeps pictures of (app/src/screenshotTest, Themes.kt), to set beside them:
/// `-sheet <theme>` when the app is launched, and `-night` for its night.
struct Sheet: View {
    let palette: Palette
    let dark: Bool

    var body: some View {
        BeyondTheme(palette, dark: dark) { Parts(title: "\(palette.id), by \(dark ? "night" : "day")") }
    }

    private struct Parts: View {
        let title: String
        @Environment(\.tints) private var t

        var body: some View {
            VStack(alignment: .leading, spacing: 0) {
                Heading(title) { Stripes([.Mapbox, .Here, .TomTom], differ: [.Esri]) }
                ListRow("Home", under: { Under("12 min by bike") }, lead: { RoleDisc(role: .Home, kind: .Place) }, trailing: { Stripes(Set(Service.allCases)) })
                Rule(start: 73)
                ListRow("Work", under: { Text("Open until 19:00").style(Type.small).foregroundStyle(t.open) }, lead: { RoleDisc(role: .Work, kind: .Place) }, trailing: { Stripes([.Mapbox]) })
                Rule(start: 73)
                ListRow("Bakery", under: { Text("Closed, opens at 7:00").style(Type.small).foregroundStyle(t.closed) }, lead: { RoleDisc(role: .Favorite, kind: .Bakery) })
                Rule(start: 73)
                ListRow(
                    "Riverside", under: { Text("4 min late").style(Type.small).foregroundStyle(t.late) },
                    lead: { LineBadge("A", .Tram, nil, nil) }, trailing: { Text("7 min").style(Type.minutes).foregroundStyle(t.tint) }
                )
                HStack(spacing: 8) {
                    ActionButton(Icons.Directions, "Directions", primary: true) {}
                    ActionButton(Icons.Star, "Save") {}
                    ActionButton(Icons.Share, "Share") {}
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                HStack(spacing: 8) {
                    Choice("Car", on: true, icon: Icons.Car) {}
                    Choice("Bike", on: false, icon: Icons.Bike) {}
                    LineBadge("12", .Bus, 0x00A0E1, nil)
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, 14)
                WordButton("Start", icon: Icons.Play, ground: t.go, ink: t.onGo, wide: true) {}.padding(.horizontal, 14).padding(.vertical, 8)
                Notice("No connection.", action: "Try again")
                Spacer(minLength: 0)
            }
            .padding(.vertical, 10)
            .frame(width: 360, height: 570)
            .background(t.card)
        }
    }
}
#endif
