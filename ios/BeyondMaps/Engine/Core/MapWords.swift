/// The words of map data in French. In English the services' own are read as they are.
enum MapWords {
    static func of(_ kind: String, _ language: String) -> String { language == "fr" ? FRENCH[kind] ?? FRENCH[kind.dropping(suffix: "s")] ?? kind : ENGLISH[kind] ?? kind }

    private static let ENGLISH: [String: String] = ["lsr": "leisure", "footway": "footpath", "street limited": "limited access", "bicycle rental": "bike rental", "toilet": "public toilet", "marker": "place", "picnic site": "picnic area"]

    private static let FRENCH: [String: String] = [
        // Land
        "residential": "résidentiel", "commercial": "commercial", "commercial area": "commercial", "industrial": "industriel", "retail": "commerces", "urban": "urbain", "urban area": "urbain",
        "park": "parc", "garden": "jardin", "forest": "forêt", "wood": "bois", "grass": "herbe", "grassland": "prairie", "meadow": "pré", "scrub": "broussailles", "shrub": "arbustes", "shrubland": "broussailles",
        "farmland": "terres agricoles", "farm": "ferme", "agriculture": "agricole", "cropland": "cultures", "crop": "cultures", "orchard": "verger", "vineyard": "vignes", "wetland": "zone humide", "swamp": "marais",
        "sand": "sable", "beach": "plage", "rock": "rochers", "bare": "sol nu", "bare ground": "sol nu", "barren": "sol nu", "ice": "glace", "snow": "neige", "glacier": "glacier", "built up": "bâti", "builtup": "bâti",
        "vegetation": "végétation", "tree": "arbres", "trees": "arbres", "tree cover": "arbres", "heath": "lande", "moss": "mousse", "mangrove": "mangrove",
        "cemetery": "cimetière", "school": "école", "university": "université", "college": "université", "hospital": "hôpital", "airport": "aéroport", "military": "militaire", "railway": "voies ferrées",
        "pitch": "terrain de sport", "playground": "aire de jeux", "stadium": "stade", "sports centre": "centre sportif", "golf course": "golf", "zoo": "zoo", "parking": "parking", "pedestrian": "zone piétonne",
        "pedestrian area": "zone piétonne", "construction": "chantier", "recreation ground": "terrain de loisirs", "recreation": "loisirs", "nature reserve": "réserve naturelle", "national park": "parc national", "allotments": "jardins partagés",
        "park or farming": "parc ou cultures", "open space or forest": "espace ouvert ou forêt", "forest or park": "forêt ou parc", "quarry": "carrière", "landfill": "décharge", "facility": "équipement", "education": "enseignement",
        "religious": "lieu de culte", "ground": "terrain", "leisure": "loisirs", "public garden": "jardin public", "square": "place", "playa": "plaine salée", "marina": "port de plaisance", "port": "port", "harbour": "port",
        // Roads and paths
        "footway": "voie piétonne", "path": "chemin", "steps": "escalier", "sidewalk": "trottoir", "crossing": "passage piéton", "cycleway": "piste cyclable", "track": "chemin", "bridleway": "chemin cavalier",
        "living street": "zone de rencontre", "street": "rue", "street limited": "accès limité", "service": "desserte", "service road": "desserte", "residential road": "rue", "unclassified": "petite route", "driveway": "allée", "alley": "ruelle",
        "tertiary": "route locale", "secondary": "route secondaire", "primary": "route principale", "trunk": "voie rapide", "motorway": "autoroute", "motorway link": "bretelle", "trunk link": "bretelle", "primary link": "bretelle",
        "secondary link": "bretelle", "tertiary link": "bretelle", "major road": "grande route", "minor road": "petite route", "highway": "grande route", "local road": "rue", "local": "rue", "connecting road": "route de liaison",
        "major rail": "voie ferrée", "minor rail": "voie ferrée", "rail": "voie ferrée", "tram": "tramway", "light rail": "tramway", "subway": "métro", "ferry": "ferry", "aerialway": "téléphérique", "roundabout": "rond-point", "busway": "voie de bus",
        "collector": "route de liaison", "arterial": "grande route", "walkway": "voie piétonne",
        // Waters
        "river": "fleuve ou rivière", "stream": "ruisseau", "canal": "canal", "drain": "fossé", "ditch": "fossé", "lake": "lac", "pond": "étang", "sea": "mer", "ocean": "océan", "reservoir": "réservoir", "basin": "bassin", "dock": "bassin",
        // Localities
        "city": "ville", "town": "ville", "village": "village", "hamlet": "hameau", "suburb": "quartier", "neighbourhood": "quartier", "neighborhood": "quartier", "quarter": "quartier", "borough": "arrondissement", "locality": "lieu-dit", "settlement": "localité",
        "settlement subdivision": "quartier", "isolated dwelling": "lieu-dit", "district": "quartier",
        // Buildings
        "house": "maison", "apartments": "immeuble", "detached": "maison", "terrace": "maisons en bande", "church": "église", "cathedral": "cathédrale", "chapel": "chapelle", "office": "bureaux", "warehouse": "entrepôt", "garage": "garage", "roof": "toit",
        "historical": "historique", "hotel": "hôtel", "train station": "gare", "public": "public", "civic": "public", "government": "administration", "shed": "abri", "greenhouse": "serre", "kindergarten": "maternelle", "dormitory": "résidence",
        // Places
        "restaurant": "restaurant", "fast food": "restauration rapide", "cafe": "café", "coffee": "café", "coffee shop": "café", "bar": "bar", "pub": "pub", "bakery": "boulangerie", "supermarket": "supermarché", "grocery": "épicerie", "convenience": "épicerie",
        "convenience store": "épicerie", "pharmacy": "pharmacie", "doctor": "médecin", "doctors": "médecin", "dentist": "dentiste", "clinic": "clinique", "bank": "banque", "atm": "distributeur", "post office": "bureau de poste", "library": "bibliothèque",
        "museum": "musée", "theatre": "théâtre", "theater": "théâtre", "cinema": "cinéma", "nightclub": "boîte de nuit", "art gallery": "galerie d’art", "gallery": "galerie d’art", "monument": "monument", "memorial": "mémorial", "statue": "statue", "artwork": "œuvre d’art",
        "attraction": "à voir", "tourist attraction": "à voir", "viewpoint": "point de vue", "fountain": "fontaine", "information": "information", "tourist information office": "office de tourisme", "place of worship": "lieu de culte", "religious site": "lieu de culte",
        "shop": "magasin", "clothes": "vêtements", "clothing": "vêtements", "clothing store": "vêtements", "hairdresser": "coiffure", "beauty salon": "institut de beauté", "beauty": "beauté", "florist": "fleuriste", "bookstore": "librairie", "books": "librairie",
        "jewelry": "bijouterie", "optician": "opticien", "shoes": "chaussures", "shopping center": "centre commercial", "shopping mall": "centre commercial", "mall": "centre commercial", "department store": "grand magasin",
        "fitness center": "salle de sport", "fitness centre": "salle de sport", "gym": "salle de sport", "swimming pool": "piscine", "hostel": "auberge", "guest house": "chambre d’hôtes", "apartment": "appartement",
        "bicycle rental": "vélos en libre-service", "bike rental": "vélos en libre-service", "bicycle parking": "stationnement vélo", "bicycle": "magasin de vélos", "car rental": "location de voitures", "car sharing": "autopartage", "car repair": "garage", "car wash": "lavage auto",
        "charging station": "borne de recharge", "charging location": "borne de recharge", "fuel": "station-service", "fuel station": "station-service", "gas station": "station-service", "parking garage": "parking", "parking lot": "parking", "parking facility": "parking", "taxi": "taxis", "taxi stand": "taxis",
        "bus stop": "arrêt de bus", "bus station": "gare routière", "tram stop": "arrêt de tram", "station": "station", "subway station": "station de métro", "railway station": "gare", "subway entrance": "entrée du métro", "ferry terminal": "embarcadère", "streetcar stop": "arrêt de tram",
        "public transport stop": "arrêt", "public transport platform": "quai", "public transport station": "station", "stop": "arrêt",
        "toilet": "toilettes", "water fountain": "fontaine", "marker": "lieu", "telephone": "téléphone", "watch": "montres", "dog park": "parc à chiens", "bicycle share": "vélos en libre-service", "parking paid": "parking payant", "lodging": "hébergement", "gift shop": "cadeaux",
        "toilets": "toilettes", "public toilet": "toilettes", "drinking water": "eau potable", "bench": "banc", "waste basket": "poubelle", "recycling": "tri", "post box": "boîte aux lettres", "police": "police", "police station": "police", "fire station": "pompiers",
        "townhall": "mairie", "town hall": "mairie", "city hall": "mairie", "courthouse": "tribunal", "embassy": "ambassade", "government office": "administration", "company": "entreprise", "estate agent": "agence immobilière", "real estate agent": "agence immobilière", "travel agency": "agence de voyages",
        "lawyer": "avocat", "insurance": "assurance", "bureau de change": "bureau de change", "laundry": "laverie", "dry cleaning": "pressing", "veterinary": "vétérinaire", "social facility": "service social", "community centre": "centre social", "childcare": "garde d’enfants",
        "ice cream": "glacier", "ice cream parlor": "glacier", "alcohol": "cave", "tobacco": "tabac", "newsagent": "presse", "car dealer": "concession", "furniture": "meubles", "electronics": "électronique", "toys": "jouets", "gift": "cadeaux", "butcher": "boucherie",
        "historic site": "site historique", "historic": "historique", "castle": "château", "ruins": "ruines", "tower": "tour", "bridge": "pont", "building": "bâtiment", "music venue": "salle de concert", "event space": "salle", "arts centre": "centre d’art",
        "hiking trail": "sentier", "picnic site": "aire de pique-nique", "camping": "camping", "campsite": "camping",
    ]
}
