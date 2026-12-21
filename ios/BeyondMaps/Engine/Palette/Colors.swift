/// A color as map styles write it.
func hex(_ color: RGB) -> String { String(format: "#%06x", color & 0xFFFFFF) }
