package meteordevelopment.meteorclient.utils.misc;

import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.config.Node;
import org.apache.logging.log4j.core.config.plugins.Plugin;
import org.apache.logging.log4j.core.filter.AbstractFilter;
import org.apache.logging.log4j.core.impl.ThrowableProxy;
import org.apache.logging.log4j.core.Appender;

@Plugin(name = "StealthLogFilter", category = Node.CATEGORY, elementType = Filter.ELEMENT_TYPE, printObject = true)
public class StealthLogFilter extends AbstractFilter {

    public StealthLogFilter() {
        super(Result.NEUTRAL, Result.NEUTRAL);
    }

    @Override
    public Result filter(LogEvent event) {
        String logger = event.getLoggerName();
        String msg = event.getMessage() != null ? event.getMessage().getFormattedMessage() : "";

        // 1. 原版聊天栏输出直接放行（保证玩家正常交流）
        if (msg != null && msg.contains("[CHAT]")) {
            return Result.NEUTRAL;
        }

        // 2. 拦截 "meteor" 关键字 (忽略大小写)
        String lowerLogger = logger != null ? logger.toLowerCase() : "";
        String lowerMsg = msg != null ? msg.toLowerCase() : "";

        if (lowerLogger.contains("meteor") || lowerMsg.contains("meteor")) {
            return Result.DENY;
        }

        // 3. 拦截 Meteor 包路径下的日志
        if (logger != null && logger.startsWith("meteordevelopment.")) {
            return Result.DENY;
        }

        // ★ 4. 新增：拦截底层 Mixin 强制加载或审计日志 (极其可疑)
        if (lowerMsg.contains("force-loading class") ||
            lowerMsg.contains("mixin apply") ||
            lowerLogger.contains("mixin") ||
            lowerMsg.contains("audit")) {
            return Result.DENY;
        }

        // 5. 拦截含 Meteor 类名的异常堆栈
        if (throwableContains(event.getThrownProxy())) {
            return Result.DENY;
        }

        return Result.NEUTRAL;
    }

    private boolean throwableContains(ThrowableProxy proxy) {
        if (proxy == null) return false;
        if (proxy.getStackTrace() != null) {
            for (StackTraceElement frame : proxy.getStackTrace()) {
                if (frame.getClassName().toLowerCase().contains("meteor")) {
                    return true;
                }
            }
        }
        ThrowableProxy causeProxy = proxy.getCauseProxy();
        return causeProxy != null && throwableContains(causeProxy);
    }

    public static void install() {
        try {
            org.apache.logging.log4j.core.LoggerContext ctx = (org.apache.logging.log4j.core.LoggerContext) org.apache.logging.log4j.LogManager.getContext(false);
            for (Appender appender : ctx.getConfiguration().getAppenders().values()) {
                if (appender instanceof org.apache.logging.log4j.core.appender.AbstractAppender abstractAppender) {
                    abstractAppender.addFilter(new StealthLogFilter());
                }
            }
            ctx.updateLoggers();
        } catch (Throwable ignored) {}
    }
}
