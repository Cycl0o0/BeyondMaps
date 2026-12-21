import Foundation

/// What the build says of itself. The keys and the names come from the folder of keys and `local.properties`, as for the
/// Android app; `scripts/build-values.sh` writes them in the app's Info.plist when it is made.
enum BuildConfig {
    private static func said(_ name: String) -> String { (Bundle.main.object(forInfoDictionaryKey: name) as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? "" }

    static let VERSION_NAME = said("CFBundleShortVersionString").orNil ?? "0"

    #if DEBUG
    static let DEBUG = true
    #else
    static let DEBUG = false
    #endif

    static let MAPBOX_TOKEN = said("BuildMapboxToken")
    static let HERE_KEY = said("BuildHereKey")
    static let TOMTOM_KEY = said("BuildTomTomKey")
    static let ESRI_KEY = said("BuildEsriKey")
    static let TRIPADVISOR_KEY = said("BuildTripadvisorKey")
    static let YELP_KEY = said("BuildYelpKey")
    static let GROK_KEY = said("BuildGrokKey")
    static let ACCUWEATHER_KEY = said("BuildAccuWeatherKey")

    /// The base maps offered, by their names, between commas.
    static let MAPS = said("BuildMaps").orNil ?? "Mapbox,Here,TomTom,Esri"

    /// The site that asks the services in the app's place; empty when the app asks them itself.
    static let RELAY = said("BuildRelay")
    static let TRIPADVISOR_SPENT = (Int(said("BuildTripadvisorSpent")) ?? 0).clamped(0, 1_000)
    static let SOURCE_URL = said("BuildSourceURL")
    static let FUNDING_URL = said("BuildFundingURL")
}
