import XCTest
@testable import Engine

/// The keys a person types in the app: what may be kept, and how it is written before the phone keeps it.
final class OwnKeysTests: XCTestCase {
    func testMapboxIsGivenItsPublicTokenAndNeverASecretOne() {
        XCTAssertNil(OwnKeys.wrong(.Mapbox, "pk.eyJ1Ijoic2VsZW5lIn0.aBc_DeF-123"))
        XCTAssertEqual(OwnKeys.Wrong.Secret, OwnKeys.wrong(.Mapbox, "sk.eyJ1Ijoic2VsZW5lIn0.aBc_DeF-123"))
        XCTAssertEqual(OwnKeys.Wrong.Secret, OwnKeys.wrong(.Mapbox, "tk.eyJ1Ijoic2VsZW5lIn0"))
        // A field left empty is a service left to the build's key, or without one.
        XCTAssertNil(OwnKeys.wrong(.Mapbox, ""))
        // The others have no such prefix.
        XCTAssertNil(OwnKeys.wrong(.Here, "sk.eyJ1Ijoic2VsZW5lIn0"))
    }

    func testWhatIsNotMadeLikeAKeyIsNotKept() {
        for key in ["AAPK0123abcd-EFGH_ijkl", "xai-0123ABCDabcd", "zpka_0123abcd+/=", "0123456789ABCDEF0123456789ABCDEF"] { XCTAssertNil(OwnKeys.wrong(.Esri, key), key) }
        for key in ["two words", "clé", "a\nb", "\"quoted\"", String(repeating: "k", count: 601)] { XCTAssertEqual(OwnKeys.Wrong.Shape, OwnKeys.wrong(.Esri, key), key) }
        // What is wrong with its making is said before what is wrong with its kind.
        XCTAssertEqual(OwnKeys.Wrong.Shape, OwnKeys.wrong(.Mapbox, "sk.with a space"))
    }

    func testTheKeysAreWrittenByTheNamesOfTheirServices() {
        let keys: [Door: String] = [.Here: "h-1", .Grok: "xai-2"]
        XCTAssertEqual(#"{"here":"h-1","grok":"xai-2"}"#, OwnKeys.write(keys))
        XCTAssertEqual(keys, OwnKeys.read(OwnKeys.write(keys)))
        // A service this version does not know is left where it is.
        XCTAssertEqual([.Here: "h-1"], OwnKeys.read(#"{"here":"h-1","elsewhere":"x"}"#))
        XCTAssertEqual([:], OwnKeys.read("[]"))
    }
}
