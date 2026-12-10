# adar-agent

The reactive agent: turns an intent into a validated proposal. It cannot execute anything or change state.

**Public API:** `intelligence { }`, `ApplicationAgent`, `ProposalValidator`, `LocalAgentStrategy`, `CloudAgentStrategy`, `HybridAgentStrategy`, `AgentProposal`

**Depends on:** adar-context, adar-inference, adar-capabilities, adar-observability, adar-runtime (configuration DSL only)
