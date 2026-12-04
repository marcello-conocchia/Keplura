# ci-local result matrix — run 20261204-162155

- repo HEAD: 4464fb2
- branch: claude/peaceful-meitner-w6uqds
- command: bash scripts/ci-local.sh 
- result: **PASS**

| stage | result | note |
|---|---|---|
| server:local-reader | PASS | locked Rust build and FD snapshot regressions |
| server:package | PASS | compile + fat jar |
| server:chunk-1 | PASS | 12 classes — [INFO] Tests run: 168, Failures: 0, Errors: 0, Skipped: 5 |
| server:chunk-2 | PASS | 12 classes — [INFO] Tests run: 145, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-3 | PASS | 12 classes — [INFO] Tests run: 141, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-4 | PASS | 12 classes — [INFO] Tests run: 88, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-5 | PASS | 12 classes — [INFO] Tests run: 85, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-6 | PASS | 12 classes — [INFO] Tests run: 113, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-7 | PASS | 12 classes — [INFO] Tests run: 77, Failures: 0, Errors: 0, Skipped: 2 |
| server:chunk-8 | PASS | 12 classes — [INFO] Tests run: 71, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-9 | PASS | 12 classes — [INFO] Tests run: 155, Failures: 0, Errors: 0, Skipped: 1 |
| server:chunk-10 | PASS | 5 classes — [INFO] Tests run: 116, Failures: 0, Errors: 0, Skipped: 0 |
| server:manifest-audit | PASS | 113 classes, each exactly once in 10 chunks |
| desktop:build | PASS | npm ci + vue-tsc + vite build |
| desktop:code-sandbox | PASS | 20/20 steps (Chromium) |
| desktop:cargo-check | PASS | cargo check --all-targets |
| e2e | SKIP | no suite selected (--suite/--with-e2e) |
