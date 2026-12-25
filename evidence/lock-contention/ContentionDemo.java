package example;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class ContentionDemo {
    public static void main(String[] args) throws Exception {
        SampleWorker worker = new SampleWorker();
        Thread owner = new Thread(() -> {
            try {
                worker.holdLock();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }, "demo-lock-owner");
        CountDownLatch completed = new CountDownLatch(1);
        Thread waiter = new Thread(() -> {
            worker.useLock();
            completed.countDown();
        }, "demo-waiter");

        owner.start();
        while (owner.isAlive() && owner.getState() != Thread.State.TIMED_WAITING) {
            Thread.onSpinWait();
        }
        if (!owner.isAlive()) throw new AssertionError("Slow worker never entered its sleep");
        waiter.start();

        if (args.length > 0 && args[0].equals("capture")) {
            // Capture while the slow operation is still in progress.
            while (waiter.isAlive() && waiter.getState() != Thread.State.BLOCKED) {
                Thread.onSpinWait();
            }
            for (int index = 1; index <= 2; index++) {
                Process capture = new ProcessBuilder(
                        System.getProperty("java.home") + "/bin/jcmd",
                        Long.toString(ProcessHandle.current().pid()), "Thread.print", "-l")
                        .redirectOutput(new java.io.File(args[1], "dump-" + index + ".txt"))
                        .redirectError(ProcessBuilder.Redirect.INHERIT)
                        .start();
                if (capture.waitFor() != 0) throw new AssertionError("jcmd failed");
                if (!owner.isAlive()) throw new AssertionError("Capture exceeded the slow operation");
            }
        } else {
            boolean ranDuringSlowOperation = completed.await(250, TimeUnit.MILLISECONDS) && owner.isAlive();
            owner.join();
            waiter.join();
            if (!ranDuringSlowOperation) {
                throw new AssertionError("Independent work was blocked during the slow operation");
            }
            System.out.println("PASS: Independent work completed while the slow operation was still running.");
        }
    }
}
