# ADR-0018: On-device model adapter

Status: Engine approved by the owner (iOS only); the choices below are implemented and await approval.

| Behaviour | Reason | Cost |
|---|---|---|
| Two turns: choose an action or none, then fill its parameters | A small model could not decline with one schema | Two model calls |
| At most one action per intent, and no follow-up steps | The model repeated itself | Multi-step requests are not handled on device |
| Fixed confidence of 0.5 | Its own estimate was meaningless | In hybrid mode every on-device answer escalates to an available cloud |
| Screens may declare `agentDescription`; `SchemaRef` gained `description` | A destination id alone does not say what the screen is for | None |
| The sample offers the model no event with free text | The model invented account data | Replies are written by reducers |
| The device model is opt-in in the sample | Accuracy ([evaluation](../benchmarks/inference-eval.md)) | The default demo uses a scripted model |
