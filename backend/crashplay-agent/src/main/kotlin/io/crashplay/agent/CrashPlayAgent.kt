package io.crashplay.agent

import io.crashplay.agent.advice.CrashPlayMethodAdvice
import io.crashplay.agent.advice.DependencyCallAdvice
import io.crashplay.agent.advice.MyBatisMapperAdvice
import io.crashplay.annotations.CrashPlay
import org.slf4j.LoggerFactory
import net.bytebuddy.agent.builder.AgentBuilder
import net.bytebuddy.agent.builder.ResettableClassFileTransformer
import net.bytebuddy.asm.Advice
import net.bytebuddy.description.method.MethodDescription
import net.bytebuddy.description.type.TypeDescription
import net.bytebuddy.dynamic.DynamicType
import net.bytebuddy.matcher.ElementMatcher
import net.bytebuddy.matcher.ElementMatchers.declaresMethod
import net.bytebuddy.matcher.ElementMatchers.hasSuperType
import net.bytebuddy.matcher.ElementMatchers.isAbstract
import net.bytebuddy.matcher.ElementMatchers.isAnnotatedWith
import net.bytebuddy.matcher.ElementMatchers.isConstructor
import net.bytebuddy.matcher.ElementMatchers.isEquals
import net.bytebuddy.matcher.ElementMatchers.isHashCode
import net.bytebuddy.matcher.ElementMatchers.isInterface
import net.bytebuddy.matcher.ElementMatchers.isMethod
import net.bytebuddy.matcher.ElementMatchers.isSynthetic
import net.bytebuddy.matcher.ElementMatchers.isToString
import net.bytebuddy.matcher.ElementMatchers.isTypeInitializer
import net.bytebuddy.matcher.ElementMatchers.nameContains
import net.bytebuddy.matcher.ElementMatchers.nameStartsWith
import net.bytebuddy.matcher.ElementMatchers.named
import net.bytebuddy.matcher.ElementMatchers.not
import net.bytebuddy.utility.JavaModule
import java.lang.instrument.Instrumentation

/**
 * JVM Java Agent entry point for CrashPlay (`-javaagent:crashplay-agent.jar`).
 *
 * When a client starts their app with `-javaagent:crashplay-agent.jar`, the JVM calls
 * [premain] before `main()`. [install] then registers 4 bytecode rules with ByteBuddy:
 * 1. Classes annotated with `@CrashPlay` -> watch all concrete methods (including private `this.` calls).
 * 2. Methods annotated with `@CrashPlay` -> watch only those annotated methods.
 * 3. Spring Data `Repository` classes -> watch DB calls while a recording is active.
 * 4. MyBatis `MapperProxy.invoke(...)` -> watch `@Mapper` and `@MapperScan` queries while a recording is active.
 *
 * @author Shashwat Singh
 */
object CrashPlayAgent {
  /** Default per-request buffer memory cap matching `@CrashPlay.maxBufferBytes` (1 MiB). */
  const val DEFAULT_MAX_BUFFER_BYTES: Int = 1_048_576

  /** Supertype name matched as plain text so we need zero Spring Data compile dependency. */
  internal const val SPRING_DATA_REPOSITORY_CLASS: String = "org.springframework.data.repository.Repository"

  /** MyBatis runtime proxy class matched as plain text so we need zero MyBatis compile dependency. */
  internal const val MYBATIS_MAPPER_PROXY_CLASS: String = "org.apache.ibatis.binding.MapperProxy"

  /** Standard SLF4J logger using the `methodName - message` format. */
  private val log = LoggerFactory.getLogger(this::class.java)

  /** Packages that CrashPlay must never rewrite (JDK internals, ByteBuddy, Kotlin runtime, SLF4J, agent itself). */
  private val IGNORED_PACKAGE_PREFIXES = listOf(
    "java.",
    "javax.",
    "jdk.",
    "sun.",
    "com.sun.",
    "net.bytebuddy.",
    "kotlin.",
    "org.slf4j.",
    "io.crashplay.agent.advice.",
    "io.crashplay.agent.hook.",
    "io.crashplay.agent.shaded."
  )

