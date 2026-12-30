package io.crashplay.agent

import io.crashplay.agent.advice.CrashPlayMethodAdvice
import io.crashplay.agent.advice.DependencyCallAdvice
import io.crashplay.agent.log.AgentLogger
import io.crashplay.annotations.CrashPlay
import net.bytebuddy.agent.builder.AgentBuilder
import net.bytebuddy.agent.builder.ResettableClassFileTransformer
import net.bytebuddy.asm.Advice
import net.bytebuddy.description.method.MethodDescription
import net.bytebuddy.description.type.TypeDescription
import net.bytebuddy.dynamic.DynamicType
import net.bytebuddy.matcher.ElementMatcher
import net.bytebuddy.matcher.ElementMatchers
import net.bytebuddy.utility.JavaModule
import java.lang.instrument.Instrumentation

/**
 * JVM Java Agent entry point for CrashPlay (`-javaagent:crashplay-agent.jar`).
 *
 * Installs ByteBuddy bytecode transformers that invoke [CrashPlayMethodAdvice] around
 * `@CrashPlay`-annotated classes/methods (including private and `this.` self-invocations)
 * and [DependencyCallAdvice] around Spring Data `Repository` subtypes.
 *
 * @author Shashwat Singh
 */
object CrashPlayAgent {
  /** Default per-request buffer memory cap matching `@CrashPlay.maxBufferBytes` (1 MiB). */
  const val DEFAULT_MAX_BUFFER_BYTES: Int = 1_048_576

  /** Supertype name matched via ByteBuddy without adding a Spring Data compile dependency. */
  internal const val SPRING_DATA_REPOSITORY_CLASS: String = "org.springframework.data.repository.Repository"

  /**
   * Standard JVM `-javaagent` entry point called before the host application's `main`.
   *
   * @param agentArgs optional comma-separated agent configuration arguments
   * @param instrumentation JVM instrumentation handle provided at startup
   */
  @JvmStatic
  fun premain(agentArgs: String?, instrumentation: Instrumentation) {
    try {
      AgentLogger.info("premain", "Installing CrashPlay bytecode agent (args=${agentArgs ?: "none"})")
      install(instrumentation)
    } catch (ex: Throwable) {
      AgentLogger.warnRateLimited("premain", "Failed to install CrashPlay agent; host app will run uninstrumented", ex)
    }
  }

  /**
   * Installs CrashPlay ByteBuddy transformers onto [instrumentation].
   *
   * @param instrumentation JVM instrumentation handle to attach transformers to
   * @param repositoryTypeName fully qualified repository supertype name to intercept
   * @return resettable transformer handle (useful for cleanup in tests)
   */
  @JvmStatic
  fun install(
    instrumentation: Instrumentation,
    repositoryTypeName: String = SPRING_DATA_REPOSITORY_CLASS
  ): ResettableClassFileTransformer {
    val eligibleMethodMatcher = buildEligibleMethodMatcher()
    val classAnnotatedMatcher = ElementMatchers.isAnnotatedWith<TypeDescription>(CrashPlay::class.java)
    val methodOnlyAnnotatedMatcher = ElementMatchers.not(classAnnotatedMatcher)
      .and(ElementMatchers.declaresMethod(ElementMatchers.isAnnotatedWith(CrashPlay::class.java)))
    val repositoryMatcher = ElementMatchers.hasSuperType<TypeDescription>(ElementMatchers.named(repositoryTypeName))
      .and(ElementMatchers.not(ElementMatchers.isInterface()))

    val transformer = AgentBuilder.Default()
      .disableClassFormatChanges()
      .with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
      .with(buildAgentListener())
      .ignore(buildIgnoreMatcher())
      .type(classAnnotatedMatcher)
      .transform { builder, _, _, _, _ ->
        builder.visit(Advice.to(CrashPlayMethodAdvice::class.java).on(eligibleMethodMatcher))
      }
      .type(methodOnlyAnnotatedMatcher)
      .transform { builder, _, _, _, _ ->
        builder.visit(
          Advice.to(CrashPlayMethodAdvice::class.java)
            .on(eligibleMethodMatcher.and(ElementMatchers.isAnnotatedWith(CrashPlay::class.java)))
        )
      }
      .type(repositoryMatcher)
      .transform { builder, _, _, _, _ ->
        builder.visit(Advice.to(DependencyCallAdvice::class.java).on(eligibleMethodMatcher))
      }
      .installOn(instrumentation)

    AgentLogger.info("install", "CrashPlay bytecode transformers installed for @CrashPlay and $repositoryTypeName")
    return transformer
  }

