package io.crashplay.agent

import io.crashplay.agent.advice.CrashPlayMethodAdvice
import io.crashplay.agent.advice.MyBatisMapperAdvice
import io.crashplay.agent.install.AgentInstallListener
import io.crashplay.agent.install.ClassesToWatch
import io.crashplay.agent.install.MethodsToWatch
import net.bytebuddy.agent.builder.AgentBuilder
import net.bytebuddy.agent.builder.ResettableClassFileTransformer
import net.bytebuddy.asm.Advice
import net.bytebuddy.asm.AsmVisitorWrapper
import net.bytebuddy.description.type.TypeDescription
import net.bytebuddy.matcher.ElementMatcher
import org.slf4j.LoggerFactory
import java.lang.instrument.Instrumentation

/**
 * Starting point of the CrashPlay agent.
 *
 * An agent is a JAR that Java loads before the app starts: `java -javaagent:crashplay-agent.jar -jar app.jar`.
 * It can add code to the app's classes while they load. We use a library called ByteBuddy to do that.
 *
 * @author Shashwat Singh
 */
object CrashPlayAgent {
  /** MyBatis sends every mapper query through this class. We use its name, so we do not need MyBatis itself. */
  internal const val MYBATIS_MAPPER_PROXY_CLASS: String = "org.apache.ibatis.binding.MapperProxy"

  private val log = LoggerFactory.getLogger(this::class.java)

  /**
   * Java calls this method before the app's own `main()`.
   *
   * @param agentArgs optional text given after `=` in the `-javaagent` option
   * @param instrumentation Java's tool for changing classes
   */
  @JvmStatic
  fun premain(agentArgs: String?, instrumentation: Instrumentation) {
    try {
      log.info("premain - Starting CrashPlay agent with args={}", agentArgs)
      install(instrumentation)
    } catch (error: Throwable) {
      // A CrashPlay problem must never stop the customer's app from starting.
      log.warn("premain - CrashPlay could not start; the app will run without it", error)
    }
  }

  /**
   * Tells Java which classes CrashPlay should watch.
   *
   * @param instrumentation Java's tool for changing classes
   * @param myBatisMapperProxyTypeName name of the MyBatis class to watch (tests pass a fake one)
   * @return handle that tests use to remove CrashPlay again
   */
  @JvmStatic
  fun install(
    instrumentation: Instrumentation,
    myBatisMapperProxyTypeName: String = MYBATIS_MAPPER_PROXY_CLASS
  ): ResettableClassFileTransformer {
    var agentBuilder = createAgentBuilder()
    agentBuilder = watchAnnotatedClasses(agentBuilder)
    agentBuilder = watchAnnotatedMethods(agentBuilder)
    agentBuilder = watchMyBatisQueries(agentBuilder, myBatisMapperProxyTypeName)

    val installedAgent = agentBuilder.installOn(instrumentation)
    log.info("install - CrashPlay is watching @CrashPlay code and {}", myBatisMapperProxyTypeName)
    return installedAgent
  }

  /**
   * Creates the ByteBuddy builder with the safety settings that every rule needs.
   *
   * @return builder with no watch rules yet
   */
  private fun createAgentBuilder(): AgentBuilder {
    return AgentBuilder.Default()
      // Java does not allow adding fields or methods to a class that is already loaded.
      .disableClassFormatChanges()
      // Some app classes may load before this agent, so those must be updated too.
      .with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
      .with(AgentInstallListener())
      .ignore(ClassesToWatch.classesToSkip())
  }

  /**
   * Rule 1: `@CrashPlay` on a class watches all methods of that class.
   *
   * @param agentBuilder builder to add the rule to
   * @return builder with the rule added
   */
  private fun watchAnnotatedClasses(agentBuilder: AgentBuilder): AgentBuilder {
    val codeToAdd = Advice.to(CrashPlayMethodAdvice::class.java).on(MethodsToWatch.allAppMethods())
    return addCodeToClasses(agentBuilder, ClassesToWatch.annotatedClasses(), codeToAdd)
  }

  /**
   * Rule 2: `@CrashPlay` on a method watches only that method.
   *
   * @param agentBuilder builder to add the rule to
   * @return builder with the rule added
   */
  private fun watchAnnotatedMethods(agentBuilder: AgentBuilder): AgentBuilder {
    val codeToAdd = Advice.to(CrashPlayMethodAdvice::class.java).on(MethodsToWatch.annotatedAppMethods())
    return addCodeToClasses(agentBuilder, ClassesToWatch.classesWithAnnotatedMethods(), codeToAdd)
  }

  /**
   * Rule 3: watch the MyBatis method that runs every mapper query.
   *
   * @param agentBuilder builder to add the rule to
   * @param myBatisProxyClassName name of the MyBatis class to watch
   * @return builder with the rule added
   */
  private fun watchMyBatisQueries(agentBuilder: AgentBuilder, myBatisProxyClassName: String): AgentBuilder {
    val codeToAdd = Advice.to(MyBatisMapperAdvice::class.java).on(MethodsToWatch.myBatisInvokeMethod())
    return addCodeToClasses(agentBuilder, ClassesToWatch.classNamed(myBatisProxyClassName), codeToAdd)
  }

  /**
   * Adds our recording code to every class that matches.
   *
   * @param agentBuilder builder to add the rule to
   * @param classesToChange decides which classes get the code
   * @param codeToAdd the recording code and the methods it goes into
   * @return builder with the rule added
   */
  private fun addCodeToClasses(
    agentBuilder: AgentBuilder,
    classesToChange: ElementMatcher<TypeDescription>,
    codeToAdd: AsmVisitorWrapper
  ): AgentBuilder {
    return agentBuilder
      .type(classesToChange)
      .transform { classBuilder, _, _, _, _ -> classBuilder.visit(codeToAdd) }
  }
}
