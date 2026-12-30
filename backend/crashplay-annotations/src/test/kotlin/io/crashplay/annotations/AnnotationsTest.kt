package io.crashplay.annotations

import java.lang.annotation.ElementType
import java.lang.annotation.Retention as JavaRetention
import java.lang.annotation.RetentionPolicy
import java.lang.annotation.Target as JavaTarget
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Unit tests verifying retention, targets, defaults, and overrides for [CrashPlay].
 *
 * @author Shashwat Singh
 */
class AnnotationsTest {

  /**
   * Sample class annotated with default [CrashPlay] values.
   *
   * @author Shashwat Singh
   */
  @CrashPlay
  private class DefaultAnnotatedService {
    /**
     * Sample function annotated with default [CrashPlay] settings.
     *
     * @param orderId order identifier passed to the handler
     * @return unchanged input value
     */
    @CrashPlay
    fun handle(orderId: String): String = orderId
  }

  /**
   * Sample class annotated with custom [CrashPlay] values.
   *
   * @author Shashwat Singh
   */
  @CrashPlay(
    captureThis = false,
    captureDependencies = false,
    maxBufferBytes = 262_144,
  )
  private class CustomAnnotatedService {
    /**
     * Sample function annotated with custom [CrashPlay] settings.
     *
     * @param orderId order identifier passed to the processor
     * @return unchanged input value
     */
    @CrashPlay(
      captureThis = true,
      captureDependencies = false,
      maxBufferBytes = 512_000,
    )
    fun process(orderId: String): String = orderId
  }

  /**
   * Verifies that [CrashPlay] uses runtime retention in both Kotlin and JVM metadata.
   */
  @Test
  fun crashPlayHasRuntimeRetention() {
    val kotlinRetention = CrashPlay::class.java.getAnnotation(Retention::class.java)
    val javaRetention = CrashPlay::class.java.getAnnotation(JavaRetention::class.java)

    assertThat(kotlinRetention).isNotNull
    assertThat(kotlinRetention.value).isEqualTo(AnnotationRetention.RUNTIME)
    assertThat(javaRetention).isNotNull
    assertThat(javaRetention.value).isEqualTo(RetentionPolicy.RUNTIME)
  }

  /**
   * Verifies that [CrashPlay] targets only classes and functions.
   */
  @Test
  fun crashPlayTargetsClassAndFunction() {
    val kotlinTarget = CrashPlay::class.java.getAnnotation(Target::class.java)
    val javaTarget = CrashPlay::class.java.getAnnotation(JavaTarget::class.java)

    assertThat(kotlinTarget).isNotNull
    assertThat(kotlinTarget.allowedTargets).containsExactlyInAnyOrder(
      AnnotationTarget.CLASS,
      AnnotationTarget.FUNCTION,
    )
    assertThat(javaTarget).isNotNull
    assertThat(javaTarget.value).containsExactlyInAnyOrder(
      ElementType.TYPE,
      ElementType.METHOD,
    )
  }

  /**
   * Verifies default parameter values for [CrashPlay] on both a class and a function.
   */
  @Test
  fun crashPlayDefaultsOnClassAndFunction() {
    val classAnnotation = DefaultAnnotatedService::class.java.getAnnotation(CrashPlay::class.java)
    val methodAnnotation = DefaultAnnotatedService::class.java
      .getDeclaredMethod("handle", String::class.java)
      .getAnnotation(CrashPlay::class.java)

    assertThat(classAnnotation).isNotNull
    assertThat(classAnnotation.captureThis).isTrue()
    assertThat(classAnnotation.captureDependencies).isTrue()
    assertThat(classAnnotation.maxBufferBytes).isEqualTo(1_048_576)

    assertThat(methodAnnotation).isNotNull
    assertThat(methodAnnotation.captureThis).isTrue()
    assertThat(methodAnnotation.captureDependencies).isTrue()
    assertThat(methodAnnotation.maxBufferBytes).isEqualTo(1_048_576)
  }

  /**
   * Verifies custom override values for [CrashPlay] on both a class and a function.
   */
  @Test
  fun crashPlayCustomOverridesOnClassAndFunction() {
    val classAnnotation = CustomAnnotatedService::class.java.getAnnotation(CrashPlay::class.java)
    val methodAnnotation = CustomAnnotatedService::class.java
      .getDeclaredMethod("process", String::class.java)
      .getAnnotation(CrashPlay::class.java)

    assertThat(classAnnotation).isNotNull
    assertThat(classAnnotation.captureThis).isFalse()
    assertThat(classAnnotation.captureDependencies).isFalse()
    assertThat(classAnnotation.maxBufferBytes).isEqualTo(262_144)

    assertThat(methodAnnotation).isNotNull
    assertThat(methodAnnotation.captureThis).isTrue()
    assertThat(methodAnnotation.captureDependencies).isFalse()
    assertThat(methodAnnotation.maxBufferBytes).isEqualTo(512_000)
  }
}
