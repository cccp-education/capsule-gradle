# Changelog

All notable changes to `capsule-gradle` are documented in this file.

The format is based on [Keep a Changelog 1.1.0](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Changed

- Re-pinned workspace catalogue to 0.0.281 and conventions workspace plugin to 0.0.62; locks refreshed.
- CNV-20.7 — removed the local `CapsuleCucumberShardCoverageTest` copy in favour of the convention `verifyShardCoverage` guard (`features` directory selectors, tag-partitioned overlap, build/CI task wiring, functional `--tests` partition); `verifyNoGuardDuplication` durably enabled.
- Source substitution `includeBuild` is declared inside `pluginManagement` so the settings plugin and convention plugins resolve from the source tree instead of the published `0.0.61` jar.
- Durable activation of `verifyWorkspaceBomPin` and `verifyCentralPortalCentralized` guards.
- Adoption of the `education.cccp.build.borough.plugin` convention facade
  (CNV-27 rollout): `gradle-plugin`, `publishing`, `quality`, `lint`, `kover`
  and `hygiene` are composed through a single plugin id; `functional-test`,
  `cucumber` and `smoke` remain explicit opt-ins.

### Added

- Adoption of the `education.cccp.build.hygiene` convention (CNV-HYG-3 rollout)
  via conditional `includeBuild` source substitution, `CHANGELOG.md` validation
  and SHA-pinned GitHub Actions across workflows.
- Composite action `.github/actions/checkout-conventions-source`.

### Validation

- Local gates: `compileKotlin compileTestKotlin validatePlugins --no-daemon --console=plain`
  green.
- CI proof: manual `test.yml` run documented in the session report.
