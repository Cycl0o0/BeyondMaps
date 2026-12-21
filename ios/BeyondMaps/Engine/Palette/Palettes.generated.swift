// Made by scripts/generate.swift from the Android app. Do not change it here.

extension Palettes {
    /// The theme of an app that was told none.
    static let defaultId = "blue"

    /// Every theme, with its colors worked out: palette/palettes.json.
    static let all: [Palette] = [
        Palette(
            id: "blue", accent: 0x2457d6, signal: 0xffc53d, flag: [], ring: nil,
            day: Shades(
                palette: "blue", dark: false,
                card: 0xffffff, fill: 0xecf0f6, line: 0xdee3ec, text: 0x2c2c2c, soft: 0x5b616e, tint: 0x1c50d6, action: 0x2356d8, onAction: 0xffffff, mark: 0x2457d6, black: 0x2c2c2c,
                go: 0xffc53d, onGo: 0x2c2c2c, onBlack: 0xffc53d, other: 0x2c2c2c, onOther: 0xffffff, open: 0x1b7a3a, closed: 0xb3261e, late: 0x8f5200, deep: 0x15171a, absent: 0x7f8899,
                stripes: [0xffc53d, 0xffffff, 0x2457d6, 0x2c2c2c],
                map: MapShades(
                    land: 0xf4f6fa, water: 0xb8cbf1, roads: 0xffffff, motorways: 0xfed477, trunks: 0xffe3a9, chosen: 0x1c50d6, chosenBuilding: 0x2457d6, puck: 0x2457d6,
                    route: 0x2457d6, routeEdge: 0x02279f, otherRoute: 0xabbee3, otherEdge: 0x8093b9, reach: [0x163d9e, 0x3d74f5, 0xb0caff], reachEdge: 0x163d9e,
                    inside: [0xecf0f6, 0xf9fafc, 0xdde3ef, 0xbbc5d7, 0x818a9c], insideText: 0x424855, label: 0x2c2c2c, quiet: 0x5b616e, halo: 0xffffff, gap: 0x5b616e, closed: 0x404856, network: 0x7f8899,
                    night: nil
                )
            ),
            night: Shades(
                palette: "blue", dark: true,
                card: 0x2c2c2c, fill: 0x3a3d43, line: 0x474a51, text: 0xffffff, soft: 0xb7bdca, tint: 0x92b6ff, action: 0x2356d8, onAction: 0xffffff, mark: 0x6697ff, black: 0x4e535c,
                go: 0xffc53d, onGo: 0x2c2c2c, onBlack: 0xffc53d, other: 0xffc53d, onOther: 0x2c2c2c, open: 0x7bdb95, closed: 0xff9389, late: 0xffc163, deep: 0x15171a, absent: 0x7f8899,
                stripes: [0xffc53d, 0xffffff, 0x2457d6, 0x000000],
                map: MapShades(
                    land: 0x3d4659, water: 0x2d62e0, roads: 0x828c9d, motorways: 0xd5ae57, trunks: 0xbda165, chosen: 0x1c50d6, chosenBuilding: 0x2457d6, puck: 0x2457d6,
                    route: 0x6697ff, routeEdge: 0x113284, otherRoute: 0x677593, otherEdge: 0x2e3646, reach: [0xdae7ff, 0x5085ff, 0x1941a5], reachEdge: 0xc0d5ff,
                    inside: [0x353d4e, 0x40495b, 0x48546d, 0x68758f, 0x8b98b0], insideText: 0xdfe4ed, label: 0xffffff, quiet: 0xb7bdca, halo: 0x15171a, gap: 0xb1b8c5, closed: 0xcbd3e4, network: 0x7f8ca4,
                    night: Night(greenspace: "#476352", commercial: "#485161", education: "#5c5350", medical: "#644d58", industrial: "#444c5b", buildings: "#6a768d", flat: "hsl(265, 51%, 87%)", ambient: "#9ba0ab", sun: "#5d636e", fog: "#191e28", haze: "#1f283a", space: "#0a0d13")
                )
            )
        ),
        Palette(
            id: "teal", accent: 0x0e7c86, signal: 0xffc53d, flag: [], ring: nil,
            day: Shades(
                palette: "teal", dark: false,
                card: 0xffffff, fill: 0xebf1f1, line: 0xdbe5e6, text: 0x2c2c2c, soft: 0x576465, tint: 0x006e77, action: 0x077c86, onAction: 0xffffff, mark: 0x0e7c86, black: 0x2c2c2c,
                go: 0xffc53d, onGo: 0x2c2c2c, onBlack: 0xffc53d, other: 0x2c2c2c, onOther: 0xffffff, open: 0x1b7a3a, closed: 0xb3261e, late: 0x8f5200, deep: 0x141818, absent: 0x7a8c8e,
                stripes: [0xffc53d, 0xffffff, 0x0e7c86, 0x2c2c2c],
                map: MapShades(
                    land: 0xf3f7f8, water: 0xa4d3e8, roads: 0xffffff, motorways: 0xfed477, trunks: 0xffe3a9, chosen: 0x006e77, chosenBuilding: 0x0e7c86, puck: 0x0e7c86,
                    route: 0x0e7c86, routeEdge: 0x004e55, otherRoute: 0x9fc6ca, otherEdge: 0x729ba0, reach: [0x005259, 0x2b8d98, 0xafd2d6], reachEdge: 0x005259,
                    inside: [0xebf1f1, 0xf9fbfb, 0xdae5e7, 0xb6c9cb, 0x7b8d90], insideText: 0x3e4b4c, label: 0x2c2c2c, quiet: 0x576465, halo: 0xffffff, gap: 0x576465, closed: 0x3c4b4c, network: 0x7a8c8e,
                    night: nil
                )
            ),
            night: Shades(
                palette: "teal", dark: true,
                card: 0x2c2c2c, fill: 0x393f3f, line: 0x464c4c, text: 0xffffff, soft: 0xb3c0c1, tint: 0x8bc2c8, action: 0x077c86, onAction: 0xffffff, mark: 0x58aab3, black: 0x4b5556,
                go: 0xffc53d, onGo: 0x2c2c2c, onBlack: 0xffc53d, other: 0xffc53d, onOther: 0x2c2c2c, open: 0x7bdb95, closed: 0xff9389, late: 0xffc163, deep: 0x141818, absent: 0x7a8c8e,
                stripes: [0xffc53d, 0xffffff, 0x0e7c86, 0x000000],
                map: MapShades(
                    land: 0x374a4f, water: 0x00799d, roads: 0x7d8f94, motorways: 0xd5ae57, trunks: 0xbda165, chosen: 0x006e77, chosenBuilding: 0x0e7c86, puck: 0x0e7c86,
                    route: 0x58aab3, routeEdge: 0x00444a, otherRoute: 0x5c7c7f, otherEdge: 0x28393b, reach: [0xd5ebee, 0x439ca6, 0x00575f], reachEdge: 0xbadce0,
                    inside: [0x304045, 0x3b4d52, 0x405960, 0x607a81, 0x849ca3], insideText: 0xdce6e7, label: 0xffffff, quiet: 0xb3c0c1, halo: 0x141818, gap: 0xadbabc, closed: 0xc6d7d9, network: 0x779194,
                    night: Night(greenspace: "#476352", commercial: "#435456", education: "#5c5350", medical: "#644d58", industrial: "#3f4f53", buildings: "#637a81", flat: "hsl(237, 49%, 87%)", ambient: "#98a3a4", sun: "#596567", fog: "#162023", haze: "#182b31", space: "#090e10")
                )
            )
        ),
        Palette(
            id: "plum", accent: 0x8e2f6f, signal: 0xffc53d, flag: [], ring: nil,
            day: Shades(
                palette: "plum", dark: false,
                card: 0xffffff, fill: 0xf4edf1, line: 0xeadfe5, text: 0x2c2c2c, soft: 0x6a5c64, tint: 0x983377, action: 0x8f2e6f, onAction: 0xffffff, mark: 0x8e2f6f, black: 0x2c2c2c,
                go: 0xffc53d, onGo: 0x2c2c2c, onBlack: 0xffc53d, other: 0x2c2c2c, onOther: 0xffffff, open: 0x1b7a3a, closed: 0xb3261e, late: 0x8f5200, deep: 0x191518, absent: 0x94818c,
                stripes: [0xffc53d, 0xffffff, 0x8e2f6f, 0x2c2c2c],
                map: MapShades(
                    land: 0xf9f5f8, water: 0xc4c7f0, roads: 0xffffff, motorways: 0xfed477, trunks: 0xffe3a9, chosen: 0x983377, chosenBuilding: 0x8e2f6f, puck: 0x8e2f6f,
                    route: 0x8e2f6f, routeEdge: 0x5d0044, otherRoute: 0xd9afc7, otherEdge: 0xae849d, reach: [0x712758, 0xb85695, 0xe8bbd5], reachEdge: 0x712758,
                    inside: [0xf4edf1, 0xfcfafb, 0xecdfe6, 0xd2bec9, 0x97838e], insideText: 0x51434b, label: 0x2c2c2c, quiet: 0x6a5c64, halo: 0xffffff, gap: 0x6a5c64, closed: 0x52424b, network: 0x94818c,
                    night: nil
                )
            ),
            night: Shades(
                palette: "plum", dark: true,
                card: 0x2c2c2c, fill: 0x423b3f, line: 0x4f484c, text: 0xffffff, soft: 0xc6b8c0, tint: 0xe29ec7, action: 0x8f2e6f, onAction: 0xffffff, mark: 0xd377b1, black: 0x5a4f55,
                go: 0xffc53d, onGo: 0x2c2c2c, onBlack: 0xffc53d, other: 0xffc53d, onOther: 0x2c2c2c, open: 0x7bdb95, closed: 0xff9389, late: 0xffc163, deep: 0x191518, absent: 0x94818c,
                stripes: [0xffc53d, 0xffffff, 0x8e2f6f, 0x000000],
                map: MapShades(
                    land: 0x51404f, water: 0x6253dc, roads: 0x968593, motorways: 0xd5ae57, trunks: 0xbda165, chosen: 0x983377, chosenBuilding: 0x8e2f6f, puck: 0x8e2f6f,
                    route: 0xd377b1, routeEdge: 0x5e1f49, otherRoute: 0x8a6a7d, otherEdge: 0x41303a, reach: [0xfadded, 0xc767a4, 0x772b5d], reachEdge: 0xf2c6df,
                    inside: [0x473745, 0x544351, 0x634c60, 0x846c81, 0xa68fa3], insideText: 0xebe0e6, label: 0xffffff, quiet: 0xc6b8c0, halo: 0x191518, gap: 0xc2b2bb, closed: 0xe0cdd7, network: 0x9d8292,
                    night: Night(greenspace: "#476352", commercial: "#5c4a55", education: "#5c5350", medical: "#644d58", industrial: "#554653", buildings: "#846e80", flat: "hsl(351, 51%, 87%)", ambient: "#a89ca3", sun: "#6b5e66", fog: "#241b23", haze: "#332130", space: "#110b10")
                )
            )
        ),
        Palette(
            id: "graphite", accent: 0x5b5f66, signal: 0xffc53d, flag: [], ring: nil,
            day: Shades(
                palette: "graphite", dark: false,
                card: 0xffffff, fill: 0xefeff0, line: 0xe2e2e3, text: 0x2c2c2c, soft: 0x606162, tint: 0x5c6168, action: 0x5b5f66, onAction: 0xffffff, mark: 0x5b5f66, black: 0x2c2c2c,
                go: 0xffc53d, onGo: 0x2c2c2c, onBlack: 0xffc53d, other: 0x2c2c2c, onOther: 0xffffff, open: 0x1b7a3a, closed: 0xb3261e, late: 0x8f5200, deep: 0x161717, absent: 0x878889,
                stripes: [0xffc53d, 0xffffff, 0x5b5f66, 0x2c2c2c],
                map: MapShades(
                    land: 0xf6f6f6, water: 0xb2cdf0, roads: 0xffffff, motorways: 0xfed477, trunks: 0xffe3a9, chosen: 0x5c6168, chosenBuilding: 0x5b5f66, puck: 0x5b5f66,
                    route: 0x5b5f66, routeEdge: 0x34373d, otherRoute: 0xbbbdc1, otherEdge: 0x919397, reach: [0x45484d, 0x7a7f86, 0xc8cace], reachEdge: 0x45484d,
                    inside: [0xefeff0, 0xfafafb, 0xe2e3e4, 0xc3c4c6, 0x88898b], insideText: 0x474849, label: 0x2c2c2c, quiet: 0x606162, halo: 0xffffff, gap: 0x606162, closed: 0x474749, network: 0x878889,
                    night: nil
                )
            ),
            night: Shades(
                palette: "graphite", dark: true,
                card: 0x2c2c2c, fill: 0x3d3d3e, line: 0x4a4a4b, text: 0xffffff, soft: 0xbcbdbe, tint: 0xb4b7bc, action: 0x5b5f66, onAction: 0xffffff, mark: 0x979ba2, black: 0x525253,
                go: 0xffc53d, onGo: 0x2c2c2c, onBlack: 0xffc53d, other: 0xffc53d, onOther: 0x2c2c2c, open: 0x7bdb95, closed: 0xff9389, late: 0xffc163, deep: 0x161717, absent: 0x878889,
                stripes: [0xffc53d, 0xffffff, 0x5b5f66, 0x000000],
                map: MapShades(
                    land: 0x454648, water: 0x006bd1, roads: 0x8a8b8d, motorways: 0xd5ae57, trunks: 0xbda165, chosen: 0x5c6168, chosenBuilding: 0x5b5f66, puck: 0x5b5f66,
                    route: 0x979ba2, routeEdge: 0x383b3f, otherRoute: 0x747578, otherEdge: 0x353637, reach: [0xe5e6e8, 0x898e95, 0x494c52], reachEdge: 0xd3d5d8,
                    inside: [0x3c3d3f, 0x48494b, 0x535557, 0x737577, 0x96989a], insideText: 0xe3e3e4, label: 0xffffff, quiet: 0xbcbdbe, halo: 0x161717, gap: 0xb6b7b9, closed: 0xd2d3d5, network: 0x8a8b8e,
                    night: Night(greenspace: "#476352", commercial: "#505152", education: "#5c5350", medical: "#644d58", industrial: "#4b4c4d", buildings: "#747678", flat: "hsl(264, 44%, 87%)", ambient: "#a0a0a1", sun: "#626364", fog: "#1d1e1f", haze: "#27282a", space: "#0d0d0e")
                )
            )
        ),
        Palette(
            id: "rainbow", accent: 0x24408e, signal: 0xffed00, flag: [0xe40303, 0xff8c00, 0xffed00, 0x008026, 0x24408e, 0x732982], ring: nil,
            day: Shades(
                palette: "rainbow", dark: false,
                card: 0xffffff, fill: 0xeceff6, line: 0xdee3ec, text: 0x2c2c2c, soft: 0x5b616e, tint: 0x3a5aaf, action: 0x23408f, onAction: 0xffffff, mark: 0x24408e, black: 0x2c2c2c,
                go: 0xffed00, onGo: 0x2c2c2c, onBlack: 0xffed00, other: 0x2c2c2c, onOther: 0xffffff, open: 0x1b7a3a, closed: 0xb3261e, late: 0x8f5200, deep: 0x15171a, absent: 0x808899,
                stripes: [0xe40303, 0xffed00, 0x008026, 0x24408e],
                map: MapShades(
                    land: 0xf4f6fa, water: 0xb9cbf1, roads: 0xffffff, motorways: 0xf6d777, trunks: 0xfae5a6, chosen: 0x3a5aaf, chosenBuilding: 0x24408e, puck: 0x24408e,
                    route: 0x24408e, routeEdge: 0x05155d, otherRoute: 0xacbde3, otherEdge: 0x8193b9, reach: [0x2b4481, 0x587ace, 0xb9caf0], reachEdge: 0x2b4481,
                    inside: [0xeceff6, 0xf9fafc, 0xdde3ef, 0xbcc5d7, 0x81899c], insideText: 0x424855, label: 0x2c2c2c, quiet: 0x5b616e, halo: 0xffffff, gap: 0x5b616e, closed: 0x414756, network: 0x808899,
                    night: nil
                )
            ),
            night: Shades(
                palette: "rainbow", dark: true,
                card: 0x2c2c2c, fill: 0x3b3d43, line: 0x474a51, text: 0xffffff, soft: 0xb7bdca, tint: 0x9cb6ef, action: 0x23408f, onAction: 0xffffff, mark: 0x7798e7, black: 0x4e535c,
                go: 0xffed00, onGo: 0x2c2c2c, onBlack: 0xffed00, other: 0xffed00, onOther: 0x2c2c2c, open: 0x7bdb95, closed: 0xff9389, late: 0xffc163, deep: 0x15171a, absent: 0x808899,
                stripes: [0xe40303, 0xffed00, 0x008026, 0x24408e],
                map: MapShades(
                    land: 0x3e4659, water: 0x3560e0, roads: 0x838b9d, motorways: 0xceb257, trunks: 0xb8a465, chosen: 0x3a5aaf, chosenBuilding: 0x24408e, puck: 0x24408e,
                    route: 0x7798e7, routeEdge: 0x23376c, otherRoute: 0x687593, otherEdge: 0x2e3646, reach: [0xdbe6ff, 0x688adc, 0x2f4888], reachEdge: 0xc4d5fa,
                    inside: [0x353d4e, 0x41495b, 0x49546d, 0x69758f, 0x8c98b1], insideText: 0xdfe4ed, label: 0xffffff, quiet: 0xb7bdca, halo: 0x15171a, gap: 0xb1b7c5, closed: 0xcbd3e4, network: 0x808ba4,
                    night: Night(greenspace: "#476352", commercial: "#495161", education: "#5c5350", medical: "#644d58", industrial: "#444c5b", buildings: "#6b768d", flat: "hsl(266, 51%, 87%)", ambient: "#9ba0ab", sun: "#5d636e", fog: "#191e28", haze: "#1f273a", space: "#0b0d13")
                )
            )
        ),
        Palette(
            id: "lesbian", accent: 0xa30262, signal: 0xff9a56, flag: [0xd52d00, 0xff9a56, 0xffffff, 0xd362a4, 0xa30262], ring: nil,
            day: Shades(
                palette: "lesbian", dark: false,
                card: 0xffffff, fill: 0xf5edf0, line: 0xebdfe3, text: 0x2c2c2c, soft: 0x6c5c62, tint: 0xad0368, action: 0xa40062, onAction: 0xffffff, mark: 0xa30262, black: 0x2c2c2c,
                go: 0xff9a56, onGo: 0x2c2c2c, onBlack: 0xff9a56, other: 0x2c2c2c, onOther: 0xffffff, open: 0x1b7a3a, closed: 0xb3261e, late: 0x8f5200, deep: 0x1a1517, absent: 0x968189,
                stripes: [0xd52d00, 0xff9a56, 0xffffff, 0xa30262],
                map: MapShades(
                    land: 0xf9f5f7, water: 0xc4c7f0, roads: 0xffffff, motorways: 0xffd0a3, trunks: 0xffe0c3, chosen: 0xad0368, chosenBuilding: 0xa30262, puck: 0xa30262,
                    route: 0xa30262, routeEdge: 0x610038, otherRoute: 0xdcafc0, otherEdge: 0xb18495, reach: [0x810d4e, 0xcf3e86, 0xf6b5ce], reachEdge: 0x810d4e,
                    inside: [0xf5edf0, 0xfcfafa, 0xeddfe4, 0xd4bdc6, 0x98838b], insideText: 0x524349, label: 0x2c2c2c, quiet: 0x6c5c62, halo: 0xffffff, gap: 0x6c5c62, closed: 0x534248, network: 0x968189,
                    night: nil
                )
            ),
            night: Shades(
                palette: "lesbian", dark: true,
                card: 0x2c2c2c, fill: 0x423b3e, line: 0x50484b, text: 0xffffff, soft: 0xc8b8be, tint: 0xf594bc, action: 0xa40062, onAction: 0xffffff, mark: 0xea66a3, black: 0x5b4f53,
                go: 0xff9a56, onGo: 0x2c2c2c, onBlack: 0xff9a56, other: 0xff9a56, onOther: 0x2c2c2c, open: 0x7bdb95, closed: 0xff9389, late: 0xffc163, deep: 0x1a1517, absent: 0x968189,
                stripes: [0xd52d00, 0xff9a56, 0xffffff, 0xa30262],
                map: MapShades(
                    land: 0x543f4c, water: 0x6253dc, roads: 0x988590, motorways: 0xe7a461, trunks: 0xca9a6b, chosen: 0xad0368, chosenBuilding: 0xa30262, puck: 0xa30262,
                    route: 0xea66a3, routeEdge: 0x6b0940, otherRoute: 0x8d6a77, otherEdge: 0x433037, reach: [0xffdbe8, 0xde5395, 0x871252], reachEdge: 0xffc0d8,
                    inside: [0x493742, 0x56434e, 0x664b5b, 0x876b7c, 0xa98f9e], insideText: 0xece0e4, label: 0xffffff, quiet: 0xc8b8be, halo: 0x1a1517, gap: 0xc3b2b8, closed: 0xe1cdd4, network: 0xa0828d,
                    night: Night(greenspace: "#476352", commercial: "#5e4a52", education: "#5c5350", medical: "#644d58", industrial: "#574650", buildings: "#866d7c", flat: "hsl(7, 51%, 87%)", ambient: "#a99ca1", sun: "#6c5e63", fog: "#251a21", haze: "#35212d", space: "#110b0f")
                )
            )
        ),
        Palette(
            id: "gay", accent: 0x078d70, signal: 0x98e8c1, flag: [0x078d70, 0x98e8c1, 0xffffff, 0x7bade2, 0x3d1a78], ring: nil,
            day: Shades(
                palette: "gay", dark: false,
                card: 0xffffff, fill: 0xeaf1ef, line: 0xdbe5e1, text: 0x2c2c2c, soft: 0x56655f, tint: 0x007259, action: 0x008267, onAction: 0xffffff, mark: 0x078d70, black: 0x2c2c2c,
                go: 0x98e8c1, onGo: 0x2c2c2c, onBlack: 0x98e8c1, other: 0x2c2c2c, onOther: 0xffffff, open: 0x1b7a3a, closed: 0xb3261e, late: 0x8f5200, deep: 0x131816, absent: 0x798d86,
                stripes: [0x078d70, 0x98e8c1, 0x7bade2, 0x3d1a78],
                map: MapShades(
                    land: 0xf2f7f6, water: 0xa4d3e8, roads: 0xffffff, motorways: 0xacecb9, trunks: 0xbef7c9, chosen: 0x007259, chosenBuilding: 0x078d70, puck: 0x078d70,
                    route: 0x078d70, routeEdge: 0x005d49, otherRoute: 0x9cc9b9, otherEdge: 0x6f9e8e, reach: [0x005542, 0x189376, 0xacd5c6], reachEdge: 0x005542,
                    inside: [0xeaf1ef, 0xf9fbfa, 0xd9e6e1, 0xb5cac2, 0x7a8f87], insideText: 0x3d4c46, label: 0x2c2c2c, quiet: 0x56655f, halo: 0xffffff, gap: 0x56655f, closed: 0x3b4c46, network: 0x798d86,
                    night: nil
                )
            ),
            night: Shades(
                palette: "gay", dark: true,
                card: 0x2c2c2c, fill: 0x383f3d, line: 0x454c4a, text: 0xffffff, soft: 0xb3c1bc, tint: 0x87c6b1, action: 0x008267, onAction: 0xffffff, mark: 0x4faf93, black: 0x4a5551,
                go: 0x98e8c1, onGo: 0x2c2c2c, onBlack: 0x98e8c1, other: 0x98e8c1, onOther: 0x2c2c2c, open: 0x7bdb95, closed: 0xff9389, late: 0xffc163, deep: 0x131816, absent: 0x798d86,
                stripes: [0x078d70, 0x98e8c1, 0x7bade2, 0x000000],
                map: MapShades(
                    land: 0x334c48, water: 0x00799d, roads: 0x7a918d, motorways: 0x86c694, trunks: 0x7eb489, chosen: 0x007259, chosenBuilding: 0x078d70, puck: 0x078d70,
                    route: 0x4faf93, routeEdge: 0x004636, otherRoute: 0x5a7e72, otherEdge: 0x273b34, reach: [0xd4ede4, 0x38a285, 0x005a46], reachEdge: 0xb8dfd1,
                    inside: [0x2c423f, 0x374f4b, 0x3a5c57, 0x5b7d77, 0x809f9a], insideText: 0xdce6e2, label: 0xffffff, quiet: 0xb3c1bc, halo: 0x131816, gap: 0xacbcb6, closed: 0xc5d8d1, network: 0x759388,
                    night: Night(greenspace: "#476352", commercial: "#42564f", education: "#5c5350", medical: "#644d58", industrial: "#3c514d", buildings: "#5e7d78", flat: "hsl(214, 50%, 87%)", ambient: "#98a39f", sun: "#596661", fog: "#14211f", haze: "#122d2a", space: "#080f0e")
                )
            )
        ),
        Palette(
            id: "bisexual", accent: 0x0038a8, signal: 0xd60270, flag: [0xd60270, 0xd60270, 0x9b4f96, 0x0038a8, 0x0038a8], ring: nil,
            day: Shades(
                palette: "bisexual", dark: false,
                card: 0xffffff, fill: 0xecf0f6, line: 0xdee3ec, text: 0x2c2c2c, soft: 0x5a616e, tint: 0x1a55cc, action: 0x0037aa, onAction: 0xffffff, mark: 0x0038a8, black: 0x2c2c2c,
                go: 0xff5195, onGo: 0x2c2c2c, onBlack: 0xff5195, other: 0x2c2c2c, onOther: 0xffffff, open: 0x1b7a3a, closed: 0xb3261e, late: 0x8f5200, deep: 0x15171a, absent: 0x7f8899,
                stripes: [0xd60270, 0x9b4f96, 0x9b4f96, 0x0038a8],
                map: MapShades(
                    land: 0xf4f6fa, water: 0xb7cbf1, roads: 0xffffff, motorways: 0xffcacf, trunks: 0xffdcdf, chosen: 0x1a55cc, chosenBuilding: 0x0038a8, puck: 0x0038a8,
                    route: 0x0038a8, routeEdge: 0x00175b, otherRoute: 0xaabee3, otherEdge: 0x7f93b9, reach: [0x154097, 0x3d77eb, 0xaecbff], reachEdge: 0x154097,
                    inside: [0xecf0f6, 0xf9fafc, 0xdde3ef, 0xbbc5d7, 0x808a9c], insideText: 0x414855, label: 0x2c2c2c, quiet: 0x5a616e, halo: 0xffffff, gap: 0x5a616e, closed: 0x404856, network: 0x7f8899,
                    night: nil
                )
            ),
            night: Shades(
                palette: "bisexual", dark: true,
                card: 0x2c2c2c, fill: 0x3a3d43, line: 0x474a51, text: 0xffffff, soft: 0xb7bdca, tint: 0x8fb7ff, action: 0x0037aa, onAction: 0xffffff, mark: 0x6298ff, black: 0x4d535c,
                go: 0xff5195, onGo: 0x2c2c2c, onBlack: 0xffffff, other: 0xff5195, onOther: 0x2c2c2c, open: 0x7bdb95, closed: 0xff9389, late: 0xffc163, deep: 0x15171a, absent: 0x7f8899,
                stripes: [0xd60270, 0x9b4f96, 0x9b4f96, 0x0038a8],
                map: MapShades(
                    land: 0x3c4759, water: 0x2563e0, roads: 0x828c9d, motorways: 0xf394a0, trunks: 0xd48f96, chosen: 0x1a55cc, chosenBuilding: 0x0038a8, puck: 0x0038a8,
                    route: 0x6298ff, routeEdge: 0x10347e, otherRoute: 0x667693, otherEdge: 0x2e3646, reach: [0xd9e7ff, 0x4e88f9, 0x18459e], reachEdge: 0xbfd6ff,
                    inside: [0x343d4e, 0x404a5b, 0x47556d, 0x67758f, 0x8b98b0], insideText: 0xdfe4ed, label: 0xffffff, quiet: 0xb7bdca, halo: 0x15171a, gap: 0xb0b8c5, closed: 0xcad3e4, network: 0x7e8ca4,
                    night: Night(greenspace: "#476352", commercial: "#485161", education: "#5c5350", medical: "#644d58", industrial: "#444c5b", buildings: "#69768d", flat: "hsl(261, 51%, 87%)", ambient: "#9ba0ab", sun: "#5d636e", fog: "#191e28", haze: "#1e283a", space: "#0a0d13")
                )
            )
        ),
        Palette(
            id: "transgender", accent: 0x5bcefa, signal: 0xf5a9b8, flag: [0x5bcefa, 0xf5a9b8, 0xffffff, 0xf5a9b8, 0x5bcefa], ring: nil,
            day: Shades(
                palette: "transgender", dark: false,
                card: 0xffffff, fill: 0xeaf1f4, line: 0xd9e5ea, text: 0x2c2c2c, soft: 0x54646b, tint: 0x006a89, action: 0x5bcefa, onAction: 0x2c2c2c, mark: 0x0e99c3, black: 0x2c2c2c,
                go: 0xf5a9b8, onGo: 0x2c2c2c, onBlack: 0xf5a9b8, other: 0x2c2c2c, onOther: 0xffffff, open: 0x1b7a3a, closed: 0xb3261e, late: 0x8f5200, deep: 0x13181a, absent: 0x768c95,
                stripes: [0x5bcefa, 0xf5a9b8, 0xffffff, 0xf5a9b8],
                map: MapShades(
                    land: 0xf2f7f9, water: 0xa4d3e8, roads: 0xffffff, motorways: 0xffcbcb, trunks: 0xffdddc, chosen: 0x006a89, chosenBuilding: 0x0e99c3, puck: 0x0e99c3,
                    route: 0x0e99c3, routeEdge: 0x006a89, otherRoute: 0x97c6da, otherEdge: 0x6a9bb0, reach: [0x004f68, 0x008bb3, 0xa8d2e4], reachEdge: 0x004f68,
                    inside: [0xeaf1f4, 0xf8fbfc, 0xd8e6ec, 0xb2c9d3, 0x788d97], insideText: 0x3b4b52, label: 0x2c2c2c, quiet: 0x54646b, halo: 0xffffff, gap: 0x54646b, closed: 0x394b52, network: 0x768c95,
                    night: nil
                )
            ),
            night: Shades(
                palette: "transgender", dark: true,
                card: 0x2c2c2c, fill: 0x383f42, line: 0x444c4f, text: 0xffffff, soft: 0xb1c0c7, tint: 0x7fc1dd, action: 0x5bcefa, onAction: 0x2c2c2c, mark: 0x5bcefa, black: 0x49555a,
                go: 0xf5a9b8, onGo: 0x2c2c2c, onBlack: 0xf5a9b8, other: 0xf5a9b8, onOther: 0x2c2c2c, open: 0x7bdb95, closed: 0xff9389, late: 0xffc163, deep: 0x13181a, absent: 0x768c95,
                stripes: [0x5bcefa, 0xf5a9b8, 0xffffff, 0xf5a9b8],
                map: MapShades(
                    land: 0x334a55, water: 0x00799d, roads: 0x7a8f99, motorways: 0xe89c9e, trunks: 0xd58f90, chosen: 0x006a89, chosenBuilding: 0x0e99c3, puck: 0x0e99c3,
                    route: 0x5bcefa, routeEdge: 0x004156, otherRoute: 0x567c8c, otherEdge: 0x253942, reach: [0xd1ebf7, 0x229bc3, 0x00546e], reachEdge: 0xb4dcee,
                    inside: [0x2c414a, 0x374d57, 0x3a5968, 0x5a7a89, 0x7f9dab], insideText: 0xdae6eb, label: 0xffffff, quiet: 0xb1c0c7, halo: 0x13181a, gap: 0xaabac2, closed: 0xc3d7e0, network: 0x72919e,
                    night: Night(greenspace: "#476352", commercial: "#40545d", education: "#5c5350", medical: "#644d58", industrial: "#3c4f58", buildings: "#5e7b88", flat: "hsl(243, 51%, 87%)", ambient: "#96a3a8", sun: "#57656c", fog: "#132026", haze: "#122b36", space: "#080e12")
                )
            )
        ),
        Palette(
            id: "genderqueer", accent: 0x4a8123, signal: 0xb57edc, flag: [0xb57edc, 0xffffff, 0x4a8123], ring: nil,
            day: Shades(
                palette: "genderqueer", dark: false,
                card: 0xffffff, fill: 0xedf1eb, line: 0xdfe5dc, text: 0x2c2c2c, soft: 0x5c6458, tint: 0x387100, action: 0x48801f, onAction: 0xffffff, mark: 0x4a8123, black: 0x2c2c2c,
                go: 0xb57edc, onGo: 0x2c2c2c, onBlack: 0xb57edc, other: 0x2c2c2c, onOther: 0xffffff, open: 0x1b7a3a, closed: 0xb3261e, late: 0x8f5200, deep: 0x151814, absent: 0x818c7b,
                stripes: [0xb57edc, 0xffffff, 0xffffff, 0x4a8123],
                map: MapShades(
                    land: 0xf4f7f4, water: 0xa4d3e8, roads: 0xffffff, motorways: 0xf8c6ff, trunks: 0xfad9ff, chosen: 0x387100, chosenBuilding: 0x4a8123, puck: 0x4a8123,
                    route: 0x4a8123, routeEdge: 0x285400, otherRoute: 0xaec6a2, otherEdge: 0x839c76, reach: [0x2a5407, 0x589034, 0xbad3ad], reachEdge: 0x2a5407,
                    inside: [0xedf1eb, 0xf9fbf9, 0xdee6da, 0xbdc9b7, 0x828e7c], insideText: 0x434b3f, label: 0x2c2c2c, quiet: 0x5c6458, halo: 0xffffff, gap: 0x5c6458, closed: 0x414b3d, network: 0x818c7b,
                    night: nil
                )
            ),
            night: Shades(
                palette: "genderqueer", dark: true,
                card: 0x2c2c2c, fill: 0x3b3f39, line: 0x484c46, text: 0xffffff, soft: 0xb8c0b4, tint: 0x9ec48a, action: 0x48801f, onAction: 0xffffff, mark: 0x78ac5a, black: 0x4f554b,
                go: 0xb57edc, onGo: 0x2c2c2c, onBlack: 0xffffff, other: 0xb57edc, onOther: 0x2c2c2c, open: 0x7bdb95, closed: 0xff9389, late: 0xffc163, deep: 0x151814, absent: 0x818c7b,
                stripes: [0xb57edc, 0xffffff, 0xffffff, 0x4a8123],
                map: MapShades(
                    land: 0x3a4c3c, water: 0x00799d, roads: 0x809081, motorways: 0xd69be0, trunks: 0xbe93c5, chosen: 0x387100, chosenBuilding: 0x4a8123, puck: 0x4a8123,
                    route: 0x78ac5a, routeEdge: 0x224505, otherRoute: 0x697c5f, otherEdge: 0x2f3a2a, reach: [0xdcecd4, 0x699f47, 0x2e590c], reachEdge: 0xc5deb9,
                    inside: [0x324234, 0x3e4e3f, 0x445b46, 0x647c66, 0x889f8a], insideText: 0xe0e6dd, label: 0xffffff, quiet: 0xb8c0b4, halo: 0x151814, gap: 0xb2bbad, closed: 0xccd7c7, network: 0x819179,
                    night: Night(greenspace: "#476352", commercial: "#4a5444", education: "#5c5350", medical: "#644d58", industrial: "#425043", buildings: "#677c69", flat: "hsl(171, 51%, 87%)", ambient: "#9ca399", sun: "#5e655a", fog: "#182118", haze: "#1b2d1d", space: "#0a0f0a")
                )
            )
        ),
        Palette(
            id: "intersex", accent: 0x7902aa, signal: 0xffd800, flag: [0xffd800], ring: 0x7902aa,
            day: Shades(
                palette: "intersex", dark: false,
                card: 0xffffff, fill: 0xf1eef4, line: 0xe5e0ea, text: 0x2c2c2c, soft: 0x655e6a, tint: 0x8918bd, action: 0x7900ab, onAction: 0xffffff, mark: 0x7902aa, black: 0x2c2c2c,
                go: 0xffd800, onGo: 0x2c2c2c, onBlack: 0xffd800, other: 0x2c2c2c, onOther: 0xffffff, open: 0x1b7a3a, closed: 0xb3261e, late: 0x8f5200, deep: 0x181619, absent: 0x8d8394,
                stripes: [0xffd800, 0x7902aa, 0x7902aa, 0xffd800],
                map: MapShades(
                    land: 0xf6f5fa, water: 0xc4c7f0, roads: 0xffffff, motorways: 0xfed477, trunks: 0xffe3a9, chosen: 0x8918bd, chosenBuilding: 0x7902aa, puck: 0x7902aa,
                    route: 0x7902aa, routeEdge: 0x440062, otherRoute: 0xc9b4d9, otherEdge: 0x9f89af, reach: [0x66188c, 0xa849dd, 0xdeb9f8], reachEdge: 0x66188c,
                    inside: [0xf1eef4, 0xfbfafc, 0xe6e0ec, 0xcac0d2, 0x8f8597], insideText: 0x4c4551, label: 0x2c2c2c, quiet: 0x655e6a, halo: 0xffffff, gap: 0x655e6a, closed: 0x4c4452, network: 0x8d8394,
                    night: nil
                )
            ),
            night: Shades(
                palette: "intersex", dark: true,
                card: 0x2c2c2c, fill: 0x3f3c42, line: 0x4c494f, text: 0xffffff, soft: 0xc1bac6, tint: 0xd49bfa, action: 0x7900ab, onAction: 0xffffff, mark: 0xc26ff5, black: 0x55505a,
                go: 0xffd800, onGo: 0x2c2c2c, onBlack: 0xffd800, other: 0xffd800, onOther: 0x2c2c2c, open: 0x7bdb95, closed: 0xff9389, late: 0xffc163, deep: 0x181619, absent: 0x8d8394,
                stripes: [0xffd800, 0x7902aa, 0x7902aa, 0xffd800],
                map: MapShades(
                    land: 0x494356, water: 0x6253dc, roads: 0x8d889b, motorways: 0xd5ae57, trunks: 0xbda165, chosen: 0x8918bd, chosenBuilding: 0x7902aa, puck: 0x7902aa,
                    route: 0xc26ff5, routeEdge: 0x541275, otherRoute: 0x7f6e8b, otherEdge: 0x3b3241, reach: [0xf1deff, 0xb65deb, 0x6b1c93], reachEdge: 0xe7c6ff,
                    inside: [0x3f3a4b, 0x4b4659, 0x574f6a, 0x78708b, 0x9b93ad], insideText: 0xe6e1eb, label: 0xffffff, quiet: 0xc1bac6, halo: 0x181619, gap: 0xbcb4c2, closed: 0xd8cfdf, network: 0x93859e,
                    night: Night(greenspace: "#476352", commercial: "#564c5d", education: "#5c5350", medical: "#644d58", industrial: "#4e4959", buildings: "#78718a", flat: "hsl(303, 51%, 87%)", ambient: "#a39ea8", sun: "#66606b", fog: "#1f1c27", haze: "#2a2438", space: "#0e0c12")
                )
            )
        ),
        Palette(
            id: "asexual", accent: 0x800080, signal: 0xa3a3a3, flag: [0x000000, 0xa3a3a3, 0xffffff, 0x800080], ring: nil,
            day: Shades(
                palette: "asexual", dark: false,
                card: 0xffffff, fill: 0xf3edf2, line: 0xe8dfe7, text: 0x2c2c2c, soft: 0x685d67, tint: 0x981f98, action: 0x800080, onAction: 0xffffff, mark: 0x800080, black: 0x2c2c2c,
                go: 0xa3a3a3, onGo: 0x2c2c2c, onBlack: 0xa3a3a3, other: 0x2c2c2c, onOther: 0xffffff, open: 0x1b7a3a, closed: 0xb3261e, late: 0x8f5200, deep: 0x191519, absent: 0x918290,
                stripes: [0x000000, 0xa3a3a3, 0xffffff, 0x800080],
                map: MapShades(
                    land: 0xf8f5f9, water: 0xc4c7f0, roads: 0xffffff, motorways: 0xdadada, trunks: 0xe6e6e6, chosen: 0x981f98, chosenBuilding: 0x800080, puck: 0x800080,
                    route: 0x800080, routeEdge: 0x450045, otherRoute: 0xd2b1d0, otherEdge: 0xa886a6, reach: [0x711a70, 0xb949b7, 0xe9b8e5], reachEdge: 0x711a70,
                    inside: [0xf3edf2, 0xfcfafb, 0xeadfe9, 0xcfbece, 0x948492], insideText: 0x4f444e, label: 0x2c2c2c, quiet: 0x685d67, halo: 0xffffff, gap: 0x685d67, closed: 0x4f434f, network: 0x918290,
                    night: nil
                )
            ),
            night: Shades(
                palette: "asexual", dark: true,
                card: 0x2c2c2c, fill: 0x413b40, line: 0x4e484d, text: 0xffffff, soft: 0xc4b9c3, tint: 0xe399df, action: 0x800080, onAction: 0xffffff, mark: 0xd46ed1, black: 0x584f57,
                go: 0xa3a3a3, onGo: 0x2c2c2c, onBlack: 0xa3a3a3, other: 0xa3a3a3, onOther: 0x2c2c2c, open: 0x7bdb95, closed: 0xff9389, late: 0xffc163, deep: 0x191519, absent: 0x918290,
                stripes: [0x000000, 0xa3a3a3, 0xffffff, 0x800080],
                map: MapShades(
                    land: 0x4e4153, water: 0x6253dc, roads: 0x928697, motorways: 0xb4b4b4, trunks: 0xa5a5a5, chosen: 0x981f98, chosenBuilding: 0x800080, puck: 0x800080,
                    route: 0xd46ed1, routeEdge: 0x5e145d, otherRoute: 0x866b84, otherEdge: 0x3f303e, reach: [0xfadbf8, 0xc75cc5, 0x771f76], reachEdge: 0xf2c3ef,
                    inside: [0x443848, 0x504455, 0x5e4d65, 0x7f6d86, 0xa191a8], insideText: 0xe9e0e8, label: 0xffffff, quiet: 0xc4b9c3, halo: 0x191519, gap: 0xbfb3be, closed: 0xddcddb, network: 0x998398,
                    night: Night(greenspace: "#476352", commercial: "#5a4b59", education: "#5c5350", medical: "#644d58", industrial: "#524756", buildings: "#7f6f85", flat: "hsl(327, 51%, 87%)", ambient: "#a69da5", sun: "#695f68", fog: "#221b25", haze: "#2f2234", space: "#0f0c11")
                )
            )
        ),
        Palette(
            id: "aromantic", accent: 0x3da542, signal: 0xa7d379, flag: [0x3da542, 0xa7d379, 0xffffff, 0xa9a9a9, 0x000000], ring: nil,
            day: Shades(
                palette: "aromantic", dark: false,
                card: 0xffffff, fill: 0xecf1ec, line: 0xdde5dd, text: 0x2c2c2c, soft: 0x5a6459, tint: 0x007614, action: 0x0c861e, onAction: 0xffffff, mark: 0x39a23f, black: 0x2c2c2c,
                go: 0xa7d379, onGo: 0x2c2c2c, onBlack: 0xa7d379, other: 0x2c2c2c, onOther: 0xffffff, open: 0x1b7a3a, closed: 0xb3261e, late: 0x8f5200, deep: 0x151814, absent: 0x7e8c7d,
                stripes: [0x3da542, 0xa7d379, 0xffffff, 0x000000],
                map: MapShades(
                    land: 0xf3f7f4, water: 0xa4d3e8, roads: 0xffffff, motorways: 0xd2e586, trunks: 0xe1efaf, chosen: 0x007614, chosenBuilding: 0x39a23f, puck: 0x39a23f,
                    route: 0x39a23f, routeEdge: 0x007314, otherRoute: 0xa8c8a7, otherEdge: 0x7c9d7b, reach: [0x00580c, 0x2c9733, 0xafd7ad], reachEdge: 0x00580c,
                    inside: [0xecf1ec, 0xf9fbf9, 0xdce6dc, 0xbac9b9, 0x7f8e7f], insideText: 0x414b40, label: 0x2c2c2c, quiet: 0x5a6459, halo: 0xffffff, gap: 0x5a6459, closed: 0x3f4b3f, network: 0x7e8c7d,
                    night: nil
                )
            ),
            night: Shades(
                palette: "aromantic", dark: true,
                card: 0x2c2c2c, fill: 0x3a3f3a, line: 0x474c47, text: 0xffffff, soft: 0xb6c0b6, tint: 0x8bc98a, action: 0x0c861e, onAction: 0xffffff, mark: 0x58b35a, black: 0x4d554d,
                go: 0xa7d379, onGo: 0x2c2c2c, onBlack: 0xa7d379, other: 0xa7d379, onOther: 0x2c2c2c, open: 0x7bdb95, closed: 0xff9389, late: 0xffc163, deep: 0x151814, absent: 0x7e8c7d,
                stripes: [0x3da542, 0xa7d379, 0xffffff, 0x000000],
                map: MapShades(
                    land: 0x384c3f, water: 0x00799d, roads: 0x7e9184, motorways: 0xadbe66, trunks: 0xa0ad6f, chosen: 0x007614, chosenBuilding: 0x39a23f, puck: 0x39a23f,
                    route: 0x58b35a, routeEdge: 0x004908, otherRoute: 0x647d63, otherEdge: 0x2d3a2c, reach: [0xd5eed4, 0x43a647, 0x005e0e], reachEdge: 0xbae1b9,
                    inside: [0x304236, 0x3b4f42, 0x405c4a, 0x617d6a, 0x859f8e], insideText: 0xdee6de, label: 0xffffff, quiet: 0xb6c0b6, halo: 0x151814, gap: 0xb0bbaf, closed: 0xcad8c9, network: 0x7d927c,
                    night: Night(greenspace: "#476352", commercial: "#475547", education: "#5c5350", medical: "#644d58", industrial: "#405045", buildings: "#647d6c", flat: "hsl(185, 51%, 87%)", ambient: "#9ba39a", sun: "#5c665c", fog: "#16211a", haze: "#182d20", space: "#090f0b")
                )
            )
        ),
        Palette(
            id: "agender", accent: 0xb8f483, signal: 0xbcc4c7, flag: [0x000000, 0xbcc4c7, 0xffffff, 0xb8f483, 0xffffff, 0xbcc4c7, 0x000000], ring: nil,
            day: Shades(
                palette: "agender", dark: false,
                card: 0xffffff, fill: 0xedf1eb, line: 0xdfe5db, text: 0x2c2c2c, soft: 0x5c6457, tint: 0x426f00, action: 0xb8f483, onAction: 0x2c2c2c, mark: 0x659c27, black: 0x2c2c2c,
                go: 0xbcc4c7, onGo: 0x2c2c2c, onBlack: 0xbcc4c7, other: 0x2c2c2c, onOther: 0xffffff, open: 0x1b7a3a, closed: 0xb3261e, late: 0x8f5200, deep: 0x151714, absent: 0x818b7a,
                stripes: [0x000000, 0xbcc4c7, 0xffffff, 0xb8f483],
                map: MapShades(
                    land: 0xf4f7f4, water: 0xa4d3e8, roads: 0xffffff, motorways: 0xd3dcdd, trunks: 0xdfe8ea, chosen: 0x426f00, chosenBuilding: 0x659c27, puck: 0x659c27,
                    route: 0x659c27, routeEdge: 0x416d00, otherRoute: 0xb0c6a0, otherEdge: 0x859b74, reach: [0x305300, 0x5a9016, 0xbbd4a7], reachEdge: 0x305300,
                    inside: [0xedf1eb, 0xfafbf9, 0xdfe5da, 0xbec9b6, 0x838d7b], insideText: 0x434b3e, label: 0x2c2c2c, quiet: 0x5c6457, halo: 0xffffff, gap: 0x5c6457, closed: 0x424b3c, network: 0x818b7a,
                    night: nil
                )
            ),
            night: Shades(
                palette: "agender", dark: true,
                card: 0x2c2c2c, fill: 0x3b3f39, line: 0x484c46, text: 0xffffff, soft: 0xb9c0b3, tint: 0x9fc580, action: 0xb8f483, onAction: 0x2c2c2c, mark: 0xb8f483, black: 0x4f554b,
                go: 0xbcc4c7, onGo: 0x2c2c2c, onBlack: 0xbcc4c7, other: 0xbcc4c7, onOther: 0x2c2c2c, open: 0x7bdb95, closed: 0xff9389, late: 0xffc163, deep: 0x151714, absent: 0x818b7a,
                stripes: [0x000000, 0xbcc4c7, 0xffffff, 0xb8f483],
                map: MapShades(
                    land: 0x3c4b3b, water: 0x00799d, roads: 0x819080, motorways: 0xadb6b7, trunks: 0x9ea7a8, chosen: 0x426f00, chosenBuilding: 0x659c27, puck: 0x659c27,
                    route: 0xb8f483, routeEdge: 0x264500, otherRoute: 0x6b7c5e, otherEdge: 0x303929, reach: [0xdcecd0, 0x6a9f32, 0x335800], reachEdge: 0xc6deb3,
                    inside: [0x334233, 0x3f4e3e, 0x465b45, 0x667c65, 0x8a9e89], insideText: 0xe0e6dc, label: 0xffffff, quiet: 0xb9c0b3, halo: 0x151714, gap: 0xb2baad, closed: 0xcdd7c6, network: 0x829178,
                    night: Night(greenspace: "#476352", commercial: "#4b5444", education: "#5c5350", medical: "#644d58", industrial: "#435042", buildings: "#687c67", flat: "hsl(160, 51%, 87%)", ambient: "#9da298", sun: "#5e655a", fog: "#182118", haze: "#1d2d1c", space: "#0a0f0a")
                )
            )
        ),
        Palette(
            id: "pansexual", accent: 0xff218c, signal: 0xffd800, flag: [0xff218c, 0xffd800, 0x21b1ff], ring: nil,
            day: Shades(
                palette: "pansexual", dark: false,
                card: 0xffffff, fill: 0xf5edef, line: 0xebdfe2, text: 0x2c2c2c, soft: 0x6c5c60, tint: 0xb0005d, action: 0xc8006a, onAction: 0xffffff, mark: 0xff218c, black: 0x2c2c2c,
                go: 0xffd800, onGo: 0x2c2c2c, onBlack: 0xffd800, other: 0x2c2c2c, onOther: 0xffffff, open: 0x1b7a3a, closed: 0xb3261e, late: 0x8f5200, deep: 0x1a1517, absent: 0x978187,
                stripes: [0xff218c, 0xffd800, 0xffd800, 0x21b1ff],
                map: MapShades(
                    land: 0xf9f4f7, water: 0xc4c7f0, roads: 0xffffff, motorways: 0xfed477, trunks: 0xffe3a9, chosen: 0xb0005d, chosenBuilding: 0xff218c, puck: 0xff218c,
                    route: 0xff218c, routeEdge: 0xb90062, otherRoute: 0xddafbc, otherEdge: 0xb38491, reach: [0x860045, 0xe3007a, 0xffb0c8], reachEdge: 0x860045,
                    inside: [0xf5edef, 0xfcfafa, 0xeddee2, 0xd5bdc4, 0x998289], insideText: 0x534347, label: 0x2c2c2c, quiet: 0x6c5c60, halo: 0xffffff, gap: 0x6c5c60, closed: 0x544247, network: 0x978187,
                    night: nil
                )
            ),
            night: Shades(
                palette: "pansexual", dark: true,
                card: 0x2c2c2c, fill: 0x433b3d, line: 0x50484a, text: 0xffffff, soft: 0xc8b8bc, tint: 0xff8eb4, action: 0xc8006a, onAction: 0xffffff, mark: 0xff4d96, black: 0x5b4f52,
                go: 0xffd800, onGo: 0x2c2c2c, onBlack: 0xffd800, other: 0xffd800, onOther: 0x2c2c2c, open: 0x7bdb95, closed: 0xff9389, late: 0xffc163, deep: 0x1a1517, absent: 0x978187,
                stripes: [0xff218c, 0xffd800, 0xffd800, 0x21b1ff],
                map: MapShades(
                    land: 0x553f4a, water: 0x6253dc, roads: 0x99848e, motorways: 0xd5ae57, trunks: 0xbda165, chosen: 0xb0005d, chosenBuilding: 0xff218c, puck: 0xff218c,
                    route: 0xff4d96, routeEdge: 0x6f0038, otherRoute: 0x8e6a74, otherEdge: 0x433035, reach: [0xffdbe5, 0xf72688, 0x8d0049], reachEdge: 0xffc1d3,
                    inside: [0x4a3740, 0x57424c, 0x674b59, 0x896b79, 0xab8e9c], insideText: 0xece0e3, label: 0xffffff, quiet: 0xc8b8bc, halo: 0x1a1517, gap: 0xc4b2b7, closed: 0xe2ccd2, network: 0xa1828a,
                    night: Night(greenspace: "#476352", commercial: "#5f4a50", education: "#5c5350", medical: "#644d58", industrial: "#58464e", buildings: "#886d7a", flat: "hsl(14, 51%, 87%)", ambient: "#a99ca0", sun: "#6d5e62", fog: "#261a20", haze: "#35202b", space: "#120b0e")
                )
            )
        ),
        Palette(
            id: "nonbinary", accent: 0x9c59d1, signal: 0xfcf434, flag: [0xfcf434, 0xffffff, 0x9c59d1, 0x2c2c2c], ring: nil,
            day: Shades(
                palette: "nonbinary", dark: false,
                card: 0xffffff, fill: 0xf1eef4, line: 0xe5e0ea, text: 0x2c2c2c, soft: 0x645e6b, tint: 0x7e35b2, action: 0x8c47c0, onAction: 0xffffff, mark: 0x9c59d1, black: 0x2c2c2c,
                go: 0xfcf434, onGo: 0x2c2c2c, onBlack: 0xfcf434, other: 0x2c2c2c, onOther: 0xffffff, open: 0x1b7a3a, closed: 0xb3261e, late: 0x8f5200, deep: 0x18161a, absent: 0x8c8395,
                stripes: [0xfcf434, 0xffffff, 0x9c59d1, 0x2c2c2c],
                map: MapShades(
                    land: 0xf6f5fa, water: 0xc4c7f0, roads: 0xffffff, motorways: 0xf3d978, trunks: 0xf8e6a6, chosen: 0x7e35b2, chosenBuilding: 0x9c59d1, puck: 0x9c59d1,
                    route: 0x9c59d1, routeEdge: 0x6f2d9d, otherRoute: 0xc7b4da, otherEdge: 0x9d89b0, reach: [0x5d2984, 0x9c59d1, 0xd8bdf2], reachEdge: 0x5d2984,
                    inside: [0xf1eef4, 0xfbfafc, 0xe6e0ec, 0xc9c0d3, 0x8e8597], insideText: 0x4b4552, label: 0x2c2c2c, quiet: 0x645e6b, halo: 0xffffff, gap: 0x645e6b, closed: 0x4b4453, network: 0x8c8395,
                    night: nil
                )
            ),
            night: Shades(
                palette: "nonbinary", dark: true,
                card: 0x2c2c2c, fill: 0x3f3c42, line: 0x4c494f, text: 0xffffff, soft: 0xc0bac7, tint: 0xcba2f2, action: 0x8c47c0, onAction: 0xffffff, mark: 0xb77bea, black: 0x55505a,
                go: 0xfcf434, onGo: 0x2c2c2c, onBlack: 0xfcf434, other: 0xfcf434, onOther: 0x2c2c2c, open: 0x7bdb95, closed: 0xff9389, late: 0xffc163, deep: 0x18161a, absent: 0x8c8395,
                stripes: [0xfcf434, 0xffffff, 0x9c59d1, 0x000000],
                map: MapShades(
                    land: 0x484357, water: 0x6253dc, roads: 0x8c889b, motorways: 0xcbb358, trunks: 0xb5a566, chosen: 0x7e35b2, chosenBuilding: 0x9c59d1, puck: 0x9c59d1,
                    route: 0xb77bea, routeEdge: 0x4d216e, otherRoute: 0x7d6e8c, otherEdge: 0x3a3242, reach: [0xefdfff, 0xaa6bdf, 0x632d8a], reachEdge: 0xe2c8fc,
                    inside: [0x3e3a4c, 0x4a4659, 0x56506b, 0x76708c, 0x9993ae], insideText: 0xe6e1eb, label: 0xffffff, quiet: 0xc0bac7, halo: 0x18161a, gap: 0xbbb4c2, closed: 0xd7cfe0, network: 0x92859f,
                    night: Night(greenspace: "#476352", commercial: "#554d5d", education: "#5c5350", medical: "#644d58", industrial: "#4d495a", buildings: "#77718b", flat: "hsl(299, 51%, 87%)", ambient: "#a39ea8", sun: "#66606c", fog: "#1f1c27", haze: "#292438", space: "#0e0c12")
                )
            )
        ),
        Palette(
            id: "genderfluid", accent: 0xc011d7, signal: 0xff76a4, flag: [0xff76a4, 0xffffff, 0xc011d7, 0x000000, 0x2f3cbe], ring: nil,
            day: Shades(
                palette: "genderfluid", dark: false,
                card: 0xffffff, fill: 0xf2eef3, line: 0xe7e0e8, text: 0x2c2c2c, soft: 0x675d69, tint: 0x9800ab, action: 0xae00c3, onAction: 0xffffff, mark: 0xc011d7, black: 0x2c2c2c,
                go: 0xff76a4, onGo: 0x2c2c2c, onBlack: 0xff76a4, other: 0x2c2c2c, onOther: 0xffffff, open: 0x1b7a3a, closed: 0xb3261e, late: 0x8f5200, deep: 0x181619, absent: 0x908292,
                stripes: [0xff76a4, 0xffffff, 0xc011d7, 0x2f3cbe],
                map: MapShades(
                    land: 0xf7f5f9, water: 0xc4c7f0, roads: 0xffffff, motorways: 0xffcace, trunks: 0xffdcdf, chosen: 0x9800ab, chosenBuilding: 0xc011d7, puck: 0xc011d7,
                    route: 0xc011d7, routeEdge: 0x820093, otherRoute: 0xcfb2d4, otherEdge: 0xa587a9, reach: [0x730082, 0xc318da, 0xeeb1f7], reachEdge: 0x730082,
                    inside: [0xf2eef3, 0xfbfafc, 0xe9dfea, 0xcdbfcf, 0x928494], insideText: 0x4e444f, label: 0x2c2c2c, quiet: 0x675d69, halo: 0xffffff, gap: 0x675d69, closed: 0x4e4350, network: 0x908292,
                    night: nil
                )
            ),
            night: Shades(
                palette: "genderfluid", dark: true,
                card: 0x2c2c2c, fill: 0x403c41, line: 0x4d484e, text: 0xffffff, soft: 0xc3b9c4, tint: 0xea8df8, action: 0xae00c3, onAction: 0xffffff, mark: 0xde55f3, black: 0x575058,
                go: 0xff76a4, onGo: 0x2c2c2c, onBlack: 0xff76a4, other: 0xff76a4, onOther: 0x2c2c2c, open: 0x7bdb95, closed: 0xff9389, late: 0xffc163, deep: 0x181619, absent: 0x908292,
                stripes: [0xff76a4, 0xffffff, 0xc011d7, 0x2f3cbe],
                map: MapShades(
                    land: 0x4c4154, water: 0x6253dc, roads: 0x918799, motorways: 0xf4949f, trunks: 0xd48f96, chosen: 0x9800ab, chosenBuilding: 0xc011d7, puck: 0xc011d7,
                    route: 0xde55f3, routeEdge: 0x60006c, otherRoute: 0x836c87, otherEdge: 0x3d313f, reach: [0xfad9ff, 0xd23ce8, 0x7a008a], reachEdge: 0xf7bdff,
                    inside: [0x423949, 0x4f4556, 0x5c4e67, 0x7d6e88, 0x9f91aa], insideText: 0xe8e1e9, label: 0xffffff, quiet: 0xc3b9c4, halo: 0x181619, gap: 0xbeb3bf, closed: 0xdbcedd, network: 0x97849a,
                    night: Night(greenspace: "#476352", commercial: "#584b5a", education: "#5c5350", medical: "#644d58", industrial: "#504857", buildings: "#7d7087", flat: "hsl(319, 51%, 87%)", ambient: "#a59da6", sun: "#685f6a", fog: "#211b26", haze: "#2e2336", space: "#0f0c11")
                )
            )
        ),
    ]
}
