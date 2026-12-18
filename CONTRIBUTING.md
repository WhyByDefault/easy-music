# Contributing to EasyMusic

[简体中文](CONTRIBUTING.zh-CN.md)

We are developing the [P1 core service](docs/specs/p1.md). Specification reviews, implementations and reproducible tests are welcome. Start with the [task list](docs/tasks/p1/README.md), then check issue status and dependencies in the [P1 milestone](https://github.com/yongchangsong/easy-music/milestone/2). See the [P0 archive](docs/tasks/p0/README.md) for earlier validation work.

1. Check [project terms](GLOSSARY.md) and the relevant specification. For a behavior change, describe the expected outcome and a failure case first.
2. Use a short branch from `main`. Keep one independently testable change per pull request. Update the contract before changing an API consumer.
3. Run `./scripts/check.sh` from the repository root with Git, Python 3.9+, sqlc v1.31.1, Go 1.26.12 and a C compiler for the SQLite comparison. Include any relevant tests and the conditions you could not verify. See [build instructions](docs/development/README.md).
4. Update both editions of user-facing documentation. Include screenshots for UI changes and comparable measurements for performance claims.

Prefer existing dependencies. Discuss new ones, their license and maintenance cost before introducing them. Use generated audio and invented metadata. Do not submit real libraries, private configuration, signing keys, unlicensed assets or third-party platform extraction code. Credit reused work as described in [THIRD_PARTY.md](THIRD_PARTY.md).

For suspected vulnerabilities, follow [SECURITY.md](SECURITY.md) privately.
