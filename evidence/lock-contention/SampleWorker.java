package example;

final class SampleWorker {
    private final Object workLock = new Object();
    private final Object firstLock = new Object();
    private final Object secondLock = new Object();
    private int workItems;

    void holdLock() throws InterruptedException {
        synchronized (workLock) {
            Thread.sleep(1000);
        }
    }

    void useLock() {
        synchronized (workLock) {
            workItems++;
        }
    }

    void acquireSecond() {
        synchronized (firstLock) {
            synchronized (secondLock) {
                workItems++;
            }
        }
    }

    void acquireFirst() {
        synchronized (secondLock) {
            synchronized (firstLock) {
                workItems++;
            }
        }
    }
}
