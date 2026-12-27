# Development and Builds

[简体中文](DEVELOPMENT.md) | [User guide](README.en.md)

This page is for contributors and extension authors. Installing the plugin does not require these steps.

## Build

Use JDK 25 and Node.js/npm. The first build downloads dependencies.

Set `lcVersion`, `paperVersion`, `javaRelease` and `releaseRepository` (GitHub `owner/repository`) in `gradle.properties`. The plugin descriptors, module download URLs, native development bundles and installation notes use these settings. Test native API compatibility when changing Paper versions. Configure the web address and port under `web` in `config.yml` and edit the panel name and logo in the UI.

```bash
cd web-ui
npm ci
npm run build
cd ..
./gradlew test :lc-core:jar :terrain-agent:jar :lc-multiverse-web:jar :lc-playertitle-web:jar :lc-structures-web:jar
python package-release.py
```

Use `gradlew.bat` on Windows. Outputs are in `dist/0.0.8-pre.1/`. Only basic commands are embedded in the core.

If local Paper tooling fails, use `-Plc.paperServerHome=server-directory` with a matching complete Paper installation. Normal builds do not require it.

Local native builds match the patched server SHA-256 to a Paper bundle in that directory and use its dependency manifest. Keep the bundle JAR; stale libraries from other builds are not mixed in. See [structure validation](docs/en-US/STRUCTURES-VALIDATION.md) for generation and recovery checks.

## Test

```bash
./gradlew test
cd web-ui
node --test tests/*.test.js tests/*.test.mjs
npm run test:i18n
```

`tools/verify-module-market-ui.py` needs a local frontend and Playwright. It uses simulated data without modifying a running game server.

## Layout and Rules

`lc-api/` provides interfaces, `lc-core/` shared services and the panel, `modules/` features, `integrations/` standalone plugins and `web-ui/` the frontend.

Communicate through APIs rather than importing other module implementations. Keep database queries and downloads off the game thread. Access Bukkit players, worlds and module lifecycle on the main thread. Release tasks, threads and connections on shutdown.

Provide Chinese and English UI text. User descriptions should explain purpose, conditions and results. Keep implementation details in code or developer references.

Use LC as the short name, `/lc` as the main command, `%lc_module_key%` for placeholders and `LC.get()` for API access. Legacy commands, placeholders and the `LC` entry point remain compatible. Existing `lc.*` game permissions, data identifiers, project directories and module filenames stay unchanged so upgrades preserve access and data.

## Release

`gradle.properties` defines `0.0.8-pre.1`, using GitHub tag `v0.0.8-pre.1`.

`module-market/catalog.json` defines names, descriptions, categories and required modules. The build adds sizes and SHA-256 file checksums. Upload modules from the same package build. Rebuild the core after rebuilding modules; do not mix outputs.

Keep ordinary Bukkit plugins separate from internal modules. Binary releases include corresponding source, build files, [MITNC-1.0](MITNC-1.0), [GPL v3](LICENSE-GPL-3.0) and [third-party notices](THIRD-PARTY-NOTICES.md). Each JAR carries its applicable license in `META-INF/LICENSE`.

Run `python tools/test-release-packaging.py` to check license files, source coverage and current download links. The root license is named `MITNC-1.0`. Release assets include both full licenses, scope documentation and `SHA256SUMS`.

Public releases use `X-LunarPale/LunarCore-LC`. The market downloads public Release files directly without an access token. Run `python tools/validate-module-market.py` to check entries and `python tools/test-module-market-validator.py` to test validation behavior. Public snapshots and source archives include current guides, without earlier handoffs or runtime data.

The generation engine is now a separate project: https://github.com/rtiags/LunarCoreStructures . This repository builds only the `:lc-structures-web` management module, including its npm frontend. Build the generator separately against this branch's published `lc-api`; see that repository's README.

## Clean build verification

Both projects passed on fresh Linux runners without restored dependency caches. See [verification and reproduction](docs/en-US/CLEAN-BUILD.md) for CI links, isolation and commands.
