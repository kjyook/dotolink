package com.pinpop.extraction.bootstrap;

import com.pinpop.extraction.infrastructure.youtube.YoutubeRuntimeState;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/** Publish first, then acknowledge. Delivery can repeat if SNS accepts a publish before the task stops. */
final class YoutubeSessionAlerts implements SmartLifecycle {
    private final YoutubeRuntimeState state;
    private final Runnable publish;
    private volatile ScheduledExecutorService scheduler;

    YoutubeSessionAlerts(YoutubeRuntimeState state, Runnable publish) {
        this.state = state;
        this.publish = publish;
    }

    void deliver() {
        try {
            for (String generation : state.pendingAlerts()) {
                publish.run();
                state.acknowledgeAlert(generation);
            }
        } catch (RuntimeException unavailable) {
            LoggerFactory.getLogger(YoutubeSessionAlerts.class).warn("pinpop_youtube_alert_delivery_unavailable");
        }
    }

    @Override public synchronized void start() {
        if (scheduler != null) return;
        scheduler = Executors.newSingleThreadScheduledExecutor(task -> {
            var thread = new Thread(task, "youtube-session-alerts");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(this::deliver, 5, 30, TimeUnit.SECONDS);
    }

    @Override public synchronized void stop() {
        if (scheduler == null) return;
        scheduler.shutdownNow();
        scheduler = null;
    }

    @Override public boolean isRunning() { return scheduler != null; }
}
