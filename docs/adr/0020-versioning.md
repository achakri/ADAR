# ADR-0020: Versioning and migration

Status: Implemented, awaiting owner approval.

| Behaviour | Reason | Alternative considered |
|---|---|---|
| One `SchemaMigration` type; the upgrade goes from any supported version straight to current | One hook to write and test | A chain of single-step upgrades |
| Events are upgraded before decoding, recording and model context | Redaction uses the current schema and would misjudge old field names | Upgrade only at decode |
| Model proposals must use the current version | A model is given the current schema | Upgrade them too |
| Kotlin's built-in ABI validation (`checkKotlinAbi`) for the multiplatform SDK modules | No extra plugin | The standalone compatibility validator |
