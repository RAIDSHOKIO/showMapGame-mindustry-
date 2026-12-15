# Show Map Game

A Java mod for [Mindustry](https://github.com/Anuken/Mindustry) (v160+) that
reveals the whole campaign map for viewing and adds a map preview button to
sectors.

Playing still requires unlocking sectors normally — the mod only lets you
*look* at the full map, it does not unlock anything.

- **Name:** `show-map-game`
- **Version:** 0.4.0
- **Author:** RAIDSHOKIO
- **Min game version:** 160

## Building

Requires JDK 17+ and Mindustry's `desktop.jar`. Either set the
`MINDUSTRY_JAR` environment variable to its path, or have Steam's default
Mindustry install in place.

```powershell
.\build.ps1
```

This compiles the sources in `src/showmapgame/`, packages them with
`mod.hjson` and `bundles/` into `dist/show-map-game.jar`, and copies the jar
into the game's `saves/mods` folder when found.

## Layout

- `src/showmapgame/` — mod code
- `bundles/` — localized strings (English / Russian)
- `mod.hjson` — mod metadata
- `build.ps1` — build script
