package io.crashplay.server

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

/**
 * Entry point for the CrashPlay Control Plane and Ingestion Server.
 *
 * @author Shashwat Singh
 */
@SpringBootApplication
class CrashPlayServerApplication

/**
 * Boots the CrashPlay Spring Boot server application.
 *
 * @param args command-line arguments passed at startup
 */
fun main(args: Array<String>) {
  runApplication<CrashPlayServerApplication>(*args)
}
