import Foundation

extension Optional where Wrapped == String {
    /// Text from a service, safe to show: no control characters, no space around; nil when nothing is left.
    func clean() -> String? { self?.clean() }
}

extension String {
    /// Text from a service, safe to show: no control characters, no space around; nil when nothing is left.
    func clean() -> String? {
        let kept = String(String.UnicodeScalarView(unicodeScalars.filter { !($0.value < 0x20 || (0x7F...0x9F).contains($0.value)) })).trimmingCharacters(in: .whitespacesAndNewlines)
        return kept.isEmpty ? nil : kept
    }

    /// `Café de l'Hôtel` → `cafe de l hotel`: for comparing names written by different hands.
    func folded() -> String {
        NOT_WORD.replace(
            MARKS.replace(decomposedStringWithCanonicalMapping, "").lowercased(with: .ROOT)
                .replacingOccurrences(of: "œ", with: "oe").replacingOccurrences(of: "æ", with: "ae").replacingOccurrences(of: "ß", with: "ss"),
            " "
        ).trimmingCharacters(in: .whitespaces)
    }

    /// `LYON PART-DIEU` → `Lyon Part-Dieu`: some networks write their signs in capitals. Short words (`CHU`, `ZI`) stay.
    func calm() -> String {
        let letters = filter(\.isLetter)
        if letters.count < 5 { return self }
        let whole = !letters.contains(where: \.isLowercase)
        return WORD.replace(self) { m in
            let w = m.value
            if INITIALS.contains(w) { return w }
            if whole && m.range.lowerBound > startIndex && SMALL.contains(w) { return w.lowercased() }
            if (whole && SAINTS.contains(w)) || w.count >= (whole ? 4 : 5) && !w.contains(where: \.isLowercase) { return w.lowercased().prefix(1).uppercased() + w.lowercased().dropFirst() }
            return w
        }
    }
}

private let MARKS = Pattern("\\p{M}+")
private let NOT_WORD = Pattern("[^\\p{L}\\p{N}]+")
private let WORD = Pattern("[\\p{L}'’]+")
private let SMALL: Set<String> = ["DE", "DU", "DES", "LA", "LE", "LES", "ET", "SUR", "AU", "AUX", "EN"]
private let INITIALS: Set<String> = ["SNCF", "RATP", "IKEA", "FNAC", "CROUS", "CPAM", "EHPAD", "INSEE", "URSSAF", "CHRU", "ESSEC", "HLM", "UGC"]
private let SAINTS: Set<String> = ["ST", "STE"]

/// Two letters for a country code of two or three (`FRA` → `FR`).
func countryCode(_ code: String?) -> String? {
    guard let c = code.clean()?.uppercased(with: .ROOT) else { return nil }
    return c.count == 3 ? ALPHA3[c] ?? c : c
}

/// The countries of ISO 3166: three letters, then the two that say the same.
private let ALPHA3: [String: String] = Dictionary(
    uniqueKeysWithValues: COUNTRIES.split(separator: " ").map { (String($0.prefix(3)), String($0.suffix(2))) }
)

private let COUNTRIES =
    "AFGAF ALAAX ALBAL DZADZ ASMAS ANDAD AGOAO AIAAI ATAAQ ATGAG ARGAR ARMAM ABWAW AUSAU AUTAT AZEAZ BHSBS BHRBH " +
    "BGDBD BRBBB BLRBY BELBE BLZBZ BENBJ BMUBM BTNBT BOLBO BESBQ BIHBA BWABW BVTBV BRABR IOTIO BRNBN BGRBG BFABF " +
    "BDIBI CPVCV KHMKH CMRCM CANCA CYMKY CAFCF TCDTD CHLCL CHNCN CXRCX CCKCC COLCO COMKM COGCG CODCD COKCK CRICR " +
    "CIVCI HRVHR CUBCU CUWCW CYPCY CZECZ DNKDK DJIDJ DMADM DOMDO ECUEC EGYEG SLVSV GNQGQ ERIER ESTEE SWZSZ ETHET " +
    "FLKFK FROFO FJIFJ FINFI FRAFR GUFGF PYFPF ATFTF GABGA GMBGM GEOGE DEUDE GHAGH GIBGI GRCGR GRLGL GRDGD GLPGP " +
    "GUMGU GTMGT GGYGG GINGN GNBGW GUYGY HTIHT HMDHM VATVA HNDHN HKGHK HUNHU ISLIS INDIN IDNID IRNIR IRQIQ IRLIE " +
    "IMNIM ISRIL ITAIT JAMJM JPNJP JEYJE JORJO KAZKZ KENKE KIRKI PRKKP KORKR KWTKW KGZKG LAOLA LVALV LBNLB LSOLS " +
    "LBRLR LBYLY LIELI LTULT LUXLU MACMO MDGMG MWIMW MYSMY MDVMV MLIML MLTMT MHLMH MTQMQ MRTMR MUSMU MYTYT MEXMX " +
    "FSMFM MDAMD MCOMC MNGMN MNEME MSRMS MARMA MOZMZ MMRMM NAMNA NRUNR NPLNP NLDNL NCLNC NZLNZ NICNI NERNE NGANG " +
    "NIUNU NFKNF MKDMK MNPMP NORNO OMNOM PAKPK PLWPW PSEPS PANPA PNGPG PRYPY PERPE PHLPH PCNPN POLPL PRTPT PRIPR " +
    "QATQA REURE ROURO RUSRU RWARW BLMBL SHNSH KNAKN LCALC MAFMF SPMPM VCTVC WSMWS SMRSM STPST SAUSA SENSN SRBRS " +
    "SYCSC SLESL SGPSG SXMSX SVKSK SVNSI SLBSB SOMSO ZAFZA SGSGS SSDSS ESPES LKALK SDNSD SURSR SJMSJ SWESE CHECH " +
    "SYRSY TWNTW TJKTJ TZATZ THATH TLSTL TGOTG TKLTK TONTO TTOTT TUNTN TURTR TKMTM TCATC TUVTV UGAUG UKRUA AREAE " +
    "GBRGB USAUS UMIUM URYUY UZBUZ VUTVU VENVE VNMVN VGBVG VIRVI WLFWF ESHEH YEMYE ZMBZM ZWEZW"
