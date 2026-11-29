package config

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory

fun captureLogs(type: Class<*>, level: Level = Level.DEBUG, action: () -> Unit): List<String> {
    val logger = LoggerFactory.getLogger(type) as Logger
    val previousLevel = logger.level
    val appender = ListAppender<ILoggingEvent>().apply { context = logger.loggerContext; start() }
    logger.level = level
    logger.addAppender(appender)
    return try {
        action()
        appender.list.map { it.formattedMessage }
    } finally {
        logger.detachAppender(appender)
        logger.level = previousLevel
        appender.stop()
    }
}
