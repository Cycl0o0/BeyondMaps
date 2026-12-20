package org.beyondmaps.core

/** The words of map data in French. In English the services' own are read as they are. */
object MapWords {
    fun of(kind: String, language: String): String = if (language == "fr") FRENCH[kind] ?: FRENCH[kind.removeSuffix("s")] ?: kind else ENGLISH[kind] ?: kind

    private val ENGLISH = mapOf("lsr" to "leisure", "footway" to "footpath", "street limited" to "limited access", "bicycle rental" to "bike rental", "toilet" to "public toilet", "marker" to "place", "picnic site" to "picnic area")

    private val FRENCH = mapOf(
        // Land
        "residential" to "résidentiel", "commercial" to "commercial", "commercial area" to "commercial", "industrial" to "industriel", "retail" to "commerces", "urban" to "urbain", "urban area" to "urbain",
        "park" to "parc", "garden" to "jardin", "forest" to "forêt", "wood" to "bois", "grass" to "herbe", "grassland" to "prairie", "meadow" to "pré", "scrub" to "broussailles", "shrub" to "arbustes", "shrubland" to "broussailles",
        "farmland" to "terres agricoles", "farm" to "ferme", "agriculture" to "agricole", "cropland" to "cultures", "crop" to "cultures", "orchard" to "verger", "vineyard" to "vignes", "wetland" to "zone humide", "swamp" to "marais",
        "sand" to "sable", "beach" to "plage", "rock" to "rochers", "bare" to "sol nu", "bare ground" to "sol nu", "barren" to "sol nu", "ice" to "glace", "snow" to "neige", "glacier" to "glacier", "built up" to "bâti", "builtup" to "bâti",
        "vegetation" to "végétation", "tree" to "arbres", "trees" to "arbres", "tree cover" to "arbres", "heath" to "lande", "moss" to "mousse", "mangrove" to "mangrove",
        "cemetery" to "cimetière", "school" to "école", "university" to "université", "college" to "université", "hospital" to "hôpital", "airport" to "aéroport", "military" to "militaire", "railway" to "voies ferrées",
        "pitch" to "terrain de sport", "playground" to "aire de jeux", "stadium" to "stade", "sports centre" to "centre sportif", "golf course" to "golf", "zoo" to "zoo", "parking" to "parking", "pedestrian" to "zone piétonne",
        "pedestrian area" to "zone piétonne", "construction" to "chantier", "recreation ground" to "terrain de loisirs", "recreation" to "loisirs", "nature reserve" to "réserve naturelle", "national park" to "parc national", "allotments" to "jardins partagés",
        "park or farming" to "parc ou cultures", "open space or forest" to "espace ouvert ou forêt", "forest or park" to "forêt ou parc", "quarry" to "carrière", "landfill" to "décharge", "facility" to "équipement", "education" to "enseignement",
        "religious" to "lieu de culte", "ground" to "terrain", "leisure" to "loisirs", "public garden" to "jardin public", "square" to "place", "playa" to "plaine salée", "marina" to "port de plaisance", "port" to "port", "harbour" to "port",
        // Roads and paths
        "footway" to "voie piétonne", "path" to "chemin", "steps" to "escalier", "sidewalk" to "trottoir", "crossing" to "passage piéton", "cycleway" to "piste cyclable", "track" to "chemin", "bridleway" to "chemin cavalier",
        "living street" to "zone de rencontre", "street" to "rue", "street limited" to "accès limité", "service" to "desserte", "service road" to "desserte", "residential road" to "rue", "unclassified" to "petite route", "driveway" to "allée", "alley" to "ruelle",
        "tertiary" to "route locale", "secondary" to "route secondaire", "primary" to "route principale", "trunk" to "voie rapide", "motorway" to "autoroute", "motorway link" to "bretelle", "trunk link" to "bretelle", "primary link" to "bretelle",
        "secondary link" to "bretelle", "tertiary link" to "bretelle", "major road" to "grande route", "minor road" to "petite route", "highway" to "grande route", "local road" to "rue", "local" to "rue", "connecting road" to "route de liaison",
        "major rail" to "voie ferrée", "minor rail" to "voie ferrée", "rail" to "voie ferrée", "tram" to "tramway", "light rail" to "tramway", "subway" to "métro", "ferry" to "ferry", "aerialway" to "téléphérique", "roundabout" to "rond-point", "busway" to "voie de bus",
        "collector" to "route de liaison", "arterial" to "grande route", "walkway" to "voie piétonne",
        // Waters
        "river" to "fleuve ou rivière", "stream" to "ruisseau", "canal" to "canal", "drain" to "fossé", "ditch" to "fossé", "lake" to "lac", "pond" to "étang", "sea" to "mer", "ocean" to "océan", "reservoir" to "réservoir", "basin" to "bassin", "dock" to "bassin",
        // Localities
        "city" to "ville", "town" to "ville", "village" to "village", "hamlet" to "hameau", "suburb" to "quartier", "neighbourhood" to "quartier", "neighborhood" to "quartier", "quarter" to "quartier", "borough" to "arrondissement", "locality" to "lieu-dit", "settlement" to "localité",
        "settlement subdivision" to "quartier", "isolated dwelling" to "lieu-dit", "district" to "quartier",
        // Buildings
        "house" to "maison", "apartments" to "immeuble", "detached" to "maison", "terrace" to "maisons en bande", "church" to "église", "cathedral" to "cathédrale", "chapel" to "chapelle", "office" to "bureaux", "warehouse" to "entrepôt", "garage" to "garage", "roof" to "toit",
        "historical" to "historique", "hotel" to "hôtel", "train station" to "gare", "public" to "public", "civic" to "public", "government" to "administration", "shed" to "abri", "greenhouse" to "serre", "kindergarten" to "maternelle", "dormitory" to "résidence",
        // Places
        "restaurant" to "restaurant", "fast food" to "restauration rapide", "cafe" to "café", "coffee" to "café", "coffee shop" to "café", "bar" to "bar", "pub" to "pub", "bakery" to "boulangerie", "supermarket" to "supermarché", "grocery" to "épicerie", "convenience" to "épicerie",
        "convenience store" to "épicerie", "pharmacy" to "pharmacie", "doctor" to "médecin", "doctors" to "médecin", "dentist" to "dentiste", "clinic" to "clinique", "bank" to "banque", "atm" to "distributeur", "post office" to "bureau de poste", "library" to "bibliothèque",
        "museum" to "musée", "theatre" to "théâtre", "theater" to "théâtre", "cinema" to "cinéma", "nightclub" to "boîte de nuit", "art gallery" to "galerie d’art", "gallery" to "galerie d’art", "monument" to "monument", "memorial" to "mémorial", "statue" to "statue", "artwork" to "œuvre d’art",
        "attraction" to "à voir", "tourist attraction" to "à voir", "viewpoint" to "point de vue", "fountain" to "fontaine", "information" to "information", "tourist information office" to "office de tourisme", "place of worship" to "lieu de culte", "religious site" to "lieu de culte",
        "shop" to "magasin", "clothes" to "vêtements", "clothing" to "vêtements", "clothing store" to "vêtements", "hairdresser" to "coiffure", "beauty salon" to "institut de beauté", "beauty" to "beauté", "florist" to "fleuriste", "bookstore" to "librairie", "books" to "librairie",
        "jewelry" to "bijouterie", "optician" to "opticien", "shoes" to "chaussures", "shopping center" to "centre commercial", "shopping mall" to "centre commercial", "mall" to "centre commercial", "department store" to "grand magasin",
        "fitness center" to "salle de sport", "fitness centre" to "salle de sport", "gym" to "salle de sport", "swimming pool" to "piscine", "hostel" to "auberge", "guest house" to "chambre d’hôtes", "apartment" to "appartement",
        "bicycle rental" to "vélos en libre-service", "bike rental" to "vélos en libre-service", "bicycle parking" to "stationnement vélo", "bicycle" to "magasin de vélos", "car rental" to "location de voitures", "car sharing" to "autopartage", "car repair" to "garage", "car wash" to "lavage auto",
        "charging station" to "borne de recharge", "charging location" to "borne de recharge", "fuel" to "station-service", "fuel station" to "station-service", "gas station" to "station-service", "parking garage" to "parking", "parking lot" to "parking", "parking facility" to "parking", "taxi" to "taxis", "taxi stand" to "taxis",
        "bus stop" to "arrêt de bus", "bus station" to "gare routière", "tram stop" to "arrêt de tram", "station" to "station", "subway station" to "station de métro", "railway station" to "gare", "subway entrance" to "entrée du métro", "ferry terminal" to "embarcadère", "streetcar stop" to "arrêt de tram",
        "public transport stop" to "arrêt", "public transport platform" to "quai", "public transport station" to "station", "stop" to "arrêt",
        "toilet" to "toilettes", "water fountain" to "fontaine", "marker" to "lieu", "telephone" to "téléphone", "watch" to "montres", "dog park" to "parc à chiens", "bicycle share" to "vélos en libre-service", "parking paid" to "parking payant", "lodging" to "hébergement", "gift shop" to "cadeaux",
        "toilets" to "toilettes", "public toilet" to "toilettes", "drinking water" to "eau potable", "bench" to "banc", "waste basket" to "poubelle", "recycling" to "tri", "post box" to "boîte aux lettres", "police" to "police", "police station" to "police", "fire station" to "pompiers",
        "townhall" to "mairie", "town hall" to "mairie", "city hall" to "mairie", "courthouse" to "tribunal", "embassy" to "ambassade", "government office" to "administration", "company" to "entreprise", "estate agent" to "agence immobilière", "real estate agent" to "agence immobilière", "travel agency" to "agence de voyages",
        "lawyer" to "avocat", "insurance" to "assurance", "bureau de change" to "bureau de change", "laundry" to "laverie", "dry cleaning" to "pressing", "veterinary" to "vétérinaire", "social facility" to "service social", "community centre" to "centre social", "childcare" to "garde d’enfants",
        "ice cream" to "glacier", "ice cream parlor" to "glacier", "alcohol" to "cave", "tobacco" to "tabac", "newsagent" to "presse", "car dealer" to "concession", "furniture" to "meubles", "electronics" to "électronique", "toys" to "jouets", "gift" to "cadeaux", "butcher" to "boucherie",
        "historic site" to "site historique", "historic" to "historique", "castle" to "château", "ruins" to "ruines", "tower" to "tour", "bridge" to "pont", "building" to "bâtiment", "music venue" to "salle de concert", "event space" to "salle", "arts centre" to "centre d’art",
        "hiking trail" to "sentier", "picnic site" to "aire de pique-nique", "camping" to "camping", "campsite" to "camping",
    )
}