  /**
   * Standard JVM `-javaagent` entry point called automatically before the app's `main()`.
   *
   * @param agentArgs optional configuration string passed after `=` in `-javaagent:jar=args`
   * @param instrumentation JVM handle that lets us rewrite classes as they load
   */
  @JvmStatic
  fun premain(agentArgs: String?, instrumentation: Instrumentation) {
    try {
      log.info("premain - Installing CrashPlay bytecode agent (args={})", agentArgs ?: "none")
      install(instrumentation)
    } catch (ex: Throwable) {
      log.warn("premain - Failed to install CrashPlay agent; host app will run uninstrumented", ex)
    }
  }

  /**
   * Attaches CrashPlay's 4 ByteBuddy bytecode rules to the JVM [instrumentation] handle.
   *
   * @param instrumentation JVM handle used to attach class transformers
   * @param repositoryTypeName fully qualified Spring Data repository interface name to watch
   * @param myBatisMapperProxyTypeName fully qualified MyBatis mapper proxy class name to watch
   * @return resettable transformer handle so tests can cleanly remove the rules afterwards
   */
  @JvmStatic
  fun install(
    instrumentation: Instrumentation,
    repositoryTypeName: String = SPRING_DATA_REPOSITORY_CLASS,
    myBatisMapperProxyTypeName: String = MYBATIS_MAPPER_PROXY_CLASS
  ): ResettableClassFileTransformer {
    // Step 1: Decide which methods inside a matched class are real app methods we want to watch.
    val methodsToWatch = buildEligibleMethodMatcher()

    // Step 2: Define the types of classes CrashPlay cares about.
    val wholeClassAnnotated = matchClassesWithCrashPlayAnnotation()
    val singleMethodAnnotated = matchClassesWithAnnotatedMethods(wholeClassAnnotated)
    val repositoryClasses = matchRepositoryClasses(repositoryTypeName)
    val myBatisProxyClass = matchMyBatisProxyClass(myBatisMapperProxyTypeName)

    // Step 3: Create the ByteBuddy rewriter and tell it which packages to skip.
    // - disableClassFormatChanges(): required by JVM when updating already-loaded classes.
    // - RETRANSFORMATION: lets us update classes that were already loaded in memory.
    var agentBuilder: AgentBuilder = AgentBuilder.Default()
      .disableClassFormatChanges()
      .with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
      .with(buildAgentListener())
      .ignore(buildIgnoreMatcher())

    // Step 4: Rule 1 — @CrashPlay on a CLASS watches all its concrete methods (including private `this.` calls).
    agentBuilder = watchAllMethodsInAnnotatedClass(agentBuilder, wholeClassAnnotated, methodsToWatch)

    // Step 5: Rule 2 — @CrashPlay on a METHOD watches only that annotated method.
    agentBuilder = watchOnlyAnnotatedMethods(agentBuilder, singleMethodAnnotated, methodsToWatch)

    // Step 6: Rule 3 — Spring Data Repository classes report DB calls whenever a recording is active.
    agentBuilder = watchRepositoryCalls(agentBuilder, repositoryClasses, methodsToWatch)

    // Step 7: Rule 4 — MyBatis MapperProxy.invoke reports @Mapper / @MapperScan queries when active.
    agentBuilder = watchMyBatisMapperCalls(agentBuilder, myBatisProxyClass)

    // Step 8: Activate all 4 rules inside the JVM.
    val transformer = agentBuilder.installOn(instrumentation)

    log.info(
      "install - CrashPlay bytecode transformers installed for @CrashPlay, {}, and {}",
      repositoryTypeName,
      myBatisMapperProxyTypeName
    )
    return transformer
  }

  /**
   * Matches classes that have `@CrashPlay` placed directly on the class declaration.
   *
   * @return class matcher for class-level `@CrashPlay`
   */
  private fun matchClassesWithCrashPlayAnnotation(): ElementMatcher<TypeDescription> {
    return isAnnotatedWith(CrashPlay::class.java)
  }

