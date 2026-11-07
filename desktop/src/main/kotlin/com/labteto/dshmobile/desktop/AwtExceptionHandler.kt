package com.labteto.dshmobile.desktop

/**
 * AWT delivers event-dispatch-thread exceptions through `sun.awt.exception.handler`; this routes
 * them to the same crash log/dialog as the JVM-wide uncaught-exception handler.
 */
class AwtExceptionHandler {
    fun handle(error: Throwable) {
        DesktopRuntime.reportCrash("AWT-EventQueue", error)
    }
}
