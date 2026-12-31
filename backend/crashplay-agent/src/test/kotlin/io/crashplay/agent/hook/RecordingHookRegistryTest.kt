package io.crashplay.agent.hook

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

/**
 * Unit tests for [RecordingHookRegistry] default no-op behavior and hook registration.
 *
 * @author Shashwat Singh
 */
class RecordingHookRegistryTest {
  /**
   * Restores the default no-op hook after each test case.
   */
  @AfterEach
  fun tearDown() {
    RecordingHookRegistry.reset()
  }

  /**
   * Verifies the default hook is inactive and handles all callbacks safely as no-ops.
   */
  @Test
  fun `default hook is inactive no-op`() {
    val hook = RecordingHookRegistry.active

    assertThat(hook.isRecordingActive()).isFalse()
    hook.onMethodEnter("Cls", "fn", null, emptyArray(), 1024)
    hook.onDependencyCall("Repo", "find", emptyArray(), null, null, 10L)
    hook.onMethodExit("Cls", "fn", null, null, null, 20L)
  }

  /**
   * Verifies `register` swaps the active hook and `reset` restores the no-op default.
   */
  @Test
  fun `register swaps active hook and reset restores default`() {
    val customHook = object : RecordingHook {
      override fun isRecordingActive(): Boolean = true
      override fun onMethodEnter(className: String, methodName: String, target: Any?, args: Array<Any?>, maxBufferBytes: Int) {}
      override fun onMethodExit(className: String, methodName: String, target: Any?, returnValue: Any?, thrown: Throwable?, durationMicros: Long) {}
      override fun onDependencyCall(beanClass: String, methodName: String, args: Array<Any?>, returnValue: Any?, thrown: Throwable?, durationMicros: Long) {}
    }

    RecordingHookRegistry.register(customHook)
    assertThat(RecordingHookRegistry.active).isSameAs(customHook)
    assertThat(RecordingHookRegistry.active.isRecordingActive()).isTrue()

    RecordingHookRegistry.reset()
    assertThat(RecordingHookRegistry.active).isNotSameAs(customHook)
    assertThat(RecordingHookRegistry.active.isRecordingActive()).isFalse()
  }
}