  /**
   * Matches classes that do NOT have `@CrashPlay` on the class itself,
   * but have `@CrashPlay` on at least one of their methods.
   *
   * Skipping class-level matches avoids wrapping the same method twice.
   *
   * @param wholeClassAnnotated matcher for classes already handled by Rule 1
   * @return class matcher for method-level `@CrashPlay`
   */
  private fun matchClassesWithAnnotatedMethods(
    wholeClassAnnotated: ElementMatcher<TypeDescription>
  ): ElementMatcher<TypeDescription> {
    val hasAnnotatedMethod = declaresMethod<TypeDescription>(isAnnotatedWith(CrashPlay::class.java))
    return not(wholeClassAnnotated).and(hasAnnotatedMethod)
  }

  /**
   * Matches concrete classes implementing [repositoryTypeName] (ignoring the interface itself).
   *
   * @param repositoryTypeName fully qualified repository supertype name
   * @return class matcher for repository implementations
   */
  private fun matchRepositoryClasses(repositoryTypeName: String): ElementMatcher<TypeDescription> {
    val implementsRepository = hasSuperType<TypeDescription>(named(repositoryTypeName))
    val isConcreteClass = not(isInterface<TypeDescription>())
    return implementsRepository.and(isConcreteClass)
  }

  /**
   * Rule 1: injects [CrashPlayMethodAdvice] into every eligible method of a `@CrashPlay` class.
   *
   * @param agentBuilder current ByteBuddy builder
   * @param classMatcher matcher for classes annotated with `@CrashPlay`
   * @param methodsToWatch matcher for eligible concrete methods
   * @return updated ByteBuddy builder
   */
  private fun watchAllMethodsInAnnotatedClass(
    agentBuilder: AgentBuilder,
    classMatcher: ElementMatcher<TypeDescription>,
    methodsToWatch: ElementMatcher.Junction<MethodDescription>
  ): AgentBuilder {
    val advice = Advice.to(CrashPlayMethodAdvice::class.java).on(methodsToWatch)
    return agentBuilder
      .type(classMatcher)
      .transform { builder, _, _, _, _ -> builder.visit(advice) }
  }

  /**
   * Rule 2: injects [CrashPlayMethodAdvice] only into methods annotated with `@CrashPlay`.
   *
   * @param agentBuilder current ByteBuddy builder
   * @param classMatcher matcher for classes declaring `@CrashPlay` methods
   * @param methodsToWatch matcher for eligible concrete methods
   * @return updated ByteBuddy builder
   */
  private fun watchOnlyAnnotatedMethods(
    agentBuilder: AgentBuilder,
    classMatcher: ElementMatcher<TypeDescription>,
    methodsToWatch: ElementMatcher.Junction<MethodDescription>
  ): AgentBuilder {
    val annotatedMethodsOnly = methodsToWatch.and(isAnnotatedWith(CrashPlay::class.java))
    val advice = Advice.to(CrashPlayMethodAdvice::class.java).on(annotatedMethodsOnly)
    return agentBuilder
      .type(classMatcher)
      .transform { builder, _, _, _, _ -> builder.visit(advice) }
  }

  /**
   * Rule 3: injects [DependencyCallAdvice] into concrete methods of repository classes.
   *
   * @param agentBuilder current ByteBuddy builder
   * @param classMatcher matcher for repository implementations
   * @param methodsToWatch matcher for eligible concrete methods
   * @return updated ByteBuddy builder
   */
  private fun watchRepositoryCalls(
    agentBuilder: AgentBuilder,
    classMatcher: ElementMatcher<TypeDescription>,
    methodsToWatch: ElementMatcher.Junction<MethodDescription>
  ): AgentBuilder {
    val advice = Advice.to(DependencyCallAdvice::class.java).on(methodsToWatch)
    return agentBuilder
      .type(classMatcher)
      .transform { builder, _, _, _, _ -> builder.visit(advice) }
  }

  /**
   * Matches MyBatis's runtime `MapperProxy` class by name.
   *
   * @param myBatisMapperProxyTypeName fully qualified MyBatis mapper proxy class name
   * @return class matcher for MyBatis `MapperProxy`
   */
  private fun matchMyBatisProxyClass(myBatisMapperProxyTypeName: String): ElementMatcher<TypeDescription> {
    return named(myBatisMapperProxyTypeName)
  }

