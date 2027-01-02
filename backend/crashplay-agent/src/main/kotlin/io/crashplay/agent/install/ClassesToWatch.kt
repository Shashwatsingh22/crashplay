package io.crashplay.agent.install

import io.crashplay.agent.CrashPlayAgent
import io.crashplay.annotations.CrashPlay
import net.bytebuddy.description.type.TypeDescription
import net.bytebuddy.matcher.ElementMatcher

/**
 * Decides which classes CrashPlay watches and which it must never touch.
 *
 * ByteBuddy describes a class with a `TypeDescription`, and asks an `ElementMatcher` a yes/no question about it.
 *
 * @author Shashwat Singh
 */
object ClassesToWatch {
  /** Java, Kotlin, logging and CrashPlay's own classes. Changing these could break the app or the agent. */
  private val PACKAGES_TO_SKIP = listOf(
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
    "io.crashplay.agent.install.",
    "io.crashplay.agent.shaded."
  )

  /**
   * Finds classes that have `@CrashPlay` on the class itself.
   *
   * @return matcher for Rule 1
   */
  fun annotatedClasses(): ElementMatcher<TypeDescription> {
    return ElementMatcher { classInfo -> isClassAnnotated(classInfo) }
  }

  /**
   * Finds classes that have `@CrashPlay` only on some of their methods.
   *
   * @return matcher for Rule 2
   */
  fun classesWithAnnotatedMethods(): ElementMatcher<TypeDescription> {
    return ElementMatcher { classInfo -> isOnlySomeMethodsAnnotated(classInfo) }
  }

  /**
   * Finds one class by its full name.
   *
   * @param className full class name, including the package
   * @return matcher for Rule 3
   */
  fun classNamed(className: String): ElementMatcher<TypeDescription> {
    return ElementMatcher { classInfo -> classInfo.name == className }
  }

  /**
   * Finds classes that CrashPlay must never change.
   *
   * @return matcher for classes to skip
   */
  fun classesToSkip(): ElementMatcher<TypeDescription> {
    return ElementMatcher { classInfo -> shouldSkip(classInfo.name) }
  }

  /**
   * Checks whether the class itself has `@CrashPlay`.
   *
   * @param classInfo class to check
   * @return `true` if the class is annotated
   */
  private fun isClassAnnotated(classInfo: TypeDescription): Boolean {
    return classInfo.declaredAnnotations.isAnnotationPresent(CrashPlay::class.java)
  }

  /**
   * Checks whether `@CrashPlay` is on a method but not on the class.
   *
   * @param classInfo class to check
   * @return `true` if only methods are annotated
   */
  private fun isOnlySomeMethodsAnnotated(classInfo: TypeDescription): Boolean {
    // Rule 1 already covers annotated classes. Matching them again would record each call twice.
    if (isClassAnnotated(classInfo)) {
      return false
    }

    for (method in classInfo.declaredMethods) {
      if (MethodsToWatch.isMethodAnnotated(method)) {
        return true
      }
    }
    return false
  }

  /**
   * Checks whether a class belongs to Java, Kotlin, a library we rely on, or CrashPlay.
   *
   * @param className full class name, including the package
   * @return `true` if the class must not be changed
   */
  private fun shouldSkip(className: String): Boolean {
    if (className == CrashPlayAgent::class.java.name) {
      return true
    }

    for (packageName in PACKAGES_TO_SKIP) {
      if (className.startsWith(packageName)) {
        return true
      }
    }
    return false
  }
}
