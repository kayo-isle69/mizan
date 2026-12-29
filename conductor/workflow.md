# Mizan — Development Workflow

1. **Ponytail Pragmatism:** Write the smallest complete, readable implementation with zero unnecessary abstractions or bloated dependencies.
2. **Test-First Core Logic:** Every strategy rule, state transition, failover normalizer, and fail-closed Shariah check is backed by deterministic `pytest` unit tests.
3. **Verify Before Shipping:** Run unit tests, live dry-run & test alert, GitHub Actions workflow checks, and CodeRabbit (`coderabbit-review` + `coderabbit-secure`) before completing any milestone.
4. **Secret Hygiene:** Keep `env.temp.txt` and `android/local.properties` untracked and verify `git status` before every commit.