  /**
   * Builds the ignore matcher excluding JDK, ByteBuddy, Kotlin runtime, and agent internals.
   *
   * @return element matcher for types that must never be instrumented
   */
  private fun buildIgnoreMatcher(): ElementMatcher.Junction<TypeDescription> {
    return ElementMatchers.nameStartsWith<TypeDescription>("java.")
      .or(ElementMatchers.nameStartsWith("javax."))
      .or(ElementMatchers.nameStartsWith("jdk."))
      .or(ElementMatchers.nameStartsWith("sun."))
      .or(ElementMatchers.nameStartsWith("com.sun."))
      .or(ElementMatchers.nameStartsWith("net.bytebuddy."))
      .or(ElementMatchers.nameStartsWith("kotlin."))
      .or(ElementMatchers.nameStartsWith("io.crashplay.agent.advice."))
      .or(ElementMatchers.nameStartsWith("io.crashplay.agent.hook."))
      .or(ElementMatchers.nameStartsWith("io.crashplay.agent.log."))
      .or(ElementMatchers.nameStartsWith("io.crashplay.agent.shaded."))
      .or(ElementMatchers.named("io.crashplay.agent.CrashPlayAgent"))
  }

  /**
   * Builds the method matcher excluding constructors, abstract/synthetic methods, and `Object` methods.
   *
   * @return element matcher selecting concrete application methods (including private `this.` calls)
   */
  private fun buildEligibleMethodMatcher(): ElementMatcher.Junction<MethodDescription> {
    return ElementMatchers.isMethod<MethodDescription>()
      .and(ElementMatchers.not(ElementMatchers.isAbstract()))
      .and(ElementMatchers.not(ElementMatchers.isSynthetic()))
      .and(ElementMatchers.not(ElementMatchers.isConstructor()))
      .and(ElementMatchers.not(ElementMatchers.isTypeInitializer()))
      .and(ElementMatchers.not(ElementMatchers.isEquals()))
      .and(ElementMatchers.not(ElementMatchers.isHashCode()))
      .and(ElementMatchers.not(ElementMatchers.isToString()))
  }

  /**
   * Creates a fail-open ByteBuddy listener that rate-limit logs transformation errors.
   *
   * @return configured [AgentBuilder.Listener]
   */
  private fun buildAgentListener(): AgentBuilder.Listener {
    return object : AgentBuilder.Listener.Adapter() {
      /**
       * Logs bytecode transformation errors without aborting class loading.
       *
       * @param typeName name of the type being transformed
       * @param classLoader class loader loading the type
       * @param module Java module of the type
       * @param loaded whether the type was already loaded in the JVM
       * @param throwable transformation error encountered
       */
      override fun onError(
        typeName: String,
        classLoader: ClassLoader?,
        module: JavaModule?,
        loaded: Boolean,
        throwable: Throwable
      ) {
        AgentLogger.warnRateLimited("onError", "ByteBuddy transform failed for $typeName; failing open", throwable)
      }

      /**
       * Logs debug confirmation when a type is successfully instrumented by CrashPlay.
       *
       * @param typeDescription transformed type metadata
       * @param classLoader class loader loading the type
       * @param module Java module of the type
       * @param loaded whether the type was already loaded
       * @param dynamicType generated dynamic type metadata
       */
      override fun onTransformation(
        typeDescription: TypeDescription,
        classLoader: ClassLoader?,
        module: JavaModule?,
        loaded: Boolean,
        dynamicType: DynamicType
      ) {
        AgentLogger.debug("onTransformation", "Instrumented ${typeDescription.name} (loaded=$loaded)")
      }

      /**
       * No-op completion hook.
       *
       * @param typeName completed type name
       * @param classLoader class loader loading the type
       * @param module Java module of the type
       * @param loaded whether the type was already loaded
       */
      override fun onComplete(
        typeName: String,
        classLoader: ClassLoader?,
        module: JavaModule?,
        loaded: Boolean
      ) {
        // Intentional no-op to keep hot class-loading paths allocation-free.
      }
    }
  }
}
