package io.crashplay.agent.install

import net.bytebuddy.agent.builder.AgentBuilder
import net.bytebuddy.description.type.TypeDescription
import net.bytebuddy.dynamic.DynamicType
import net.bytebuddy.utility.JavaModule
import org.slf4j.LoggerFactory

/**
 * Logs which classes CrashPlay changed and which ones it could not change.
 *
 * @author Shashwat Singh
 */
class AgentInstallListener : AgentBuilder.Listener.Adapter() {
  private val log = LoggerFactory.getLogger(this::class.java)

  /**
   * ByteBuddy calls this when a class could not be changed. The app keeps using the original class.
   *
   * @param typeName name of the class
   * @param classLoader loader of the class
   * @param module Java module of the class
   * @param loaded whether the class was already loaded
   * @param throwable reason for the failure
   */
  override fun onError(
    typeName: String,
    classLoader: ClassLoader?,
    module: JavaModule?,
    loaded: Boolean,
    throwable: Throwable
  ) {
    log.warn("onError - Could not watch class {}; the app will use it unchanged", typeName, throwable)
  }

  /**
   * ByteBuddy calls this after our recording code was added to a class.
   *
   * @param typeDescription the changed class
   * @param classLoader loader of the class
   * @param module Java module of the class
   * @param loaded whether the class was already loaded
   * @param dynamicType the new version of the class
   */
  override fun onTransformation(
    typeDescription: TypeDescription,
    classLoader: ClassLoader?,
    module: JavaModule?,
    loaded: Boolean,
    dynamicType: DynamicType
  ) {
    log.debug("onTransformation - Now watching class {}", typeDescription.name)
  }
}
