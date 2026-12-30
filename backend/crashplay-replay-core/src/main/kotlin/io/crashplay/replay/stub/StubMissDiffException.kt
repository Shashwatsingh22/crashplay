package io.crashplay.replay.stub

/**
 * Exception thrown during deterministic replay when the target method invokes a dependency
 * with unexpected arguments, an unexpected method, or beyond the recorded call sequence.
 *
 * @author Shashwat Singh
 */
class StubMissDiffException(
  val expectedBean: String,
  val expectedMethod: String,
  val expectedArgs: List<Any?>,
  val actualArgs: List<Any?>,
  val sequence: Int,
  val actualBean: String? = null,
  val actualMethod: String? = null,
  val reason: String = "ARGUMENT_MISMATCH",
  message: String = formatMessage(
    reason = reason,
    sequence = sequence,
    expectedBean = expectedBean,
    expectedMethod = expectedMethod,
    expectedArgs = expectedArgs,
    actualBean = actualBean,
    actualMethod = actualMethod,
    actualArgs = actualArgs
  )
) : RuntimeException(message) {

  companion object {

    /**
     * Formats a concise, actionable diff message describing the stub mismatch.
     *
     * @param reason short mismatch classification code
     * @param sequence recorded timeline sequence number involved in the mismatch
     * @param expectedBean expected collaborator bean FQCN
     * @param expectedMethod expected method name
     * @param expectedArgs expected argument list
     * @param actualBean actual collaborator bean FQCN invoked during replay
     * @param actualMethod actual method name invoked during replay
     * @param actualArgs actual argument list passed during replay
     * @return formatted diagnostic message
     */
    fun formatMessage(
      reason: String,
      sequence: Int,
      expectedBean: String,
      expectedMethod: String,
      expectedArgs: List<Any?>,
      actualBean: String?,
      actualMethod: String?,
      actualArgs: List<Any?>
    ): String {
      val expectedTarget = "$expectedBean.$expectedMethod"
      val actualTarget = if (actualBean != null && actualMethod != null) {
        "$actualBean.$actualMethod"
      } else {
        expectedTarget
      }
      return when (reason) {
        "UNEXPECTED_CALL" ->
          "Stub miss [$reason] at seq=$sequence: unexpected call to $actualTarget with args=$actualArgs (no more recorded calls)"
        "METHOD_MISMATCH" ->
          "Stub miss [$reason] at seq=$sequence: expected $expectedTarget(args=$expectedArgs) but got $actualTarget(args=$actualArgs)"
        else ->
          "Stub miss [$reason] at seq=$sequence for $expectedTarget: expected args=$expectedArgs but got actual args=$actualArgs"
      }
    }
  }
}
