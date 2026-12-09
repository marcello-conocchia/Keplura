# ci-local result matrix — run 20261209-210735

- repo HEAD: 664385d
- branch: claude/brave-newton-btphuj
- command: bash scripts/ci-local.sh 
- result: **FAIL (exit 1)**

| stage | result | note |
|---|---|---|
| server:local-reader | PASS | locked Rust build and FD snapshot regressions |
| server:package | PASS | compile + fat jar |
| server:chunk-1 | PASS | 12 classes — [INFO] Tests run: 175, Failures: 0, Errors: 0, Skipped: 5 |
| server:chunk-2 | PASS | 12 classes — [INFO] Tests run: 145, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-3 | PASS | 12 classes — [INFO] Tests run: 141, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-4 | PASS | 12 classes — [INFO] Tests run: 88, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-5 | PASS | 12 classes — [INFO] Tests run: 85, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-6 | PASS | 12 classes — [INFO] Tests run: 113, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-7 | PASS | 12 classes — [INFO] Tests run: 77, Failures: 0, Errors: 0, Skipped: 2 |
| server:chunk-8 | PASS | 12 classes — [INFO] Tests run: 71, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-9 | PASS | 12 classes — [INFO] Tests run: 136, Failures: 0, Errors: 0, Skipped: 10 |
| server:chunk-10 | PASS | 10 classes — [INFO] Tests run: 190, Failures: 0, Errors: 0, Skipped: 0 |
| server:manifest-audit | PASS | 118 classes, each exactly once in 10 chunks |
| desktop:build | PASS | npm ci + vue-tsc + vite build |
| desktop:code-sandbox | PASS | 20/20 steps (Chromium) |
| desktop:cargo-check | FAIL | see cargo-check.log |
