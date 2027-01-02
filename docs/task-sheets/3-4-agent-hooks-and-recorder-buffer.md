# Task Sheet — Agent Hooks (Task 3) and Flight Recorder Buffer (Task 4)

> **Status:** PR A is approved and in progress. PRs B and C are waiting for approval.
> **Source:** Tasks 3 and 4 in [11-task-breakdown-by-commit.md](../11-task-breakdown-by-commit.md).

**Flow:** `CrashPlayAgent` → `CrashPlayMethodAdvice` / `MyBatisMapperAdvice` → `RecordingHookRegistry` → `FlightRecorderHook` → `RecordingContext` → `FlightRecorderBuffer`

- **PR A** writes the Task 3 agent code in a simple, easy-to-review style. Behaviour is the same as in PR 8.
- **PR B** fixes the known problems in the agent.
- **PR C** delivers Task 4.

| # | Task | Layer | Files affected | Depends on | PR | Status |
| :---: | :--- | :--- | :--- | :---: | :---: | :--- |
| 1 | Start the agent and list the setup steps | Entry point | `CrashPlayAgent.kt`, `crashplay-agent/pom.xml` | 2, 3, 4 | A | Done |
| 2 | Choose which classes and methods to watch | Setup | `install/ClassesToWatch.kt`, `install/MethodsToWatch.kt`, `install/AgentInstallListener.kt` | - | A | Done |
| 3 | Report each watched method and MyBatis query | Advice | `advice/CrashPlayMethodAdvice.kt`, `advice/MyBatisMapperAdvice.kt` | 4 | A | Done |
| 4 | Pass each report to the current recorder | Hook | `hook/RecordingHookRegistry.kt`, `hook/RecordingHook.kt` | - | A | Done |
| 5 | Stop the agent JAR from breaking the host app's logging at startup | Packaging | `crashplay-agent/pom.xml` | 1 | B | Todo |
| 6 | Rate-limit agent warnings, so a repeated failure cannot flood the host's logs | Advice | `install/AgentInstallListener.kt`, both advice classes, new `support/WarningRateLimiter.kt` | 5 | B | Todo |
| 7 | Register the recorder when the agent starts | Entry point | `CrashPlayAgent.kt` | 8 | C | Todo |
| 8 | Turn hook callbacks into recorded events | Hook | new `hook/FlightRecorderHook.kt` | 9, 10, 11 | C | Todo |
| 9 | Start, nest and end a recording on the current thread | Context | new `buffer/RecordingContext.kt` | 10 | C | Todo |
| 10 | Store events within the event and byte limits, never evicting the entry of a method that is still running | Core logic | new `buffer/FlightRecorderBuffer.kt` | 11 | C | Todo |
| 11 | Define the event models, one per file | Models | new `buffer/models/` files: `FlightEvent.kt`, `MethodEnterEvent.kt`, `DependencyCallEvent.kt`, `ExceptionThrownEvent.kt` | - | C | Todo |
| 12 | Test the full path from an annotated method to the buffer | Tests | `CrashPlayAgentTest.kt` | 7 | C | Todo |

The table follows execution order. Each task includes its own unit tests. Code may be committed in a different order so that every commit compiles.
