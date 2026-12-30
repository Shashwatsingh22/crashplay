package io.crashplay.annotations

import java.lang.annotation.Retention as JavaRetention
import java.lang.annotation.RetentionPolicy
import java.lang.annotation.Target as JavaTarget
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Unit tests verifying retention, targets, defaults, and overrides for [CrashPlay],
 * [Sensitive], and [MaskMode].
 *
 * @author Shashwat Singh
 */
class AnnotationsTest {

  /**
   * Sample class annotated with default [CrashPlay] values and [Sensitive] targets.
   *
   * @property apiKey sensitive property retained on the backing field
   * @property token sensitive property retained on the Kotlin property metadata method
   * @author Shashwat Singh
   */
  @CrashPlay
  private class DefaultAnnotatedService(
    @field:Sensitive
    val apiKey: String,
    @property:Sensitive
    val token: String,
  ) {
    /**
     * Sample function annotated with default [CrashPlay] settings.
     *
     * @param secret sensitive parameter using default masking mode
     * @return unchanged input value
     */
    @CrashPlay
    fun handle(@Sensitive secret: String): String = secret
  }

  /**
   * Sample class annotated with custom [CrashPlay] values and [MaskMode.HASH_TOKEN].
   *
   * @property cardNumber sensitive field using deterministic hash tokenization
   * @author Shashwat Singh
   */
  @CrashPlay(
    captureThis = false,
    captureDependencies = false,
    maxBufferBytes = 262_144,
  )
  private class CustomAnnotatedService(
    @field:Sensitive(mode = MaskMode.HASH_TOKEN)
    val cardNumber: String,
  ) {
    /**
     * Sample function annotated with custom [CrashPlay] settings and [MaskMode.HASH_TOKEN].
     *
     * @param ssn sensitive parameter masked with [MaskMode.HASH_TOKEN]
     * @return unchanged input value
     */
    @CrashPlay(
      captureThis = true,
      captureDependencies = false,
      maxBufferBytes = 512_000,
    )
    fun process(@Sensitive(mode = MaskMode.HASH_TOKEN) ssn: String): String = ssn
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
      java.lang.annotation.ElementType.TYPE,
      java.lang.annotation.ElementType.METHOD,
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

  /**
   * Verifies that [Sensitive] uses runtime retention in both Kotlin and JVM metadata.
   */
  @Test
  fun sensitiveHasRuntimeRetention() {
    val kotlinRetention = Sensitive::class.java.getAnnotation(Retention::class.java)
    val javaRetention = Sensitive::class.java.getAnnotation(JavaRetention::class.java)

    assertThat(kotlinRetention).isNotNull
    assertThat(kotlinRetention.value).isEqualTo(AnnotationRetention.RUNTIME)
    assertThat(javaRetention).isNotNull
    assertThat(javaRetention.value).isEqualTo(RetentionPolicy.RUNTIME)
  }

  /**
   * Verifies that [Sensitive] targets fields, properties, and value parameters.
   */
  @Test
  fun sensitiveTargetsFieldPropertyAndValueParameter() {
    val kotlinTarget = Sensitive::class.java.getAnnotation(Target::class.java)
    val javaTarget = Sensitive::class.java.getAnnotation(JavaTarget::class.java)

    assertThat(kotlinTarget).isNotNull
    assertThat(kotlinTarget.allowedTargets).containsExactlyInAnyOrder(
      AnnotationTarget.FIELD,
      AnnotationTarget.PROPERTY,
      AnnotationTarget.VALUE_PARAMETER,
    )
    assertThat(javaTarget).isNotNull
    assertThat(javaTarget.value).containsExactlyInAnyOrder(
      java.lang.annotation.ElementType.FIELD,
      java.lang.annotation.ElementType.PARAMETER,
    )
  }

  /**
   * Verifies default [Sensitive] mode on a field, a property, and a value parameter.
   */
  @Test
  fun sensitiveDefaultModeOnAllTargets() {
    val fieldAnnotation = DefaultAnnotatedService::class.java
      .getDeclaredField("apiKey")
      .getAnnotation(Sensitive::class.java)
    val propertyAnnotationsMethod = DefaultAnnotatedService::class.java
      .getDeclaredMethod("getToken\$annotations")
    val propertyAnnotation = propertyAnnotationsMethod.getAnnotation(Sensitive::class.java)
    val parameterAnnotation = DefaultAnnotatedService::class.java
      .getDeclaredMethod("handle", String::class.java)
      .parameters[0]
      .getAnnotation(Sensitive::class.java)

    assertThat(fieldAnnotation).isNotNull
    assertThat(fieldAnnotation.mode).isEqualTo(MaskMode.REDACT)

    assertThat(propertyAnnotation).isNotNull
    assertThat(propertyAnnotation.mode).isEqualTo(MaskMode.REDACT)

    assertThat(parameterAnnotation).isNotNull
    assertThat(parameterAnnotation.mode).isEqualTo(MaskMode.REDACT)
  }

  /**
   * Verifies custom [MaskMode.HASH_TOKEN] override on a field and a value parameter.
   */
  @Test
  fun sensitiveCustomModeOverride() {
    val fieldAnnotation = CustomAnnotatedService::class.java
      .getDeclaredField("cardNumber")
      .getAnnotation(Sensitive::class.java)
    val parameterAnnotation = CustomAnnotatedService::class.java
      .getDeclaredMethod("process", String::class.java)
      .parameters[0]
      .getAnnotation(Sensitive::class.java)

    assertThat(fieldAnnotation).isNotNull
    assertThat(fieldAnnotation.mode).isEqualTo(MaskMode.HASH_TOKEN)

    assertThat(parameterAnnotation).isNotNull
    assertThat(parameterAnnotation.mode).isEqualTo(MaskMode.HASH_TOKEN)
  }

  /**
   * Verifies that [MaskMode] defines exactly the expected masking strategies.
   */
  @Test
  fun maskModeContainsExpectedValues() {
    assertThat(MaskMode.entries).containsExactly(
      MaskMode.REDACT,
      MaskMode.HASH_TOKEN,
    )
  }
}
