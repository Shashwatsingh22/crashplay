package io.crashplay.agent.install

import net.bytebuddy.description.method.MethodDescription
import net.bytebuddy.description.type.TypeDescription
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Checks which methods of a watched class get our recording code.
 *
 * @author Shashwat Singh
 */
class MethodsToWatchTest {
  /** Only methods with a body, written by the developer, should be watched. */
  @Test
  fun `watches only methods written by the developer`() {
    val watchedMethodNames = mutableListOf<String>()
    val sampleClass = TypeDescription.ForLoadedType.of(SampleServiceWithManyMethods::class.java)

    for (method in sampleClass.declaredMethods) {
      if (MethodsToWatch.allAppMethods().matches(method)) {
        watchedMethodNames.add(method.name)
      }
    }

    assertThat(watchedMethodNames).containsExactlyInAnyOrder("publicMethod", "privateMethod")
  }

  /** Only `invoke` runs queries, so no other method should match. */
  @Test
  fun `myBatis rule matches only the invoke method`() {
    val invokeMethod = findMethod(java.lang.reflect.Method::class.java, "invoke")
    val otherMethod = findMethod(java.lang.reflect.Method::class.java, "getName")

    assertThat(MethodsToWatch.myBatisInvokeMethod().matches(invokeMethod)).isTrue()
    assertThat(MethodsToWatch.myBatisInvokeMethod().matches(otherMethod)).isFalse()
  }

  /**
   * Finds the first method with the given name.
   *
   * @param ownerClass class that contains the method
   * @param methodName name to look for
   * @return ByteBuddy description of the method
   */
  private fun findMethod(ownerClass: Class<*>, methodName: String): MethodDescription {
    val method = ownerClass.declaredMethods.first { it.name == methodName }
    return MethodDescription.ForLoadedMethod(method)
  }
}

/**
 * Sample class with every kind of method that [MethodsToWatch] must tell apart.
 *
 * @author Shashwat Singh
 */
abstract class SampleServiceWithManyMethods {
  /**
   * Calls the private method. The default value makes Kotlin create an extra hidden method.
   *
   * @param amount any number
   * @return the same number
   */
  fun publicMethod(amount: Int = 1): Int {
    return privateMethod(amount)
  }

  /** Has no body, so it cannot be watched. */
  abstract fun abstractMethod()

  /** Basic object method that should be skipped. */
  override fun toString(): String {
    return "sample"
  }

  /**
   * Private methods must be watched too.
   *
   * @param amount any number
   * @return the same number
   */
  private fun privateMethod(amount: Int): Int {
    return amount
  }
}
