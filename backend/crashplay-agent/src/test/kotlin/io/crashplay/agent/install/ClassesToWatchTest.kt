package io.crashplay.agent.install

import io.crashplay.agent.ClassAnnotatedSampleService
import io.crashplay.agent.CrashPlayAgent
import io.crashplay.agent.MethodAnnotatedSampleService
import net.bytebuddy.description.type.TypeDescription
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Checks which classes CrashPlay watches and which it skips.
 *
 * @author Shashwat Singh
 */
class ClassesToWatchTest {
  private val annotatedClass = TypeDescription.ForLoadedType.of(ClassAnnotatedSampleService::class.java)
  private val classWithAnnotatedMethod = TypeDescription.ForLoadedType.of(MethodAnnotatedSampleService::class.java)

  /** Each class must match only one rule, otherwise its calls would be recorded twice. */
  @Test
  fun `each annotated class matches exactly one rule`() {
    assertThat(ClassesToWatch.annotatedClasses().matches(annotatedClass)).isTrue()
    assertThat(ClassesToWatch.classesWithAnnotatedMethods().matches(annotatedClass)).isFalse()

    assertThat(ClassesToWatch.annotatedClasses().matches(classWithAnnotatedMethod)).isFalse()
    assertThat(ClassesToWatch.classesWithAnnotatedMethods().matches(classWithAnnotatedMethod)).isTrue()
  }

  /** Java and agent classes are skipped, but the app's classes are not. */
  @Test
  fun `skips Java and agent classes but not app classes`() {
    val javaClass = TypeDescription.ForLoadedType.of(String::class.java)
    val agentClass = TypeDescription.ForLoadedType.of(CrashPlayAgent::class.java)

    assertThat(ClassesToWatch.classesToSkip().matches(javaClass)).isTrue()
    assertThat(ClassesToWatch.classesToSkip().matches(agentClass)).isTrue()
    assertThat(ClassesToWatch.classesToSkip().matches(annotatedClass)).isFalse()
  }
}
