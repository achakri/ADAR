# Changelog

## 0.2.1 — 2026-12-17

### Added
- App-scoped screens: `ADARConfigBuilder.registerAppScreen(definition, onSubjectChange)`,
  `OnSubjectChange { RESET, KEEP }` and `ScreenDefinition.attachAppScoped(runtime)`. One instance per runtime,
  outside the back stack, with streams running while any screen is on top. See
  [docs/ONBOARDING.md](docs/ONBOARDING.md#app-scoped-screens).
- Saved state gains an optional `appScreens` map; states saved by 0.2.0 still restore.
