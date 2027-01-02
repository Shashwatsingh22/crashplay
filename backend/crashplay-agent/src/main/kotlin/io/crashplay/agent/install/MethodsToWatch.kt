package io.crashplay.agent.install

import io.crashplay.annotations.CrashPlay
import net.bytebuddy.description.method.MethodDescription
import net.bytebuddy.matcher.ElementMatcher
import net.bytebuddy.matcher.ElementMatchers

/**
 * Decides which methods inside a watched class get our recording code.
 *
 * ByteBuddy describes a method with a `MethodDescription`, and asks an `ElementMatcher` a yes/no question about it.
 *
 * @author Shashwat Singh
 */
object MethodsToWatch {
  /**
   * Finds every method written by the app's developers, including private ones.
   *
   * @return matcher for Rule 1
   */
  fun allAppMethods(): ElementMatcher<MethodDescription> {
    return ElementMatcher { method -> isAppMethod(method) }
  }

  /**
   * Finds only the app methods that have `@CrashPlay`.
   *
   * @return matcher for Rule 2
   */
  fun annotatedAppMethods(): ElementMatcher<MethodDescription> {
    return ElementMatcher { method -> isAppMethod(method) && isMethodAnnotated(method) }
  }

  /**
   * Finds the `invoke` method that MyBatis uses to run every mapper query.
   *
   * @return matcher for Rule 3
   */
  fun myBatisInvokeMethod(): ElementMatcher<MethodDescription> {
    return ElementMatcher { method -> isMyBatisInvokeMethod(method) }
  }

  /**
   * Checks whether the method has `@CrashPlay`.
   *
   * @param method method to check
   * @return `true` if the method is annotated
   */
  internal fun isMethodAnnotated(method: MethodDescription): Boolean {
    return method.declaredAnnotations.isAnnotationPresent(CrashPlay::class.java)
  }

  /**
   * Checks whether a developer wrote this method and it has a body we can add code to.
   *
   * @param method method to check
   * @return `true` if the method should be watched
   */
  private fun isAppMethod(method: MethodDescription): Boolean {
    // `isMethod` is false for constructors and static setup blocks.
    if (!method.isMethod) {
      return false
    }
    // An abstract method has no body, so there is nowhere to add code.
    if (method.isAbstract) {
      return false
    }
    if (isCreatedByCompiler(method)) {
      return false
    }
    if (isBasicObjectMethod(method)) {
      return false
    }
    return true
  }

  /**
   * Checks whether the compiler added this method, so it does not appear in the developer's source code.
   *
   * @param method method to check
   * @return `true` if the compiler created it
   */
  private fun isCreatedByCompiler(method: MethodDescription): Boolean {
    // Java marks most compiler-made methods as "synthetic", but some Kotlin lambda methods are not marked.
    return method.isSynthetic || method.name.contains("\$lambda\$")
  }

  /**
   * Checks for `equals`, `hashCode` and `toString`. They are called very often and rarely explain a crash.
   *
   * @param method method to check
   * @return `true` if it is one of these three methods
   */
  private fun isBasicObjectMethod(method: MethodDescription): Boolean {
    val isEquals = ElementMatchers.isEquals<MethodDescription>().matches(method)
    val isHashCode = ElementMatchers.isHashCode<MethodDescription>().matches(method)
    val isToString = ElementMatchers.isToString<MethodDescription>().matches(method)
    return isEquals || isHashCode || isToString
  }

  /**
   * Checks whether this is a real `invoke` method with a body.
   *
   * @param method method to check
   * @return `true` if MyBatis runs queries through it
   */
  private fun isMyBatisInvokeMethod(method: MethodDescription): Boolean {
    if (!method.isMethod || method.isAbstract || method.isSynthetic) {
      return false
    }
    return method.name == "invoke"
  }
}
