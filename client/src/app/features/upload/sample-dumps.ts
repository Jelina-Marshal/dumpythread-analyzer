const HEADER = 'Full thread dump OpenJDK 64-Bit Server VM (synthetic sample):';

const MONITOR_WAIT = `
"sample-lock-owner" #21 prio=5
   java.lang.Thread.State: TIMED_WAITING (sleeping)
        at java.lang.Thread.sleep(Thread.java:509)
        at example.SampleWorker.holdLock(SampleWorker.java:11)
        - locked <0x42> (a java.lang.Object)

"sample-blocked-worker" #22 prio=5
   java.lang.Thread.State: BLOCKED (on object monitor)
        at example.SampleWorker.useLock(SampleWorker.java:16)
        - waiting to lock <0x42> (a java.lang.Object)
`;

const DEADLOCK = `
"sample-deadlock-a" #23 prio=5
   java.lang.Thread.State: BLOCKED (on object monitor)
        at example.SampleWorker.acquireSecond(SampleWorker.java:23)
        - waiting to lock <0x52> (a java.lang.Object)
        - locked <0x51> (a java.lang.Object)

"sample-deadlock-b" #24 prio=5
   java.lang.Thread.State: BLOCKED (on object monitor)
        at example.SampleWorker.acquireFirst(SampleWorker.java:31)
        - waiting to lock <0x51> (a java.lang.Object)
        - locked <0x52> (a java.lang.Object)
`;

const FOLLOW_UP = `
"sample-maintenance-worker" #25 prio=5
   java.lang.Thread.State: RUNNABLE
        at example.MaintenanceWorker.run(MaintenanceWorker.java:17)
`;

function queuedWorker(id: number, name = `sample-queued-worker-${id}`): string {
  return `
"${name}" #${id} prio=5
   java.lang.Thread.State: BLOCKED (on object monitor)
        at example.SampleWorker.useLock(SampleWorker.java:16)
        - waiting to lock <0x42> (a java.lang.Object)

`;
}

export function sampleDumps(): File[] {
  return [
    new File(['2026-12-16 10:00:00\n', HEADER, '\n', MONITOR_WAIT, DEADLOCK, queuedWorker(30, '')],
      'sample-dump-1.txt', { type: 'text/plain' }),
    new File(['2026-12-16 10:00:15\n', HEADER, '\n', MONITOR_WAIT, FOLLOW_UP, queuedWorker(31)],
      'sample-dump-2.txt', { type: 'text/plain' }),
  ];
}