  /**
   * Rule 4: injects [MyBatisMapperAdvice] into `MapperProxy.invoke(proxy, method, args)`.
   *
   * @param agentBuilder current ByteBuddy builder
   * @param classMatcher matcher for the MyBatis `MapperProxy` class
   * @return updated ByteBuddy builder
   */
  private fun watchMyBatisMapperCalls(
    agentBuilder: AgentBuilder,
    classMatcher: ElementMatcher<TypeDescription>
  ): AgentBuilder {
    val invokeMethodMatcher = isMethod<MethodDescription>()
      .and(named("invoke"))
      .and(not(isAbstract()))
      .and(not(isSynthetic()))
    val advice = Advice.to(MyBatisMapperAdvice::class.java).on(invokeMethodMatcher)
    return agentBuilder
      .type(classMatcher)
      .transform { builder, _, _, _, _ -> builder.visit(advice) }
  }

  /**
   * Builds the skip list so JDK, ByteBuddy, Kotlin runtime, and agent classes are never rewritten.
   *
   * @return matcher selecting types that should be ignored
   */
  private fun buildIgnoreMatcher(): ElementMatcher.Junction<TypeDescription> {
    var ignoreMatcher: ElementMatcher.Junction<TypeDescription> = named(CrashPlayAgent::class.java.name)
    for (prefix in IGNORED_PACKAGE_PREFIXES) {
      ignoreMatcher = ignoreMatcher.or(nameStartsWith(prefix))
    }
    return ignoreMatcher
  }

  /**
   * Selects real application methods (including private `this.` calls) and skips:
   * - constructors and static `init` blocks
   * - abstract methods with no body
   * - Kotlin compiler-generated helpers (default-argument `$default` bridges via `isSynthetic`,
   *   and lambda helpers containing `$lambda$` which `isSynthetic` does not always catch)
   * - `equals`, `hashCode`, and `toString`
   *
   * @return matcher selecting concrete application methods safe to instrument
   */
  private fun buildEligibleMethodMatcher(): ElementMatcher.Junction<MethodDescription> {
    val isRealMethod = isMethod<MethodDescription>()
    val isNotAbstract = not(isAbstract<MethodDescription>())
    val isNotConstructor = not(isConstructor<MethodDescription>())
    val isNotStaticInit = not(isTypeInitializer<MethodDescription>())
    val isNotCompilerHelper = not(isSynthetic<MethodDescription>()).and(not(nameContains("\$lambda\$")))
    val isNotObjectUtility = not(isEquals<MethodDescription>())
      .and(not(isHashCode()))
      .and(not(isToString()))

    return isRealMethod
      .and(isNotAbstract)
      .and(isNotConstructor)
      .and(isNotStaticInit)
      .and(isNotCompilerHelper)
      .and(isNotObjectUtility)
  }

  /**
   * Creates a fail-open ByteBuddy listener that logs transform errors without stopping app startup.
   *
   * @return configured [AgentBuilder.Listener]
   */
  private fun buildAgentListener(): AgentBuilder.Listener {
    return object : AgentBuilder.Listener.Adapter() {
      /**
       * Logs bytecode transformation failures as rate-limited warnings instead of crashing startup.
       *
       * @param typeName name of the class that failed transformation
       * @param classLoader class loader loading the class
       * @param module Java module of the class
       * @param loaded whether the class was already loaded in the JVM
       * @param throwable error thrown during transformation
       */
      override fun onError(
        typeName: String,
        classLoader: ClassLoader?,
        module: JavaModule?,
        loaded: Boolean,
        throwable: Throwable
      ) {
        log.warn("onError - ByteBuddy transform failed for {}; failing open", typeName, throwable)
      }

      /**
       * Logs debug confirmation when CrashPlay instruments a class.
       *
       * @param typeDescription transformed class metadata
       * @param classLoader class loader loading the class
       * @param module Java module of the class
       * @param loaded whether the class was already loaded
       * @param dynamicType generated dynamic type metadata
       */
      override fun onTransformation(
        typeDescription: TypeDescription,
        classLoader: ClassLoader?,
        module: JavaModule?,
        loaded: Boolean,
        dynamicType: DynamicType
      ) {
        log.debug("onTransformation - Instrumented {} (loaded={})", typeDescription.name, loaded)
      }
    }
  }
}
