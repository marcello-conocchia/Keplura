# ci-local result matrix — run 20261130-184859

- repo HEAD: bff2b06
- branch: feat/tool-use-relay
- command: bash scripts/ci-local.sh 
- result: **PASS**

| stage | result | note |
|---|---|---|
| server:local-reader | PASS | locked Rust build and FD snapshot regressions |
| server:package | PASS | compile + fat jar |
| server:chunk-1 | PASS | 12 classes — [INFO] Tests run: 213, Failures: 0, Errors: 0, Skipped: 4 |
| server:chunk-2 | PASS | 12 classes — [INFO] Tests run: 93, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-3 | PASS | 12 classes — [INFO] Tests run: 146, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-4 | PASS | 12 classes — [INFO] Tests run: 91, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-5 | PASS | 12 classes — [INFO] Tests run: 77, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-6 | PASS | 12 classes — [INFO] Tests run: 111, Failures: 0, Errors: 0, Skipped: 1 |
| server:chunk-7 | PASS | 12 classes — [INFO] Tests run: 65, Failures: 0, Errors: 0, Skipped: 1 |
| server:chunk-8 | PASS | 12 classes — [INFO] Tests run: 113, Failures: 0, Errors: 0, Skipped: 1 |
| server:chunk-9 | PASS | 11 classes — [INFO] Tests run: 197, Failures: 0, Errors: 0, Skipped: 0 |
| server:manifest-audit | PASS | 107 classes, each exactly once in 9 chunks |
| desktop:build | PASS | npm ci + vue-tsc + vite build |
| desktop:cargo-check | PASS | cargo check --all-targets |
| e2e | SKIP | no suite selected (--suite/--with-e2e) |
