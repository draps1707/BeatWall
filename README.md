# BeatWall

*Auto-documented by Zip2Apk.*

## App Overview

- **Package ID:** `com.beatwall.lyrics`
- **Version:** `30.6.0`
- **SDK:** Min `31` / Target `35`
- **Tech Stack:** Kotlin Coroutines

## Permissions

- `INTERNET`
- `VIBRATE`
- `ACCESS_NETWORK_STATE`
- `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`
- `ACCESS_COARSE_LOCATION`
- `RECORD_AUDIO`
- `MODIFY_AUDIO_SETTINGS`
- `BLUETOOTH_CONNECT`

## What's What (File Map)

| File | Role |
| :--- | :--- |
| `.github/workflows/build.yml` | GitHub Actions workflow: **Build BeatWall v30.6.0 APK** |
| `app/src/main/java/com/beatwall/lyrics/ArtEffectProcessor.kt` | Defines `ProcessedArt`, `CircadianTheme`, `ArtEffectProcessor`, `SkyAnchor` |
| `app/src/main/java/com/beatwall/lyrics/AudioBeatReactor.kt` | Defines `AudioBeatReactor` |
| `app/src/main/java/com/beatwall/lyrics/AuraPreferences.kt` | Defines `WallpaperMode`, `AuraStyle`, `AuraColorMode`, `AuraMotionSpeed`, `LyricStylePref` |
| `app/src/main/java/com/beatwall/lyrics/BeatWallService.kt` | Defines `BeatWallHealthSnapshot`, `BeatWallService`, `LyricComposition`, `BeatWallEngine` |
| `app/src/main/java/com/beatwall/lyrics/BeatWallTileService.kt` | Defines `BeatWallTileService` |
| `app/src/main/java/com/beatwall/lyrics/ClassicalMoodDetector.kt` | Defines `InstrumentalStyle`, `ClassicalMood`, `ClassicalMoodDetector`, `RagaInfo` |
| `app/src/main/java/com/beatwall/lyrics/DeviceSenseEngine.kt` | Defines `DeviceSenseEngine` |
| `app/src/main/java/com/beatwall/lyrics/GalleryPreferences.kt` | Defines `WeatherPlacement`, `WeatherIntensity`, `LyricScriptPref`, `AmbientAtmosphere`, `GalleryConfig` |
| `app/src/main/java/com/beatwall/lyrics/InfiniteGalleryEngine.kt` | Defines `InfiniteGalleryEngine`, `EngineListener` |
| `app/src/main/java/com/beatwall/lyrics/LandscapeEngine.kt` | Defines `WorldBiome`, `LandscapeEngine` |
| `app/src/main/java/com/beatwall/lyrics/ListeningPulseStore.kt` | Defines `SavedLyricLine`, `WeeklyPulseSummary`, `ListeningPulseStore` |
| `app/src/main/java/com/beatwall/lyrics/LocationStore.kt` | Defines `SavedLocation`, `LocationStore` |
| `app/src/main/java/com/beatwall/lyrics/LrcLibClient.kt` | Defines `LrcLibClient` |
| `app/src/main/java/com/beatwall/lyrics/LrcParser.kt` | Defines `LyricWord`, `LyricLine`, `LrcParser` |
| `app/src/main/java/com/beatwall/lyrics/LyricMomentTileService.kt` | Defines `LyricMomentTileService` |
| `app/src/main/java/com/beatwall/lyrics/MainActivity.kt` | Defines `MainActivity` |
| `app/src/main/java/com/beatwall/lyrics/MediaListenerService.kt` | Defines `MediaListenerService` |
| `app/src/main/java/com/beatwall/lyrics/MediaSessionTracker.kt` | Defines `ActiveTrackState`, `MediaSessionTracker`, `Listener` |
| `app/src/main/java/com/beatwall/lyrics/NatureBiomes.kt` | Defines `NatureBiome`, `NatureBiomes` |
| `app/src/main/java/com/beatwall/lyrics/NonLyricStageEngine.kt` | Defines `NonLyricStageEngine` |
| `app/src/main/java/com/beatwall/lyrics/PhotoAmbientWeatherEngine.kt` | Defines `PhotoAmbientWeatherEngine` |
| `app/src/main/java/com/beatwall/lyrics/PhotoVaultManager.kt` | Defines `PhotoVaultManager`, `PhotoMeta`, `Candidate`, `VaultStats`, `Listener` |
| `app/src/main/java/com/beatwall/lyrics/ProceduralAnimator.kt` | Defines `ProceduralAnimator` |
| `app/src/main/java/com/beatwall/lyrics/Romanizer.kt` | Defines `Romanizer` |
| `app/src/main/java/com/beatwall/lyrics/SkyAstronomy.kt` | Defines `SkyBody`, `SkySnapshot`, `SkyAstronomy`, `StarEntry`, `Elem` |
| `app/src/main/java/com/beatwall/lyrics/TitleSanitizer.kt` | Defines `TitleSanitizer`, `CleanTrack` |
| `app/src/main/java/com/beatwall/lyrics/VaultSyncWorker.kt` | Defines `VaultSyncWorker` |
| `app/src/main/java/com/beatwall/lyrics/WeatherClient.kt` | Defines `SkyWeather`, `WeatherState`, `WeatherClient` |
| `app/src/main/java/com/beatwall/lyrics/WordSyncConverter.kt` | Defines `WordSyncConverter` |
| `app/src/main/java/com/beatwall/lyrics/spotify/AiDjBrain.kt` | Defines `AutoPilotAiDirective`, `AiDjBrain` |
| `app/src/main/java/com/beatwall/lyrics/spotify/BeatWallAutoMediaService.kt` | Defines `BeatWallAutoMediaService`, `DrivePick`, `MoodCardSpec` |
| `app/src/main/java/com/beatwall/lyrics/spotify/BluetoothMoodReceiver.kt` | Defines `BluetoothMoodReceiver` |
| `app/src/main/java/com/beatwall/lyrics/spotify/LocalSearchBrain.kt` | Defines `SearchModeFilter`, `DjArcMode`, `DjSearchBlueprint`, `LocalSearchBrain` |
| `app/src/main/java/com/beatwall/lyrics/spotify/MoodDialMatrix.kt` | Defines `MoodPreset`, `CircadianWindow`, `MicroSlot`, `PacingArc`, `DiscoveryQuerySpec` |
| `app/src/main/java/com/beatwall/lyrics/spotify/MoodDialTileService.kt` | Defines `MoodDialTileService` |
| `app/src/main/java/com/beatwall/lyrics/spotify/MoodDialWidgetProvider.kt` | Defines `MoodDialWidgetProvider`, `MetroTileSpec` |
| `app/src/main/java/com/beatwall/lyrics/spotify/MoodLaunchActivity.kt` | Defines `MoodLaunchActivity` |
| `app/src/main/java/com/beatwall/lyrics/spotify/MoodSearchActivity.kt` | Defines `MoodSearchActivity` |
| `app/src/main/java/com/beatwall/lyrics/spotify/ReccoBeatsClient.kt` | Defines `TrackAudioPhysics`, `ReccoBeatsClient` |

