# ci-local result matrix — run 20261202-194211

- repo HEAD: 3a1b0ad
- branch: feat/tool-use-tu07abd
- command: bash scripts/ci-local.sh 
- result: **PASS**

| stage | result | note |
|---|---|---|
| server:local-reader | PASS | locked Rust build and FD snapshot regressions |
| server:package | PASS | compile + fat jar |
| server:chunk-1 | PASS | 12 classes — [INFO] Tests run: 159, Failures: 0, Errors: 0, Skipped: 5 |
| server:chunk-2 | PASS | 12 classes — [INFO] Tests run: 139, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-3 | PASS | 12 classes — [INFO] Tests run: 155, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-4 | PASS | 12 classes — [INFO] Tests run: 87, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-5 | PASS | 12 classes — [INFO] Tests run: 73, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-6 | PASS | 12 classes — [INFO] Tests run: 118, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-7 | PASS | 12 classes — [INFO] Tests run: 82, Failures: 0, Errors: 0, Skipped: 2 |
| server:chunk-8 | PASS | 12 classes — [INFO] Tests run: 72, Failures: 0, Errors: 0, Skipped: 0 |
| server:chunk-9 | PASS | 12 classes — [INFO] Tests run: 225, Failures: 0, Errors: 0, Skipped: 1 |
| server:chunk-10 | PASS | 3 classes — [INFO] Tests run: 26, Failures: 0, Errors: 0, Skipped: 0 |
| server:manifest-audit | PASS | 111 classes, each exactly once in 10 chunks |
| desktop:build | PASS | npm ci + vue-tsc + vite build |
| desktop:cargo-check | PASS | cargo check --all-targets |
| e2e | SKIP | no suite selected (--suite/--with-e2e) |
