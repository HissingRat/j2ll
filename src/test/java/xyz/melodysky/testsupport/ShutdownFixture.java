package xyz.melodysky.testsupport;

import java.util.Objects;
import java.util.Timer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Java 21 input and child-JVM assertions for the synchronized shutdown regression. */
public final class ShutdownFixture {
    private static final Timer RECONNECT_TIMER = new Timer(true);
    private static boolean shuttingDown;
    private static int cancellations;
    private static ShutdownFixture instance;
    private static Object connection;

    private final CountDownLatch closed = new CountDownLatch(1);
    private boolean ranOnVirtualThread;

    private static void cancelReconnect() {
        cancellations++;
    }

    private void closeForShutdown() {
        ranOnVirtualThread = Thread.currentThread().isVirtual();
        closed.countDown();
    }

    public static void shutdown() {
        synchronized (ShutdownFixture.class) {
            if (shuttingDown) {
                return;
            }
            shuttingDown = true;
            cancelReconnect();
            RECONNECT_TIMER.cancel();
            ShutdownFixture receiver = instance;
            if (receiver != null) {
                Thread.Builder.OfVirtual builder = Thread.ofVirtual();
                Objects.requireNonNull(connection);
                builder.start(receiver::closeForShutdown);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        shutdown();
        assert cancellations == 1;
        instance = new ShutdownFixture();
        shuttingDown = false;
        try {
            shutdown();
            throw new AssertionError("missing null check");
        } catch (NullPointerException expected) {
            assert !Thread.holdsLock(ShutdownFixture.class);
            assert instance.closed.getCount() == 1;
        }
        shuttingDown = false;
        connection = new Object();
        shutdown();
        assert instance.closed.await(3, TimeUnit.SECONDS);
        assert instance.ranOnVirtualThread;
        shutdown();
        assert cancellations == 3;
        System.out.println("ok");
    }
}
